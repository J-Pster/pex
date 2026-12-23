//! The Mobile pane: native Mobile Bridge configuration so PEX Android can
//! transcribe on this PC's GPU over Tailscale or LAN without an external proxy.

use std::sync::mpsc::{self, Receiver, TryRecvError};
use std::thread;
use std::time::Duration;

use rune::{Color, El, Icon, Tx, col, el, row, text};

use super::controls::{
    self, ButtonKind, CardRow, Paint, button, button_enabled, icon_row, note, section, step_row,
};
use super::icons;
use super::{Pane, Ui, settings_body};
use crate::desktop::i18n::tr;
use crate::mobile_bridge::{
    self, AddressKind, BridgeRuntimeStatus, DetectedAddress, PairRequestView,
    detect_network_address,
};

static KEY_ICON: Icon = Icon {
    name: "hex-mobile-key",
    view: 24.0,
    body: concat!(
        r#"<circle cx="7.5" cy="15.5" r="4.5" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round"/>"#,
        r#"<path d="m21 2-9.6 9.6" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round"/>"#,
        r#"<path d="m15.5 7.5 3 3L22 7l-3-3" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round"/>"#,
    ),
};

static NETWORK_ICON: Icon = Icon {
    name: "hex-mobile-network",
    view: 24.0,
    body: concat!(
        r#"<path d="M5 12.55a11 11 0 0 1 14.08 0" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round"/>"#,
        r#"<path d="M8.53 16.11a6 6 0 0 1 6.95 0" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round"/>"#,
        r#"<path d="M12 20h.01" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/>"#,
    ),
};

#[derive(Clone, Copy, PartialEq, Eq)]
enum CopiedField {
    Url,
    Token,
}

pub(super) struct MobilePane {
    address: Option<DetectedAddress>,
    pending: Option<Receiver<DetectedAddress>>,
    reveal_token: bool,
    show_qr: bool,
    copied: Option<CopiedField>,
    last_status: BridgeRuntimeStatus,
    pending_pairs: Vec<PairRequestView>,
}

impl Default for MobilePane {
    fn default() -> Self {
        Self {
            address: None,
            pending: None,
            reveal_token: false,
            show_qr: false,
            copied: None,
            last_status: BridgeRuntimeStatus::Stopped,
            pending_pairs: Vec::new(),
        }
    }
}

impl MobilePane {
    pub(super) fn fixture() -> Self {
        Self {
            address: Some(DetectedAddress {
                ip: "100.64.0.10".into(),
                kind: AddressKind::Tailscale,
            }),
            pending: None,
            reveal_token: false,
            show_qr: true,
            copied: None,
            last_status: BridgeRuntimeStatus::Stopped,
            pending_pairs: vec![PairRequestView {
                id: "fixture-req".into(),
                device_name: "Android Phone".into(),
                code: "482-910".into(),
                peer_ip: "192.168.1.42".into(),
            }],
        }
    }

    pub(super) fn refresh(&mut self, tx: &mut Tx) {
        if self.pending.is_some() {
            return;
        }
        let (sender, receiver) = mpsc::sync_channel(1);
        if thread::Builder::new()
            .name("hex-mobile-net-detect".to_owned())
            .spawn(move || {
                let _ = sender.send(detect_network_address());
            })
            .is_ok()
        {
            self.pending = Some(receiver);
            tx.wake_after(Duration::from_millis(100));
        }
    }

    pub(super) fn on_leave(&mut self) {
        self.reveal_token = false;
        self.show_qr = false;
        self.copied = None;
    }
}

pub(super) fn poll(ui: &mut Ui, tx: &mut Tx) -> bool {
    let mut changed = false;

    if let Some(receiver) = &ui.mobile.pending {
        match receiver.try_recv() {
            Ok(address) => {
                ui.mobile.address = Some(address);
                ui.mobile.pending = None;
                changed = true;
            }
            Err(TryRecvError::Empty) => {
                tx.wake_after(Duration::from_millis(100));
            }
            Err(TryRecvError::Disconnected) => {
                ui.mobile.pending = None;
                changed = true;
            }
        }
    }

    if ui.live() && ui.pane == Pane::Mobile {
        let current = mobile_bridge::runtime_status();
        if current != ui.mobile.last_status {
            ui.mobile.last_status = current;
            changed = true;
        }
        let pairs = mobile_bridge::pending_pair_requests();
        if pairs != ui.mobile.pending_pairs {
            ui.mobile.pending_pairs = pairs;
            changed = true;
        }
        if ui.settings.mobile_bridge.enabled {
            let interval = if ui.mobile.last_status == BridgeRuntimeStatus::Stopped {
                Duration::from_millis(100)
            } else {
                Duration::from_millis(500)
            };
            tx.wake_after(interval);
        }
    }

    changed
}

fn masked_token(token: &str) -> String {
    let trimmed = token.trim();
    if trimmed.is_empty() {
        return tr("Generated automatically when enabled").to_owned();
    }
    let prefix: String = trimmed.chars().take(12).collect();
    let suffix: String = trimmed
        .chars()
        .rev()
        .take(4)
        .collect::<String>()
        .chars()
        .rev()
        .collect();
    if trimmed.chars().count() <= 16 {
        "••••••••••••".to_owned()
    } else {
        format!("{prefix}••••••••{suffix}")
    }
}

fn render_qr_box(payload: &str, p: Paint) -> Option<El> {
    let (width, modules) = mobile_bridge::qr_matrix(payload)?;
    let quiet = 2usize;
    let total = width + quiet * 2;
    let target = 152.0f32;
    let cell = target / total as f32;
    let mut canvas = el()
        .key("qr-box")
        .size(target, target)
        .radius(p.k.radius.lg)
        .fill(Color::srgb_u8(255, 255, 255))
        .shrink();

    let ink = Color::srgb_u8(14, 14, 16);
    let mut idx = 0usize;
    for y in 0..width {
        let row_offset = y * width;
        let mut x = 0usize;
        while x < width {
            if !modules[row_offset + x] {
                x += 1;
                continue;
            }
            let start = x;
            while x < width && modules[row_offset + x] {
                x += 1;
            }
            let run = x - start;
            let px = (start + quiet) as f32 * cell;
            let py = (y + quiet) as f32 * cell;
            let pw = run as f32 * cell + 0.25;
            let ph = cell + 0.25;
            canvas = canvas.child(
                el().key(format!("q{idx}"))
                    .absolute(px, py)
                    .size(pw, ph)
                    .fill(ink)
                    .a11y_hidden(),
            );
            idx += 1;
        }
    }
    Some(canvas)
}

fn pairing_request_rows(ui: &Ui, p: Paint) -> Vec<CardRow> {
    let pairs = if ui.is_fixture() {
        ui.mobile.pending_pairs.clone()
    } else {
        mobile_bridge::pending_pair_requests()
    };
    pairs
        .into_iter()
        .map(|req| {
            let approve_id = req.id.clone();
            let deny_id = req.id.clone();
            let subtitle = format!("Code {} · {} · Confirm this code matches your phone", req.code, req.peer_ip);
            row()
                .key(format!("pair-req-{}", req.id))
                .px(controls::METRICS.row_px)
                .py(14.0)
                .gap(12.0)
                .center_y()
                .child(controls::status_dot(p.warning()))
                .child(
                    col()
                        .key("copy")
                        .grow(1.0)
                        .shrink()
                        .gap(2.0)
                        .child(
                            text(format!("{} wants to connect", req.device_name))
                                .key("title")
                                .font(p.row_title())
                                .color(p.text()),
                        )
                        .child(
                            text(subtitle)
                                .key("subtitle")
                                .font(controls::DESCRIPTION)
                                .color(p.muted())
                                .wrap(),
                        ),
                )
                .child(
                    row()
                        .key("actions")
                        .gap(6.0)
                        .center_y()
                        .child(button(
                            p,
                            &format!("deny-{}", req.id),
                            tr("Deny"),
                            ButtonKind::Secondary,
                            move |ui, tx| {
                                mobile_bridge::deny_pair_request(&deny_id);
                                ui.mobile.pending_pairs.retain(|r| r.id != deny_id);
                                tx.wake_after(Duration::from_millis(50));
                            },
                        ))
                        .child(button(
                            p,
                            &format!("approve-{}", req.id),
                            tr("Approve"),
                            ButtonKind::Primary,
                            move |ui, tx| {
                                mobile_bridge::approve_pair_request(&approve_id);
                                ui.mobile.pending_pairs.retain(|r| r.id != approve_id);
                                tx.wake_after(Duration::from_millis(50));
                            },
                        )),
                )
                .into()
        })
        .collect()
}

pub(super) fn pane(ui: &Ui, p: Paint) -> El {
    let bridge = &ui.settings.mobile_bridge;
    let port = bridge.effective_port();
    let detected = ui.mobile.address.as_ref();
    let url = detected.map(|addr| format!("http://{}:{port}", addr.ip));
    let url_display = url
        .clone()
        .unwrap_or_else(|| tr("Detecting network address…").to_owned());
    let token = bridge.token.trim().to_owned();
    let has_token = !token.is_empty();

    let runtime = if ui.is_fixture() {
        if bridge.enabled {
            BridgeRuntimeStatus::Running { port }
        } else {
            BridgeRuntimeStatus::Stopped
        }
    } else {
        mobile_bridge::runtime_status()
    };

    let (status_title, status_desc, dot_color) = match (&runtime, bridge.enabled) {
        (BridgeRuntimeStatus::Running { port }, true) => (
            tr("Bridge active"),
            match detected {
                Some(addr) => format!(
                    "Listening on http://{}:{port} · {} & LAN peers only",
                    addr.ip,
                    addr.kind.label()
                ),
                None => format!("Listening on port {port} · Tailscale & LAN peers only"),
            },
            p.success(),
        ),
        (BridgeRuntimeStatus::Error(err), true) => (tr("Bridge error"), err.clone(), p.danger()),
        (BridgeRuntimeStatus::Stopped, true) => (
            tr("Starting bridge…"),
            format!("Binding port {port} for mobile transcription"),
            p.muted(),
        ),
        (_, false) => (
            tr("Bridge off"),
            tr("Enable to let PEX Android transcribe using this PC's GPU").to_owned(),
            p.faint(),
        ),
    };

    let toggle_label = if bridge.enabled {
        tr("Disable")
    } else {
        tr("Enable")
    };
    let toggle_kind = if bridge.enabled {
        ButtonKind::Secondary
    } else {
        ButtonKind::Primary
    };
    let toggle_btn = button(p, "mobile-bridge-toggle", toggle_label, toggle_kind, |ui, tx| {
        let next = !ui.settings.mobile_bridge.enabled;
        let new_token = if next && ui.settings.mobile_bridge.token.trim().is_empty() {
            match mobile_bridge::resolve_or_generate_token() {
                Ok(tok) => Some(tok),
                Err(err) => {
                    ui.error = Some(format!("{err:#}"));
                    return;
                }
            }
        } else {
            None
        };
        ui.update(|settings| {
            if let Some(tok) = new_token {
                settings.mobile_bridge.token = tok;
            }
            settings.mobile_bridge.enabled = next;
        });
        mobile_bridge::notify_settings_changed();
        if ui.live() {
            ui.mobile.refresh(tx);
        }
        tx.wake_after(Duration::from_millis(150));
    });

    let status_row = row()
        .key("mobile-bridge-status-row")
        .px(controls::METRICS.row_px)
        .py(14.0)
        .gap(12.0)
        .center_y()
        .child(controls::status_dot(dot_color))
        .child(
            rune::col()
                .key("copy")
                .grow(1.0)
                .shrink()
                .gap(2.0)
                .child(
                    rune::text(status_title)
                        .key("title")
                        .font(p.row_title())
                        .color(p.text()),
                )
                .child(
                    rune::text(status_desc)
                        .key("description")
                        .font(controls::DESCRIPTION)
                        .color(if matches!(runtime, BridgeRuntimeStatus::Error(_)) {
                            p.danger()
                        } else {
                            p.muted()
                        })
                        .wrap(),
                ),
        )
        .child(toggle_btn);

    let url_copy_label = if ui.mobile.copied == Some(CopiedField::Url) {
        tr("Copied")
    } else {
        tr("Copy URL")
    };
    let has_url = url.is_some();
    let url_for_copy = url.clone().unwrap_or_default();
    let url_row = icon_row(
        p,
        "mobile-server-url",
        &icons::GLOBE,
        tr("Server URL"),
        Some(&url_display),
        button_enabled(
            p,
            "copy-url",
            url_copy_label,
            ButtonKind::Secondary,
            has_url,
            move |ui, tx| {
                tx.copy(&url_for_copy);
                ui.mobile.copied = Some(CopiedField::Url);
            },
        ),
    );

    let token_display = if ui.mobile.reveal_token && has_token {
        token.clone()
    } else {
        masked_token(&token)
    };
    let token_copy_label = if ui.mobile.copied == Some(CopiedField::Token) {
        tr("Copied")
    } else {
        tr("Copy key")
    };
    let token_for_copy = token.clone();
    let reveal_label = if ui.mobile.reveal_token {
        tr("Hide")
    } else {
        tr("Show")
    };
    let token_controls = row()
        .key("token-actions")
        .gap(6.0)
        .center_y()
        .child(button_enabled(
            p,
            "toggle-reveal-token",
            reveal_label,
            ButtonKind::Secondary,
            has_token,
            |ui, _| {
                ui.mobile.reveal_token = !ui.mobile.reveal_token;
            },
        ))
        .child(button_enabled(
            p,
            "copy-token",
            token_copy_label,
            ButtonKind::Secondary,
            has_token,
            move |ui, tx| {
                tx.copy(&token_for_copy);
                ui.mobile.copied = Some(CopiedField::Token);
            },
        ))
        .child(button(
            p,
            "regen-token",
            tr("Regenerate"),
            ButtonKind::Secondary,
            |ui, tx| {
                let tok = match mobile_bridge::generate_token() {
                    Ok(tok) => tok,
                    Err(err) => {
                        ui.error = Some(format!("{err:#}"));
                        return;
                    }
                };
                ui.update(|settings| {
                    settings.mobile_bridge.token = tok;
                });
                mobile_bridge::notify_settings_changed();
                ui.mobile.copied = None;
                tx.wake_after(Duration::from_millis(150));
            },
        ));
    let token_row = icon_row(
        p,
        "mobile-auth-token",
        &KEY_ICON,
        tr("Auth token"),
        Some(&token_display),
        token_controls,
    );

    let network_desc = match detected {
        Some(addr) => format!("{} · {} (port {port})", addr.kind.label(), addr.ip),
        None => tr("Detecting…").to_owned(),
    };
    let refresh_label = if ui.mobile.pending.is_some() {
        tr("Detecting…")
    } else {
        tr("Refresh IP")
    };
    let network_row = icon_row(
        p,
        "mobile-network",
        &NETWORK_ICON,
        tr("Network address"),
        Some(&network_desc),
        button_enabled(
            p,
            "refresh-ip",
            refresh_label,
            ButtonKind::Secondary,
            ui.mobile.pending.is_none(),
            |ui, tx| {
                if ui.live() {
                    ui.mobile.refresh(tx);
                }
            },
        ),
    );

    let mut connection_rows: Vec<CardRow> = vec![url_row.into(), token_row.into(), network_row.into()];
    if detected.is_some_and(|addr| addr.kind == AddressKind::Loopback) {
        connection_rows.push(
            note(
                "loopback-warning",
                tr("No Tailscale or LAN IP detected. Connect Tailscale or Wi-Fi, then click Refresh IP."),
                p.danger(),
            )
            .into(),
        );
    }

    let steps: Vec<CardRow> = vec![
        step_row(
            p,
            "mobile-step-1",
            1,
            tr("Open PEX on Android"),
            Some(tr("Tap PC GPU from the Home screen.")),
            None,
        )
        .into(),
        step_row(
            p,
            "mobile-step-2",
            2,
            tr("Tap Find my PC or Scan QR"),
            Some(tr("On the same Wi-Fi, Find my PC sends an approval prompt here. On 4G or Tailscale, scan the QR code above.")),
            None,
        )
        .into(),
        step_row(
            p,
            "mobile-step-3",
            3,
            tr("Approve and dictate"),
            Some(tr("Once paired, select PC GPU on Home to transcribe with this PC's GPU.")),
            None,
        )
        .into(),
    ];

    let qr_payload = (bridge.enabled && has_url && has_token)
        .then(|| mobile_bridge::build_pair_qr_payload(url.as_deref().unwrap_or(""), &token));
    let qr_row = {
        let toggle_qr_label = if ui.mobile.show_qr {
            tr("Hide QR")
        } else {
            tr("Show QR")
        };
        let mut container = row()
            .key("mobile-qr-row")
            .px(controls::METRICS.row_px)
            .py(16.0)
            .gap(20.0)
            .center_y();
        if ui.mobile.show_qr
            && let Some(payload) = qr_payload.as_deref()
            && let Some(qr_el) = render_qr_box(payload, p)
        {
            container = container.child(qr_el);
        }
        let desc = if !bridge.enabled {
            tr("Enable the Mobile Bridge above to generate a pairing QR code and accept Find my PC requests.")
        } else if !has_url || !has_token {
            tr("Waiting for network address and auth token…")
        } else {
            tr("Scan from PEX Android → PC GPU → Scan QR (works on Tailscale, 4G, and Wi-Fi), or tap Find my PC on the same Wi-Fi to approve here.")
        };
        container
            .child(
                col()
                    .key("qr-copy")
                    .grow(1.0)
                    .shrink()
                    .gap(6.0)
                    .child(
                        text(tr("Pair with QR code or Wi-Fi discovery"))
                            .key("title")
                            .font(p.row_title())
                            .color(p.text()),
                    )
                    .child(
                        text(desc)
                            .key("description")
                            .font(controls::DESCRIPTION)
                            .color(p.muted())
                            .wrap(),
                    )
                    .child(
                        row().key("qr-actions").pt(4.0).child(button_enabled(
                            p,
                            "toggle-qr",
                            toggle_qr_label,
                            ButtonKind::Secondary,
                            qr_payload.is_some(),
                            |ui, _| {
                                ui.mobile.show_qr = !ui.mobile.show_qr;
                            },
                        )),
                    ),
            )
    };

    let pending_rows = pairing_request_rows(ui, p);
    let mut content = controls::page(p, "mobile-page");
    if !pending_rows.is_empty() {
        content = content.child(section(
            p,
            "bridge-pairing-requests",
            tr("Pairing request"),
            pending_rows,
        ));
    }
    content = content
        .child(section(
            p,
            "bridge-status",
            tr("Mobile Bridge"),
            vec![status_row],
        ))
        .child(section(
            p,
            "bridge-quick-pair",
            tr("Quick pair"),
            vec![qr_row],
        ))
        .child(section(
            p,
            "bridge-connection",
            tr("Connection"),
            connection_rows,
        ))
        .child(section(
            p,
            "bridge-setup",
            tr("Connect from Android"),
            steps,
        ));

    settings_body(p, "mobile-scroll", content)
}
