# Privacy Policy — Screen RecorderX

**Effective Date:** December 19, 2026  
**Developer:** Xnick417x  
**Package ID:** `com.zygisk_enc.RecorderX.xnick`  
**Source Code:** https://github.com/Xnick417x/RecorderX

## Summary
**Screen RecorderX does not collect, store, transmit, or share any personal data.**

The application does **not** request Android's `INTERNET` permission, contains **no advertisements**, **no analytics**, **no crash-reporting SDKs**, and **no third-party tracking libraries**. All screen recordings, screenshots, audio, camera previews, and settings remain strictly on your device under your sole control.

## Permissions Used & Why
Screen RecorderX requests only the local Android permissions required for user-initiated screen recording features:

- **Screen Capture (`MediaProjection` & `FOREGROUND_SERVICE_MEDIA_PROJECTION`):** Used only when you explicitly start a recording to capture your screen, single app, or selected area and save the resulting MP4 file locally on your device.
- **Microphone (`RECORD_AUDIO` & `FOREGROUND_SERVICE_MICROPHONE`):** Optional. Used only when you select Microphone (`MIC`), System Audio (`SYS`), or Mixed (`SYS+MIC`) recording modes. Audio is encoded locally into your saved video file and never leaves your device.
- **Camera (`CAMERA` & `FOREGROUND_SERVICE_CAMERA`):** Optional. Used solely to display the live Facecam overlay on your screen when you explicitly enable Facecam. Camera frames are never uploaded or stored separately.
- **Display Over Other Apps (`SYSTEM_ALERT_WINDOW`):** Optional. Used to display the floating control bubble, Facecam preview, on-screen Brush tool, custom capture area frame, and realtime FPS/CPU/GPU overlay.
- **Notifications (`POST_NOTIFICATIONS`):** Used to show the active recording notification (Pause/Resume/Stop/Hide controls), standby bubble status, and locally saved recording notifications.
- **Foreground Services (`FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, `WAKE_LOCK`):** Used to keep active screen recordings running reliably without interruption and to keep the optional standby floating bubble available between recordings.
- **Storage (`MediaStore` / Storage Access Framework):** Used exclusively to save your recorded MP4 videos (default `/Movies/RecorderX` or your chosen folder) and screenshots (`Pictures/RecorderX`), and to list or delete your recordings in the in-app Recent Recordings browser.
- **Accessibility Service (`BIND_ACCESSIBILITY_SERVICE`):** Optional, disabled by default. Used only if explicitly enabled by you to trigger native system screenshots during recording sessions without interrupting video capture. Screen RecorderX does not read, collect, log, or transmit screen content or user input through the Accessibility API.
- **Optional Shizuku / `WRITE_SECURE_SETTINGS`:** Optional, disabled by default. Used only if explicitly connected by you to enable Android's built-in "Show touches" indicator while recording (and restore it on stop) or streamline `PROJECT_MEDIA` consent.

## Data Sharing, Retention & Deletion
- **Data Sharing:** None. Screen RecorderX has no network access and cannot send data to the developer or any third party.
- **Data Retention & Deletion:** All recordings and screenshots are stored locally in your device storage. You can delete them anytime from the in-app Recent Recordings (`LAST`) browser, from the saved notification, or with any file manager/gallery app. App preferences are stored locally and deleted automatically if you uninstall the app or clear app data.

## Children's Privacy
Screen RecorderX does not collect personal information from anyone, including children under the age of 13.

## Open Source Verification
Screen RecorderX is open source under the Apache License 2.0. Anyone can inspect the complete source code at https://github.com/Xnick417x/RecorderX.

## Contact
If you have questions about this Privacy Policy, please open an issue on GitHub:  
https://github.com/Xnick417x/RecorderX/issues
