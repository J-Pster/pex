# Hex Android Design System

> Derived directly from shipped code (`HexUiKit.kt`, `HexSettings.kt`, `MainActivity.kt`, `values/colors.xml`, `values-night/colors.xml`).
> Reference surface: **Home V3 (Hardware Keycaps + Built-in Local / PC GPU Rocker + Bubble Studio)**.

---

## 1. Visual Identity & Authority

- **Aesthetic:** *Tactile Hardware Console* — cool-neutral monochrome surfaces with crisp `1.dp` hairline borders, physical keycap depth on hero controls, monospace telemetry, and semantic status LEDs.
- **Visitor Mode:** *Operate* (tool/utility). Familiarity beats novelty. Every interactive control must look unambiguously interactive (pill buttons, bordered inputs, radio circles, rocker switches).
- **Authority:** Preserve and expand from `HexUiKit.kt`. Never introduce a second styling system or Material You purple/pastel defaults.

---

## 2. Color Tokens

One cool-neutral family only (no warm/slate mixing). Saturated color is strictly reserved for live semantic status LEDs and status badges.

| Token | Light (`values/colors.xml`) | Dark (`values-night/colors.xml`) | Usage |
|---|---|---|---|
| `page` | `#FAFBFC` | `#111316` | Window ground, input fill, inner tracks |
| `sheet` | `#F0F2F5` | `#202329` | Elevated cards (`Card`), back button, chips |
| `ink` | `#191C20` | `#F5F6F7` | Primary text, active keycap fill, primary `PillButton`, selected check circle |
| `quiet` | `#575E68` | `#AEB3BC` | Secondary copy, section headers, monospace metadata |
| `rule` | `#D9DDE2` | `#343940` | `1.dp` hairline card/input borders and internal dividers |
| `modifier` | `#CED3DA` | `#434952` | Inactive toggle track |
| `key` | `#FFFFFF` | `#32363D` | Inactive toggle thumb |

### Semantic Status LEDs (`HexUiKit.kt`)

| Constant | Hex | Meaning |
|---|---|---|
| `HexLedGreen` | `#2E9E5B` | Bubble active, PC GPU connected, model active badge |
| `HexLedAmber` | `#D99B26` | Bubble paused, checking connection, PC GPU off/warning |
| `HexLedRed` | `#D94B4B` | Live recording button, PC GPU offline/error |

---

## 3. Typography

- **UI Typeface:** `Inter` (`HexType.kt`) — emphasis stays inside the family via weight (`Medium`, `SemiBold`) and size.
- **Telemetry & Fields:** `FontFamily.Monospace` for RAM/CPU specs, model sizes (`740 MB · 25 EU languages · Q8_0`), percentages, bubble scale/opacity readouts, URLs, and auth tokens.
- **Type Scale:**
  - Page title: `24.sp`–`26.sp`, `SemiBold`
  - Keycap state headline: `19.sp`–`20.sp`, `SemiBold`
  - Row / card title: `15.sp`–`16.sp`, `Medium` or `SemiBold`
  - Body / input: `14.5.sp`–`15.sp`, `Normal`
  - Secondary note: `13.sp`, `quiet`
  - Section header kicker: `11.sp`, `SemiBold`, uppercase, `letterSpacing = 0.8.sp`, `quiet`
  - Micro badge: `11.sp`, `SemiBold`

---

## 4. Concentric Corner-Radius Scale

Every corner radius comes from this locked scale so nested elements align optically:

| Level | Radius | Components |
|---|---|---|
| Outer container | `18.dp` | `Card`, Home V3 Hardware Keycaps |
| Inner track / chrome | `12.dp` | `SegmentedToggle` track, subpage back button, Bubble Studio preview stage, live dictation trigger |
| Control / input | `10.dp` | `HexFormField`, `HexMultilineField`, `PillButton`, top-bar language/style chips |
| Inner thumb / badge | `8.dp`–`9.dp` | `StatusBadge`, `SegmentedToggle` active thumb, Home rocker active segment (`7.dp` inside `9.dp` track) |
| Status indicator | `CircleShape` | `9.dp`–`10.dp` status LEDs, `22.dp` `ChoiceRow` radio/check circle, `Toggle` pill |

---

## 5. Component Grammar (`HexUiKit.kt`)

- **`Card`**: `18.dp` radius, `sheet` background, `1.dp` border (`rule` at `65%` alpha). Max 2 levels of surface nesting (never nest a `Card` inside a `Card`).
- **`SectionHeader`**: Uppercase tracked `11.sp` label placed **outside** the `Card` (`start = 6.dp`), with optional right-aligned monospace summary (e.g. `12 GB RAM`).
- **`StatusBadge`**: `8.dp` pill (`Neutral`, `Active`, `Success`, `Warning`, `Error`) for `Best`, `Active`, `On`, and hardware tiers.
- **`PillButton`**: `10.dp` tactile button (`minHeight = 38.dp`). Primary uses inverted `ink` fill + `page` text; secondary uses `page` fill + `1.dp` `rule` border. Replaces passive text-only actions (`Download`, `Use`, `Delete`, `Test connection`).
- **`ModelCardRow`**: Structured on-device model row with title + `Best`/`Active` badges, monospace size/quantization line, status note, linear `5.dp` progress bar when downloading, inline `PillButton` actions, and a dynamic model-aware language footer (`ModelAutoLanguageStrip` for auto-detect-only models like Parakeet v3; `InlineLanguagePicker` defaulting to `Auto-detect` for hint-capable Whisper models and PC GPU — matching Desktop Hex's `definitions.rs` with zero separate language page).
- **`InlineLanguagePicker`**: Collapsible `10.dp` bordered picker embedded inside the active model card (and `PC GPU` card) showing `Auto-detect` (default) or the pinned language, expanding in place into a 3-column chip grid.
- **`ChoiceRow`**: Radio selection row (`minHeight = 54.dp`) with a `22.dp` right-aligned indicator (`ink` filled circle with inverted `✓` when selected; `1.5.dp` `rule` ring when unselected). Used on all picker subpages (`Language`, `Layout`, `Height`, `Styles`, `KeyColors`, `Holds`, `HoldDelays`, `Sounds`, `HardwareShortcuts`, and `PC GPU` offline backup).
- **`HexFormField` / `HexMultilineField`**: `10.dp` bordered input (`page` fill + `1.dp` `rule` border, `minHeight = 48.dp`) with `55%` alpha `quiet` placeholder text so empty placeholders never blend with entered values.
- **Subpage Header**: `40.dp` rounded-square (`12.dp` radius) bordered back button + `24.sp SemiBold` title.

---

## 6. Motion & Frequency Gate

- **High-frequency navigation** (switching settings pages, picking a language/style/height): **0 ms animation** — instant, zero-latency state swap.
- **Collapsible accordions** (`Bubble Studio`, Engine `Text formatting`): `AnimatedVisibility` with `expandVertically` / `shrinkVertically` using `spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow)` + fade.
- **Live preview feedback** (`Bubble Studio` scaled bubble): `animateDpAsState` with `DampingRatioNoBouncy`.
- **Floating Bubble overlay** (`BubbleView.kt` / `BubbleAccessibilityService.kt`): Dynamic-Island 3-piece detached bar during recording, smooth edge snap, idle auto-shrink to edge handle after 6s, default idle opacity `50%`.

---

## 7. Terminology Lock (One Label Per Intent)

| Concept | Locked Label | Avoid |
|---|---|---|
| Desktop GPU transcription bridge | **PC GPU** | Server, Tailscale Bridge, Remote Host |
| Speech models & dictation settings | **Engine** | Models & Server, Dictation Settings |
| Floating bubble customization | **Bubble Studio** | Bubble Settings, Overlay Options |
| Local phone transcription | **On-Device** / **Local** | Offline Engine |

---

## 8. Anti-Slop Rules

1. **Zero emoji in UI chrome** — use vector drawables (`ic_back`, `ic_lock`, `hex_mark`) and crisp geometric glyphs only.
2. **No ungrouped toggle walls** — every settings page groups related controls into `SectionHeader` + `Card` blocks of 2–6 items.
3. **No borderless invisible inputs** — every editable text field uses `HexFormField` or `HexMultilineField`.
4. **No passive text actions** — primary commands (`Download`, `Use`, `Test connection`, `Connect ›`) use `PillButton` or high-contrast inverted pills.
5. **No decorative gradients or shadows under borders** — elevation is declared once via `1.dp` hairline borders (plus `3.dp` bottom keycap lip on Home's two hero switches).
