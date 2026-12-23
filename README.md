# PEX

**Local-first voice dictation for Desktop and Android — a fork of [anomalyco/hex](https://github.com/anomalyco/hex).**

PEX extends Hex with a floating dictation bubble on Android, a native Desktop-to-Mobile GPU bridge with QR and Wi-Fi pairing, unified Phone + PC history, customizable post-processing rules, and a shared monochrome Hardware Console UI across both platforms.

<p align="center">
  <img src="https://raw.githubusercontent.com/J-Pster/pex/assets/android-showcase/desktop-01-general-dark.png" width="66%" alt="PEX Desktop — General screen in dark mode" />
  <img src="https://raw.githubusercontent.com/J-Pster/pex/assets/android-showcase/03-home.png" width="28%" alt="PEX Android — Home screen with Bubble and Engine controls" />
</p>

## What PEX adds over upstream Hex

- **Floating Bubble & Dot Scope (Android):** Dictate on top of Gboard, Samsung Keyboard, or any other keyboard using a floating `AccessibilityService` overlay with a real-time dual-helix **Dot Scope** voice animation, 6 s auto-shrink edge handle, 50% default idle opacity, and **Bubble Studio**.
- **Native PC GPU Bridge & Quick Pair:** Built-in Rust HTTP bridge inside the Desktop daemon (no external proxy required) that lets Android transcribe on your desktop GPU over Tailscale or LAN — with one-tap **Find my PC** Wi-Fi discovery (desktop notification + 6-digit **Approve / Deny** prompt) and **QR Code** pairing (hidden by default until revealed).
- **Unified History (Phone + PC):** Dictations sent from Android to PC GPU are recorded in Desktop History under `Mobile`, Desktop History adds **All / PC / Mobile** filters, and Android merges local and desktop dictations with tap-to-copy.
- **On-Device Parakeet v3 & Dynamic Language Picker:** Adds **NVIDIA Parakeet TDT 0.6B v3** (25 EU languages with auto-detect) and **Whisper Large-v3-Turbo** alongside Whisper Small, automatic device-tier recommendations, and an inline per-model language selector inside the active model card.
- **Editable Post-processing & PC Sync:** Runs deterministic cleanup rules (spacing, filler-word stripping, custom regex rules with a live preview) on every Android dictation — both on-device and PC GPU — with one-tap **Sync from PC** for custom vocabulary and word replacements.
- **Unified Hardware Console UI:** One cool-neutral monochrome design language across Desktop and Android (`android/DESIGN.md`) with unified `2 px` outline icons, `32 px` bordered icon wells, monochrome pill switches, and structured hero cards.

---

## Floating Bubble, Models & Bubble Studio (Android)

Keep your existing keyboard and trigger dictation from anywhere with the floating bubble, or switch to the full Hex Keyboard during onboarding. **Bubble Studio** lets you tune size, idle opacity, auto-shrink, and haptics with a live preview.

| Mode Picker | Bubble Studio | On-Device Engine | Inline Language |
| :---: | :---: | :---: | :---: |
| <img src="https://raw.githubusercontent.com/J-Pster/pex/assets/android-showcase/02-onboarding-modes.png" width="200" alt="Onboarding mode picker comparing Floating Bubble and Hex Keyboard" /> | <img src="https://raw.githubusercontent.com/J-Pster/pex/assets/android-showcase/04-home-bubble-studio.png" width="200" alt="Bubble Studio with live preview, size selector, and opacity slider" /> | <img src="https://raw.githubusercontent.com/J-Pster/pex/assets/android-showcase/05-engine-top.png" width="200" alt="Engine screen with Hardware Advisor recommending Parakeet v3" /> | <img src="https://raw.githubusercontent.com/J-Pster/pex/assets/android-showcase/06-engine-language-inline.png" width="200" alt="Inline 3-column language grid inside the active model card" /> |

---

## Native PC GPU Bridge & Quick Pair

Enable **Mobile** in PEX Desktop to expose the local transcription engine exclusively to Tailscale (`100.64.0.0/10`), RFC 1918 LAN, and loopback peers with constant-time Bearer token authentication.

- **Wi-Fi Discovery (`Find my PC`):** Broadcasts on UDP `7843`, sends a pairing request to your computer, and triggers a desktop notification with a 6-digit verification code. Approving delivers credentials once and automatically falls back to LAN if Tailscale is off.
- **QR Code Pairing (`Scan QR`):** Works across Tailscale, cellular, and Wi-Fi using Android's native code scanner with zero extra camera permissions. The QR code stays hidden on Desktop until **Show QR** is clicked.
- **Offline Fallback:** If your PC is unreachable, Android automatically falls back to your selected on-device model or ElevenLabs Scribe v2.

<p align="center">
  <img src="https://raw.githubusercontent.com/J-Pster/pex/assets/android-showcase/desktop-08-mobile-dark.png" width="66%" alt="PEX Desktop — Mobile pairing screen with Approve/Deny prompt and QR code" />
  <img src="https://raw.githubusercontent.com/J-Pster/pex/assets/android-showcase/07-pc-gpu.png" width="28%" alt="PEX Android — PC GPU configuration screen" />
</p>

---

## Unified History & Post-processing

- **Desktop & Android History:** Filter dictations by **All**, **PC**, or **Mobile**, inspect latency and speech model metadata, and copy any entry with one tap.
- **Post-processing & Rules:** Configure spacing cleanup, spoken filler-word removal, and custom regex transformations directly on Android with a real-time **Live Preview**, or pull your Desktop vocabulary and word replacements with **Sync from PC**.

<p align="center">
  <img src="https://raw.githubusercontent.com/J-Pster/pex/assets/android-showcase/desktop-05-history-dark.png" width="84%" alt="PEX Desktop — Refactored History screen with All / PC / Mobile filters and detail card" />
</p>

---

## Desktop Hardware Console (Dark & Light)

| Dark Mode | Light Mode |
| :---: | :---: |
| <img src="https://raw.githubusercontent.com/J-Pster/pex/assets/android-showcase/desktop-01-general-dark.png" width="420" alt="PEX Desktop General screen in dark mode" /> | <img src="https://raw.githubusercontent.com/J-Pster/pex/assets/android-showcase/desktop-02-general-light.png" width="420" alt="PEX Desktop General screen in light mode" /> |

---

## Feature Comparison

| Capability | Upstream Hex | PEX |
| --- | --- | --- |
| Android input mode | Full IME (`Hex Keyboard`) only | **Floating Bubble** overlay + Hex Keyboard |
| Android voice indicator | Keyboard bar | **Dot Scope** dual-helix animation + detached recording pill |
| On-device Android models | Whisper Small | **Parakeet TDT 0.6B v3**, **Whisper Large-v3-Turbo**, Whisper Small |
| Android language picker | Separate page | Dynamic inline per-model selector |
| Phone → Desktop GPU bridge | None | **Native Rust bridge** + **Find my PC** approval + **QR Code** |
| Cross-device history | Desktop only | **Unified Phone + PC History** with `All / PC / Mobile` filters |
| Android post-processing | Vocabulary & word replacements | Cleanup, filler removal, **custom regex rules**, live preview & **PC Sync** |
| Visual system | Separate desktop & mobile styles | Shared **Hardware Console** monochrome system + unified `2 px` outline icons |

---

## Building from Source

### Desktop (Linux / macOS / Windows)

```bash
cargo build --release --bin hex
```

Run Mobile Bridge unit tests:

```bash
cargo test --bin hex mobile_bridge
```

### Android

```bash
cd android
./gradlew assembleDebug
```

Run Android unit tests:

```bash
cd android
./gradlew testDebugUnitTest \
  --tests 'ly.anoma.hex.bubble.BubbleGeometryTest' \
  --tests 'ly.anoma.hex.bubble.DotScopeFieldTest' \
  --tests 'ly.anoma.hex.speech.RemoteSpeechClientTest' \
  --tests 'ly.anoma.hex.speech.PcPairingClientTest' \
  --tests 'ly.anoma.hex.speech.DictationHistoryStoreTest' \
  --tests 'ly.anoma.hex.speech.PostProcessingTest'
```

---

## Branch Strategy

- **`pster-main`** *(default)* — Full PEX release branch combining all desktop and Android features.
- **`main` / `dev`** — Clean 1:1 mirrors of `upstream/dev` ([anomalyco/hex](https://github.com/anomalyco/hex)) with zero local divergence.
- **`feat/*`** — Isolated feature branches ready for upstream PRs and merged into `pster-main`.

For upstream architecture docs, see [docs/README.md](docs/README.md). For the shared visual design tokens, see [android/DESIGN.md](android/DESIGN.md).
