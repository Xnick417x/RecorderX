<div align="center">
  <h1>RecorderX (Xnick417x Fork)</h1>
  <p>A resilient, open-source Android screen recorder built on upstream <a href="https://github.com/snap24/RecorderX">snap24/RecorderX</a>, featuring screen-shaped capture, persistent floating controls, hardware-first encoding, and zero telemetry.</p>
  <img src=".github/assets/iconz.png" width="256" height="256" />
  <br>

  [![Latest Version](https://img.shields.io/badge/Version-v3.1.1-06B6D4?style=flat&logo=github&logoColor=white)](https://github.com/Xnick417x/RecorderX/releases)
  ![Java](https://img.shields.io/badge/Java-21-ED8B00?style=flat&logo=openjdk&logoColor=white)
  ![Android](https://img.shields.io/badge/API-29%2B-3DDC84?style=flat&logo=android&logoColor=white)
  [![License](https://img.shields.io/badge/License-Apache_2.0-blue?style=flat&logo=apache&logoColor=white)](LICENSE)
  <img alt="GitHub Downloads (all assets, all releases)" src="https://img.shields.io/github/downloads/Xnick417x/RecorderX/total">

</div>

---
<h3>RecorderX is an application designed for high-fidelity, zero-telemetry Android screen capture.</h3>

This fork installs side-by-side (`com.zygisk_enc.RecorderX.xnick`) alongside official [`snap24/RecorderX`](https://github.com/snap24/RecorderX) releases.

## Fork Highlights (Built on Upstream v3.1.1)

- **Screen-Shaped Presets & Fallbacks:** 4K, 2K, 1080p, 720p, and 480p derive the long edge from your display's real aspect ratio (no baked-in black side bars in portrait or landscape), and fallback rungs keep the same screen shape.
- **Pixel-Exact Encoder Alignment & Reactive Fit:** Queries the hardware encoder's real width/height alignment (e.g. `2×2` instead of forcing multiples of 16, eliminating Native rescaling scanlines), retries the requested size without High Profile / `>60fps` before downsizing, and proportionally fits reactively only if `configure()` rejects the requested size.
- **Hardware-First Selection & Dedicated `AV1 (SOFTWARE)` Option:** Walks `MediaCodecList` to prefer hardware encoders (`AV1` stays hardware-only with clean H.264 fallback), and exposes `AV1 (SOFTWARE)` as a separate 4th option capped at 1080p short edge & 60 FPS with an explainer dialog.
- **40 Mbps Bitrate Ceiling:** Restores the `2M / 4M / 8M / 12M / 20M / 40M` bitrate slider and 40 Mbps encoder cap.
- **Persistent Floating Bubble & Menu:** Keeps floating controls alive between recordings via a `specialUse` foreground service with a silent, lock-screen-hidden notification channel (`IMPORTANCE_MIN`, `VISIBILITY_SECRET`); includes a combined Record/Stop toggle, draggable expanded menu, dynamic gap-closing strip, long-edge auto-rotate toggle, bottom-center drag-to-dismiss target, optional Settings gear toggle, always-available idle Screenshot button (Android 14+), and Facecam integration.
- **Brush & UI Polish:** Brush toolbar re-seats automatically on screen rotation (docked & undocked), thinner `20dp` slider tracks show all 6 ticks cleanly, shorter `LENGTH_SHORT` toasts, clean red-dot launcher icon, and Cyan default accent color.

## Versions

- **v3.1.1 (Latest — Xnick417x Fork)**: Rebuilt cleanly on upstream `v3.1.1` (Facecam floating camera overlay, Quick Record & Control Center home screen widgets, 80 languages, compact grid brush + move tool, WakeLock) with all fork enhancements above and without the experimental EGL pass.
- **v3.1.0 (Upstream)**: 80 Global Languages System with searchable selector, display keep-awake engine, and native MediaCodec stability fixes.
- **v3.0.1 (Upstream)**: Android 14/15/16 & OnePlus recording fixes ([#8](https://github.com/snap24/RecorderX/pull/8)), movable brush tools, and notification actions.
- **v3.0.0 (Upstream)**: Title Bar Swipe Gesture Theme Customizer, Floating overlay controls, real-time screen brush tools, compact MediaStyle notification buttons, and Java 21 transition.

## Core Features

- High Resolution Capture: Native, 4K, 2K, 1080p, 720p, and 480p matched to your screen's aspect ratio.
- Enhanced Framerates: Support for 24, 30, 60, 90, and 120 FPS recording modes.
- Advanced Codecs: H.264 (AVC), H.265 (HEVC), hardware AV1, and dedicated `AV1 (SOFTWARE)` (capped 1080p/60fps).
- Audio Management: Capture Microphone, System internal audio, or both (Sys + Mic) simultaneously.
- Facecam & Widgets: Resizable circle/rounded-rect Facecam overlay (front/back, lockable) plus 1×1 Quick Record and 1×2 Control Center home screen widgets.
- Complete Privacy: Operates entirely offline with no internet permissions or telemetry.
- Persistent Floating Controls: Start, pause, resume, stop, screenshot, Facecam, and brush tools accessible over any app, between recordings.
- Screen Brush & Drawing Tool: Compact grid drawing toolbar with move tool and rotation-aware positioning.
- 80 Languages & Theme Customizer: Searchable 80-language picker and swipe-to-recolor title bar cycling 12 AMOLED neon accents.

## Advanced Capabilities

- Live-Reboot Watchdog: Self-healing encoder recovery loop that catches hardware overload and steps down safely.
- Custom ROM & GSI Compatibility: Works reliably on custom ROMs and modified Android environments.
- Graceful Degradation: Hardware-first codec selection with automatic profile/FPS retry, reactive proportional fitting, and aspect-matched fallback rungs.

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

- Video Bitrate: Configurable up to 40 Mbps (`2M, 4M, 8M, 12M, 20M, 40M`, CBR/VBR support, with resolution-scaled bitrate floor).
- Audio Fidelity: Adjustable quality tiers from 64kbps to 320kbps.
- Storage Path: All recordings are stored locally in `/Movies/RecorderX`.
- Package ID: `com.zygisk_enc.RecorderX.xnick` (installs side-by-side with upstream `com.zygisk_enc.RecorderX`).
- Naming Conventions: Custom filename templates using `{timestamp}` placeholders.

## Build Requirements

1. Clone: `git clone https://github.com/Xnick417x/RecorderX.git`
2. Environment: Android Studio Koala+, JDK 21.
3. Target: Minimum SDK 29 (Android 10), Target SDK 34 (Android 14).
4. Execution: Run `./gradlew assembleDebug` (or `./gradlew assembleRelease` with signing env vars).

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
