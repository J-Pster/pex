//! Native Mobile Bridge: exposes Desktop Hex's local transcription service
//! directly over Tailscale or LAN with Bearer token authentication, so PEX
//! Android can transcribe on this PC's GPU without an external proxy script.

use std::io::{Read, Write};
use std::net::{IpAddr, Ipv4Addr, SocketAddr, TcpListener, TcpStream, UdpSocket};
use std::process::{Command, Stdio};
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

use color_eyre::eyre::{Result, eyre};
use serde::{Deserialize, Serialize};

pub const MOBILE_HISTORY_APP: &str = "PEX Android";

pub const DEFAULT_PORT: u16 = 7842;
pub const DISCOVERY_PORT: u16 = 7843;
const DISCOVERY_MAGIC: &[u8] = b"PEX_DISCOVER_V1";
const MAX_AUDIO_BODY_BYTES: usize = 32 * 1024 * 1024;
const MAX_PAIR_BODY_BYTES: usize = 4 * 1024;
const MAX_HEADER_BYTES: usize = 16 * 1024;
const MAX_HEADERS: usize = 64;
const MAX_PATH_BYTES: usize = 2 * 1024;
const MAX_CONCURRENT_CLIENTS: usize = 8;
const MAX_PENDING_PAIRS: usize = 4;
const PAIR_TTL: Duration = Duration::from_secs(90);
const PAIR_PEER_COOLDOWN: Duration = Duration::from_secs(5);
const DISCOVERY_ADDR_REFRESH: Duration = Duration::from_secs(30);
const STREAM_POLL_TIMEOUT: Duration = Duration::from_millis(500);
const HEADER_DEADLINE: Duration = Duration::from_secs(5);
const BODY_DEADLINE: Duration = Duration::from_secs(30);
const HEALTH_UPSTREAM_TIMEOUT: Duration = Duration::from_secs(5);
const TRANSCRIPTION_UPSTREAM_TIMEOUT: Duration = Duration::from_secs(120);
const TAILSCALE_DETECT_TIMEOUT: Duration = Duration::from_secs(2);

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct MobileBridgeSettings {
    pub enabled: bool,
    pub port: u16,
    pub token: String,
}

impl Default for MobileBridgeSettings {
    fn default() -> Self {
        Self {
            enabled: false,
            port: DEFAULT_PORT,
            token: String::new(),
        }
    }
}

impl MobileBridgeSettings {
    pub fn effective_port(&self) -> u16 {
        if self.port == 0 {
            DEFAULT_PORT
        } else {
            self.port
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum AddressKind {
    Tailscale,
    Lan,
    Loopback,
}

impl AddressKind {
    pub fn label(self) -> &'static str {
        match self {
            Self::Tailscale => "Tailscale",
            Self::Lan => "Local LAN",
            Self::Loopback => "Localhost only",
        }
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct DetectedAddress {
    pub ip: String,
    pub kind: AddressKind,
}

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub enum BridgeRuntimeStatus {
    #[default]
    Stopped,
    Running { port: u16 },
    Error(String),
}

static SETTINGS_GENERATION: AtomicU64 = AtomicU64::new(1);
static RUNTIME_STATUS: OnceLock<Mutex<BridgeRuntimeStatus>> = OnceLock::new();
static PAIR_STORE: OnceLock<Mutex<PairStoreState>> = OnceLock::new();

#[derive(Default)]
struct PairStoreState {
    entries: Vec<PairRequestEntry>,
    last_request_by_peer: std::collections::HashMap<IpAddr, Instant>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum PairDecision {
    Pending,
    Approved,
    Denied,
}

#[derive(Clone, Debug)]
struct PairRequestEntry {
    id: String,
    device_name: String,
    code: String,
    peer_ip: IpAddr,
    created_at: Instant,
    decision: PairDecision,
}

/// Snapshot of a pending mobile pairing request shown in the Desktop Mobile pane.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PairRequestView {
    pub id: String,
    pub device_name: String,
    pub code: String,
    pub peer_ip: String,
}

fn pair_store() -> &'static Mutex<PairStoreState> {
    PAIR_STORE.get_or_init(|| Mutex::new(PairStoreState::default()))
}

fn clear_pair_store() {
    if let Ok(mut guard) = pair_store().lock() {
        guard.entries.clear();
        guard.last_request_by_peer.clear();
    }
}

fn prune_expired(entries: &mut Vec<PairRequestEntry>) {
    let now = Instant::now();
    entries.retain(|entry| now.saturating_duration_since(entry.created_at) < PAIR_TTL);
}

/// Returns all currently pending pairing requests awaiting Desktop approval.
pub fn pending_pair_requests() -> Vec<PairRequestView> {
    let Ok(mut guard) = pair_store().lock() else {
        return Vec::new();
    };
    prune_expired(&mut guard.entries);
    guard
        .entries
        .iter()
        .filter(|entry| entry.decision == PairDecision::Pending)
        .map(|entry| PairRequestView {
            id: entry.id.clone(),
            device_name: entry.device_name.clone(),
            code: entry.code.clone(),
            peer_ip: entry.peer_ip.to_string(),
        })
        .collect()
}

/// Approves a pending pairing request by id so the phone can claim the bridge URL & token once.
pub fn approve_pair_request(id: &str) -> bool {
    let Ok(mut guard) = pair_store().lock() else {
        return false;
    };
    prune_expired(&mut guard.entries);
    if let Some(entry) = guard
        .entries
        .iter_mut()
        .find(|e| e.id == id && e.decision == PairDecision::Pending)
    {
        entry.decision = PairDecision::Approved;
        return true;
    }
    false
}

/// Denies a pending pairing request by id.
pub fn deny_pair_request(id: &str) -> bool {
    let Ok(mut guard) = pair_store().lock() else {
        return false;
    };
    prune_expired(&mut guard.entries);
    if let Some(entry) = guard
        .entries
        .iter_mut()
        .find(|e| e.id == id && e.decision == PairDecision::Pending)
    {
        entry.decision = PairDecision::Denied;
        return true;
    }
    false
}

/// Best-effort human-readable hostname for this PC.
pub fn host_name() -> String {
    if let Ok(name) = std::fs::read_to_string("/etc/hostname") {
        let trimmed = name.trim();
        if !trimmed.is_empty() {
            return trimmed.to_owned();
        }
    }
    for var in ["HOSTNAME", "COMPUTERNAME"] {
        if let Ok(val) = std::env::var(var) {
            let trimmed = val.trim();
            if !trimmed.is_empty() {
                return trimmed.to_owned();
            }
        }
    }
    "PEX Desktop".to_owned()
}

/// Builds the `pex://pair?...` URI encoded in the Desktop QR code.
pub fn build_pair_qr_payload(url: &str, token: &str) -> String {
    let host = host_name();
    let mut query = url::form_urlencoded::Serializer::new(String::new());
    query.append_pair("url", url.trim());
    query.append_pair("token", token.trim());
    query.append_pair("host", &host);
    format!("pex://pair?{}", query.finish())
}

/// Encodes `payload` into a square boolean matrix `(width, dark_modules)` for rendering a QR code.
pub fn qr_matrix(payload: &str) -> Option<(usize, Vec<bool>)> {
    let code = qrcode::QrCode::new(payload.as_bytes()).ok()?;
    let width = code.width();
    let modules = code
        .to_colors()
        .into_iter()
        .map(|c| c == qrcode::Color::Dark)
        .collect();
    Some((width, modules))
}

fn sanitize_device_name(raw: &str) -> String {
    let cleaned: String = raw
        .chars()
        .filter(|c| !c.is_control())
        .take(64)
        .collect();
    let trimmed = cleaned.trim();
    if trimmed.is_empty() {
        "Android phone".to_owned()
    } else {
        trimmed.to_owned()
    }
}

fn generate_pair_id_and_code() -> Result<(String, String)> {
    let mut bytes = [0u8; 20];
    getrandom::fill(&mut bytes)
        .map_err(|error| eyre!("could not generate pairing id: {error}"))?;
    let mut id = String::with_capacity(32);
    for b in &bytes[..16] {
        use std::fmt::Write as _;
        let _ = write!(&mut id, "{b:02x}");
    }
    let raw_num = u32::from_be_bytes([bytes[16], bytes[17], bytes[18], bytes[19]]) % 1_000_000;
    let code = format!("{:03}-{:03}", raw_num / 1000, raw_num % 1000);
    Ok((id, code))
}

fn notify_desktop_pair_request(device_name: &str, code: &str) {
    #[cfg(test)]
    {
        let _ = (device_name, code);
        return;
    }
    #[cfg(not(test))]
    {
    let title = format!("PEX Mobile pairing · {code}");
    let body = format!("{device_name} wants to connect. Open Hex → Mobile to approve.");
    let _ = thread::Builder::new()
        .name("hex-pair-notify".to_owned())
        .spawn(move || {
            #[cfg(target_os = "linux")]
            {
                let _ = Command::new("notify-send")
                    .args([
                        "--app-name=PEX",
                        "--urgency=normal",
                        "--expire-time=15000",
                        "--",
                        &title,
                        &body,
                    ])
                    .stdin(Stdio::null())
                    .stdout(Stdio::null())
                    .stderr(Stdio::null())
                    .status();
            }
            #[cfg(not(target_os = "linux"))]
            {
                let _ = (title, body);
            }
        });
    }
}

fn status_cell() -> &'static Mutex<BridgeRuntimeStatus> {
    RUNTIME_STATUS.get_or_init(|| Mutex::new(BridgeRuntimeStatus::Stopped))
}

fn set_runtime_status(next: BridgeRuntimeStatus) {
    if let Ok(mut guard) = status_cell().lock() {
        *guard = next;
    }
}

pub fn runtime_status() -> BridgeRuntimeStatus {
    status_cell()
        .lock()
        .map(|g| g.clone())
        .unwrap_or(BridgeRuntimeStatus::Stopped)
}

/// Wakes the bridge supervisor immediately after settings change in the UI.
pub fn notify_settings_changed() {
    SETTINGS_GENERATION.fetch_add(1, Ordering::Release);
}

/// Adopts the legacy `~/.config/hex/bridge-token` if present, otherwise generates a new token.
pub fn resolve_or_generate_token() -> Result<String> {
    if let Some(legacy) = read_legacy_bridge_token() {
        return Ok(legacy);
    }
    generate_token()
}

/// Generates a 24-byte (48-hex-char) bearer token prefixed with `pex_bridge_`.
pub fn generate_token() -> Result<String> {
    let mut bytes = [0u8; 24];
    getrandom::fill(&mut bytes)
        .map_err(|error| eyre!("could not generate mobile bridge token: {error}"))?;
    let mut out = String::with_capacity("pex_bridge_".len() + 48);
    out.push_str("pex_bridge_");
    for b in bytes {
        use std::fmt::Write as _;
        let _ = write!(&mut out, "{b:02x}");
    }
    Ok(out)
}

fn read_legacy_bridge_token() -> Option<String> {
    let home = std::env::var_os("HOME")?;
    let path = std::path::PathBuf::from(home)
        .join(".config")
        .join("hex")
        .join("bridge-token");
    let text = std::fs::read_to_string(path).ok()?;
    let trimmed = text.trim();
    if trimmed.len() >= 16 {
        Some(trimmed.to_owned())
    } else {
        None
    }
}

/// Detects the best reachable IPv4 address for Android pairing (Tailscale first, then LAN).
pub fn detect_network_address() -> DetectedAddress {
    if let Some(ts) = detect_tailscale_ipv4() {
        return DetectedAddress {
            ip: ts,
            kind: AddressKind::Tailscale,
        };
    }
    if let Some(lan) = detect_lan_ipv4() {
        return DetectedAddress {
            ip: lan,
            kind: AddressKind::Lan,
        };
    }
    DetectedAddress {
        ip: "127.0.0.1".to_owned(),
        kind: AddressKind::Loopback,
    }
}

fn detect_tailscale_ipv4() -> Option<String> {
    let mut child = Command::new("tailscale")
        .args(["ip", "-4"])
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()
        .ok()?;

    let deadline = Instant::now() + TAILSCALE_DETECT_TIMEOUT;
    let status = loop {
        match child.try_wait().ok()? {
            Some(status) => break status,
            None if Instant::now() >= deadline => {
                let _ = child.kill();
                let _ = child.wait();
                return None;
            }
            None => thread::sleep(Duration::from_millis(25)),
        }
    };
    if !status.success() {
        return None;
    }
    let mut stdout = String::new();
    child.stdout.take()?.read_to_string(&mut stdout).ok()?;
    stdout
        .lines()
        .map(str::trim)
        .find(|line| line.parse::<Ipv4Addr>().is_ok())
        .map(str::to_owned)
}

fn detect_lan_ipv4() -> Option<String> {
    let sock = UdpSocket::bind("0.0.0.0:0").ok()?;
    sock.connect("8.8.8.8:80").ok()?;
    match sock.local_addr().ok()?.ip() {
        IpAddr::V4(v4) if !v4.is_loopback() => Some(v4.to_string()),
        _ => None,
    }
}

/// Only allow Tailscale CGNAT (100.64.0.0/10), private RFC1918 LAN, and loopback peers.
pub fn is_allowed_peer(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v4) => {
            let [a, b, _, _] = v4.octets();
            v4.is_loopback()
                || a == 10
                || (a == 192 && b == 168)
                || (a == 172 && (16..=31).contains(&b))
                || (a == 100 && (64..=127).contains(&b))
        }
        IpAddr::V6(v6) => v6.is_loopback(),
    }
}

pub fn constant_time_eq(a: &str, b: &str) -> bool {
    let ab = a.as_bytes();
    let bb = b.as_bytes();
    if ab.len() != bb.len() || ab.is_empty() {
        return false;
    }
    let mut diff = 0u8;
    for (x, y) in ab.iter().zip(bb.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

pub struct MobileBridgeHandle {
    stop: Arc<AtomicBool>,
    worker: Option<JoinHandle<()>>,
}

impl Drop for MobileBridgeHandle {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Release);
        if let Some(worker) = self.worker.take() {
            let _ = worker.join();
        }
    }
}

/// Starts the background Mobile Bridge supervisor thread inside the Hex Desktop daemon.
pub fn start_supervisor(shutdown: &'static AtomicBool) -> MobileBridgeHandle {
    let stop = Arc::new(AtomicBool::new(false));
    let worker_stop = Arc::clone(&stop);
    let worker = thread::Builder::new()
        .name("hex-mobile-bridge".to_owned())
        .spawn(move || supervisor_loop(shutdown, worker_stop))
        .ok();
    MobileBridgeHandle { stop, worker }
}

struct ActiveClientGuard {
    active: Arc<AtomicUsize>,
}

impl ActiveClientGuard {
    fn try_acquire(active: &Arc<AtomicUsize>, max: usize) -> Option<Self> {
        active
            .try_update(Ordering::AcqRel, Ordering::Acquire, |count| {
                (count < max).then_some(count + 1)
            })
            .ok()?;
        Some(Self {
            active: Arc::clone(active),
        })
    }
}

impl Drop for ActiveClientGuard {
    fn drop(&mut self) {
        self.active.fetch_sub(1, Ordering::AcqRel);
    }
}

fn supervisor_loop(shutdown: &'static AtomicBool, stop: Arc<AtomicBool>) {
    let mut active_cfg: Option<MobileBridgeSettings> = None;
    let mut listener: Option<TcpListener> = None;
    let mut discovery_sock: Option<UdpSocket> = None;
    let mut cached_preferred_url = String::new();
    let mut cached_lan_ip = String::new();
    let mut last_addr_refresh: Option<Instant> = None;
    let host = host_name();
    let mut last_gen = 0u64;
    let mut polls_since_reload = 0u32;
    let active_clients = Arc::new(AtomicUsize::new(0));

    while !shutdown.load(Ordering::Acquire) && !stop.load(Ordering::Acquire) {
        let cur_gen = SETTINGS_GENERATION.load(Ordering::Acquire);
        if cur_gen != last_gen || polls_since_reload >= 16 {
            last_gen = cur_gen;
            polls_since_reload = 0;
            match crate::app_settings::AppSettings::read() {
                Ok(settings) => {
                    let loaded = settings.mobile_bridge;
                    if active_cfg.as_ref() != Some(&loaded) {
                        clear_pair_store();
                        listener = None;
                        discovery_sock = None;
                        if loaded.enabled && !loaded.token.trim().is_empty() {
                            let port = loaded.effective_port();
                            match TcpListener::bind(("0.0.0.0", port)) {
                                Ok(sock) => {
                                    let _ = sock.set_nonblocking(true);
                                    listener = Some(sock);
                                    set_runtime_status(BridgeRuntimeStatus::Running { port });
                                    if let Ok(udp) = UdpSocket::bind(("0.0.0.0", DISCOVERY_PORT)) {
                                        let _ = udp.set_nonblocking(true);
                                        discovery_sock = Some(udp);
                                    }
                                    let detected = detect_network_address();
                                    cached_preferred_url = format!("http://{}:{port}", detected.ip);
                                    cached_lan_ip = detect_lan_ipv4().unwrap_or(detected.ip);
                                    last_addr_refresh = Some(Instant::now());
                                }
                                Err(err) => {
                                    set_runtime_status(BridgeRuntimeStatus::Error(format!(
                                        "Port {port} unavailable: {err}"
                                    )));
                                }
                            }
                        } else {
                            set_runtime_status(BridgeRuntimeStatus::Stopped);
                        }
                        active_cfg = Some(loaded);
                    }
                }
                Err(err) => {
                    tracing::debug!(
                        %err,
                        "skipping mobile bridge settings reload after transient read error"
                    );
                }
            }
        }
        polls_since_reload += 1;

        if let (Some(udp), Some(cfg)) = (&discovery_sock, &active_cfg) {
            if last_addr_refresh.is_none_or(|t| t.elapsed() >= DISCOVERY_ADDR_REFRESH) {
                let port = cfg.effective_port();
                let detected = detect_network_address();
                cached_preferred_url = format!("http://{}:{port}", detected.ip);
                cached_lan_ip = detect_lan_ipv4().unwrap_or(detected.ip);
                last_addr_refresh = Some(Instant::now());
            }
            let mut buf = [0u8; 128];
            while let Ok((len, peer)) = udp.recv_from(&mut buf) {
                if is_allowed_peer(peer.ip())
                    && buf[..len].starts_with(DISCOVERY_MAGIC)
                {
                    let reply = serde_json::json!({
                        "protocol": "pex-bridge-v1",
                        "host": host,
                        "port": cfg.effective_port(),
                        "lan_ip": cached_lan_ip,
                        "preferred_url": cached_preferred_url,
                        "version": env!("CARGO_PKG_VERSION"),
                    })
                    .to_string();
                    let _ = udp.send_to(reply.as_bytes(), peer);
                }
            }
        }

        if let (Some(sock), Some(cfg)) = (&listener, &active_cfg) {
            match sock.accept() {
                Ok((mut stream, peer)) => {
                    let Some(guard) =
                        ActiveClientGuard::try_acquire(&active_clients, MAX_CONCURRENT_CLIENTS)
                    else {
                        let _ = stream.set_nonblocking(true);
                        write_json(&mut stream, 503, r#"{"error":"bridge-busy"}"#);
                        continue;
                    };
                    let token = cfg.token.trim().to_owned();
                    let preferred_url = cached_preferred_url.clone();
                    let host_copy = host.clone();
                    if thread::Builder::new()
                        .name("hex-mobile-bridge-client".to_owned())
                        .spawn(move || {
                            let _guard = guard;
                            handle_client(
                                stream,
                                peer,
                                &token,
                                &preferred_url,
                                &host_copy,
                                shutdown,
                            );
                        })
                        .is_err()
                    {
                        tracing::warn!("could not spawn mobile bridge client handler");
                    }
                    continue;
                }
                Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => {}
                Err(_) => {}
            }
        }
        thread::sleep(Duration::from_millis(50));
    }
    clear_pair_store();
    set_runtime_status(BridgeRuntimeStatus::Stopped);
}

struct BridgeRequest {
    method: String,
    path: String,
    authorization: Option<String>,
    content_length: Option<usize>,
    content_type: String,
    body_prefix: Vec<u8>,
}

#[derive(Debug, PartialEq, Eq)]
enum RequestReadError {
    TooLarge,
    Invalid,
    Deadline,
    Shutdown,
    Io,
}

fn read_request_until(
    stream: &mut TcpStream,
    shutdown: &AtomicBool,
    deadline: Instant,
) -> std::result::Result<BridgeRequest, RequestReadError> {
    let mut data = Vec::with_capacity(1024);
    let mut buffer = [0_u8; 1024];
    let header_end = loop {
        if shutdown.load(Ordering::Acquire) {
            return Err(RequestReadError::Shutdown);
        }
        if Instant::now() >= deadline {
            return Err(RequestReadError::Deadline);
        }
        let read = match stream.read(&mut buffer) {
            Ok(read) => read,
            Err(error)
                if matches!(
                    error.kind(),
                    std::io::ErrorKind::WouldBlock | std::io::ErrorKind::TimedOut
                ) =>
            {
                continue;
            }
            Err(_) => return Err(RequestReadError::Io),
        };
        if Instant::now() >= deadline {
            return Err(RequestReadError::Deadline);
        }
        if read == 0 {
            return Err(RequestReadError::Invalid);
        }
        if data.len() + read > MAX_HEADER_BYTES {
            return Err(RequestReadError::TooLarge);
        }
        data.extend_from_slice(&buffer[..read]);
        if let Some(end) = data.windows(4).position(|window| window == b"\r\n\r\n") {
            break end;
        }
    };

    let header = std::str::from_utf8(&data[..header_end]).map_err(|_| RequestReadError::Invalid)?;
    let mut lines = header.split("\r\n");
    let mut request_line = lines
        .next()
        .ok_or(RequestReadError::Invalid)?
        .split_ascii_whitespace();
    let method = request_line.next().ok_or(RequestReadError::Invalid)?;
    let path = request_line.next().ok_or(RequestReadError::Invalid)?;
    let version = request_line.next().ok_or(RequestReadError::Invalid)?;
    if request_line.next().is_some()
        || !matches!(version, "HTTP/1.0" | "HTTP/1.1")
        || !path.starts_with('/')
        || path.len() > MAX_PATH_BYTES
    {
        return Err(RequestReadError::Invalid);
    }

    let mut authorization = None;
    let mut content_length = None;
    let mut content_type = "audio/wav".to_owned();
    for (index, line) in lines.enumerate() {
        if index >= MAX_HEADERS {
            return Err(RequestReadError::TooLarge);
        }
        let (name, value) = line.split_once(':').ok_or(RequestReadError::Invalid)?;
        if name.eq_ignore_ascii_case("authorization") {
            authorization = Some(value.trim().to_owned());
        } else if name.eq_ignore_ascii_case("content-length") {
            if content_length.is_some() {
                return Err(RequestReadError::Invalid);
            }
            content_length = Some(
                value
                    .trim()
                    .parse::<usize>()
                    .map_err(|_| RequestReadError::Invalid)?,
            );
        } else if name.eq_ignore_ascii_case("content-type") {
            content_type = value.trim().to_owned();
        } else if name.eq_ignore_ascii_case("transfer-encoding") {
            return Err(RequestReadError::Invalid);
        }
    }

    let body_prefix = data[header_end + 4..].to_vec();
    if content_length.is_some_and(|length| body_prefix.len() > length) {
        return Err(RequestReadError::Invalid);
    }

    Ok(BridgeRequest {
        method: method.to_owned(),
        path: path.to_owned(),
        authorization,
        content_length,
        content_type,
        body_prefix,
    })
}

enum BodyReadError {
    TooLarge,
    Invalid,
    Deadline,
    Shutdown,
}

fn read_body_bounded(
    stream: &mut TcpStream,
    content_length: usize,
    body: &mut Vec<u8>,
    shutdown: &AtomicBool,
    maximum: usize,
    timeout: Duration,
) -> std::result::Result<(), BodyReadError> {
    if content_length == 0 || content_length > maximum {
        return Err(BodyReadError::TooLarge);
    }
    if body.len() > content_length {
        return Err(BodyReadError::Invalid);
    }
    body.try_reserve_exact(content_length - body.len())
        .map_err(|_| BodyReadError::TooLarge)?;
    let deadline = Instant::now() + timeout;
    let mut buffer = [0_u8; 16 * 1024];
    while body.len() < content_length {
        if shutdown.load(Ordering::Acquire) {
            return Err(BodyReadError::Shutdown);
        }
        if Instant::now() >= deadline {
            return Err(BodyReadError::Deadline);
        }
        let remaining = content_length - body.len();
        let read_length = remaining.min(buffer.len());
        let read = match stream.read(&mut buffer[..read_length]) {
            Ok(read) => read,
            Err(error)
                if matches!(
                    error.kind(),
                    std::io::ErrorKind::WouldBlock | std::io::ErrorKind::TimedOut
                ) =>
            {
                continue;
            }
            Err(_) => return Err(BodyReadError::Invalid),
        };
        if Instant::now() >= deadline {
            return Err(BodyReadError::Deadline);
        }
        if read == 0 {
            return Err(BodyReadError::Invalid);
        }
        body.extend_from_slice(&buffer[..read]);
    }
    Ok(())
}

fn handle_client(
    mut stream: TcpStream,
    peer: SocketAddr,
    expected_token: &str,
    preferred_url: &str,
    host: &str,
    shutdown: &AtomicBool,
) {
    // Accepted sockets inherit non-blocking mode from the listener on macOS/Windows.
    let _ = stream.set_nonblocking(false);
    if !is_allowed_peer(peer.ip()) {
        write_json(&mut stream, 403, r#"{"error":"forbidden-peer"}"#);
        return;
    }
    let _ = stream.set_read_timeout(Some(STREAM_POLL_TIMEOUT));
    let _ = stream.set_write_timeout(Some(Duration::from_secs(30)));

    let request = match read_request_until(&mut stream, shutdown, Instant::now() + HEADER_DEADLINE)
    {
        Ok(request) => request,
        Err(RequestReadError::TooLarge) => {
            write_json(&mut stream, 431, r#"{"error":"headers-too-large"}"#);
            return;
        }
        Err(RequestReadError::Deadline) => {
            write_json(&mut stream, 408, r#"{"error":"request-timeout"}"#);
            return;
        }
        Err(RequestReadError::Shutdown) => {
            write_json(&mut stream, 503, r#"{"error":"shutting-down"}"#);
            return;
        }
        Err(RequestReadError::Invalid) => {
            write_json(&mut stream, 400, r#"{"error":"bad-request"}"#);
            return;
        }
        Err(RequestReadError::Io) => return,
    };

    let method = request.method.as_str();
    let path = request.path.as_str();

    // Unauthenticated LAN/Tailscale pairing flow (explicitly approved on Desktop).
    if method == "POST" && (path == "/pair/request" || path.starts_with("/pair/request?")) {
        handle_pair_request(&mut stream, peer.ip(), request, host, shutdown);
        return;
    }
    if method == "GET" && path.starts_with("/pair/status") {
        handle_pair_status(&mut stream, peer.ip(), path, preferred_url, expected_token, host);
        return;
    }

    let provided = request
        .authorization
        .as_deref()
        .and_then(|v| v.strip_prefix("Bearer "))
        .unwrap_or("");
    if !constant_time_eq(provided, expected_token) {
        write_json(&mut stream, 401, r#"{"error":"unauthorized"}"#);
        return;
    }

    if method == "GET" && (path == "/history" || path.starts_with("/history?")) {
        handle_history(&mut stream, path, host);
        return;
    }
    if method == "GET"
        && (path == "/config/post-processing" || path.starts_with("/config/post-processing?"))
    {
        handle_post_processing_config(&mut stream);
        return;
    }

    let endpoint = match crate::local_api::discover() {
        Ok(crate::local_api::Discovered::Live(ep)) => ep,
        Ok(crate::local_api::Discovered::Absent) => {
            write_json(
                &mut stream,
                503,
                r#"{"error":"hex-local-api-unavailable","detail":"Hex local API is not running"}"#,
            );
            return;
        }
        Err(e) => {
            write_json(
                &mut stream,
                503,
                &serde_json::json!({ "error": "hex-local-api-unavailable", "detail": e.to_string() }).to_string(),
            );
            return;
        }
    };

    if method == "GET" && (path == "/health" || path.starts_with("/health?")) {
        let url = format!("{}/health", endpoint.url());
        let agent = crate::net::loopback_agent(|cfg| {
            cfg.http_status_as_error(false)
                .timeout_global(Some(HEALTH_UPSTREAM_TIMEOUT))
        });
        match agent
            .get(&url)
            .header("Authorization", &format!("Bearer {}", endpoint.token()))
            .call()
        {
            Ok(mut resp) => {
                let status = resp.status().as_u16();
                let body = resp.body_mut().read_to_string().unwrap_or_default();
                if status == 200 {
                    let hex_json: serde_json::Value =
                        serde_json::from_str(&body).unwrap_or(serde_json::Value::Null);
                    let out = serde_json::json!({ "ok": true, "hex": hex_json }).to_string();
                    write_json(&mut stream, 200, &out);
                } else {
                    let fallback =
                        serde_json::json!({ "ok": false, "error": format!("upstream-http-{status}") })
                            .to_string();
                    let payload = if body.trim().is_empty() {
                        &fallback
                    } else {
                        &body
                    };
                    write_json(&mut stream, status, payload);
                }
            }
            Err(e) => {
                write_json(
                    &mut stream,
                    502,
                    &serde_json::json!({ "ok": false, "error": e.to_string() }).to_string(),
                );
            }
        }
        return;
    }

    if method == "POST" && (path == "/transcriptions" || path.starts_with("/transcriptions?")) {
        let content_length = request.content_length.unwrap_or(0);
        let mut body = request.body_prefix;
        if let Err(err) = read_body_bounded(
            &mut stream,
            content_length,
            &mut body,
            shutdown,
            MAX_AUDIO_BODY_BYTES,
            BODY_DEADLINE,
        ) {
            match err {
                BodyReadError::TooLarge => {
                    write_json(&mut stream, 413, r#"{"error":"invalid-audio-size"}"#);
                }
                BodyReadError::Deadline => {
                    write_json(&mut stream, 408, r#"{"error":"request-timeout"}"#);
                }
                BodyReadError::Shutdown => {
                    write_json(&mut stream, 503, r#"{"error":"shutting-down"}"#);
                }
                BodyReadError::Invalid => {
                    write_json(&mut stream, 400, r#"{"error":"incomplete-body"}"#);
                }
            }
            return;
        }
        let active_model = crate::app_settings::AppSettings::read()
            .map(|s| s.transcription.model.as_str().to_owned())
            .unwrap_or_else(|_| "whisper_large_v3_turbo".to_owned());
        let forward_path = append_default_model(path, &active_model);
        let url = format!("{}{}", endpoint.url(), forward_path);
        let agent = crate::net::loopback_agent(|cfg| {
            cfg.http_status_as_error(false)
                .timeout_global(Some(TRANSCRIPTION_UPSTREAM_TIMEOUT))
        });
        match agent
            .post(&url)
            .header("Authorization", &format!("Bearer {}", endpoint.token()))
            .header("Content-Type", &request.content_type)
            .send(&body)
        {
            Ok(mut resp) => {
                let status = resp.status().as_u16();
                let text = resp.body_mut().read_to_string().unwrap_or_default();
                if status == 200 {
                    record_mobile_transcription_in_history(&text, &active_model);
                }
                write_json(&mut stream, status, &text);
            }
            Err(e) => {
                write_json(
                    &mut stream,
                    502,
                    &serde_json::json!({ "error": e.to_string() }).to_string(),
                );
            }
        }
        return;
    }

    write_json(&mut stream, 404, r#"{"error":"not-found"}"#);
}

#[derive(Deserialize)]
struct PairRequestBody {
    #[serde(default)]
    device_name: String,
}

fn handle_pair_request(
    stream: &mut TcpStream,
    peer_ip: IpAddr,
    request: BridgeRequest,
    host: &str,
    shutdown: &AtomicBool,
) {
    let device_name = if let Some(content_length) = request.content_length {
        if content_length > 0 {
            let mut body = request.body_prefix;
            if let Err(err) = read_body_bounded(
                stream,
                content_length,
                &mut body,
                shutdown,
                MAX_PAIR_BODY_BYTES,
                HEADER_DEADLINE,
            ) {
                let (code, msg) = match err {
                    BodyReadError::TooLarge => (413, r#"{"error":"payload-too-large"}"#),
                    BodyReadError::Deadline => (408, r#"{"error":"request-timeout"}"#),
                    BodyReadError::Shutdown => (503, r#"{"error":"shutting-down"}"#),
                    BodyReadError::Invalid => (400, r#"{"error":"bad-request"}"#),
                };
                write_json(stream, code, msg);
                return;
            }
            serde_json::from_slice::<PairRequestBody>(&body)
                .map(|b| sanitize_device_name(&b.device_name))
                .unwrap_or_else(|_| "Android phone".to_owned())
        } else {
            "Android phone".to_owned()
        }
    } else {
        "Android phone".to_owned()
    };

    let Ok((id, code)) = generate_pair_id_and_code() else {
        write_json(stream, 500, r#"{"error":"pair-init-failed"}"#);
        return;
    };

    {
        let Ok(mut guard) = pair_store().lock() else {
            write_json(stream, 500, r#"{"error":"pair-store-unavailable"}"#);
            return;
        };
        let now = Instant::now();
        prune_expired(&mut guard.entries);
        guard
            .last_request_by_peer
            .retain(|_, last| now.saturating_duration_since(*last) < PAIR_PEER_COOLDOWN);
        if guard.last_request_by_peer.contains_key(&peer_ip) {
            write_json(stream, 429, r#"{"error":"pair-request-rate-limited"}"#);
            return;
        }
        let has_existing_pending = guard
            .entries
            .iter()
            .any(|e| e.peer_ip == peer_ip && e.decision == PairDecision::Pending);
        let pending_count = guard
            .entries
            .iter()
            .filter(|e| e.decision == PairDecision::Pending)
            .count();
        if !has_existing_pending && pending_count >= MAX_PENDING_PAIRS {
            write_json(stream, 429, r#"{"error":"too-many-pairing-requests"}"#);
            return;
        }
        // Replace any previous pending request from the same peer IP.
        guard
            .entries
            .retain(|e| !(e.peer_ip == peer_ip && e.decision == PairDecision::Pending));
        guard.last_request_by_peer.insert(peer_ip, now);
        guard.entries.push(PairRequestEntry {
            id: id.clone(),
            device_name: device_name.clone(),
            code: code.clone(),
            peer_ip,
            created_at: now,
            decision: PairDecision::Pending,
        });
    }

    notify_desktop_pair_request(&device_name, &code);
    let out = serde_json::json!({
        "request_id": id,
        "code": code,
        "host": host,
        "expires_in": PAIR_TTL.as_secs(),
    })
    .to_string();
    write_json(stream, 200, &out);
}

fn connected_url_from_stream(stream: &TcpStream) -> Option<String> {
    let local = stream.local_addr().ok()?;
    match local.ip() {
        IpAddr::V4(v4) if !v4.is_unspecified() => Some(format!("http://{v4}:{}", local.port())),
        _ => None,
    }
}

fn handle_pair_status(
    stream: &mut TcpStream,
    peer_ip: IpAddr,
    path: &str,
    preferred_url: &str,
    expected_token: &str,
    host: &str,
) {
    let Some(id) = extract_query_param(path, "id") else {
        write_json(stream, 400, r#"{"error":"missing-id"}"#);
        return;
    };
    let decision = {
        let Ok(mut guard) = pair_store().lock() else {
            write_json(stream, 500, r#"{"error":"pair-store-unavailable"}"#);
            return;
        };
        prune_expired(&mut guard.entries);
        let pos = guard
            .entries
            .iter()
            .position(|e| e.id == id && e.peer_ip == peer_ip);
        match pos {
            Some(idx) => match guard.entries[idx].decision {
                PairDecision::Pending => Some(PairDecision::Pending),
                PairDecision::Approved => {
                    // One-time delivery: remove immediately so the token cannot be claimed twice.
                    guard.entries.remove(idx);
                    Some(PairDecision::Approved)
                }
                PairDecision::Denied => {
                    guard.entries.remove(idx);
                    Some(PairDecision::Denied)
                }
            },
            None => None,
        }
    };

    match decision {
        Some(PairDecision::Pending) => {
            write_json(stream, 200, r#"{"status":"pending"}"#);
        }
        Some(PairDecision::Denied) => {
            write_json(stream, 200, r#"{"status":"denied"}"#);
        }
        Some(PairDecision::Approved) => {
            let lan_url = connected_url_from_stream(stream)
                .unwrap_or_else(|| preferred_url.to_owned());
            let out = serde_json::json!({
                "status": "approved",
                "url": preferred_url,
                "lan_url": lan_url,
                "token": expected_token,
                "host": host,
            })
            .to_string();
            write_json(stream, 200, &out);
        }
        None => {
            write_json(stream, 200, r#"{"status":"expired"}"#);
        }
    }
}

fn extract_query_param(path: &str, key: &str) -> Option<String> {
    let query = path.split_once('?')?.1;
    for (k, v) in url::form_urlencoded::parse(query.as_bytes()) {
        if k == key {
            let val = v.trim();
            if !val.is_empty() {
                return Some(val.to_owned());
            }
        }
    }
    None
}

fn handle_post_processing_config(stream: &mut TcpStream) {
    let settings = match crate::app_settings::AppSettings::read() {
        Ok(s) => s,
        Err(err) => {
            write_json(
                stream,
                500,
                &serde_json::json!({ "error": "settings-read-failed", "detail": err.to_string() })
                    .to_string(),
            );
            return;
        }
    };
    let vocabulary: Vec<String> = settings
        .vocabulary
        .iter()
        .map(|entry| entry.term.trim().to_owned())
        .filter(|t| !t.is_empty())
        .collect();
    let replacements: Vec<serde_json::Value> = settings
        .dictation_processing
        .default_mode
        .replacements
        .iter()
        .filter(|r| !r.matched_phrase.trim().is_empty() && !r.output.trim().is_empty())
        .map(|r| {
            serde_json::json!({
                "heard": r.matched_phrase.trim(),
                "write": r.output.trim(),
            })
        })
        .collect();
    let out = serde_json::json!({
        "clean_up_what_i_say": settings.clean_up_what_i_say,
        "vocabulary": vocabulary,
        "replacements": replacements,
    })
    .to_string();
    write_json(stream, 200, &out);
}

fn handle_history(stream: &mut TcpStream, path: &str, host: &str) {
    let limit = extract_query_param(path, "limit")
        .and_then(|v| v.parse::<usize>().ok())
        .unwrap_or(100)
        .clamp(1, 200);
    let Ok(dir) = crate::app_paths::support_dir() else {
        write_json(stream, 500, r#"{"error":"history-path-unavailable"}"#);
        return;
    };
    let history_path = dir.join("history.json");
    let retention = crate::app_settings::AppSettings::read()
        .map(|s| s.history_retention)
        .unwrap_or_default();
    let now_ms = crate::history::now_ms();
    let entries = match crate::history::read_snapshot(&history_path) {
        Ok(entries) => entries,
        Err(err) => {
            write_json(
                stream,
                500,
                &serde_json::json!({ "error": "history-read-failed", "detail": err.to_string() })
                    .to_string(),
            );
            return;
        }
    };
    let items = serialize_history_items(&entries, retention, now_ms, limit);
    let out = serde_json::json!({
        "host": host,
        "items": items,
    })
    .to_string();
    write_json(stream, 200, &out);
}

fn record_mobile_transcription_in_history(response_json: &str, model_id: &str) {
    let parsed: serde_json::Value = match serde_json::from_str(response_json) {
        Ok(val) => val,
        Err(_) => return,
    };
    let text = parsed
        .get("text")
        .and_then(serde_json::Value::as_str)
        .map(str::trim)
        .unwrap_or("");
    if text.is_empty() {
        return;
    }
    let Ok(dir) = crate::app_paths::support_dir() else {
        return;
    };
    let retention = crate::app_settings::AppSettings::read()
        .map(|s| s.history_retention)
        .unwrap_or_default();
    if retention.is_off() {
        return;
    }
    let now_ms = crate::history::now_ms();
    let mut store =
        crate::history::HistoryStore::open(dir.join("history.json"), retention, now_ms);
    let _ = store.record(
        crate::history::HistoryDraft {
            kind: crate::history::HistoryKind::Dictation,
            raw_text: text.to_owned(),
            final_text: text.to_owned(),
            ocr_prompt: None,
            application: Some(MOBILE_HISTORY_APP.to_owned()),
            processing: None,
            audio_ms: 0,
            inference_ms: 0,
            total_ms: 0,
            recording: None,
            model: Some(model_id.to_owned()),
        },
        now_ms,
    );
}

fn serialize_history_items(
    entries: &[crate::history::HistoryEntry],
    retention: crate::history::HistoryRetention,
    now_ms: u64,
    limit: usize,
) -> Vec<serde_json::Value> {
    let cutoff = retention.cutoff(now_ms);
    let mut filtered: Vec<&crate::history::HistoryEntry> = entries
        .iter()
        .filter(|e| !e.cancelled)
        .filter(|e| e.application.as_deref() != Some(MOBILE_HISTORY_APP))
        .filter(|e| !e.final_text.trim().is_empty())
        .filter(|e| cutoff.is_none_or(|min_ts| e.timestamp_ms >= min_ts))
        .collect();
    filtered.sort_by(|a, b| b.timestamp_ms.cmp(&a.timestamp_ms).then_with(|| b.id.cmp(&a.id)));
    filtered
        .into_iter()
        .take(limit)
        .map(|e| {
            serde_json::json!({
                "id": format!("pc-{}", e.id),
                "text": e.final_text,
                "timestamp_ms": e.timestamp_ms,
                "model": e.model,
                "app": e.application,
            })
        })
        .collect()
}

pub fn append_default_model(path: &str, model_id: &str) -> String {
    if path.contains("model=") {
        return path.to_owned();
    }
    if path.contains('?') {
        format!("{path}&model={model_id}")
    } else {
        format!("{path}?model={model_id}")
    }
}

fn write_json(stream: &mut TcpStream, status: u16, body: &str) {
    let reason = match status {
        200 => "OK",
        400 => "Bad Request",
        401 => "Unauthorized",
        403 => "Forbidden",
        404 => "Not Found",
        408 => "Request Timeout",
        409 => "Conflict",
        411 => "Length Required",
        413 => "Payload Too Large",
        415 => "Unsupported Media Type",
        422 => "Unprocessable Content",
        429 => "Too Many Requests",
        431 => "Request Header Fields Too Large",
        500 => "Internal Server Error",
        502 => "Bad Gateway",
        503 => "Service Unavailable",
        504 => "Gateway Timeout",
        _ => "Error",
    };
    let resp = format!(
        "HTTP/1.1 {status} {reason}\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
        body.len()
    );
    let _ = stream.write_all(resp.as_bytes());
    let _ = stream.flush();
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn allows_only_tailscale_lan_and_loopback() {
        assert!(is_allowed_peer(IpAddr::V4(Ipv4Addr::new(100, 117, 77, 84))));
        assert!(is_allowed_peer(IpAddr::V4(Ipv4Addr::new(192, 168, 1, 5))));
        assert!(is_allowed_peer(IpAddr::V4(Ipv4Addr::new(10, 0, 0, 2))));
        assert!(is_allowed_peer(IpAddr::V4(Ipv4Addr::new(127, 0, 0, 1))));
        assert!(!is_allowed_peer(IpAddr::V4(Ipv4Addr::new(8, 8, 8, 8))));
        assert!(!is_allowed_peer(IpAddr::V4(Ipv4Addr::new(100, 63, 0, 1))));
    }

    #[test]
    fn constant_time_token_comparison() {
        assert!(constant_time_eq("pex_bridge_abc123", "pex_bridge_abc123"));
        assert!(!constant_time_eq("pex_bridge_abc123", "pex_bridge_abc124"));
        assert!(!constant_time_eq("", ""));
    }

    #[test]
    fn appends_default_model_only_when_missing() {
        assert_eq!(
            append_default_model("/transcriptions?language=auto", "whisper_large_v3_turbo"),
            "/transcriptions?language=auto&model=whisper_large_v3_turbo"
        );
        assert_eq!(
            append_default_model("/transcriptions", "parakeet_v3"),
            "/transcriptions?model=parakeet_v3"
        );
        assert_eq!(
            append_default_model("/transcriptions?model=parakeet_v3", "whisper_large_v3_turbo"),
            "/transcriptions?model=parakeet_v3"
        );
    }

    #[test]
    fn generated_token_has_expected_prefix_and_length() {
        let tok = generate_token().expect("CSPRNG should succeed");
        assert!(tok.starts_with("pex_bridge_"));
        assert_eq!(tok.len(), "pex_bridge_".len() + 48);
    }

    #[test]
    fn read_request_rejects_oversized_unterminated_line() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let writer = thread::spawn(move || {
            let mut client = TcpStream::connect(addr).unwrap();
            let oversized = vec![b'A'; MAX_HEADER_BYTES + 2048];
            let _ = client.write_all(&oversized);
        });
        let (mut server, _) = listener.accept().unwrap();
        let _ = server.set_read_timeout(Some(Duration::from_millis(100)));
        let shutdown = AtomicBool::new(false);
        let result = read_request_until(
            &mut server,
            &shutdown,
            Instant::now() + Duration::from_secs(2),
        );
        assert!(matches!(result, Err(RequestReadError::TooLarge)));
        let _ = writer.join();
    }

    #[test]
    fn read_request_enforces_header_deadline() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let _client = TcpStream::connect(addr).unwrap();
        let (mut server, _) = listener.accept().unwrap();
        let _ = server.set_read_timeout(Some(Duration::from_millis(20)));
        let shutdown = AtomicBool::new(false);
        let result = read_request_until(
            &mut server,
            &shutdown,
            Instant::now() + Duration::from_millis(60),
        );
        assert!(matches!(result, Err(RequestReadError::Deadline)));
    }

    #[test]
    fn active_client_guard_caps_concurrency_and_releases_on_drop() {
        let counter = Arc::new(AtomicUsize::new(0));
        let g1 = ActiveClientGuard::try_acquire(&counter, 2).expect("slot 1");
        let g2 = ActiveClientGuard::try_acquire(&counter, 2).expect("slot 2");
        assert!(ActiveClientGuard::try_acquire(&counter, 2).is_none());
        drop(g1);
        let g3 = ActiveClientGuard::try_acquire(&counter, 2).expect("slot 1 reused");
        drop(g2);
        drop(g3);
        assert_eq!(counter.load(Ordering::Acquire), 0);
    }

    #[test]
    fn qr_payload_encodes_and_generates_square_matrix() {
        let payload = build_pair_qr_payload("http://100.117.77.84:7842", "pex_bridge_0000000000000000");
        assert!(payload.starts_with("pex://pair?"));
        assert!(payload.contains("url=http%3A%2F%2F100.117.77.84%3A7842"));
        assert!(payload.contains("token=pex_bridge_0000000000000000"));
        let (width, modules) = qr_matrix(&payload).expect("QR code should encode");
        assert!(width >= 21);
        assert_eq!(modules.len(), width * width);
    }

    static PAIR_TEST_LOCK: Mutex<()> = Mutex::new(());

    #[test]
    fn pair_approve_and_deny_lifecycle() {
        let _test_guard = PAIR_TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let peer: IpAddr = "192.168.1.42".parse().unwrap();
        let (id, code) = generate_pair_id_and_code().unwrap();
        assert_eq!(code.len(), 7);
        assert_eq!(&code[3..4], "-");
        {
            let mut guard = pair_store().lock().unwrap();
            guard.entries.push(PairRequestEntry {
                id: id.clone(),
                device_name: sanitize_device_name("Galaxy S24+\n\t"),
                code: code.clone(),
                peer_ip: peer,
                created_at: Instant::now(),
                decision: PairDecision::Pending,
            });
        }
        assert!(pending_pair_requests().iter().any(|r| r.id == id && r.device_name == "Galaxy S24+"));
        assert!(approve_pair_request(&id));
        assert!(!pending_pair_requests().iter().any(|r| r.id == id));
        // Second approve returns false because it's no longer pending.
        assert!(!approve_pair_request(&id));
    }

    #[test]
    fn clear_pair_store_removes_pending_and_cooldowns() {
        let _test_guard = PAIR_TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let peer: IpAddr = "192.168.1.99".parse().unwrap();
        let (id, code) = generate_pair_id_and_code().unwrap();
        {
            let mut guard = pair_store().lock().unwrap();
            guard.last_request_by_peer.insert(peer, Instant::now());
            guard.entries.push(PairRequestEntry {
                id: id.clone(),
                device_name: "Pixel".to_owned(),
                code,
                peer_ip: peer,
                created_at: Instant::now(),
                decision: PairDecision::Pending,
            });
        }
        clear_pair_store();
        assert!(!pending_pair_requests().iter().any(|r| r.id == id));
        assert!(!pair_store().lock().unwrap().last_request_by_peer.contains_key(&peer));
    }

    #[test]
    fn pair_request_rate_limits_same_peer_and_status_includes_lan_url() {
        let _test_guard = PAIR_TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        clear_pair_store();
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let peer: IpAddr = "192.168.1.77".parse().unwrap();
        let shutdown = AtomicBool::new(false);

        // First request from peer succeeds.
        let c1 = thread::spawn(move || {
            let mut client = TcpStream::connect(addr).unwrap();
            let mut resp = String::new();
            let _ = client.read_to_string(&mut resp);
            resp
        });
        let (mut s1, _) = listener.accept().unwrap();
        let req1 = BridgeRequest {
            method: "POST".to_owned(),
            path: "/pair/request".to_owned(),
            authorization: None,
            content_length: None,
            content_type: "application/json".to_owned(),
            body_prefix: Vec::new(),
        };
        handle_pair_request(&mut s1, peer, req1, "test-host", &shutdown);
        drop(s1);
        let resp1 = c1.join().unwrap();
        assert!(resp1.starts_with("HTTP/1.1 200 OK"), "resp1={resp1}");
        let body1 = resp1.split("\r\n\r\n").nth(1).unwrap();
        let json1: serde_json::Value = serde_json::from_str(body1).unwrap();
        let request_id = json1["request_id"].as_str().unwrap().to_owned();

        // Immediate second request from same peer is rate-limited (429).
        let c2 = thread::spawn(move || {
            let mut client = TcpStream::connect(addr).unwrap();
            let mut resp = String::new();
            let _ = client.read_to_string(&mut resp);
            resp
        });
        let (mut s2, _) = listener.accept().unwrap();
        let req2 = BridgeRequest {
            method: "POST".to_owned(),
            path: "/pair/request".to_owned(),
            authorization: None,
            content_length: None,
            content_type: "application/json".to_owned(),
            body_prefix: Vec::new(),
        };
        handle_pair_request(&mut s2, peer, req2, "test-host", &shutdown);
        drop(s2);
        let resp2 = c2.join().unwrap();
        assert!(resp2.starts_with("HTTP/1.1 429 Too Many Requests"), "resp2={resp2}");

        // Approve and verify /pair/status returns both url and lan_url.
        assert!(approve_pair_request(&request_id));
        let c3 = thread::spawn(move || {
            let mut client = TcpStream::connect(addr).unwrap();
            let mut resp = String::new();
            let _ = client.read_to_string(&mut resp);
            resp
        });
        let (mut s3, _) = listener.accept().unwrap();
        handle_pair_status(
            &mut s3,
            peer,
            &format!("/pair/status?id={request_id}"),
            "http://100.117.77.84:7842",
            "pex_bridge_testtoken",
            "test-host",
        );
        drop(s3);
        let resp3 = c3.join().unwrap();
        assert!(resp3.starts_with("HTTP/1.1 200 OK"), "resp3={resp3}");
        let body3 = resp3.split("\r\n\r\n").nth(1).unwrap();
        let json3: serde_json::Value = serde_json::from_str(body3).unwrap();
        assert_eq!(json3["status"], "approved");
        assert_eq!(json3["url"], "http://100.117.77.84:7842");
        assert_eq!(json3["lan_url"], format!("http://127.0.0.1:{}", addr.port()));
    }

    #[test]
    fn history_serialization_filters_cancelled_and_sorts_newest_first() {
        use crate::history::{HistoryEntry, HistoryKind, HistoryRetention};
        let make = |id: u64, ts: u64, text: &str, cancelled: bool| HistoryEntry {
            cancelled,
            id,
            timestamp_ms: ts,
            kind: HistoryKind::Dictation,
            raw_text: text.into(),
            final_text: text.into(),
            ocr_prompt: None,
            application: Some("Chrome".into()),
            processing: None,
            audio_ms: 1000,
            inference_ms: 200,
            total_ms: 1200,
            recording_bytes: 0,
            model: Some("Whisper large-v3-turbo".into()),
            language: None,
            text_ms: None,
            versions: Vec::new(),
        };
        let entries = vec![
            make(1, 1000, "older", false),
            make(2, 2000, "cancelled entry", true),
            make(3, 3000, "newest", false),
            make(4, 4000, "   ", false),
        ];
        let items = serialize_history_items(&entries, HistoryRetention::Forever, 5000, 10);
        assert_eq!(items.len(), 2);
        assert_eq!(items[0]["id"], "pc-3");
        assert_eq!(items[0]["text"], "newest");
        assert_eq!(items[1]["id"], "pc-1");
        assert_eq!(items[1]["text"], "older");
    }
}
