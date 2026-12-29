# TypeFlow for Android

Offline self-learning bilingual (`RU + EN`) keyboard for Android (`com.typeflow.keyboard`) with continuous swipe decoding, live on-device adaptation (`Ada-LoRA-TTT`), zero-globe layout recovery, and Clipboard 3.0.

Zero internet permission. All language modeling, gesture decoding, link sanitization, and personal vocabulary adaptation run strictly locally on the device.

## Download & Auto-Updates

- **Latest Release APK (`v1.8.1`, `arm64-v8a`, Android 7.0+)**:
  [**Download `TypeFlow_arm64.apk`**](https://github.com/typeflow-labs/typeflow/releases/latest/download/TypeFlow_arm64.apk)
- **Automatic updates via [Obtainium](https://github.com/ImranR98/Obtainium)**:
  Add `https://github.com/typeflow-labs/typeflow` in Obtainium — every new release updates seamlessly in one tap.
- **Migrating from pre-release `v1.7.x` (`helium314.keyboard.debug`)**:
  `v1.8.0` transitions to the permanent package ID `com.typeflow.keyboard` and installs side-by-side with `v1.7.x`. Export your `.nup` memory capsule in `v1.7.x` (*Settings → AI Memory & Dictionary → Export `.nup`*), import it into `v1.8.0`, and uninstall the old debug build.

## Screenshots

| Clean Layout (`RU + EN`) | Context Suggestions | Inline Smart Paste (`OTP / URL / Photo`) |
| :---: | :---: | :---: |
| ![Keyboard](docs/screenshots/01_keyboard_ru.png) | ![Suggestions](docs/screenshots/02_suggestions_ru.png) | ![Inline OTP](docs/screenshots/03_inline_otp_chip.png) |
| **Tools Panel (`···`)** | **Clipboard & Full Preview** | **Settings** |
| ![Tools](docs/screenshots/04_tools_drawer.png) | ![Clipboard](docs/screenshots/05_clipboard_preview.png) | ![Settings](docs/screenshots/06_settings_ru.png) |

## Key Highlights

- **On-Device Continual Adaptation (`Ada-LoRA-TTT` + `Motor-TTT`)**: learns personal terms, abbreviations, Russian case inflections, and thumb-hitbox offsets directly as you type, with instant rollback on `Backspace` and strict freeze in Incognito mode.
- **Continuous-Time Swipe (`Liquid CfC`)**: smooth bilingual gesture typing backed by a `984k`-form pruned `RU + EN` prefix trie (`NTR5` compact CSR format).
- **Zero-Globe Layout Switch**: typing `ghbdtn` or `вщслук` automatically resolves across `ЙЦУКЕН <-> QWERTY` without switching layouts manually.
- **Clipboard 3.0 (Stage A)**:
  - **Instant Screenshot Capture**: live `MediaStore` observer with Android 11–16 `IS_PENDING` write-completion tracking and Android 14–16 partial-access detection surfaces new screenshots in the suggestion bar within `<0.5s` without opening the system share sheet.
  - **Sensitive Clip & OTP Hygiene**: password-manager copies (`EXTRA_IS_SENSITIVE`) stay masked (`••••••••`) in RAM only for 60 seconds with zero SQLite disk writes; one-time SMS/2FA codes auto-expire 30 seconds after paste (or after 3 minutes).
  - **Offline Tracking-Link Cleaner**: 1-tap removal of `utm_*`, `yclid`, `ymclid`, `fbclid`, `gclid`, `igshid`, `si`, `spm`, and affiliate tracking parameters in long-press clipboard preview.
- **Cross-Update Dictionary Capsules (`NUP6`)**: export, import, and preserve learned personal weights across app updates.
- **Opt-In Touch Dataset Collector (`CC0`)**: built-in 30-word swipe/slang/tap sprint trainer and zero-context shuffled `.zip` exporter (`swipes.jsonl`, `taps.jsonl`, `layouts.json`) for building clean open touch datasets directly on device.

## Building from Source

This repository contains the complete `GPL-3.0` Android keyboard client (built upon [HeliBoard](https://github.com/HeliBorg/HeliBoard)) paired with an open-source JNI fallback stub (`neuralime/src/main/cpp/neural_ime_jni_stub.cpp`) so the UI shell compiles cleanly out of the box without bundling quantized neural weights or private signing keys in Git:

```bash
./gradlew assembleDebug
```

Official release APKs published under [Releases](https://github.com/typeflow-labs/typeflow/releases) are signed with the TypeFlow Labs production key (`SHA-256: 3A:BF:E1:2A:89:DE:A7:53:9C:22:FC:C3:F9:D0:F1:17:49:6C:48:4C:64:EC:F9:B9:F3:60:F7:4E:1A:E0:F7:03`) and include the prebuilt **TypeFlow Core** neural engine (`libjni_neuralime.so` + `INT8` models; see [`typeflow-labs/typeflow-sdk`](https://github.com/typeflow-labs/typeflow-sdk)).

## License

Android application and UI shell: [`GPL-3.0-only`](LICENSE) (upstream attribution: HeliBoard & AOSP LatinIME contributors).
