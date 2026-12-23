//! The sidebar: wide items that lead with a unified 2px outline icon matching
//! PEX Android's Hardware Console icon set.

use super::*;

/// The sidebar's width.
pub(super) const WIDTH: f32 = 220.0;

/// From the sidebar's edge to its items.
pub(super) const EDGE: f32 = 10.0;

/// From an item's edge to its icon well, and the footer's lines to their words.
pub(super) const INSET: f32 = 6.0;

/// The corner of Search and the items: the design's 12 pt, past the
/// theme's largest (10 pt).
pub(super) const RADIUS: f32 = 12.0;

/// An item's height, and Search's.
pub(super) const ITEM_H: f32 = 36.0;

/// From Search to the first item.
pub(super) const SEARCH_GAP: f32 = 10.0;

/// From the icon well to the item's name.
pub(super) const LABEL_GAP: f32 = 10.0;

const TILE: f32 = 24.0;
const GLYPH_SIZE: f32 = 16.0;

macro_rules! outline_icon {
    ($vis:vis $static:ident, $name:literal, [$($d:literal),+ $(,)?]) => {
        $vis static $static: Icon = Icon {
            name: $name,
            view: 24.0,
            body: concat!($(
                "<path d=\"", $d,
                "\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\" stroke-linejoin=\"round\"/>"
            ),+),
        };
    };
}

macro_rules! glyph {
    ($vis:vis $static:ident, $name:literal, $view:literal, $file:literal) => {
        $vis static $static: Icon = Icon {
            name: $name,
            view: $view,
            body: include_str!(concat!("../../assets/icons/", $file)),
        };
    };
}

// Unified 2px geometric outline icons matching PEX Android (`ic_*.xml`).
outline_icon!(
    GENERAL,
    "hex-sidebar-general",
    [
        "M4 7h16",
        "M4 17h16",
        "M9 7m-2.2 0a2.2 2.2 0 1 0 4.4 0a2.2 2.2 0 1 0-4.4 0",
        "M15 17m-2.2 0a2.2 2.2 0 1 0 4.4 0a2.2 2.2 0 1 0-4.4 0",
    ]
);
outline_icon!(
    OUTPUT,
    "hex-sidebar-output",
    ["M4 6h16", "M4 12h12", "M4 18h8", "M17 15l3 3-3 3"]
);
outline_icon!(
    HISTORY,
    "hex-sidebar-history",
    ["M3 12a9 9 0 1 0 3-6.7L3 8", "M3 3v5h5", "M12 7v5l3 2"]
);
outline_icon!(
    MOBILE,
    "hex-sidebar-mobile",
    [
        "M7 3h10a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z",
        "M12 17.5h.01",
    ]
);
outline_icon!(
    MEETINGS,
    "hex-sidebar-meetings",
    [
        "M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2",
        "M9 7m-3.5 0a3.5 3.5 0 1 0 7 0a3.5 3.5 0 1 0-7 0",
        "M22 21v-2a4 4 0 0 0-3-3.87",
        "M16 3.13a3.5 3.5 0 0 1 0 6.74",
    ]
);
outline_icon!(
    CAPTURE,
    "hex-sidebar-capture",
    [
        "M4 8V6a2 2 0 0 1 2-2h2",
        "M20 8V6a2 2 0 0 0-2-2h-2",
        "M4 16v2a2 2 0 0 0 2 2h2",
        "M20 16v2a2 2 0 0 1-2 2h-2",
        "M12 12m-3 0a3 3 0 1 0 6 0a3 3 0 1 0-6 0",
    ]
);
outline_icon!(
    WHATS_NEW,
    "hex-sidebar-whats-new",
    [
        "M12 3l1.8 4.6L18.5 9l-4.7 1.4L12 15l-1.8-4.6L5.5 9l4.7-1.4L12 3z",
        "M19 16l.8 2 2 .8-2 .8-.8 2-.8-2-2-.8 2-.8.8-2z",
    ]
);
outline_icon!(
    LABS,
    "hex-sidebar-labs",
    [
        "M9 3h6",
        "M10 3v5.5L4.8 18.2A2 2 0 0 0 6.5 21h11a2 2 0 0 0 1.7-2.8L14 8.5V3",
        "M7.5 15h9",
    ]
);
outline_icon!(
    MODES,
    "hex-sidebar-modes",
    ["M12 3L3 8l9 5 9-5-9-5z", "M3 13l9 5 9-5", "M3 18l9 5 9-5"]
);
outline_icon!(
    VOICE_FILTER,
    "hex-sidebar-voice-filter",
    [
        "M3 10v4", "M7.5 6v12", "M12 3v18", "M16.5 7v10", "M21 10v4",
    ]
);
outline_icon!(
    SEARCH,
    "hex-sidebar-search",
    [
        "M11 11m-7 0a7 7 0 1 0 14 0a7 7 0 1 0-14 0",
        "M20 20l-4.2-4.2",
    ]
);

// The update buttons' glyphs in the footer.
glyph!(pub(super) UPDATE_DOWNLOAD, "hex-update-download", 16.0, "update-download.svg");
glyph!(pub(super) UPDATE_SWITCH, "hex-update-switch", 16.0, "update-switch.svg");
glyph!(pub(super) UPDATE_RESTART, "hex-update-restart", 16.0, "update-restart.svg");

/// Search's glyph.
pub(super) fn search_icon(p: Paint) -> El {
    icon(&SEARCH, 15.0).color(p.k.c.icon_muted).a11y_hidden()
}

/// Monochrome 2px outline icon inside a subtle Hardware Console frame,
/// matching PEX Android's navigation icons with zero purple gradients.
pub(super) fn tile(p: Paint, key: &str, fallback: &'static Icon) -> El {
    let glyph = match key {
        "nav-general" => &GENERAL,
        "nav-output" => &OUTPUT,
        "nav-history" => &HISTORY,
        "nav-mobile" => &MOBILE,
        "nav-capture" => &CAPTURE,
        "nav-whats-new" => &WHATS_NEW,
        "nav-labs" => &LABS,
        "nav-meetings" => &MEETINGS,
        "nav-modes" => &MODES,
        "nav-voice-filter" => &VOICE_FILTER,
        _ => fallback,
    };
    row()
        .key("tile")
        .size(TILE, TILE)
        .center()
        .radius(p.k.radius.sm)
        .child(icon(glyph, GLYPH_SIZE).color(p.k.c.icon_muted))
        .a11y_hidden()
}
