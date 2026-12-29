# DiceFrame Android 架构文档

> 本文档是 `diceframe-android` 当前实现的架构事实来源与跨端稳定契约（Stable Surface）清单。
> 修改代码结构、JS Bridge、嵌入运行契约或发布协议后，必须在同一 PR 内同步更新本文档。

## 1. 仓库定位与双仓边界

`diceframe-android` 是 [diceframe/diceframe](https://github.com/diceframe/diceframe) 的官方 Android 客户端壳工程。

| 维度 | `diceframe/diceframe`（主仓库） | `diceframe/diceframe-android`（本仓库） |
| --- | --- | --- |
| 职责范围 | 核心游戏引擎、规则系统、AI 编排、WebUI (`frontend-v3`)、存档与多端同步协议 | Android 宿主壳、Chaquopy Python 3.13 运行时封装、原生桥接（导出/分享/更新/系统栏/前台服务）、APK 签名与发布流水线 |
| 代码复用方式 | 作为上游事实来源，通过 `scripts/sync_core.py` 单向打包为 `diceframe_assets.zip` | **单向消费**上游产物，不向主仓反向分叉业务逻辑与前端页面 |
| 变更落点 | 规则、UI 交互、通用后端路由、AI 配置 | Android 生命周期、WebView 适配、原生对话框/权限、SELinux/Chaquopy 兼容、APK 构建 |

---

## 2. 运行时总体架构

```mermaid
flowchart TB
    subgraph AndroidHost["Android 原生宿主 (Kotlin / API 26-35 / arm64-v8a)"]
        MA["MainActivity\nWebView / 悬浮控制中心 / 权限 / 远程模式"]
        BRIDGE["AndroidHostBridge\nwindow.__DF_ANDROID__"]
        EXP["NativeFileExporter\nMediaStore 导出 + FileProvider 分享"]
        UPD["AppUpdater\nmanifest 检查 + SHA-256 + 原地安装"]
        I18N["HostStrings + res/values-*\n五语实时同步"]
        SVC["DiceFrameService (Foreground)\nChaquopy 生命周期 & 通知栏"]
        EXT["AssetExtractor\nSHA 校验 + 原子解压 + zip-slip 防护"]
    end

    subgraph EmbeddedPy["嵌入式 Python 3.13 (Chaquopy 后台线程)"]
        SRV["android_server.py\n127.0.0.1:18765..18775\nBootstrap 一次性鉴权 / Polyfill 注入 / Updater 隔离"]
        SHIM["android_handoff_routes/service.py\n(上游原生路由缺失时的自动 fallback)"]
        CORE["filesDir/app_root/\nDiceFrame Core (src/, templates/, prompts/, static-v3/)"]
    end

    MA -->|"本地模式启动"| SVC
    MA -->|"远程模式直连"| REMOTE["自建远程 DiceFrame 实例\n(HTTP/HTTPS)"]
    MA <-->|"JS <-> Native"| BRIDGE
    BRIDGE --> EXP
    BRIDGE --> UPD
    BRIDGE --> I18N
    SVC --> EXT
    EXT -->|"首次/升级解压"| CORE
    SVC -->|"Chaquopy callAttr"| SRV
    SRV --> CORE
    SRV -.->|"仅当原生路由未注册"| SHIM
    MA <-->|"127.0.0.1:18765\n/__android_bootstrap"| SRV
```

### 目录与存储布局（设备端）

| 路径 | 用途 | 覆盖升级行为 |
| --- | --- | --- |
| `filesDir/app_root/` | 从 `assets/diceframe_assets.zip` 原子解压出的只读核心代码与前端资源，带 `.assets.sha256` 标记 | APK 升级且 SHA 变化时，通过 `app_root_staging` 原子替换 |
| `filesDir/diceframe_data/` | 用户持久化数据（存档、数据库、配置、媒体、`.android_local_owner_token`、`ui_bundles/`） | **严禁清空或破坏**，原地覆盖升级必须完整保留 |
| `cacheDir/updates/` | `AppUpdater` 下载并校验中的 APK 缓存，经 `FileProvider` (`apk_updates`) 交给系统安装器 | 下次检查下载前清理旧包 |
| `cacheDir/exports/` | `NativeFileExporter` 临时分享副本，经 `FileProvider` (`exports`) 唤起系统分享，最多保留 6 份 | 可安全清理 |
| `cacheDir/shared/` | `FileShareBridge` 系统分享临时文件，经 `FileProvider` (`shared_exports`) 分享 | 可安全清理 |
| `Download/DiceFrame/` | Android 10+ 经 `MediaStore.Downloads` 写入的用户导出文件（无需存储权限） | 用户自行管理 |

---

## 3. 核心模块清单

### Kotlin 宿主层 (`app/src/main/kotlin/com/diceframe/app/`)

| 模块 | 职责 | 维护状态 |
| --- | --- | --- |
| `DiceFrameApp.kt` | `Application` 入口，初始化 Chaquopy `AndroidPlatform` | 稳定 |
| `MainActivity.kt` | WebView 容器、JS Bridge、悬浮控制中心、远程模式、权限回调、更新弹窗调度 | 存量高复杂度文件（渐进拆出独立协作者） |
| `FloatingControlButton.kt` | 原生悬浮控制按钮，根据 WebView 的明暗配色更新底色、描边与齿轮图标 | 稳定 |
| `DiceFrameService.kt` | `dataSync` 前台服务，管理 `AssetExtractor` 与 `android_server.py` 生命周期 | 稳定 |
| `ServerState.kt` | `ServerPhase` / `ServerSnapshot` / `ServerStateBus` 主线程状态广播 | 稳定 |
| `AssetExtractor.kt` | 校验 `diceframe_assets.sha256`、流式解压、zip-slip 防护与原子目录切换 | 稳定 |
| `NativeFileExporter.kt` | Base64 与本地 HTTP 下载导出到 `Download/DiceFrame/` 并触发分享 | 稳定 |
| `AppUpdater.kt` | 多镜像获取 `android-manifest.json`、流式下载并强制 SHA-256 校验、调起安装器 | 稳定 |
| `HostStrings.kt` | 英文基准（`en` 必填、`zh-CN`/`ja`/`de`/`ru` 可选自动回退英文）运行时字典，持久化并跟随 WebView 实时切换 | 稳定（受 `check_i18n.py` 门禁约束） |
| `DfSheetDialog.kt` | 原生底部抽屉、确认弹窗、进度条与日志弹窗对外门面；控制中心按「连接与联机 / 设备与内容 / 系统与维护」分组，二级页返回时回到控制中心 | 瘦门面（组合委托至 `SheetUiKit` / `SheetThemePalette`） |
| `SheetUiKit.kt` | 基于已有 `BottomSheetDialog` 与 `RippleDrawable` 的原生手势抽屉、系统栏安全区、卡片与按钮原语 | 稳定内部原语 |
| `SheetThemePalette.kt` | 纯 Kotlin 动态主题色板解析器，将 WebView 上报的 6 套皮肤 CSS token 派生为宿主弹层与悬浮球配色 | 稳定（含 JVM 单元测试） |

### Python 运行时与构建脚本

| 模块 | 职责 | 维护状态 |
| --- | --- | --- |
| `app/src/main/python/android_server.py` | Chaquopy 入口与嵌入式 `aiohttp` 服务编排（回环端口、bootstrap 鉴权、polyfill 注入、PC updater/SIGINT 隔离、SELinux `os.link` 回退） | 存量高复杂度文件（新增职责应独立模块） |
| `app/src/main/python/android_handoff_routes.py` | 跨端接力同步 fallback HTTP 路由（仅在上游未注册 `/api/sync/handoff/catalog` 时挂载） | 临时兼容层（见 §4.6 退场条件） |
| `app/src/main/python/android_handoff_service.py` | 跨端接力同步 fallback 服务实现 | 临时兼容层（见 §4.6 退场条件） |
| `scripts/sync_core.py` | 从 `diceframe` 主仓单向打包 `diceframe_assets.zip` + `.sha256` | 构建核心 |
| `scripts/release_meta.py` | 版本解析、单调 `versionCode` 计算、`android-manifest.json` 生成与上游发布比对 | 构建核心（由 `pytest` 直接覆盖） |
| `scripts/build_pydantic_core_android_wheel.py` | 交叉编译 Chaquopy `cp313-android_24_arm64_v8a`（16KB 页对齐）`pydantic-core` wheel | 构建核心 |
| `scripts/test_embedded_local.py` | 与真实 `diceframe` 主仓联动的 8 项沙箱端到端冒烟测试 | 集成验证 |
| `scripts/check_i18n.py` | 五语 `strings.xml` + `HostStrings.kt` 完整性、占位符与硬编码检查 | CI 门禁 |
| `scripts/check_repo_hygiene.py` | 构建产物/密钥防误提交、JS Bridge 契约清单、AndroidManifest 安全底线检查 | CI 门禁 |
| `scripts/check_all.py` | 本地一键运行全部 Python 静态检查、审计脚本与独立单元测试 | 开发入口 |

---

## 4. Stable Surface（稳定契约清单）

### 4.1 可插拔原生能力桥接 (`window.__DF_ANDROID__` / `CapabilityCatalog`)

由 `AndroidBridgeHost` 通过 AndroidX `WebViewCompat.addWebMessageListener` + `OriginGuard` 来源白名单注入，所有原生能力均经由 `CapabilityCatalog.REGISTERED_MODULES` 统一装配（`CapabilityArchitectureTest` 与 `scripts/check_repo_hygiene.py` 双向强校验）：

| 模块 (`app/src/main/kotlin/com/diceframe/app/capabilities/`) | 职责摘要 |
| --- | --- |
| `CoreHostCapability` | 宿主信息聚合（`getHostInfo`：`platform="android"`、`platform_channel="android-apk"`、`transport="androidx_web_message_listener"`、`capabilities` 等）、更新检查、控制中心、重置内置前端、状态栏与语言同步 |
| `WebViewHealthCapability` | Android System WebView 版本健康检查与商店升级引导 |
| `HapticsCapability` | 3 档高清触觉反馈（`HapticsManager`） |
| `QrScanCapability` | 零 GMS 离线扫码（CameraX + ZXing，`QrScanActivity` + `QrLinkParser`） |
| `NativeAudioCapability` | 局域网/本地原生录音捕获（`NativeAudioRecorder`） |
| `LocalCardVaultCapability` | 跨源本地角色卡保险库读写（`LocalCardVaultBridge`） |
| `FileShareCapability` | 原生文件导出、系统分享与外部文件接收（`FileShareBridge` + `NativeFileExporter`） |
| `ShakeDiceCapability` | 摇一摇掷骰传感器状态机（`ShakeDiceDetector`） |
| `NfcCapability` | NFC 物理标签读写与 HCE 碰一碰传卡（`NfcController` + `NfcProtocol` + `DiceFrameHceService`） |

`webview-theme.js` 通过宿主现有的来源白名单注入本机与远程 WebView 页面，读取页面的 `--bg-canvas` 及皮肤语义 token（`--bg-surface-1` / `--bg-surface-2` / `--accent-strong` / `--text-primary` / `--border-subtle`）调用 `syncSystemBars`（完全向后兼容仅传 `bgHex` + `isLight`），同时监听 `<html lang>` 变化调用 `syncLocale`（本地与远程模式均实时同步宿主语言）。系统栏、悬浮按钮、基于 `BottomSheetDialog` 的可拖拽控制中心以及全部二级原生弹层共用该实时皮肤配色；控制中心打开二级弹层时保持自身存活，返回或关闭二级弹层即回到控制中心。

### 4.2 Chaquopy Kotlin → Python 入口 (`android_server.py`)

- `start_server(app_root, data_dir, bind_host="127.0.0.1", port=-1, disable_ui_auto_update=True, android_version_code=0, android_version_name="", update_repo="") -> str (JSON)`
- `stop_server(timeout_sec=10.0) -> bool`
- `mint_bootstrap_url() -> str`
- `get_local_auth_token() -> str`
- `reset_ui_bundle(data_dir) -> str (JSON)`
- `get_status() -> str (JSON)`
- `get_recent_logs(max_lines=200) -> str`

### 4.3 嵌入式运行时不变量

1. **稳定回环端口**：默认优先绑定 `127.0.0.1:18765`（占用时依次尝试 `18766..18775`，最后回落临时端口），确保 WebView origin 跨重启不变，防止 `localStorage`（语言、引导状态、本地角色卡、主题）丢失。
2. **一次性自动鉴权**：`/__android_bootstrap?ticket=...` 仅接受回环来源（`127.0.0.1` / `::1` / `localhost`），单次消费后立即失效（重放返回 `403`），向 WebView `localStorage` 写入设备专属 `.android_local_owner_token` 并跳转到 `/`。
3. **SELinux `os.link` 回退**：Android 9+ SELinux 拒绝硬链接时，保留原子排他语义（目标存在抛 `FileExistsError`，否则 `os.replace`），保障 `ServerIdentityStore` 正常初始化。
4. **旧版 WebView Polyfill 注入**：向 HTML `<head>` 顶部同步注入 ES2023/ES2024 polyfill（`Promise.withResolvers`、`Object.groupBy`、`Map.groupBy`、`Array.prototype.{toSorted,toReversed,with,findLast,findLastIndex}`）以及主题栏/语言同步钩子。
5. **桌面更新与 SIGINT 隔离**：
   - `/api/config` 注入 `embedded_mobile=True`、`platform_channel="android-apk"`、`android_version_code`、`android_version_name`；
   - `/api/system/update/status` 返回 `platform_channel="android-apk"`、`can_self_update=False`；
   - `POST /api/system/update/download` 返回 `400` + `error_code="android_managed_update"`；
   - `POST /api/system/restart` 返回 `200` + `managed_by_host=True`（禁止向 Android 进程发 `SIGINT`）。

### 4.4 `android-manifest.json` 与版本升级契约

发布到 GitHub Release 的 `android-manifest.json` 必须包含以下稳定字段：

```json
{
  "application_id": "com.diceframe.app",
  "channel": "stable | preview",
  "prerelease": false,
  "version_code": 5000810,
  "version_name": "5.0.8-android.10",
  "core_version": "5.0.8",
  "core_sha": "ac55a20",
  "tag": "v5.0.8-android.10",
  "apk_name": "diceframe-android-5.0.8-b10-ac55a20.apk",
  "apk_url": "https://github.com/<repo>/releases/download/<tag>/<apk_name>",
  "release_url": "https://github.com/<repo>/releases/tag/<tag>",
  "sha256": "<64-char-hex>",
  "size_bytes": 12345678,
  "min_android_sdk": 26,
  "abi": "arm64-v8a",
  "notes": "..."
}
```

- **`versionCode` 单调递增公式**：`major * 1_000_000 + minor * 10_000 + patch * 100 + build_rev`（统一由 `scripts/release_meta.py` 计算，禁止散落多份实现）。
  - `build_rev`（`1..99`）按本仓 Releases / Git Tags 中同一 `major.minor.patch`（含预发布）已占用的最大序号自动 `+1`，与 CI 定时轮询空转次数完全解耦；耗尽 99 时停止构建。自动分配需要成功读完远端 Tags 和 Releases 两份记录。定时同步、上游派发与手动发布共享同一并发组，从查询版本历史到发布完成依次执行。
- **双通道隔离**：含连字符的预发布版本（如 `v5.1.0-rc.1`）或显式 `prerelease=true` 必须标记为 GitHub Pre-release，**不得覆盖 `releases/latest`**。
- **签名稳定性**：正式 Release 必须使用 Secrets 中的同一份 PKCS12 keystore（`ANDROID_KEYSTORE_BASE64`）签名，保证覆盖安装不丢失用户数据。
- **ABI 与页对齐**：`minSdk = 26`、`targetSdk = 35`、`abiFilters = ["arm64-v8a"]`，原生依赖（含 `pydantic-core`）必须满足 Android 15+ 16KB 页对齐（`-Wl,-z,max-page-size=16384`）。

### 4.5 临时兼容层退场清单

| 兼容层 | 当前作用 | 退场条件 |
| --- | --- | --- |
| `app/src/main/python/android_handoff_routes.py` + `android_handoff_service.py` | 当打包的 `diceframe` 核心尚未合并 `src.webui.routes.handoff` 时，自动挂载 `/api/sync/handoff/*` | 当 `diceframe/diceframe` 正式发布版本已稳定包含 `/api/sync/handoff/catalog` 且不再需要兼容旧核心快照时，整组移除并清理 `android_server.py` 挂载调用 |
