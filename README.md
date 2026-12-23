# PEX (a Hex fork)

PEX is my personal fork of [anomalyco/hex](https://github.com/anomalyco/hex) (a local voice dictation app) built for daily use across my Linux desktop (RTX 4070 SUPER) and my Samsung Galaxy S24+ (Exynos 2400, 10.9 GB RAM reported, Android 16). I keep `main` and `dev` synced 1:1 with upstream `anomalyco/hex:dev`, build features on clean `feat/*` branches so they stay ready for upstream PRs, and merge everything I run into `pster-main` (this branch).

I started this fork after running into two gaps in upstream Hex. On Android, I did not want to replace Samsung Keyboard or Gboard just to dictate, and I wanted on-device NVIDIA Parakeet TDT 0.6B v3 plus a way to send long voice notes to my desktop GPU over Tailscale. On desktop Linux, the settings window mixed shortcuts, models, audio, and system toggles into long ungrouped lists with inconsistent switches and a sidebar update command that overflowed the frame.

## What PEX adds over upstream Hex

| Surface | Upstream Hex | PEX (`pster-main`) |
| --- | --- | --- |
| Android input mode | Full IME (`Hex Keyboard`) only | **Floating Bubble** (`AccessibilityService` overlay over Gboard or Samsung Keyboard) plus Hex Keyboard, chosen in onboarding |
| Android recording UI | Keyboard bar only | 3-piece detached bar (live timer chip, 9-band waveform, cancel and confirm buttons), 6 s auto-shrink edge handle, 50% default idle opacity, and **Bubble Studio** |
| Android speech models | Whisper Small (`190 MB`) | **NVIDIA Parakeet TDT 0.6B v3** (`740 MB`, `Q8_0`, 25 EU languages via existing `libhexenglish.so`), **Whisper Large-v3-Turbo** (`574 MB`, `Q5_0`), Whisper Small, plus `DeviceAdvisor` |
| Android language control | Separate language page | Dynamic per-model language control right inside the active model card (`Auto-detect` only on Parakeet v3, expandable 3-column grid on Whisper and PC GPU) |
| Android to PC GPU | None | Dedicated **PC GPU** page calling desktop Hex's local HTTP service (`docs/specs/local-transcription-service.md`) via `scripts/hex-tailscale-bridge.py`, with 1-level fallback to local model or ElevenLabs Scribe v2 |
| Desktop and Android UI | Separate themes, blue toggles on Linux, flat lists | One shared monochrome cool-neutral design system (`android/DESIGN.md`) with `1 px` bordered cards, `32 px` icon wells, tracked uppercase section headers, monochrome pill switches, and 2-card hero decks |

## Desktop UI refactor (`feat/desktop-ui-refactor`)

The desktop window runs on Rune (`src/rune_ui/`) with the same cool-neutral monochrome palette I shipped on Android (`#111316` / `#1B1E24` in dark mode, `#FAFBFC` / `#F0F2F5` in light mode, `#2E9E5B` / `#D99B26` / `#D94B4B` reserved for status indicators). `General` now opens with a two-card hero deck (dictation status and shortcut on the left, active speech model with speed badge and language on the right), `Labs` and `Output` share the same `38 x 22` monochrome pill switch, every settings icon sits inside a `32 x 32` bordered container, and the Linux package-update command stays clipped inside a bordered box in the sidebar footer.

| General (Dark) | General (Light) |
| :---: | :---: |
| <img src="https://raw.githubusercontent.com/J-Pster/pex/assets/android-showcase/desktop-01-general-dark.png" width="420" alt="PEX Desktop General screen in dark mode with two-card Dictation and Engine hero deck" /> | <img src="https://raw.githubusercontent.com/J-Pster/pex/assets/android-showcase/desktop-02-general-light.png" width="420" alt="PEX Desktop General screen in light mode with monochrome cards and shortcut keycaps" /> |

| Output | Labs |
| :---: | :---: |
| <img src="https://raw.githubusercontent.com/J-Pster/pex/assets/android-showcase/desktop-04-output-dark.png" width="420" alt="PEX Desktop Output screen with Cleanup, Every Dictation, and In Some Apps sections" /> | <img src="https://raw.githubusercontent.com/J-Pster/pex/assets/android-showcase/desktop-07-labs-dark.png" width="420" alt="PEX Desktop Labs screen with unified monochrome pill switches and bordered icon wells" /> |

## Android Floating Bubble, Parakeet v3, and UI kit (`feat/android-floating-bubble`)

Onboarding checks microphone permission first and then lets you pick between **Floating Bubble** and **Hex Keyboard** with interactive mini-phone previews. Home puts Bubble and Local / PC GPU controls at the top, followed by a live dictation test strip, **Bubble Studio**, and separated **Voice & Models** (`Engine` above `PC GPU`), **App & Keyboard**, and **System** cards.

| Onboarding mode picker | Home | Bubble Studio |
| :---: | :---: | :---: |
| <img src="https://raw.githubusercontent.com/J-Pster/pex/assets/android-showcase/02-onboarding-modes.png" width="240" alt="PEX Android onboarding mode picker comparing Floating Bubble and Hex Keyboard" /> | <img src="https://raw.githubusercontent.com/J-Pster/pex/assets/android-showcase/03-home.png" width="240" alt="PEX Android Home screen with Bubble and Engine keycap-style buttons and Voice and Models section" /> | <img src="https://raw.githubusercontent.com/J-Pster/pex/assets/android-showcase/04-home-bubble-studio.png" width="240" alt="PEX Android Bubble Studio expanded with live preview, size rocker, and opacity slider" /> |

| Engine (Galaxy S24+) | Inline language selector | PC GPU |
| :---: | :---: | :---: |
| <img src="https://raw.githubusercontent.com/J-Pster/pex/assets/android-showcase/05-engine-top.png" width="240" alt="PEX Android Engine screen with Flagship Hardware Advisor recommending NVIDIA Parakeet TDT 0.6B v3" /> | <img src="https://raw.githubusercontent.com/J-Pster/pex/assets/android-showcase/06-engine-language-inline.png" width="240" alt="Inline 3-column language selector expanded inside the active model card" /> | <img src="https://raw.githubusercontent.com/J-Pster/pex/assets/android-showcase/07-pc-gpu.png" width="240" alt="PEX Android PC GPU settings screen with Tailscale URL, auth token, and offline backup options" /> |

## Branch workflow (three-way fork)

- `pster-main` (default branch) holds everything I run daily across desktop and Android.
- `main` and `dev` mirror `upstream/dev` (`anomalyco/hex`) with zero local commits.
- `feat/*` branches (`feat/android-floating-bubble`, `feat/desktop-ui-refactor`) always branch from `main` so any feature can be submitted upstream (see [anomalyco/hex#4392](https://github.com/anomalyco/hex/issues/4392)) and merged into `pster-main`.

## Building locally

Desktop (Linux with Vulkan, tested on Ubuntu 26.04):

```bash
cargo build --release --bin hex
```

Android (debug APK and unit tests):

```bash
cd android
./gradlew testDebugUnitTest --tests 'ly.anoma.hex.bubble.BubbleGeometryTest' \
  --tests 'ly.anoma.hex.speech.RemoteSpeechClientTest' \
  --tests 'ly.anoma.hex.speech.DeviceAdvisorTest' assembleDebug
```

Optional Tailscale bridge for Android PC GPU mode (no changes needed in desktop Hex):

```bash
python3 scripts/hex-tailscale-bridge.py
```

Upstream Hex documentation lives in [docs/README.md](docs/README.md), and the shared visual tokens live in [android/DESIGN.md](android/DESIGN.md).
