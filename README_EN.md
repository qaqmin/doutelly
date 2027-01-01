<p align="center">
  <img src="docs/banner.png" alt="DouTelly Banner" width="760" />
</p>

<h1 align="center">DouTelly (抖视)</h1>

<p align="center">
  <b>Native Android TV & Tablet Client for Douyin</b><br/>
  Media3 Hardware Watchdog · Low-RAM Lazy Engine · Multi-Account Family Switcher · 60fps Danmaku & Nested Comments · Phone Companion 2.0
</p>

<p align="center">
  <a href="README.md">简体中文</a> · <b>English</b> · <a href="README_JA.md">日本語</a> · <a href="README_KO.md">한국어</a>
</p>

<p align="center">
  <a href="https://github.com/qaqmin/doutelly/releases/latest">
    <img alt="Latest Release" src="https://img.shields.io/github/v/release/qaqmin/doutelly?style=flat&color=blue">
  </a>
  <a href="https://github.com/qaqmin/doutelly/actions/workflows/android-ci.yml">
    <img alt="Android CI" src="https://img.shields.io/github/actions/workflow/status/qaqmin/doutelly/android-ci.yml?label=Android%20CI">
  </a>
  <img alt="API" src="https://img.shields.io/badge/API-23%2B-brightgreen">
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-2.1-purple">
</p>

> Free & Open-Source at **[https://github.com/qaqmin/doutelly](https://github.com/qaqmin/doutelly)**.

## Highlights (v1.6.0)

- **Media3 ExoPlayer 1.9.3 + Smart Decoder Watchdog**: Separates HTTP/network errors from hardware codec faults so transient 403s never trap your session in software decode. Includes Allwinner H618/CedarC dropped-frame & codec-error per-item auto-fallback, `720P`/`1080P` toggle, and `0.75x–2.0x` playback speed.
- **Low-RAM Lazy WebView Engine**: Search and Live WebViews are created on demand and immediately destroyed when leaving, cutting idle resident WebViews from 3 down to 1 for 1–2 GB RAM TV boxes.
- **Living-Room Multi-Account ("Who's Watching?")**: Save multiple family accounts locally and switch personalized recommendation feeds, likes, collections, and watch history in one click.
- **Apple tvOS Obsidian Glass UI + Tablet Touch Gestures**: Translucent glass status capsules, smooth focus spring scaling, ambient blurred vertical backdrop, 60fps Canvas danmaku, expandable level-2 comment replies, and full tablet gestures (swipe next/prev, brightness/volume edge drag, horizontal seek, hold for 2x).
- **LAN Phone Companion 2.0 (`:8990`)**: Full virtual remote pad, live now-playing status, remote search, one-tap Douyin share-link casting, family profile switching, and SMS/Cookie login.
- **In-App Mirror-Accelerated OTA**: Automatic GitHub Release check with domestic mirror fallback and one-click APK installation.

## `*Telly` Family

- **[BTelly](https://github.com/qaqmin/btelly)** — Android TV / Automotive client for Bilibili
- **[LiveTelly](https://github.com/qaqmin/livetelly)** — Lightweight Android TV IPTV & Cinema VOD
- **DouTelly** *(this repo)* — Native Android TV & Tablet client for Douyin
- **[GuoTelly](https://github.com/qaqmin/guotelly)** — Pure Kotlin Hongguo Short-Drama client for TV, Phone & Tablet

## Disclaimer

For personal learning and Android TV playback research only. All content copyrights belong to their respective creators and platforms.
