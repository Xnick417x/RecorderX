<div align="center">
  <h1>Screen RecorderX</h1>
  <p>A resilient, open-source <strong>Rust rewrite</strong> of Android screen recorder <a href="https://github.com/snap24/RecorderX">snap24/RecorderX</a>, powered by a native <strong>Rust NDK recording engine</strong>, a lightweight, <strong>SIGKILL-proof pure-Rust Fragmented MP4 (fMP4) muxer</strong>, 4K &amp; custom-area capture, and a unified <strong>Rust UI</strong> with live <strong>AMOLED</strong>, <strong>Frost</strong>, and <strong>Slate</strong> themes in a single APK — zero telemetry, zero ads, zero tracking.</p>
  <img src=".github/assets/iconz.png" width="256" height="256" />
  <br>

  [![Latest Version](https://img.shields.io/badge/Version-v3.2.3c-10B981?style=flat&logo=github&logoColor=white)](https://github.com/Xnick417x/RecorderX/releases)
  ![Rust Rewrite](https://img.shields.io/badge/Rust-Rewrite-DEA584?style=flat&logo=rust&logoColor=black)
  ![Java](https://img.shields.io/badge/Java-21-ED8B00?style=flat&logo=openjdk&logoColor=white)
  ![Android](https://img.shields.io/badge/API-29%2B-3DDC84?style=flat&logo=android&logoColor=white)
  [![License](https://img.shields.io/badge/License-Apache_2.0-blue?style=flat&logo=apache&logoColor=white)](LICENSE)
  [![Ko-fi](https://img.shields.io/badge/Support_on-Ko--fi-FF5E5B?style=flat&logo=ko-fi&logoColor=white)](https://ko-fi.com/xnick417x)
  <img alt="GitHub Downloads (all assets, all releases)" src="https://img.shields.io/github/downloads/Xnick417x/RecorderX/total">

</div>

---
<h3>Screen RecorderX is an Android application built for high-fidelity, crash-safe, privacy-first screen capture.</h3>

**Screen RecorderX** (maintained by **Xnick417x**) installs side-by-side (`com.zygisk_enc.RecorderX.xnick`) alongside upstream [`snap24/RecorderX`](https://github.com/snap24/RecorderX) releases. Starting with **v3.2.2a (Rust Rewrite)**, the core recording engine, muxer, audio mixer, area crop, telemetry, and main UI are rewritten in native **Rust**, shipping **AMOLED**, **Frost**, and **Slate** together in **one unified APK** with live theme switching.

## Core Features (v3.2.3c — Rust Rewrite)

- **Native Rust NDK Recording Engine (`librecorderx_engine.so`):** Zero-dependency Rust core driving `AMediaCodec`, `AAudio` on-demand mic capture & lock-free PCM mixing, Zero-EGL `AImageReader` custom-area cropping, hardware-first codec fallback, realtime CPU/GPU/FPS telemetry, and filename templating (~470 KB `arm64-v8a` / ~341 KB `armeabi-v7a`).
- **SIGKILL, Low-RAM, Low-Storage & Thermal Safeguards (Pure-Rust fMP4):** Replaces Android's `AMediaMuxer` with a custom pure-Rust Fragmented MP4 (`fMP4`) muxer supporting **H.264, H.265/HEVC, AV1, and AAC-LC**. Self-contained `moof + mdat` fragments flush to flash every ~2 seconds with `fdatasync` so videos survive `lmkd` `SIGKILL` with automatic startup recovery; `onTrimMemory` and a `StatFs` storage guard auto-save cleanly under critical RAM or low disk space (`< 150 MB`); thermal listeners dynamically step down bitrate on `SEVERE`/`CRITICAL` thermals; plus optional **Pre-Record Countdown (`OFF`/`3s`/`5s`)** and **Auto-Stop on Screen Off**.
- **Unified Hybrid Rust UI (Live AMOLED / Frost / Slate):** Single APK with a custom Rust layout/state/gesture engine rendering via a zero-GC cached-shader Android `Canvas` host (`RustUiView`) — switch live between pure pitch-black **AMOLED**, smoked-glass parallax **Frost**, and accent-coordinated matte **Slate** across 12 accent colors, with full RTL layout mirroring and TalkBack accessibility (`ExploreByTouchHelper`).
- **Capture Modes — Full, Single-App & Custom Area (Zero EGL):** Standard `FULL` screen and Android 14+ `APP` single-app isolation run directly on `VirtualDisplay`, while `AREA` mode uses a native Rust Zero-EGL `AImageReader` crop pipeline with a 4-corner resizable selector and a live `MOVE AREA` drag handle (tap to lock/unlock).
- **Shizuku Integration (Smart `PROJECT_MEDIA` Sync):** Optional privileged Shizuku user service with live status and one-tap **CONNECT / DISCONNECT**. Automatically grants `WRITE_SECURE_SETTINGS`, sets `PROJECT_MEDIA allow` for instant zero-popup starts in `FULL`/`AREA` modes, and switches to `PROJECT_MEDIA default` in `APP` mode so Android's single-app picker still appears.
- **Show Touches While Recording:** Automatically enables Android's touch indicator on recording start (via Shizuku or `WRITE_SECURE_SETTINGS`) and restores your previous setting on stop without overriding manual Developer Options.
- **Facecam Style Customization:** 5 overlay shapes (`Circle`, `Rounded`, `Square`, `3:4` Portrait, `4:3` Landscape), free size (`80–240dp`), opacity (`30–100%`), border toggle, front/back lens toggle, and position lock with live preview updates.
- **Bubble While Recording (`VISIBLE` / `HIDE` / `GHOST`):** Keep the compact `40dp` standby/recording bubble visible, `HIDE` it automatically before frame 0 (restoring standby on stop), or use `GHOST` mode (0% opacity so it's invisible in the video while remaining tappable at the screen edge).
- **Theme-Coordinated Realtime FPS / CPU / GPU / Bitrate HUD:** Draggable performance HUD color-coordinated live with your active AMOLED / Frost / Slate theme and accent color, displaying native Rust FPS, CPU %, GPU %, and live encoded bitrate (`BR`).
- **Clean Frame-0 Capture Start:** Waits for the notification shade and capture consent dialog to finish collapsing before capturing frame 0 so audio and video start cleanly together.
- **Flexible Resolution & Live Auto Orientation:** Supports Native screen capture alongside `4K (UHD)`, `2K (QHD)`, `1080p`, `720p`, and `480p` with cross-device aspect-ratio preservation, live `DisplayManager` rotation detection (immune to custom-locale staleness), and `Auto` / `Portrait` / `Landscape` locking.
- **High Refresh Rate & Dynamic FPS:** Captures at `24`, `30`, `60`, `90`, or `120 FPS`, plus `DYN` mode targeting your display's maximum supported refresh rate (up to `240 Hz`).
- **4 Codecs, Dynamic Bitrate, `colr` Metadata & Optional 10-Bit Color:** Encodes in `H.264 (AVC)`, `H.265 (HEVC)`, `AV1` (hardware-first with automatic Software AV1 fallback), or dedicated `AV1 (SOFTWARE)` (capped at `1080p @ 60fps`), with `4–32 Mbps` manual steps plus `DYN` bitrate (auto-scaled up to `48 Mbps`), `VBR`/`CBR` rate control, accurate BT.709 `fMP4` `colr` (`nclx`) color metadata, and optional `10-BIT COLOR` (`Main10` / `Profile2`) for HEVC/AV1 with automatic 8-bit fallback.
- **Audio Capture, Mix Balance & Noise Gate:** Records Silence (`OFF`), Microphone (`MIC`), System internal loopback (`SYS`), or mixed (`SYS+MIC`) with on-demand `AAudio` mic open/close on live mute/unmute, live `GAME` / `BALANCED` / `VOICE+` mix presets with smooth peak noise-gate attenuation, pause-interval subtraction, and monotonic timestamp guards.
- **PiP-Safe Capture Start:** Launches the capture/camera consent trampoline with `FLAG_ACTIVITY_NO_USER_ACTION` and `screenOrientation="behind"`, keeping YouTube and other Picture-in-Picture apps fullscreen when starting recordings.
- **Enhanced Standby Floating Bubble & Brush Tool:** Compact `40dp` bubble backed by a silent, lock-screen-hidden idle channel (`IMPORTANCE_MIN`, `VISIBILITY_SECRET`), combined Record/Stop toggle, draggable expanded menu, optional Settings button, Screenshot button (Android 14+), Facecam quick popup, and interactive on-screen Brush with Move/Cursor modes.
- **Native Notification Controls & Swipe-to-Stop:** Standard Android notification action buttons (`Pause`/`Resume`, `Stop`, `Hide`/`Show`) plus Android 14+ swipe-away-to-stop (`deleteIntent`), and a single unified saved/low-memory/recovered notification with video preview thumbnail and Delete action.
- **In-App Recordings Browser, Custom Save Location & Naming Templates:** Tap the top-right `LAST` pill to browse up to 15 recent clips with one-tap **PLAY**, **SHARE**, and **DELETE** across `/Movies/RecorderX` or any custom Storage Access Framework (SAF) folder, with customizable filename templates (`RecorderX_{timestamp}` default).
- **Google Play Update Banner:** A small banner above the record button tells you when a newer version is on Google Play. It asks the Play Store app at most once a day, so Screen RecorderX still needs no `INTERNET` permission.
- **80-Language Localization & Complete Privacy:** Full in-app searchable 80-language picker with zero `INTERNET` permission, zero telemetry, and zero ads.

<details>
<summary><h3><b>Interface Gallery</b></h3></summary>
<br>
<div align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.jpeg" width="200" />&nbsp;&nbsp;&nbsp;&nbsp;
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.jpeg" width="200" />
  <br><br>
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.jpeg" width="200" />&nbsp;&nbsp;&nbsp;&nbsp;
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.jpeg" width="200" />
</div>
</details>

## How to Enable the Floating Bubble

Having trouble enabling the Floating Bubble (especially on **Android 16+**, which adds stricter restrictions on *Display over other apps*)? Watch this quick walkthrough showing how to get it working:

https://github.com/user-attachments/assets/924a5939-d5fe-4549-a741-d51d3577d021

<a href="https://m.youtube.com/shorts/noxFBeH2DRY"><img src="https://img.shields.io/badge/Watch_on_YouTube-How_to_Enable_Floating_Bubble-FF0000?style=for-the-badge&logo=youtube&logoColor=white" height="32" alt="Watch on YouTube" /></a>

## Technical Configuration

- **Video Bitrate:** Manual steps `4, 8, 12, 18, 24, 32 Mbps` plus `DYN` (up to `48 Mbps` auto-scaled), with `VBR` and `CBR` support.
- **Frame Rate:** `24, 30, 60, 90, 120 FPS` plus `DYN` (up to display max Hz, capped at `240 Hz`).
- **Audio Fidelity:** Three AAC encoding tiers (`LOW`: `32 kHz / 64 kbps`, `MID`: `44.1 kHz / 128 kbps`, `MAX`: `48 kHz / 320 kbps`).
- **Container Format:** Crash-safe Fragmented MP4 (`fMP4` / ISO BMFF `ftyp + moov + [moof + mdat]* + mfra`).
- **Storage Path:** Video recordings default to `/Movies/RecorderX` and support any custom folder via Android SAF; screenshots save to `Pictures/RecorderX`.
- **Package ID:** `com.zygisk_enc.RecorderX.xnick` (release) / `com.zygisk_enc.RecorderX.xnick.debug` (debug) — installs side-by-side with upstream `com.zygisk_enc.RecorderX`.
- **Naming Conventions:** Customizable filename templates using date/timestamp variables (defaults to `RecorderX_{timestamp}`).

## Build Requirements

1. Clone: `git clone https://github.com/Xnick417x/RecorderX.git`
2. Environment: JDK 21, Rust toolchain (`aarch64-linux-android` + `armv7-linux-androideabi` targets), Android SDK + NDK.
3. SDK: `minSdk 29` (Android 10), `compileSdk` & `targetSdk 36` (Android 16), 16 KB ELF page-aligned `arm64-v8a`.
4. Build native engine:
   ```sh
   cargo test --manifest-path native/Cargo.toml
   CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$NDK_BIN/aarch64-linux-android29-clang" \
   CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384" \
     cargo build --release --manifest-path native/Cargo.toml --target aarch64-linux-android
   CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER="$NDK_BIN/armv7a-linux-androideabi29-clang" \
     cargo build --release --manifest-path native/Cargo.toml --target armv7-linux-androideabi
   ```
5. Build APK / AAB: Copy `librecorderx_engine.so` into `app/src/main/jniLibs/{arm64-v8a,armeabi-v7a}/` and run `./gradlew assembleDebug` (or `./gradlew assembleRelease bundleRelease` with signing env vars; `dependenciesInfo` disabled for clean, reproducible builds).

## DirectAudio / Low-Latency AAudio (MMAP) Disclaimer

> [!IMPORTANT]
> **Recording games using DirectAudio (e.g., Bannerlator / `winedirectaudio.drv`) or other low-latency AAudio apps:**
> If you start recording **after** the game's DirectAudio stream is already playing, internal system audio (`SYS` / `SYS+MIC`) may be **muted** in the recording.

**Why this happens:**
Low-latency AAudio streams use Android's **MMAP NOIRQ** fast path, which sends audio directly to the hardware DSP and bypasses Android's software `AudioFlinger` mixer. Because third-party screen recorders are restricted by Android to the public `AudioPlaybackCapture` API (which taps the software mixer — unlike system-privileged built-in OEM recorders with `CAPTURE_AUDIO_OUTPUT` / DSP loopback access), Android will not retroactively pull an already-active MMAP stream into the capture mix.

**How to avoid muted audio:**
- **Start Screen RecorderX before launching the game** — when `AudioPlaybackCapture` is already active, Android automatically falls AAudio back to the capturable software mixer path and audio records normally.
- **Or switch audio modes in your emulator** — set DirectAudio performance mode to **Normal (`PERF=0`)** if you need to start/stop recordings mid-game.
- **Using PulseAudio in Bannerlator?** Start recording before the game too. Starting mid-game can silence the game itself, including through your speakers. Plugging in headphones or connecting Bluetooth should bring the sound back.
- *(If you already started recording mid-game, briefly toggling Bluetooth/headphones or nudging DirectAudio's live buffer/`PERF` setting forces the stream to reopen onto the capturable path.)*

## Support

Screen RecorderX is 100% free, open-source, and ad-free with zero tracking. If it has helped you, please consider supporting ongoing development on Ko-fi — it means the world and thank you for your support!

<a href="https://ko-fi.com/xnick417x"><img src="https://img.shields.io/badge/Support_on-Ko--fi-FF5E5B?style=for-the-badge&logo=ko-fi&logoColor=white" height="40" alt="Support on Ko-fi"></a>

## Upstream & Credits

Built on upstream [**snap24/RecorderX**](https://github.com/snap24/RecorderX), originally created and maintained by **Chinmai H B (snap24)**.

## Available On

<a href="https://github.com/Xnick417x/RecorderX/releases"><img src=".github/assets/badge_github.png" height="60" alt="Get it on GitHub" /></a>

## License
<a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache_2.0-blue?style=for-the-badge&logo=apache" height="40" alt="Apache 2.0"></a>

This project is licensed under the Apache License 2.0. See [LICENSE](LICENSE) for details.

---
<div align="center">
  Screen RecorderX by Xnick417x · Built on upstream snap24/RecorderX by Chinmai H B (snap24)
</div>
