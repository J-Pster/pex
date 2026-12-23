//! The Mobile pane: native Mobile Bridge configuration so PEX Android can
//! transcribe on this PC's GPU over Tailscale or LAN without an external proxy.

use std::sync::mpsc::{self, Receiver, TryRecvError};
use std::thread;
use std::time::Duration;

use rune::{El, Icon, Tx, row};

use super::controls::{
    self, ButtonKind, CardRow, Paint, button, button_enabled, icon_row, note, section, step_row,
};
use super::icons;
use super::{Pane, Ui, settings_body};
use crate::desktop::i18n::tr;
use crate::mobile_bridge::{
    self, AddressKind, BridgeRuntimeStatus, DetectedAddress, detect_network_address,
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

#[derive(Default)]
pub(super) struct MobilePane {
    address: Option<DetectedAddress>,
    pending: Option<Receiver<DetectedAddress>>,
    reveal_token: bool,
    copied: Option<CopiedField>,
    last_status: BridgeRuntimeStatus,
}

impl MobilePane {
    pub(super) fn fixture() -> Self {
        Self {
            address: Some(DetectedAddress {
                ip: "100.117.77.84".into(),
                kind: AddressKind::Tailscale,
            }),
            pending: None,
            reveal_token: false,
            copied: None,
            last_status: BridgeRuntimeStatus::Stopped,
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
        if ui.settings.mobile_bridge.enabled
            && ui.mobile.last_status == BridgeRuntimeStatus::Stopped
        {
            tx.wake_after(Duration::from_millis(100));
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
    let url_for_copy = url.unwrap_or_default();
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
            tr("Paste Server URL and Auth token"),
            Some(tr("Use the Copy buttons above to paste both fields into Android.")),
            None,
        )
        .into(),
        step_row(
            p,
            "mobile-step-3",
            3,
            tr("Test connection and dictate"),
            Some(tr("Tap Test connection, then select PC GPU as your active engine on Home.")),
            None,
        )
        .into(),
    ];

    let content = controls::page(p, "mobile-page")
        .child(section(p, "bridge-status", tr("Mobile Bridge"), vec![status_row]))
        .child(section(p, "bridge-connection", tr("Connection"), connection_rows))
        .child(section(
            p,
            "bridge-setup",
            tr("Connect from Android"),
            steps,
        ));

    settings_body(p, "mobile-scroll", content)
}
