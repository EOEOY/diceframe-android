# DiceFrame Android — AI 与协作者工程入口

修改 `diceframe-android` 代码前，按任务范围阅读：

1. 架构事实来源与跨端稳定契约：
   - [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)
2. 工程修改规则、安全红线与发版规范：
   - [docs/ENGINEERING_RULES.md](docs/ENGINEERING_RULES.md)
3. 移动端原生体验与可插拔能力设计：
   - [docs/MOBILE_NATIVE_EXPERIENCE_DESIGN.md](docs/MOBILE_NATIVE_EXPERIENCE_DESIGN.md)
4. 主仓库架构与核心规则（涉及核心引擎/前端联动改动时必读）：
   - `diceframe/diceframe` 的 `AGENTS.md` 与 `docs/ENGINEERING_RULES.md`

## 关键原则

- **双仓边界清晰**：核心游戏引擎、规则系统、AI 调度、WebUI 界面与通用 API 属于主仓库 `diceframe/diceframe`；本仓库只负责 Android 宿主壳、Chaquopy 嵌入式运行时适配、原生能力桥接（导出/分享/更新/沉浸状态栏/前台服务）与 APK 构建发布。**禁止**在安卓仓分叉或复制维护核心业务与前端代码。
- **临时兼容层必须可退场**：为兼容上游未合并能力引入的 fallback shim（例如 `android_handoff_*`），必须保持显式探测开关、只作过渡并在上游主仓合入原生能力后及时移除。
- **英文基准与轻量国际化红线**：
  - 宿主面向用户的文案以 **英文（`en`）为唯一必填源语言**（`HostStrings.kt` 中 `en` 必填，系统资源 `app/src/main/res/values/strings.xml` 为必填基准）；中文（`zh-CN`）及 `ja` / `de` / `ru` 均为**可选覆写**，未填写时运行时自动回退英文（方便不熟悉中文的海外贡献者直接提交英文 PR，也避免给维护者制造 5 语填空压力）。
  - 任何已填写的译文必须保持与 `en` 相同的格式占位符，且**禁止**在 `HostStrings.kt` 之外的任意 Kotlin UI 代码中新增硬编码中文；改动词条后须通过 `python scripts/check_i18n.py`。
- **原生桥接与安全不变量**：
  - WebView 与宿主通信采用基于 AndroidX `WebViewCompat.addWebMessageListener` + `OriginGuard` 的可插拔能力注册表（`AndroidBridgeHost` + `CapabilityCatalog`）。新增或移除原生能力模块必须同步登记在 `CapabilityCatalog.REGISTERED_MODULES` 与 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) §4.1（由 `CapabilityArchitectureTest` 与 `scripts/check_repo_hygiene.py` 双向门禁把关）。
  - 严禁绕过 `OriginGuard` 来源白名单、`127.0.0.1` 回环鉴权、`/__android_bootstrap` 一次性票据消费校验、`AssetExtractor` 的 zip-slip 路径防护、`NativeFileExporter` 的文件名清洗与 64 MB 体积上限，或扩大 `FileProvider` 暴露范围。
- **原地覆盖升级与用户数据保护**：
  - 任何改动不得破坏既有用户的 `filesDir/diceframe_data` 存档与配置、固定回环端口 `18765..18775`（保护 WebView `localStorage`）、单调递增 `versionCode` 规则及稳定签名契约。
  - **禁止**向 Git 提交构建产物或敏感凭据（`*.apk`、`*.aab`、`*.p12`、`*.jks`、`*.keystore`、`app/src/main/assets/diceframe_assets.zip`、`app/src/main/python/src/`、`wheels/`、`dist-apk/`）。
- **渐进治理大文件**：`MainActivity.kt`、`DfSheetDialog.kt`、`android_server.py`、`android_handoff_service.py` 属于存量膨胀文件，不是继续堆积新职责的先例。新增独立功能应拆分为独立 Kotlin 类或 Python 模块。
- **CI 纪律**：
  - 本仓库采用双轨 CI：日常 PR / `push main` 由轻量快速门禁 `.github/workflows/ci.yml` 把关；重型 APK 构建与发布由 `.github/workflows/build-android.yml` 独立承载。
  - **禁止**在提交信息中加 `[skip ci]` 绕过日常 CI。

## 本地一键自检

```bash
# Python 静态检查 + 独立单测 + 五语 i18n 校验 + 仓库卫生与契约审计
python scripts/check_all.py

# （本机安装 JDK 17 + Gradle 8.11 + Android SDK 时）快速验证 Kotlin 编译、单测、Android Lint 与 detekt
gradle :app:compileDebugKotlin :app:testDebugUnitTest :app:lintDebug :app:detekt \
  -PDF_SKIP_CHAQUOPY_PIP=true \
  -x findDebugPythonCommand -x generateDebugPythonProxies -x generateDebugPythonRequirements \
  -x mergeDebugPythonSources -x extractDebugPythonBuildPackages --no-daemon
```
