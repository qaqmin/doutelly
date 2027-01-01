<p align="center">
  <img src="docs/banner.png" alt="抖视 DouTelly Banner" width="760" />
</p>

<h1 align="center">抖视 · DouTelly</h1>

<p align="center">
  <b>专为 Android TV / 电视盒子打造的原生大屏抖音客户端</b><br/>
  Media3 原生硬解 · B视机风格 60fps 滚动弹幕 · 竖屏氛围模糊背景 · 蓝光原画直播 · 双轨扫码/局域网登录
</p>

<p align="center">
  <a href="https://github.com/qaqmin/doutelly/releases/latest">
    <img alt="Latest Release" src="https://img.shields.io/github/v/release/qaqmin/doutelly?style=flat&color=blue">
  </a>
  <a href="https://github.com/qaqmin/doutelly/actions/workflows/android-ci.yml">
    <img alt="Android CI" src="https://github.com/qaqmin/doutelly/actions/workflows/android-ci.yml/badge.svg">
  </a>
  <img alt="API" src="https://img.shields.io/badge/API-23%2B-brightgreen">
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-2.1-purple">
</p>

---

## 核心特性

- **原生大屏播放器（Media3 ExoPlayer 1.9.3）**
  - 非网页套壳，直连抖音 CDN 原生硬件解码，支持硬解 / 软解一键切换，针对全志 H618 等电视盒子深度调优。
  - `400ms` 极速起播缓冲、`80 MB` 本地 LRU 磁盘缓存、后台自动预拉下一条 `1.5 MB` 视频头，上下键切视频丝滑无等待。
  - 默认 `720P` 极速缓冲模式，支持一键切换 `1080P` 高清；支持 `←/→ ±10s` 交互拖动进度条。
- **沉浸式大屏观感**
  - **信息栏自动淡出**：开播 / 切视频 / 拖动后 4 秒平滑隐藏顶底 HUD，全屏零遮挡；暂停或打开菜单时常驻。
  - **横竖屏内容过滤**：菜单一键在 `全部视频` / `仅横屏长视频` / `仅竖屏短视频` 间切换，不匹配的批次自动续拉。
  - **竖屏氛围模糊背景**：竖屏视频保持完整等比居中不裁切，底层加载降采样模糊封面 + 暗色遮罩填充左右黑边。
- **B视机风格原生 60fps 滚动弹幕**
  - 原生 `Canvas` 防重叠多轨道渲染，支持开关、**上半屏（防遮字幕）**与**全屏滚动**切换，自动同步播放、暂停与快进快退。
- **抖音原画蓝光直播**
  - 内置 **🔴 热门直播**（跨游戏 / 王者荣耀 / 英雄联盟 / 音乐 / 聊天多分区聚合，按真实在线人数降序排列）与 **📡 关注直播**。
  - 默认优先拉取 `ORIGIN` / `FULL_HD1` 原画蓝光 HTTP-FLV 直播流（HLS 容灾兜底），全志硬解流畅高帧率。
- **双轨 TV 登录 & 手机伴侣**
  - 支持原生提取抖音官方登录二维码扫码登录；同时内置局域网 `:8990` 手机伴侣网页，手机扫码即可一键推送 Cookie 或远程搜片。

## 遥控器按键说明

| 按键 | 功能 |
| :--- | :--- |
| `↑` / `↓` | 切换上一条 / 下一条视频或直播间 |
| `←` / `→` | 快退 / 快进 `±10 秒`（短视频模式） |
| `OK` / 确认键 | 暂停 / 播放，并呼出底部快捷工具栏（频道、评论、弹幕、画质） |
| `菜单键` | 打开 / 关闭左侧频道与设置抽屉 |
| `返回键` | 关闭抽屉或工具栏；主界面双击退出 |

## 构建与签名

项目使用 Gradle 8.14 + Kotlin 2.1 + AGP 8.13 构建。发布版签名配置位于本地私有文件 `signing/keystore.properties`（已加入 `.gitignore`，不包含在仓库中）：

```bash
./gradlew assembleRelease
```

## `*Telly` 客厅大屏全家桶

| 项目 | 平台 | 简介 |
| :--- | :--- | :--- |
| **[BTelly（B视机）](https://github.com/qaqmin/btelly)** | Android TV / 车机 | 第三方 Bilibili 大屏客户端 · 双内核 · 弹幕评论 · 空降助手 |
| **[LiveTelly（视界频道）](https://github.com/qaqmin/livetelly)** | Android TV | 轻量级电视直播 + 视界影院点播 + 手机 `:8989` 遥控 |
| **DouTelly（抖视）** *（当前仓库）* | Android TV | 原生大屏抖音客户端 · Media3 硬解 · 60fps 滚动弹幕 · 蓝光直播 |
| **[GuoTelly（果视）](https://github.com/qaqmin/guotelly)** | Android TV & 手机 | 纯 Kotlin 零 JNI 红果短剧双端客户端 · 云同步 · `:8991` 遥控 |

## 许可与声明

本项目仅供个人学习与 Android TV 播放技术研究使用，所有视频及直播内容版权归原平台及创作者所有。
