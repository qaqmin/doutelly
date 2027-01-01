# Changelog

All notable changes to **DouTelly (抖视)** are documented in this file.

## [v1.6.0] - 2027-01-02

### P0 · Engine & Stability Hardening
- **Lazy WebView Lifecycle**: `searchWebView` and `liveWebView` are now created strictly on demand and destroyed immediately after leaving Search/Live mode, cutting resident WebViews from 3 down to 1 during normal short-video playback.
- **Low-RAM TV Box Mode**: Auto-detects 1–2 GB RAM devices (with manual toggle in drawer), trims WebView cache on `onTrimMemory`, lowers Media3 disk cache to 24 MB, and disables heavy background prefetch.
- **Smart Decoder Watchdog (`DecoderWatchdog.kt`)**: Distinguishes HTTP/network failures from real hardware codec errors so 403/timeouts never trap the session in software decode. Added `AnalyticsListener` dropped-frame & codec-error auto-fallback (with Allwinner H618/CedarC tuning) that recovers per video and restores HW decode on the next video.
- **Fixed Release ProGuard Bug**: Added `LiveJsBridge` & `@JavascriptInterface` keep rules so Release APKs preserve live rooms and live danmaku.
- **Fixed Auto-Next Persistence Bug**: Removed duplicate click listener in `MainActivity` that overwrote SharedPreferences persistence.
- **Unit Test Suite**: Added JUnit test coverage for `DouyinJsonParser`, `DecoderWatchdog`, `AccountProfileCodec`, `OtaVersionHelper`, and `LanCompanionProtocol`.
- **Domestic-Mirror One-Click OTA**: Added `OtaUpdater` with semantic version comparison, multi-mirror acceleration (`gh-proxy`, `ghfast`), live download progress, and `FileProvider` APK installer.

### P1 · Living-Room Experience & Companion 2.0
- **Multi-Account "谁在观看？" Family Switcher**: Save multiple Douyin accounts locally and switch personalized recommendation feeds or Guest mode in one click (from TV drawer, quick bar, or Phone Companion).
- **Apple tvOS Obsidian Glass UI**: Upgraded status capsules, left/right drawers, bottom gradient scrim, focus spring scaling, and smooth fade animations.
- **Comments Level-2 Replies & Live Line Hot-Switch**: Comments now show IP region, author-liked badges, and inline expandable replies; live rooms support real-time danmaku bridging and one-click FLV/HLS quality line hot-switching.
- **Playback Speed (`0.75x–2.0x`)**: Added speed cycling in quick bar/drawer and phone remote.
- **`:8990` Phone Companion 2.0**: Redesigned dark mobile web UI with live now-playing card, full virtual remote pad (volume/mute/seek/speed/comments/danmaku/quality/live line), dedicated search box, share-link casting, family profile pills, and SMS/Cookie login.

### P2 · Open-Source Branding, Tablet Support & Release Automation
- **Android Tablet & Touch Gestures**: Unlocked orientation & multi-window resizing; added `TouchGestureController` (vertical swipe next/prev, left brightness / right volume edge drag, horizontal seek, double-tap pause, long-press 2.0x hold).
- **Open-Source & Anti-Resale Card**: Added dedicated About dialog with scannable `github.com/qaqmin/doutelly` QR code, device diagnostics, and one-click OTA check.
- **4-Language Docs & Signed Release CI**: Added `README.md`, `README_EN.md`, `README_JA.md`, `README_KO.md`, `CHANGELOG.md`, and `.github/workflows/release.yml`.
