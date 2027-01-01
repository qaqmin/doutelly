<p align="center">
  <img src="docs/banner.png" alt="DouTelly Banner" width="760" />
</p>

<h1 align="center">DouTelly（抖視）</h1>

<p align="center">
  <b>Android TV・テレビボックス・タブレット向けネイティブ Douyin クライアント</b><br/>
  Media3 ハードウェア監視 · 低メモリ遅延エンジン · 家族マルチアカウント切替 · 60fps 弾幕＆返信展開 · スマホリモコン 2.0
</p>

<p align="center">
  <a href="README.md">简体中文</a> · <a href="README_EN.md">English</a> · <b>日本語</b> · <a href="README_KO.md">한국어</a>
</p>

## 主な機能（v1.6.0）

- **Media3 原生デコード＆スマート監視**：ネットワークエラーとデコーダ異常を厳密に分離。Allwinner H618/CedarC 等のコマ落ち・異常時は該当動画のみ自動でソフトデコードへフォールバックし、次の動画でハードウェアデコードへ自動復帰します。
- **低メモリ省電力設計**：検索用・ライブ用の WebView をオンデマンド生成・終了時即座に破棄し、1〜2GB RAM の TV ボックスでも軽快に動作します。
- **家族マルチアカウント（「誰が見ていますか？」）**：複数アカウントの Cookie を安全にローカル保存し、ワンクリックで各メンバーのおすすめフィード・履歴へ切替可能。
- **Apple tvOS 風ガラス UI＆タブレットジェスチャー**：磨りガラス風 HUD、60fps Canvas 弾幕、コメントの二次返信展開、タッチ操作（上下スワイプ、左右端で輝度/音量、長押し 2 倍速）に対応。
- **LAN スマホコンパニオン 2.0（`:8990`）**：仮想リモコン、共有リンクの即時キャスト、リモート検索、アカウント切替、アプリ内 OTA アップデート対応。

## 公式リポジトリ

完全無料オープンソース：**[https://github.com/qaqmin/doutelly](https://github.com/qaqmin/doutelly)**
