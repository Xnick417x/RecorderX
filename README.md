<div align="center">
  <h1>RecorderX (Xnick417x Fork)</h1>
  <p>A resilient, open-source Android screen recorder built on upstream <a href="https://github.com/snap24/RecorderX">snap24/RecorderX</a>, offered in both true <strong>AMOLED</strong> and frosted <strong>Liquid-Glass (Frost)</strong> flavors with dynamic FPS &amp; bitrate, Shizuku tools, custom area capture, and zero telemetry.</p>
  <img src=".github/assets/iconz.png" width="256" height="256" />
  <br>

  [![Latest Version](https://img.shields.io/badge/Version-v3.2.2-10B981?style=flat&logo=github&logoColor=white)](https://github.com/Xnick417x/RecorderX/releases)
  ![Java](https://img.shields.io/badge/Java-21-ED8B00?style=flat&logo=openjdk&logoColor=white)
  ![Android](https://img.shields.io/badge/API-29%2B-3DDC84?style=flat&logo=android&logoColor=white)
  [![License](https://img.shields.io/badge/License-Apache_2.0-blue?style=flat&logo=apache&logoColor=white)](LICENSE)
  <img alt="GitHub Downloads (all assets, all releases)" src="https://img.shields.io/github/downloads/Xnick417x/RecorderX/total">

</div>

---
<h3>RecorderX is an Android application built for high-fidelity, privacy-first screen capture.</h3>

This fork installs side-by-side (`com.zygisk_enc.RecorderX.xnick`) alongside official [`snap24/RecorderX`](https://github.com/snap24/RecorderX) releases.

## Core Features (Upstream v3.2.2 + Xnick417x Fork Enhancements)

- **Two UI Flavors (AMOLED & Frost):** Offered as **AMOLED** (true pitch-black `#000000` UI, flat cards/dialogs/overlays, 12 swipeable accent colors) and **Frost** (frosted Liquid-Glass surfaces with Android 12+ cross-window blur and Light / Dark / AMOLED Mono switching), built from a single codebase.
- **Capture Modes — Full, Single-App & Custom Area (Zero EGL):** Standard `FULL` screen and Android 14+ `APP` single-app isolation (natively excluding overlays from video) run directly on `VirtualDisplay`, while `AREA` mode uses a zero-EGL `HardwareBuffer` crop pipeline with a 4-corner resizable selector and an external live `MOVE AREA` drag handle (tap to lock/unlock).
- **Shizuku Integration (Connect / Disconnect):** Optional privileged Shizuku user service with live status and one-tap **CONNECT / DISCONNECT**, automatically granting `PROJECT_MEDIA` and `WRITE_SECURE_SETTINGS` when connected and cleanly unbinding when disconnected.
- **Show Touches While Recording:** Automatically enables Android's touch indicator on recording start (via Shizuku or `WRITE_SECURE_SETTINGS`) and restores your previous setting on stop without overriding manual Developer Options.
- **Facecam Style Customization:** 5 overlay shapes (`Circle`, `Rounded`, `Square`, `3:4` Portrait, `4:3` Landscape), free size (`80–240dp`), opacity (`30–100%`), border toggle, front/back lens toggle, and position lock, configured in a flavor-matched settings dialog with live preview updates.
- **Bubble While Recording (`VISIBLE` / `HIDE` / `GHOST`):** Keep the compact `40dp` standby/recording bubble visible, `HIDE` it automatically before frame 0 (restoring standby on stop), or use `GHOST` mode (0% opacity so it's invisible in the video while remaining tappable at the screen edge).
- **Realtime FPS / CPU / GPU Overlay HUD:** Draggable, flavor-matched performance HUD showing live encoded FPS, CPU %, and GPU % while recording.
- **Clean Frame-0 Capture Start:** Waits for the notification/Quick Settings shade and capture consent dialog to finish collapsing before capturing frame 0 so audio and video start cleanly together.
- **Flexible Resolution & Live Auto Orientation:** Supports Native screen capture alongside `4K (UHD)`, `2K (QHD)`, `1080p`, `720p`, and `480p` with cross-device aspect-ratio preservation, live `DisplayManager` rotation detection (immune to custom-locale staleness), and `Auto` / `Portrait` / `Landscape` locking.
- **High Refresh Rate & Dynamic FPS:** Captures at `24`, `30`, `60`, `90`, or `120 FPS`, plus `DYN` mode targeting your display's maximum supported refresh rate (up to `240 Hz`).
- **4 Codecs & Dynamic Bitrate:** Encodes in `H.264 (AVC)`, `H.265 (HEVC)`, `AV1` (hardware-first with automatic Software AV1 fallback), or dedicated `AV1 (SOFTWARE)` (capped at `1080p @ 60fps`), with `4–32 Mbps` manual steps plus `DYN` bitrate (auto-scaled up to `48 Mbps`) and `VBR`/`CBR` rate control.
- **Audio Capture & Tight A/V Sync:** Records Silence (`OFF`), Microphone (`MIC`), System internal loopback (`SYS`), or mixed (`SYS+MIC`) with deferred audio track start, audio-video sync drift correction, and self-healing audio recovery.
- **PiP-Safe Capture Start:** Launches the capture/camera consent trampoline with `FLAG_ACTIVITY_NO_USER_ACTION` and `screenOrientation="behind"`, keeping YouTube and other Picture-in-Picture apps fullscreen when starting recordings.
- **Enhanced Standby Floating Bubble:** Compact `40dp` bubble backed by a silent, lock-screen-hidden idle channel (`IMPORTANCE_MIN`, `VISIBILITY_SECRET`), combined Record/Stop toggle, draggable expanded menu, dynamic gap-closing layout, long-edge auto-rotate toggle, optional **Settings (gear)** button, bottom-center drag-to-dismiss **X**, always-available Screenshot button (Android 14+), and Facecam quick popup.
- **Interactive Screen Brush Tool:** Annotate live on screen during capture with undo/clear, auto-docking **Move** and **Cursor** modes (keeping underlying apps scrollable), and automatic rotation re-seating.
- **Native Notification Controls & Swipe-to-Stop:** Standard Android notification action buttons (`Pause`/`Resume`, `Stop`, `Hide`/`Show`) via `NotificationActionReceiver`, plus Android 14+ swipe-away-to-stop (`deleteIntent`) so dismissing the recording notification cleanly finalizes the recording and releases `MediaProjection`.
- **Custom Save Location & Naming Templates:** Defaults to `/Movies/RecorderX` with an in-app Storage Access Framework (SAF) folder picker displayed live in the header, plus customizable filename templates (`RecorderX_{timestamp}` default).
- **80-Language Localization & Complete Privacy:** Full in-app searchable 80-language picker with zero `INTERNET` permission, zero telemetry, and zero ads.

## Advanced Capabilities

- **Live-Reboot Watchdog:** Self-healing encoder loop catches unexpected MediaCodec/surface failures and restarts encoding seamlessly.
- **Cross-Device Compatibility & SoC Fallback:** Automatically probes device encoder capabilities and alignment constraints, gracefully downgrading codec mode/tier without crashing.
- **Display Keep-Awake & RAM Cleanup:** Prevents unexpected screen dimming during capture while cleanly releasing resources after recording.

<details>
<summary><h3><b>Interface Gallery</b></h3></summary>
<br>
<div align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.jpeg" width="200" />&nbsp;&nbsp;&nbsp;&nbsp;
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.jpeg" width="200" />&nbsp;&nbsp;&nbsp;&nbsp;
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.jpeg" width="200" />
  <br><br>
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.jpeg" width="200" />&nbsp;&nbsp;&nbsp;&nbsp;
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5.jpeg" width="200" />
</div>
</details>

## Technical Configuration

- **Video Bitrate:** Manual steps `4, 8, 12, 18, 24, 32 Mbps` plus `DYN` (up to `48 Mbps` auto-scaled), with `VBR` and `CBR` support.
- **Frame Rate:** `24, 30, 60, 90, 120 FPS` plus `DYN` (up to display max Hz, capped at `240 Hz`).
- **Audio Fidelity:** Three AAC encoding tiers (`LOW`: `32 kHz / 64 kbps`, `MID`: `44.1 kHz / 128 kbps`, `MAX`: `48 kHz / 320 kbps`).
- **Storage Path:** Video recordings default to `/Movies/RecorderX` and support any custom folder via Android SAF; screenshots save to `Pictures/RecorderX`.
- **Package ID:** `com.zygisk_enc.RecorderX.xnick` (release) / `com.zygisk_enc.RecorderX.xnick.debug` (debug) — installs side-by-side with upstream `com.zygisk_enc.RecorderX`.
- **Naming Conventions:** Customizable filename templates using date/timestamp variables (defaults to `RecorderX_{timestamp}`).

## Build Requirements

1. Clone: `git clone https://github.com/Xnick417x/RecorderX.git`
2. Environment: Android Studio Koala+, JDK 21.
3. SDK: `minSdk 29` (Android 10), `compileSdk` & `targetSdk 34` (Android 14).
4. Execution: Run `./gradlew assembleDebug` (or `./gradlew assembleRelease` with signing env vars; `dependenciesInfo` disabled for clean, reproducible APKs).

## Upstream & Credits

Built on upstream [**snap24/RecorderX**](https://github.com/snap24/RecorderX), originally created and maintained by **Chinmai H B (snap24)**.

## Available On

<a href="https://github.com/Xnick417x/RecorderX/releases"><img src=".github/assets/badge_github.png" height="60" alt="Get it on GitHub" /></a>

## License
<a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache_2.0-blue.svg?style=for-the-badge&logo=apache" height="40" alt="Apache 2.0"></a>

This project is licensed under the Apache License 2.0. See [LICENSE](LICENSE) for details.

---
<div align="center">
  Fork maintained by Xnick417x · Upstream by Chinmai H B (snap24)
</div>
