<p align="center">
  <img src="docs/banner.png" alt="抖视 DouTelly Banner" width="760" />
</p>

<h1 align="center">抖视 · DouTelly</h1>

<p align="center">
  <b>专为 Android TV / 电视盒子 / 安卓平板打造的原生大屏抖音客户端</b><br/>
  Media3 硬解看门狗 · 懒加载低内存架构 · 客厅多账号「谁在观看？」 · 60fps 弹幕与楼中楼评论 · 蓝光直播 · 手机伴侣 2.0
</p>

<p align="center">
  <b>简体中文</b> · <a href="README_EN.md">English</a> · <a href="README_JA.md">日本語</a> · <a href="README_KO.md">한국어</a>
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
  <a href="CHANGELOG.md">
    <img alt="Changelog" src="https://img.shields.io/badge/Changelog-v1.6.0-00f2ea">
  </a>
</p>

> ⚠️ **完全免费开源声明**：本应用唯一官方开源地址为 **[https://github.com/qaqmin/doutelly](https://github.com/qaqmin/doutelly)**，免费提供给所有个人用户。请勿从闲鱼、淘宝、拼多多或付费群购买倒卖包！

---

## 核心特性（v1.6.0 旗舰架构）

- **Media3 原生硬解 + 全志 CedarC 看门狗护航**
  - 直连抖音视频流与直播流，支持 `720P 极速` / `1080P 高清` 一键切换，支持 `0.75x ~ 2.0x` 倍速播放与长按 2x 临时加速。
  - **智能解码看门狗**：严格区分 HTTP 403/网络超时与真正的硬解码器异常，绝不因单条线路波动将整场会话锁死在软解；遇到硬解报错或掉帧风暴时仅对当前条目自动切软解防绿屏，切下一条视频自动恢复硬解。
  - **懒加载低内存架构（适配 1–2GB 老电视/全志 H618 盒子）**：搜索与直播 WebView 按需动态创建、离开即刻 `destroy()` 释放内存；自动识别低内存设备（支持手动开关），自动压降磁盘缓存与后台预拉开销。
- **客厅多账号「谁在观看？」**
  - 支持在客厅电视保存多位家庭成员的抖音登录态，一键在 **家庭成员账号 / 访客通用推荐流** 之间无缝切换，每人独享自己的推荐算法、关注、喜欢、收藏与观看历史，新增成员不覆盖旧账号。
- **Apple tvOS 黑曜石毛玻璃沉浸大屏**
  - 磨砂玻璃状态胶囊 + 渐变电影暗角 + 焦点弹簧微缩放动效 + 4 秒自动淡出 HUD，全屏观影零遮挡。
  - **横竖屏内容过滤**：一键切换 `全部视频` / `仅横屏长视频` / `仅竖屏短视频`，竖屏自动铺设降采样模糊封面氛围背景。
- **60fps 滚动弹幕 & 楼中楼精选评论**
  - 原生 `Canvas` 防重叠多轨道弹幕，支持上半屏防遮字幕 / 全屏滚动切换，同时支持短视频弹幕与直播间实时弹幕。
  - 评论抽屉展示 IP 属地、点赞数、作者赞过标签，按确认键或点击即可**原地展开楼中楼二级回复**。
- **抖音蓝光原画直播 & 热切线路**
  - 聚合热门直播（按真实在线人数排序）与关注开播；优先 `ORIGIN` / `FULL_HD1` HTTP-FLV 原画蓝光，支持一键热切多清晰度/FLV/HLS 线路。
- **`:8990` 手机伴侣 2.0（零电脑全能遥控）**
  - 同一局域网手机扫码打开网页即可：**查看大屏正在播放状态、全能虚拟遥控器（上下集/播停/±10s/音量/静音/倍速/评论/弹幕/画质/切线）、远程搜片、抖音分享链接零风控秒投屏、切换客厅成员、短信验证码或 Cookie 一键登录**。
- **国内镜像加速一键 OTA 更新**
  - 内置 GitHub Release 版本检测，自动轮询多个国内加速镜像节点（`gh-proxy` / `ghfast`）并回退直连，应用内直接下载进度可视化并拉起系统安装器。
- **安卓平板 & 触控屏原生手势**
  - 解除横竖屏锁死，支持自由旋转与分屏；支持触屏上下滑切视频、左边缘调亮度、右边缘调音量、左右滑拖进度、双击暂停、长按 2x 倍速。

---

## 遥控器 & 触控操作说明

| 操作方式 | TV 遥控器按键 | 安卓平板 / 触控手势 |
| :--- | :--- | :--- |
| 切换上/下一条视频或直播 | `↑` / `↓` | 屏幕中央上下滑动 |
| 暂停 / 播放 / 呼出工具栏 | `OK` / 确认键 | 单击呼出工具栏 · 双击暂停/播放 |
| 快退 / 快进 | `←` / `→`（`±10s`） | 横向拖动调节进度 |
| 2.0x 临时倍速 | 工具栏 / 菜单切倍速 | 长按屏幕任意处 2x，松手恢复 |
| 音量 / 亮度调节 | 电视音量键 / 手机伴侣 | 屏幕左侧上下滑调亮度 · 右侧调音量 |
| 频道 / 多账号 / 设置抽屉 | `菜单键`（右键关闭） | 点击左上角频道胶囊打开 |
| 退出应用 | 主界面双击 `返回键` | 系统返回手势 |

---

## 构建与签名发版

项目基于 Gradle 8.14 + Kotlin 2.1 + AGP 8.13 构建：

```bash
./gradlew testDebugUnitTest assembleDebug
./gradlew assembleRelease
```

- 本地签名配置读取 `signing/keystore.properties`（已加入 `.gitignore`）。
- 仓库已配置 GitHub Actions CI（[android-ci.yml](.github/workflows/android-ci.yml)）与自动签名发版流水线（[release.yml](.github/workflows/release.yml)）。

---

## `*Telly` 客厅大屏全家桶

| 项目 | 平台 | 简介 |
| :--- | :--- | :--- |
| **[BTelly（B视机）](https://github.com/qaqmin/btelly)** | Android TV / 车机 | 第三方 Bilibili 大屏客户端 · 双内核 · 弹幕评论 · 空降助手 |
| **[LiveTelly（视界频道）](https://github.com/qaqmin/livetelly)** | Android TV | 轻量级电视直播 + 视界影院点播 + 手机 `:8989` 遥控 |
| **DouTelly（抖视）** *（当前仓库）* | Android TV / 平板 | 原生大屏抖音客户端 · Media3 看门狗 · 多账号 · 60fps 弹幕 · 蓝光直播 |
| **[GuoTelly（果视）](https://github.com/qaqmin/guotelly)** | Android TV / 手机 / 平板 | 纯 Kotlin 零 JNI 红果短剧全端客户端 · 云同步 · `:8991` 遥控 |

---

## 许可与声明

本项目仅供个人学习与 Android TV 播放技术研究使用，所有视频及直播内容版权归原平台及创作者所有。
