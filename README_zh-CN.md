<p align="center">
  <img src="docs/assets/diceframe-logo.svg" width="88" height="88" alt="DiceFrame Logo">
</p>
<h1 align="center">DiceFrame for Android</h1>
<p align="center"><a href="README.md">English</a> | 简体中文</p>
<p align="center">
  <a href="https://github.com/diceframe/diceframe-android/releases"><img src="https://img.shields.io/github/v/release/diceframe/diceframe-android?style=flat-square&logo=android&label=Release" alt="GitHub Release"></a>
  <a href="https://github.com/diceframe/diceframe-android/stargazers"><img src="https://img.shields.io/github/stars/diceframe/diceframe-android?style=flat-square&logo=github&label=Stars" alt="GitHub Stars"></a>
  <a href="https://github.com/diceframe/diceframe"><img src="https://img.shields.io/badge/Core-diceframe%2Fdiceframe-d8ad52?style=flat-square" alt="DiceFrame Core"></a>
</p>

[DiceFrame](https://github.com/diceframe/diceframe) 官方 Android 客户端——在手机上完整体验 AI 驱动的桌面角色扮演（TRPG）冒险，并支持随时切换连接电脑或自建远程服务器。

## 核心特性

- **完整单机体验**：将 DiceFrame 完整功能（AI 跑团、规则库、角色卡、世界书、长期记忆、语音与场景画廊）打包为单个安装包，无需额外搭建服务器，装上即可游玩。
- **跨设备进度接力（PC ↔ 手机）**：
  - **局域网 / 直连同步**：通过配对码或访问密码直连电脑端，一键拉取或推回对局进度（含完整聊天记录、媒体资源与长期记忆）；
  - **WebDAV 云端加密中转**：支持坚果云、Alist、Nextcloud 等 WebDAV 服务，可选本机 AES-256-GCM 端到端加密，出门用手机继续玩、回家用电脑接着推；
  - **分叉保护**：两端同时推进时自动拦截覆盖，并在每次覆盖前自动保留本地快照备份。
- **应用内原地覆盖升级**：支持在 App 内直接检测新版本、校验安装包并原地覆盖升级，全部存档、记忆与配置完整保留。
- **沉浸式移动适配**：状态栏与手势导航栏随深浅模式及多套主题皮肤自动沉浸变色，提供可拖拽防烧屏半透明控制中心按钮。
- **远程主机模式**：可随时切换为轻客户端，直接连接你部署在电脑或云服务器上的 DiceFrame 实例。

## 下载与安装

1. 前往本仓库 [Releases 页面](https://github.com/diceframe/diceframe-android/releases/latest) 下载最新正式版 `.apk` 安装包。
2. 系统要求：**Android 8.0 及以上**（`arm64-v8a` 64 位设备）。
3. **升级说明**：已安装官方正式版的用户，直接覆盖安装或在应用内点击 **「设置 → 检查更新」**（或右侧悬浮控制中心 → **「检查 App 更新」**）即可自动原地升级，无需卸载，本地数据完整保留。

## 电脑与手机进度同步

1. 点击屏幕右侧悬浮齿轮图标打开 **控制中心** → **跨端接力同步**。
2. 选择以下任一方式：
   - **局域网 / 直连电脑**：在电脑端 DiceFrame 打开「设备配对」获取配对码（或使用主访问密码），输入电脑地址配对后即可对比并拉取 / 推送对局。
   - **WebDAV 云端中转**：在电脑和手机填入相同的 WebDAV 地址、账号密码与端到端加密口令，即可随时跨网络接力存档。

## 版本同步与反馈

- 本仓库与主项目 [diceframe/diceframe](https://github.com/diceframe/diceframe) 自动保持版本同步：每当 DiceFrame 发布新正式版本，Android 安装包将自动构建并发布到本仓库 [Releases](https://github.com/diceframe/diceframe-android/releases)。
- 遇到使用问题、崩溃日志或功能建议，欢迎在 [Issues](https://github.com/diceframe/diceframe-android/issues) 提交反馈（可在控制中心一键复制运行日志附在 Issue 中）。
- 核心引擎、规则与前端界面贡献请前往主仓库：[diceframe/diceframe](https://github.com/diceframe/diceframe)。
