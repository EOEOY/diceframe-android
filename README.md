# DiceFrame Android

DiceFrame 官方路线全量端侧 Android 客户端（包名：`com.diceframe.app`）：将完整 **DiceFrame**（Python `aiohttp` 权威后端 + `frontend-v3` 静态前端）直接嵌入到 Android 单机 APK 中运行，并支持一键切换「本机全量引擎 / 连接远端服务器」双模式。

## 架构概览

```text
Android App (com.diceframe.app · Kotlin 薄壳，零游戏业务逻辑)
├─ MainActivity        WebView 承载 static-v3 + Android 15 安全区/键盘避让 + 可拖拽 DF 浮标 + JSBridge
├─ AppUpdater          独立 Android 更新通道（拉取 android-manifest.json + 镜像轮换 + SHA-256 + 覆盖安装）
├─ DiceFrameService    Foreground Service 前台保活 + SHA-256 增量解压 + 启停嵌入式 Python 后端
└─ Chaquopy 17+ (Python 3.13 / arm64-v8a)
    └─ android_server.py
        ├─ 固定首选端口 18765（保持 Origin 稳定，永久保留 WebView localStorage）
        ├─ 同步注入 ES2024 Polyfill（兼容老内核 Android WebView，修复 Promise.withResolvers）
        ├─ Android SELinux os.link 降级兼容（ServerIdentityStore）
        └─ 屏蔽 PC 自更新器与 SIGINT 进程自杀
```

## 更新通道与热更新隔离

1. **App 本体 / 后端 / 规则更新（Android 通道）**：
   - 点右侧 `DF` 浮标 →「检查 App 更新」（也已向前端暴露 `window.__DF_ANDROID__.checkApkUpdate()` 供主仓设置页对接）；
   - 拉取最新 GitHub Release 的 `android-manifest.json`（内置国内镜像兜底）→ 下载 APK → 严格校验 SHA-256 → 调起系统安装器直接覆盖升级（固定签名，存档 100% 保留）。
2. **纯前端界面小修（ADR-0018 UI Bundle）**：
   - 沿用主仓 `api_contract_version` / `min_app_version` 双门控与升级自动对账；
   - `DF` 浮标内置「重置回内置前端（清除热更与缓存）」逃生口，即使外部前端包异常白屏也能 1 秒恢复。
3. **PC 自更新器**：
   - 在 Android 端自动返回 `platform_channel: "android-apk"` 并阻止 PC zip 下载与 `SIGINT` 重启。

## 固定签名证书（永久覆盖升级）

仓库已在 GitHub Actions Secrets 配置 30 年固定 PKCS#12 签名证书（`ANDROID_KEYSTORE_BASE64` / `ANDROID_KEYSTORE_PASSWORD` / `ANDROID_KEY_ALIAS` / `ANDROID_KEY_PASSWORD`）。
版本号使用跨仓库单调递增公式：`major * 1_000_000 + minor * 10_000 + patch * 100 + min(run_number, 99)`，未来从 `EOEOY/diceframe-android` 迁至 `diceframe/diceframe-android` 同样可无痛覆盖升级。

## 同步 `diceframe/diceframe@main` 与本地验证

- **云端同步发版**：GitHub Actions → `Build DiceFrame Android APK` → `Run workflow`（默认拉取 `diceframe/diceframe@main`，勾选 `publish_release` 同步发布 GitHub Release + `android-manifest.json`）。
- **本地隔离沙箱测试（无需 Android SDK）**：
  ```bash
  python scripts/test_embedded_local.py --source ../diceframe
  ```
