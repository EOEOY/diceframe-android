# DiceFrame Android 工程规范（Engineering Rules）

> 本规范对齐主仓库 `diceframe/diceframe` 的工程风格，规定“如何安全地修改、测试与发布 `diceframe-android`”。
> 架构事实来源与稳定契约详见 [docs/ARCHITECTURE.md](ARCHITECTURE.md)。

## 1. 规范用语与风险分级

- **MUST**：默认不可违反的产品、数据、升级或安全要求。
- **SHOULD**：当前推荐的工程做法；有充分理由可调整，但需在 PR 中说明并更新文档。
- **MAY**：明确允许的自由重构范围。

区分两类 **MUST**：
1. **可版本化的产品/跨端契约**（如 JS Bridge 方法、manifest 字段、Chaquopy 入口）：可以显式 breaking，但 **MUST** 同步更新上游/下游调用方与文档。
2. **安全与数据不变量**：**不可**通过“显式 breaking”放宽，任何回归都是必须修复的缺陷：
   - 回环鉴权绕过或一次性票据重放；
   - 任意文件读写 / zip-slip / `FileProvider` 越权暴露；
   - APK 更新校验绕过（跳过 SHA-256 或破坏签名原地升级）；
   - 无条件破坏或清空用户 `filesDir/diceframe_data` 存档与配置；
   - 签名密钥、凭据或本地构建产物泄露到 Git 历史。

### Stable Surface 风险分级

- **Level 0（内部实现）**：私有辅助函数、内部 UI 样式重构、日志格式微调 —— **MAY** 自由重构。
- **Level 1（宿主内部协议）**：`ServerStateBus`、`HostStrings` 键名、本地导出缓存布局 —— **SHOULD** 保持内聚并补充对应单元测试。
- **Level 2（跨仓契约 / 持久化 / 发版协议）**：`window.__DF_ANDROID__`、`android_server.py` Chaquopy 入口、`android-manifest.json`、`versionCode` 公式、端口 `18765..18775`、`filesDir/diceframe_data` 路径 —— **MUST** 同步更新 `docs/ARCHITECTURE.md` 并配齐回归测试。
- **Level 3（安全与数据不变量）**：鉴权、加密、文件边界、签名与安装校验 —— **MUST** 有自动化回归测试，禁止降级。

---

## 2. 双仓边界与临时兼容层纪律

1. 核心引擎、规则力学、AI 调度、WebUI 界面与通用 API **MUST** 在 `diceframe/diceframe` 修改；**禁止**在 `diceframe-android` 中复制或魔改主仓业务文件。
2. 本仓库 **MUST** 仅通过 `scripts/sync_core.py` 单向打包主仓运行时资产，且打包产物 `diceframe_assets.zip` / `.sha256` **MUST NOT** 提交入库。
3. 为兼容主仓过渡期新增的 fallback shim **MUST**：
   - 放在独立文件（不得散落写进 `android_server.py` 主逻辑）；
   - 通过路由/能力探测自动让位于主仓原生实现；
   - 在 `docs/ARCHITECTURE.md` 登记明确退场条件。

---

## 3. 安全与权限红线

1. **回环服务与一次性票据**：
   - 嵌入式服务默认 **MUST** 仅绑定 `127.0.0.1`。
   - `/__android_bootstrap` **MUST** 校验回环来源并对 ticket 执行原子一次性消费（禁止重复使用）。
   - 不得将 `.android_local_owner_token` 打印到普通日志或暴露给非本机请求。
2. **WebView 与 JS Bridge (`window.__DF_ANDROID__`)**：
   - `@JavascriptInterface` 方法 **MUST** 校验参数边界、切换到正确线程（UI 操作 `runOnUiThread`，IO 操作专用后台线程池），禁止在 Bridge 线程做阻塞磁盘/网络操作。
   - 导出文件 **MUST** 经过 `NativeFileExporter.sanitizeFilename` 清洗，并强制执行体积上限（当前 64 MB），防止路径穿越或 OOM。
   - **远程主机模式注意**：加载用户填写的远程 HTTP/HTTPS 服务器时，新增敏感原生 Bridge 能力 **MUST** 评估是否应限制仅本地模式可用，禁止盲目向任意远端页面开放高危能力。
3. **文件与权限最小化**：
   - `AndroidManifest.xml` 中 `android:allowBackup="false"` **MUST** 保持禁用，避免未加密备份或跨机恢复引发状态错乱。
   - `res/xml/file_paths.xml` **MUST** 仅暴露 `cacheDir/updates/` 与 `cacheDir/exports/`，严禁将 `filesDir` 或 `diceframe_data/` 直接暴露给 `FileProvider`。
   - `AssetExtractor` 解压 **MUST** 保持 `canonicalPath` 前缀校验（防 zip-slip）与先解压到 `staging` 再原子切换目录的策略。
   - `network_security_config.xml` 允许明文流量仅服务于回环 `127.0.0.1` 与用户自建局域网主机；任何应用内自更新请求（`AppUpdater`）**MUST** 使用 HTTPS 并强制核对 `sha256`（不得跳过校验或静默降级为无校验安装）。
4. **密钥与构建卫生**：
   - **MUST NOT** 提交 `*.apk`、`*.aab`、`*.p12`、`*.jks`、`*.keystore`、`dist-apk/`、`wheels/`、`app/src/main/python/src/` 或任何密钥文件。

---

## 4. 原地覆盖升级与持久化契约

1. 任何发布版本的 `applicationId`（`com.diceframe.app`）、签名证书与 `versionCode` 单调递增规则 **MUST** 保持连续，确保用户原地覆盖升级时系统完整保留 `filesDir/diceframe_data/`。
2. **MUST** 保留首选回环端口范围 `18765..18775`，避免升级或重启后 WebView origin 变化导致 `localStorage` 数据清空。
3. **MUST** 保留「重置内置前端（`reset_ui_bundle`）」逃生通道，且只清理 `ui_bundles/` 指针与 WebView 缓存，**MUST NOT** 触碰用户存档、世界书或配置。
4. 预发布（Preview / RC / Beta）构建 **MUST** 标记 GitHub `prerelease: true`，绝不覆盖 `releases/latest` 正式版通道。

---

## 5. 国际化策略（英文基准 + 可选覆写）

1. 本仓库宿主界面支持与主仓 `frontend-v3` 对应的 5 种语言标识（`zh-CN`、`en`、`ja`、`de`、`ru`），但采用 **English-first（英文唯一必填、其他语种可选自动回退英文）** 策略，确保不熟悉中文的海外贡献者可以直接提交英文 PR，也避免薄壳项目背负全量五语维护负担。
2. **MUST** 遵守双层文案归属：
   - 运行时动态切换的宿主界面（启动遮罩、控制中心、弹窗、更新器、导出提示等）统一维护在 `HostStrings.kt`（支持 `tr(en = "...")` 或 `tr(zh = "...", en = "...")`，缺失语种自动回退 `en`），由 `window.__DF_ANDROID__.syncLocale(...)` 在本地与远程模式下随 WebView 实时联动；
   - 系统级资源（应用名、前台服务通知渠道与通知文案）以 `app/src/main/res/values/strings.xml`（英文）为唯一必填基准，`values-{zh,ja,de,ru}/strings.xml` 均为可选覆写（缺失键由 Android 系统自动回退英文）。
3. **MUST NOT** 在 `HostStrings.kt` 之外的 Kotlin UI 文件中新增硬编码中文；存量 M1-M4 历史硬编码由 `config/i18n_ratchet.json` 棘轮锁定（只减不增，未列文件预算严格为 `0`）。
4. 新增或修改词条后 **MUST** 保证 `en` 非空、所有已填译文的格式占位符（`%s` / `%d` / `%1$s` / `%.1f` 等）与 `en` 一致，并全绿通过 `python scripts/check_i18n.py`。

---

## 6. 代码组织与渐进治理基线

存量以下文件已超过常规单文件体量，列为**渐进治理对象**（不再作为继续堆代码的先例）：

- `MainActivity.kt`（~2060 行）
- `DfSheetDialog.kt`（~910 行）
- `android_server.py`（~967 行）
- `android_handoff_service.py`（~947 行，待上游合入后整体退场）

新增独立功能（例如新的原生设置项、新的文件/媒体桥接、新的运行时中间件）**SHOULD** 拆为独立类或独立 Python 模块，并在 `MainActivity` / `android_server.py` 中仅做薄组合与委托。

Kotlin 静态门禁启用 `Android Lint` 与 `detekt`（配合 `config/detekt/detekt.yml`）；Python 静态门禁启用 `ruff`（配置位于 `pyproject.toml`）。

---

## 7. 测试、门禁与双轨 CI 纪律

### 双轨工作流职责

| 工作流 | 触发条件 | 定位与耗时 | 门禁要求 |
| --- | --- | --- | --- |
| `.github/workflows/ci.yml` | `pull_request`、`push main`、`workflow_dispatch` | **日常快速门禁**（约 2–5 分钟）：Python lint/单测/i18n/卫生审计 + Kotlin 编译/单测/Android Lint/detekt +（变更 Python 运行时/同步脚本时）沙箱集成测试 | PR 合并必需检查 |
| `.github/workflows/build-android.yml` | `workflow_dispatch`、`repository_dispatch`、每 2 小时 `schedule`、`v*` tag | **重型 APK 构建与发布**（拉主仓、编 `frontend-v3`、缓存/编 `pydantic-core` wheel、Gradle 签名打包、上传 Release） | 仅发布/同步/手动触发 |

### 提交与测试纪律

1. **MUST NOT** 使用 `[skip ci]` 绕过日常 CI 检查。
2. 修改纯逻辑（版本计算、manifest 生成、文件名清洗、五语解析、bootstrap 票据、polyfill 注入、打包过滤）**MUST** 补充或更新对应单元测试（`tests/` 或 `app/src/test/`），且单元测试 **MUST** 独立于外部网络与完整 `core-src` 检出，可在秒级运行。
3. 修改 `android_server.py`、`android_handoff_*.py` 或 `scripts/sync_core.py` 时，**SHOULD** 运行 `scripts/test_embedded_local.py` 验证与真实 `diceframe` 主仓的端到端集成。
4. PR 提审前，本地至少执行并通过：
   ```bash
   python scripts/check_all.py
   ```
   具备 JDK 17 + Gradle 8.11 + Android SDK 的开发环境应额外执行：
   ```bash
   gradle compileDebugKotlin testDebugUnitTest lintDebug detekt -PDF_SKIP_CHAQUOPY_PIP=true
   ```

---

## 8. 发版与分支保护 Checklist

- [ ] `ci.yml` 全部检查项通过（`Python checks & audits`、`Android Kotlin checks`、涉及运行时时的 `Embedded sandbox smoke`）。
- [ ] 如改动 `window.__DF_ANDROID__`、`android_server.py` 入口或 `android-manifest.json`，已同步更新 `docs/ARCHITECTURE.md` 并核对 `diceframe/diceframe` 兼容状态。
- [ ] 正式版发版确认 `ANDROID_KEYSTORE_BASE64` / 密码 / Alias Secrets 完整，且 `prerelease` 标记正确（预发布不覆盖 Latest）。
- [ ] 真机/模拟器抽验原地覆盖升级后：既有存档仍在、`localStorage` 未丢失、WebView 控制中心与文件导出/分享正常。
- [ ] 建议仓库管理员在 GitHub `Settings → Branches` 为 `main` 开启分支保护，并将 `Python checks & audits` 与 `Android Kotlin checks` 设为 Required status checks。
