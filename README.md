# TypeFlow for Android (`v1.9.0`)

Offline self-learning bilingual (`RU + EN`) keyboard for Android (`com.typeflow.keyboard`, One UI 9 Dark) with 90-channel topological swipe decoding (`Topo90 + SwipeCurveTopoAE`), live on-device adaptation (`Ada-LoRA-TTT`), zero-globe layout recovery, and **Clipboard 3.0**.

Zero internet permission (`0` `android.permission.INTERNET`). All language modeling, gesture decoding, smart clipboard atomization, screenshot redaction, link sanitization, and personal vocabulary adaptation run strictly locally on the device.

## Download & Auto-Updates

- **Latest Release APK (`v1.9.0`, `arm64-v8a`, Android 7.0+)**:
  [**Download `TypeFlow_arm64.apk`**](https://github.com/typeflow-labs/typeflow/releases/latest/download/TypeFlow_arm64.apk)
- **Automatic updates via [Obtainium](https://github.com/ImranR98/Obtainium)**:
  Add `https://github.com/typeflow-labs/typeflow` in Obtainium — every new release updates seamlessly in one tap.
- **Migrating from pre-release `v1.7.x` (`helium314.keyboard.debug`)**:
  `v1.8+` uses the permanent package ID `com.typeflow.keyboard` and installs side-by-side with `v1.7.x`. Export your `.nup` memory capsule in `v1.7.x` (*Settings → AI Memory & Dictionary → Export `.nup`*), import it into `v1.9.0`, and uninstall the old debug build.

## Screenshots

| Clean Layout (`RU + EN`) | Context Suggestions | Inline Smart Paste (`OTP / URL / Photo`) |
| :---: | :---: | :---: |
| ![Keyboard](docs/screenshots/01_keyboard_ru.png) | ![Suggestions](docs/screenshots/02_suggestions_ru.png) | ![Inline OTP](docs/screenshots/03_inline_otp_chip.png) |
| **Tools Panel (`···`)** | **Clipboard & Full Preview** | **Settings** |
| ![Tools](docs/screenshots/04_tools_drawer.png) | ![Clipboard](docs/screenshots/05_clipboard_preview.png) | ![Settings](docs/screenshots/06_settings_ru.png) |

## `v1.9.0` Key Highlights

- **Topological Continuous-Time Swipe (`Topo90 + SwipeCurveTopoAE` + `Liquid CfC`)**: 90-channel biomechanical gesture features and a `140 KB` curve topology autoencoder resolve mirror-ambiguous trajectories across a `984k`-form pruned `RU + EN` CSR prefix trie (`1,308 / 1,500` [`87.20%`] Top-1 and `1,386 / 1,500` [`92.40%`] Top-3 on physical `NeuroSwipe` + `FUTO` human traces; `314 / 369` [`85.10%`] with `0.0%` valid-word/slang FPR on the paired Gboard 15.1 suite).
- **On-Device Continual Adaptation (`Ada-LoRA-TTT` + `Motor-TTT`)**: learns personal terms, abbreviations, Russian case inflections, and thumb-hitbox offsets directly as you type (`11 / 11` `SSS-Bench` suites), with instant rollback on `Backspace` and strict freeze in Incognito mode.
- **Zero-Globe Layout Switch**: typing `ghbdtn` or `вщслук` automatically resolves across `ЙЦУКЕН <-> QWERTY` without switching layouts manually.
- **Clipboard 3.0**:
  - **Smart Requisites Atomizer & PDF Line Healer**: locally extracts 1-tap chips for Luhn-verified bank cards, checksum-verified Russian INN numbers, phone numbers, 2FA/pickup codes, `IP:port` endpoints, and tracking-stripped URLs from multi-line messages, plus automatic broken PDF hyphenation/line-break reflow.
  - **Inline `/slash` Snippets**: trigger pinned requisites and templates directly in any text field via `/карта`, `/инн`, `/тел`, `/адрес`, or custom `/triggers` without opening the clipboard panel.
  - **Instant Screenshot Capture & Privacy Mosaic Editor**: `<0.5s` `MediaStore` screenshot detection with 1-tap status/navigation bar smart-trim and an in-keyboard privacy mosaic redaction brush before sharing.
  - **Sensitive Clip & OTP Hygiene**: password-manager copies (`EXTRA_IS_SENSITIVE`) stay masked (`••••••••`) in volatile RAM only for 60 seconds with zero SQLite disk writes; one-time codes auto-expire 30 seconds after paste.
  - **Offline Tracking-Link Cleaner**: 1-tap removal of `utm_*`, `yclid`, `ymclid`, `fbclid`, `gclid`, `igshid`, `si`, `spm`, and affiliate tracking parameters.
- **Cross-Update Dictionary Capsules (`NUP6`)**: export, import, and preserve learned personal weights across app updates.
- **Opt-In Touch Dataset Collector (`CC0`)**: built-in 30-word swipe/slang/tap sprint trainer and zero-context shuffled `.zip` exporter (`swipes.jsonl`, `taps.jsonl`, `layouts.json`).

## Building from Source

This repository contains the complete `GPL-3.0-only` Android keyboard UI shell (built upon [HeliBoard](https://github.com/HeliBorg/HeliBoard)) paired with a standalone open-source JNI fallback stub ([`neuralime/src/main/cpp/neural_ime_jni_stub.cpp`](neuralime/src/main/cpp/neural_ime_jni_stub.cpp)) so the client compiles and passes unit tests out of the box with **JDK 21** without bundling proprietary neural engine headers, quantized `.onnx`/`.bin` weights, or private signing keys in Git:

```bash
./gradlew assembleDebugNoMinify :app:testDebugNoMinifyUnitTest --tests "helium314.keyboard.keyboard.clipboard.Clipboard3FeaturesTest"
```

Official release APKs published under [Releases](https://github.com/typeflow-labs/typeflow/releases) are signed with the TypeFlow Labs production key (`SHA-256: 3A:BF:E1:2A:89:DE:A7:53:9C:22:FC:C3:F9:D0:F1:17:49:6C:48:4C:64:EC:F9:B9:F3:60:F7:4E:1A:E0:F7:03`) and bundle the prebuilt **TypeFlow Core** neural engine (`libjni_neuralime.so` + `INT8` models; public C99 contract at [`typeflow-labs/typeflow-sdk`](https://github.com/typeflow-labs/typeflow-sdk)).

## Privacy & License

- Privacy Policy: [`PRIVACY_POLICY.md`](PRIVACY_POLICY.md) (`0` network access, `0` trackers).
- Android application and UI shell: [`GPL-3.0-only`](LICENSE) (upstream attribution: HeliBoard & AOSP LatinIME contributors).
