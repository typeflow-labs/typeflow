# TypeFlow for Android

Offline self-learning bilingual (`RU + EN`) keyboard for Android with continuous swipe decoding, live on-device adaptation (`Ada-LoRA-TTT`), zero-globe layout recovery, and Clipboard 2.0.

Zero internet permission. All language modeling, gesture decoding, and personal vocabulary adaptation run strictly locally on the device.

## Download & Auto-Updates

- **Latest Release APK (`arm64-v8a`, Android 7.0+)**:
  [**Download `TypeFlow_arm64.apk`**](https://github.com/typeflow-labs/typeflow/releases/latest/download/TypeFlow_arm64.apk)
- **Automatic updates via [Obtainium](https://github.com/ImranR98/Obtainium)**:
  Add `https://github.com/typeflow-labs/typeflow` in Obtainium — every new release updates in one tap without Google Play.

## Screenshots (`v1.7`)

| Clean Layout (`RU + EN`) | Context Suggestions | Inline Smart Paste (`OTP / URL / Photo`) |
| :---: | :---: | :---: |
| ![Keyboard](docs/screenshots/01_keyboard_ru.png) | ![Suggestions](docs/screenshots/02_suggestions_ru.png) | ![Inline OTP](docs/screenshots/03_inline_otp_chip.png) |
| **Tools Panel (`···`)** | **Clipboard 2.0 & Full Preview** | **Settings** |
| ![Tools](docs/screenshots/04_tools_drawer.png) | ![Clipboard](docs/screenshots/05_clipboard_preview.png) | ![Settings](docs/screenshots/06_settings_ru.png) |

## Key Highlights

- **On-Device Continual Adaptation (`Ada-LoRA-TTT` + `Motor-TTT`)**: learns personal terms, abbreviations, Russian case inflections, and thumb-hitbox offsets directly as you type, with instant rollback on `Backspace` and strict freeze in Incognito mode.
- **Continuous-Time Swipe (`Liquid CfC`)**: smooth bilingual gesture typing backed by a `984k`-form pruned `RU + EN` prefix trie.
- **Zero-Globe Layout Switch**: typing `ghbdtn` or `вщслук` automatically resolves across `ЙЦУКЕН <-> QWERTY` without switching layouts manually.
- **Clipboard 2.0**: full-bleed image cards from screenshots and messengers, smart inline OTP/URL/Image paste chips, long-press full text/image preview, pin protection, and 5-second Undo on clear.
- **Cross-Update Dictionary Capsules (`.nup`)**: export, import, and preserve learned personal weights across app updates.

## Building from Source

This repository contains the complete `GPL-3.0` Android keyboard client (built upon [HeliBoard](https://github.com/HeliBorg/HeliBoard)) paired with an open-source JNI fallback stub (`neuralime/src/main/cpp/neural_ime_jni_stub.cpp`) so the UI shell compiles cleanly out of the box without bundling `180 MB` of quantized neural weights in Git:

```bash
./gradlew assembleDebug
```

Official release APKs published under [Releases](https://github.com/typeflow-labs/typeflow/releases) include the prebuilt **TypeFlow Core** neural engine (`libjni_neuralime.so` + `INT8` models; see [`typeflow-labs/typeflow-sdk`](https://github.com/typeflow-labs/typeflow-sdk)).

## License

Android application and UI shell: [`GPL-3.0-only`](LICENSE) (upstream attribution: HeliBoard & AOSP LatinIME contributors).
