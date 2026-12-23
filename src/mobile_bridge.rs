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

pub const DEFAULT_PORT: u16 = 7842;
const MAX_AUDIO_BODY_BYTES: usize = 32 * 1024 * 1024;
const MAX_HEADER_BYTES: usize = 16 * 1024;
const MAX_HEADERS: usize = 64;
const MAX_PATH_BYTES: usize = 2 * 1024;
const MAX_CONCURRENT_CLIENTS: usize = 8;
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
                        listener = None;
                        if loaded.enabled && !loaded.token.trim().is_empty() {
                            let port = loaded.effective_port();
                            match TcpListener::bind(("0.0.0.0", port)) {
                                Ok(sock) => {
                                    let _ = sock.set_nonblocking(true);
                                    listener = Some(sock);
                                    set_runtime_status(BridgeRuntimeStatus::Running { port });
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
                    if thread::Builder::new()
                        .name("hex-mobile-bridge-client".to_owned())
                        .spawn(move || {
                            let _guard = guard;
                            handle_client(stream, peer, &token, shutdown);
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

    let provided = request
        .authorization
        .as_deref()
        .and_then(|v| v.strip_prefix("Bearer "))
        .unwrap_or("");
    if !constant_time_eq(provided, expected_token) {
        write_json(&mut stream, 401, r#"{"error":"unauthorized"}"#);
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

    let method = request.method.as_str();
    let path = request.path.as_str();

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
}
