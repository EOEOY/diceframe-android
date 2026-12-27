# DiceFrame Android (Experimental Full-Stack Port)

实验性探索项目：将完整 **DiceFrame**（Python `aiohttp` 权威后端 + `frontend-v3` 静态前端）直接嵌入到 Android 单机 APK 中运行，并兼容“连接远端 DiceFrame 服务器”模式，彻底消除“独立原生安卓客户端反复对齐主仓”的维护成本。

> 当前挂在 `EOEOY` 名下验证，**零侵入 `diceframe` 主仓**。

## 架构概览

```text
Android App (Kotlin 薄壳，不含任何游戏业务)
├─ MainActivity        WebView 承载 static-v3 + Android 15 安全区/键盘避让 + 可拖拽 DF 浮标 + 远端切换
├─ DiceFrameService    Foreground Service 前台保活 + SHA-256 增量解压 + 启动/停止嵌入式 Python 后端
└─ Chaquopy 17+ (Python 3.13 / arm64-v8a)
    └─ android_server.py  复用主仓 src/webui/* 在后台线程跑 aiohttp (127.0.0.1:随机端口) + os.link SELinux 兼容
```

## 固定签名证书（保证每次版本平滑覆盖升级、不丢存档）

Android 要求同一包名覆盖升级时**必须使用同一把签名证书**，且 `versionCode` 递增。
若不配置固定密钥，CI 会退回到每次临时生成的 debug 签名，升级时必须先卸载导致本地存档丢失。

配置一次即可永久平滑覆盖升级：
1. 在仓库外生成 30 年有效期的 PKCS#12 签名证书（无需安装 JDK）：
   ```bash
   python scripts/generate_signing_keystore.py
   ```
   请把生成的 `~/.diceframe-android-signing/` 目录妥善备份到密码管理器或加密云盘，**严禁提交到 Git**。
2. 将以下 4 个 Secrets 写入 GitHub 仓库（Settings → Secrets and variables → Actions）：
   - `ANDROID_KEYSTORE_BASE64`（`.p12.base64.txt` 全文）
   - `ANDROID_KEYSTORE_PASSWORD`
   - `ANDROID_KEY_ALIAS`（默认 `diceframe`）
   - `ANDROID_KEY_PASSWORD`（同上）
3. 配置完成后，CI 自动切换为固定签名 `assembleRelease`（包名固定 `io.github.eoeoy.diceframe`），后续每次构建的新 APK 均可直接覆盖安装、100% 保留手机里的存档与 API 配置。

## 同步 `diceframe/diceframe@main` 流程

本仓库**绝不保存** `diceframe` 主仓源码副本，所有主仓内容在构建期单向拉取：

1. **平时随时手动同步**：
   打开 GitHub → Actions → `Build DiceFrame Android APK` → `Run workflow`：
   - `diceframe_ref` 默认拉取 `diceframe/diceframe@main` 最新提交（也可以填任意 tag 如 `v5.0.8` 或分支名）；
   - 勾选 `publish_release` 可直接发成 GitHub Pre-Release 供手机直接下载；
   - APK 版本名自动读取主仓 `src/version.py`（如 `5.0.7-android.<run>`）。
2. **主仓发版自动联动（未来转正可选）**：
   本 workflow 已监听 `repository_dispatch: [diceframe-core-updated]`，未来在 `diceframe/diceframe` 的 release workflow 末尾加一次 GitHub API dispatch 调用，即可实现“主仓发版 → Android 端 2 分半自动同步发 APK”。
3. **本地开发同步 & 隔离沙箱自测（无需 Android SDK）**：
   ```bash
   python scripts/test_embedded_local.py --source ../diceframe
   ```

## 移动端能力边界

- **完整保留**：内置规则（D&D 2024 / CoC / Freeform 等）、世界书、长期记忆（词法检索 + 远端 Embedding）、存档迁移、AI GM / AI 托管 / AI 助手、像素小镇、3D 骰子、声明型插件（内容包/模组/主题）、`edge-tts` 与远端 TTS/ASR/生图、WebRTC P2P 联机。
- **沙箱受限关闭**：依赖子进程的外部插件 / stdio 规则进程、本地 TTS 下载器、cloudflared 隧道、桌面自更新器、本地 `onnxruntime` 推理。
