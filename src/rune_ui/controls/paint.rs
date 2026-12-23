//! Shared paint context: themed `rune-kit` tokens, hairline pixel width,
//! landing-row highlight state, zoomed viewport size, and refined chrome flag.

use std::sync::LazyLock;

use rune::{Color, TextStyle};
use rune_kit::Kit;

use super::{DESCRIPTION, DISPLAY};

/// Everything a control needs to paint itself.
#[derive(Clone, Copy)]
pub(crate) struct Paint {
    #[cfg(hex_live_knobs)]
    pub(in crate::rune_ui) tuning: Option<crate::rune_ui::knobs::Values>,
    pub(in crate::rune_ui) k: &'static Kit,
    pub(in crate::rune_ui) hair: f32,
    /// The row settings search just opened, shaded while it lands.
    pub(in crate::rune_ui) landing: Option<&'static str>,
    /// The zoomed window viewport in view points, or `(0.0, 0.0)` off-window.
    pub(in crate::rune_ui) viewport: (f32, f32),
    /// Whether the refined navigation chrome variant is active.
    pub(in crate::rune_ui) refined: bool,
}

fn hex_color(code: &str, fallback: Color) -> Color {
    rune::color::hex(code).unwrap_or(fallback)
}

fn window_kit(dark: bool, refined: bool) -> Kit {
    let mut kit = rune_theme_opencode::kit(dark).clone();
    // Apply Hex Hardware Console tokens (cool-neutral monochrome + semantic LEDs only,
    // matching android/DESIGN.md across desktop and mobile).
    if dark {
        let ground = hex_color("#111316", kit.c.bg_base);
        let sheet = hex_color("#1B1E24", kit.c.layer_01);
        let raised = hex_color("#23272F", kit.c.layer_02);
        let ink = hex_color("#F5F6F7", kit.c.text_base);
        let quiet = hex_color("#AEB3BC", kit.c.text_muted);
        let faint = hex_color("#767D89", kit.c.text_faint);
        let rule_muted = hex_color("#2E333B", kit.c.border_muted);
        let rule = hex_color("#343940", kit.c.border_base);
        let rule_strong = hex_color("#484F5A", kit.c.border_strong);

        kit.c.bg_base = ground;
        kit.c.bg_deep = ground;
        kit.c.layer_01 = sheet;
        kit.c.layer_02 = raised;
        kit.c.surface_raised_base = sheet;
        kit.c.surface_raised = raised;
        kit.c.text_base = ink;
        kit.c.text_strong = ink;
        kit.c.text_muted = quiet;
        kit.c.text_faint = faint;
        kit.c.text_accent = ink;
        kit.c.icon_accent = ink;
        kit.c.icon_muted = quiet;
        kit.c.bg_accent = ink;
        kit.c.bg_contrast = ink;
        kit.c.text_contrast = ground;
        kit.c.icon_contrast = ground;
        kit.c.border_muted = rule_muted;
        kit.c.border_base = rule;
        kit.c.border_strong = rule_strong;
        kit.c.border_focus = ink;
    } else {
        let ground = hex_color("#FAFBFC", kit.c.bg_base);
        let sheet = hex_color("#F0F2F5", kit.c.layer_01);
        let raised = hex_color("#E5E8EC", kit.c.layer_02);
        let ink = hex_color("#191C20", kit.c.text_base);
        let quiet = hex_color("#575E68", kit.c.text_muted);
        let faint = hex_color("#7B838E", kit.c.text_faint);
        let rule_muted = hex_color("#D9DDE2", kit.c.border_muted);
        let rule = hex_color("#CED3DA", kit.c.border_base);
        let rule_strong = hex_color("#B7BDC6", kit.c.border_strong);

        kit.c.bg_base = ground;
        kit.c.bg_deep = ground;
        kit.c.layer_01 = sheet;
        kit.c.layer_02 = raised;
        kit.c.surface_raised_base = sheet;
        kit.c.surface_raised = raised;
        kit.c.text_base = ink;
        kit.c.text_strong = ink;
        kit.c.text_muted = quiet;
        kit.c.text_faint = faint;
        kit.c.text_accent = ink;
        kit.c.icon_accent = ink;
        kit.c.icon_muted = quiet;
        kit.c.bg_accent = ink;
        kit.c.bg_contrast = ink;
        kit.c.text_contrast = ground;
        kit.c.icon_contrast = ground;
        kit.c.border_muted = rule_muted;
        kit.c.border_base = rule;
        kit.c.border_strong = rule_strong;
        kit.c.border_focus = ink;
    }
    kit.c.success.fg = hex_color("#2E9E5B", kit.c.success.fg);
    kit.c.warning.fg = hex_color("#D99B26", kit.c.warning.fg);
    kit.c.danger.fg = hex_color("#D94B4B", kit.c.danger.fg);

    kit.metrics.segmented = Some(rune_kit::SegmentedMetrics {
        inset: kit.radius.md - kit.radius.sm,
        gap: 2.0,
        ..rune_kit::SegmentedMetrics::kit(&kit)
    });
    if refined {
        kit.metrics.segmented_look = Some(rune_kit::SegmentedLook::recessed(&kit));
    }
    kit
}

impl Paint {
    pub(in crate::rune_ui) fn new(dark: bool, scale: f32) -> Self {
        Self {
            k: rune_theme_opencode::kit(dark),
            hair: 1.0 / scale,
            #[cfg(hex_live_knobs)]
            tuning: None,
            landing: None,
            viewport: (0.0, 0.0),
            refined: false,
        }
    }

    /// The window gives each segment a groove, so a 6 pt track encloses a
    /// 4 pt indicator.
    #[cfg(test)]
    pub(in crate::rune_ui) fn window(dark: bool, scale: f32) -> Self {
        Self::window_with(dark, scale, false)
    }

    /// Like [`Self::window`], selecting the refined navigation kit variant when
    /// `refined` is `true`.
    pub(in crate::rune_ui) fn window_with(dark: bool, scale: f32, refined: bool) -> Self {
        static DARK: LazyLock<Kit> = LazyLock::new(|| window_kit(true, false));
        static LIGHT: LazyLock<Kit> = LazyLock::new(|| window_kit(false, false));
        static DARK_REFINED: LazyLock<Kit> = LazyLock::new(|| window_kit(true, true));
        static LIGHT_REFINED: LazyLock<Kit> = LazyLock::new(|| window_kit(false, true));
        Self {
            k: match (dark, refined) {
                (true, false) => &DARK,
                (false, false) => &LIGHT,
                (true, true) => &DARK_REFINED,
                (false, true) => &LIGHT_REFINED,
            },
            hair: 1.0 / scale,
            #[cfg(hex_live_knobs)]
            tuning: None,
            landing: None,
            viewport: (0.0, 0.0),
            refined,
        }
    }

    /// Shades the row keyed `key` while settings search lands on it.
    pub(in crate::rune_ui) fn landing(self, key: Option<&'static str>) -> Self {
        Self {
            landing: key,
            ..self
        }
    }

    /// Section and kind detail titles.
    pub(in crate::rune_ui) fn title(self) -> TextStyle {
        self.k.ty.body_medium
    }
    /// Pane, setup and sheet titles, and headline stat numbers.
    #[allow(dead_code)]
    pub(in crate::rune_ui) fn display(self) -> TextStyle {
        DISPLAY
    }
    /// A row’s value (value button, borderless select).
    pub(in crate::rune_ui) fn label(self) -> TextStyle {
        self.k.ty.ui_medium.lh(16.0)
    }
    /// Row title and sidebar item.
    #[allow(dead_code)]
    pub(in crate::rune_ui) fn row_title(self) -> TextStyle {
        self.k.ty.ui
    }
    /// List item title, capsule title, capsule primary row, and button label.
    #[allow(dead_code)]
    pub(in crate::rune_ui) fn strong(self) -> TextStyle {
        self.k.ty.ui_medium
    }
    /// Selection brings the current name forward; secondary lines stay put.
    pub(in crate::rune_ui) fn item_title(self, selected: bool) -> TextStyle {
        if selected {
            self.strong()
        } else {
            self.row_title()
        }
    }
    /// Note, detail meta, capsule detail/summary, and empty-state hints.
    #[allow(dead_code)]
    pub(in crate::rune_ui) fn description(self) -> TextStyle {
        DESCRIPTION
    }
    /// List item meta, sidebar footer, and compact hints.
    #[allow(dead_code)]
    pub(in crate::rune_ui) fn meta(self) -> TextStyle {
        self.k.ty.small
    }
    /// Timer, elapsed time, and countdown (`ui_medium` with tabular numerals).
    #[allow(dead_code)]
    pub(in crate::rune_ui) fn clock(self) -> TextStyle {
        self.tabular(self.k.ty.ui_medium)
    }
    /// Applies tabular numerals (`'tnum' 1`) so digits changing in place or
    /// stacked in a column stay aligned.
    #[allow(dead_code)]
    pub(in crate::rune_ui) fn tabular(self, style: TextStyle) -> TextStyle {
        style.features("'tnum' 1")
    }
    pub(in crate::rune_ui) fn text(self) -> Color {
        self.k.c.text_base
    }
    pub(in crate::rune_ui) fn muted(self) -> Color {
        self.k.c.text_muted
    }
    pub(in crate::rune_ui) fn faint(self) -> Color {
        self.k.c.text_faint
    }
    /// A persistent selection is one step past hover. Use the kit's
    /// translucent pressed tone so that step holds on the sidebar, panel
    /// and popovers alike, including in the light theme.
    pub(in crate::rune_ui) fn selection(self) -> Color {
        self.k.c.pressed
    }
    pub(in crate::rune_ui) fn danger(self) -> Color {
        self.k.c.danger.fg
    }
    pub(in crate::rune_ui) fn success(self) -> Color {
        self.k.c.success.fg
    }
    pub(in crate::rune_ui) fn warning(self) -> Color {
        self.k.c.warning.fg
    }
    pub(in crate::rune_ui) fn accent(self) -> Color {
        self.k.c.text_accent
    }
}

/// Returns `page_edge(p)` when refined navigation is active, else the legacy
/// `METRICS.edge()` horizontal inset.
pub(in crate::rune_ui) fn page_or_hang(p: Paint) -> f32 {
    if p.refined {
        super::page_edge(p)
    } else {
        super::METRICS.edge()
    }
}
