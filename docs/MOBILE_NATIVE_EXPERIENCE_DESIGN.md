# DiceFrame Android 全量端原生能力与移动端体验技术设计

> **适用仓库**：`diceframe`（Python 后端 + `frontend-v3`）与 `diceframe-android`（Kotlin 薄壳 + Chaquopy 嵌入式 Python）  
> **目标**：以单一主仓承载全部跑团业务与界面，让 `diceframe-android` 成为**「全量端侧运行时 + 破除浏览器沙盒限制层 + 手机硬件能力桥」**，全面覆盖无服务器单机跑团、扫码联机、车卡跨端流转与移动端专属物理交互。

---

## 1. 总体架构与职责边界

```mermaid
flowchart TB
    subgraph WebView["Android WebView (frontend-v3)"]
        UI["Play / Characters / Join / Settings UI"]
        BridgeClient["androidBridge.ts\n能力探测 · postMessage 封装 · 事件分发"]
        UI --> BridgeClient
    end

    subgraph KotlinShell["diceframe-android (Kotlin 薄壳 · 零游戏业务逻辑)"]
        Transport["AndroidBridgeHost\nAndroidX WebViewCompat.addWebMessageListener\n(Chromium 底层 Origin 白名单)"]
        Haptics["HapticsManager\n3 档自适应 HD 震动"]
        Scanner["QrScanActivity\nCameraX + ZXing + 相册"]
        Audio["NativeAudioRecorder\nAAC/M4A 局域网录音"]
        CardBridge["LocalCardVaultBridge\n跨 Origin 卡库 + 系统分享"]
        NFC["NfcController\nNTAG 读写 + HCE 碰一碰"]
        Shake["ShakeDiceSensor\n线性加速度监听"]
        WebViewCheck["WebViewHealthChecker & AppUpdater"]
        Transport --> Haptics & Scanner & Audio & CardBridge & NFC & Shake
    end

    subgraph Runtime["后端运行层 (无 CORS 限制)"]
        LocalPy["本机嵌入式 Python\n127.0.0.1:18765\ndata_dir/character_cards.json"]
        RemoteSrv["远端 / 局域网 DiceFrame 服务器\n/api/pairing · /api/content/* · /api/asr/*"]
    end

    BridgeClient <-->|"window.__DF_ANDROID__ (postMessage)"| Transport
    UI -->|"本机模式 (同源)"| LocalPy
    UI -->|"远程模式 (同源)"| RemoteSrv
    LocalPy <-->|"节点同步 (HTTP Client · 免 CORS)"| RemoteSrv
    CardBridge -.->|"仅远程停机态直读/原子写"| LocalPy
```

### 核心设计红线
1. **零业务双写**：所有跑团规则、协议解析、四语文案、页面交互全部留在 `diceframe` 主仓；Kotlin 壳层只提供**无状态的系统/硬件原子能力**与运行环境托管。
2. **能力发现优先，禁止版本硬编码**：`frontend-v3` 永远根据 `getHostInfo().capabilities` 判断是否启用某项原生能力，未命中则平滑降级到标准 Web API 或隐藏入口——确保**旧版 APK 加载新版前端热更包**、或**新版 APK 连接旧版远程服务器**都不会崩溃。
3. **无 CORS / 无安全上下文瓶颈**：
   - 跨服务器内容同步由**本机 Python 后端**作为 HTTP Client 发起，彻底规避浏览器 CORS；
   - 局域网明文 HTTP 下的录音由 **Kotlin 原生录音桥**采集后回传 Blob，彻底规避 WebView 非 HTTPS 拦截 `getUserMedia`。

---

## 2. 统一通信底座：纯 AndroidX `WebViewCompat.addWebMessageListener`

为避免“双通道并行维护、日后漏改一边”的隐患，通信层**只保留唯一标准通道**：直接使用 `androidx.webkit:webkit` 官方自带的 **`WebViewCompat.addWebMessageListener`**，不再维护 `@JavascriptInterface` 平行通道或 `evaluateJavascript` 回调拼串。

### 2.1 为什么可以直接统一到 AndroidX？

1. `WEB_MESSAGE_LISTENER` 自 **Chromium 81（2020 年）**起即已原生支持，而 `frontend-v3`（Tailwind v4 + 现代 JS）本身要求 Chromium ≥ 111（低于 111 时 `WebViewHealthChecker` 已引导用户升级系统 WebView）；
2. 注册对象名直接为 `window.__DF_ANDROID__`，并传入精确的 `allowedOriginRules`（仅本机 `http://127.0.0.1:<port>` 或当前用户连接的远端精确 Origin），由 **Chromium 底层在对象注入前即强制隔离非授权页面**；
3. 全程标准 `postMessage` + `onmessage` 双向通信，不拼 JS 字符串，载荷统一采用 JSON 文本（不触碰需 Chromium 116+ 的 `ArrayBuffer` 特性）。
4. 运行时仍以 `WebViewFeature.isFeatureSupported(WEB_MESSAGE_LISTENER)` + `runCatching` 保护，极老设备不支持时优雅降级为纯网页体验且不崩溃。

### 2.2 统一消息信封

- **前端 → 原生请求**：
  ```js
  window.__DF_ANDROID__.postMessage(JSON.stringify({
    id: "req_1",
    method: "scanQrCode",
    params: { title: "扫描二维码" }
  }))
  ```
- **原生 → 前端响应 / 事件**（通过 `window.__DF_ANDROID__.onmessage` 接收）：
  ```json
  { "type": "response", "id": "req_1", "ok": true, "data": { "raw": "diceframe://pair?..." } }
  ```
  ```json
  { "type": "event", "event": "shake_commit", "data": { "peakAccel": 18.4 } }
  ```
  - 主动推送事件集合：`deep_link`、`qr_result`、`shake_progress`、`shake_commit`、`nfc_payload`、`incoming_file`、`audio_level`。

### 2.3 宿主信息与能力清单（`getHostInfo`）

```json
{
  "platform": "android",
  "platform_channel": "android-apk",
  "transport": "androidx_web_message_listener",
  "bridge_active": true,
  "application_id": "com.diceframe.app",
  "version_code": 12,
  "version_name": "0.2.0",
  "core_version": "5.0.6",
  "mode": "local",
  "install_id": "android-8f2a9c...",
  "webview_package": "com.google.android.webview",
  "webview_version": "128.0.6613.127",
  "webview_chrome_major": 128,
  "webview_status": "optimal",
  "haptics_tier": "hd_primitives",
  "haptics_enabled": true,
  "capabilities": [
    "haptics",
    "haptics_hd",
    "qr_scan",
    "qr_album",
    "deep_link_pair",
    "webview_health"
  ]
}
```
> 后续阶段完成对应原生模块后，依次追加 `"native_audio"`、`"local_card_vault"`、`"file_share"`、`"node_sync"`、`"shake_dice"`、`"nfc_tag"`、`"nfc_hce"`。

### 2.4 可拆卸插拔架构（IoC 注册表 + 自动扫描架构守卫）

为防止后期新增玩法导致桥接中心膨胀、或“写了模块忘注册 / 架构被后人写散”：

1. **核心插座完全解耦**：`AndroidBridgeHost` 仅负责 AndroidX `WebViewCompat.addWebMessageListener` 通信、`getHostInfo` 聚合、生命周期转发与方法路由，**严禁直接引用任何具体功能模块**；
2. **标准模块契约（`NativeCapabilityModule`）**：所有原生能力均作为独立模块放在 `com.diceframe.app.capabilities` 包下（如 `CoreHostCapability`、`WebViewHealthCapability`、`HapticsCapability`、`QrScanCapability`），由 `CapabilityCatalog` 统一装配进 `CapabilityRegistry`；
3. **两道防呆门禁**：
   - **运行期 Fail-Fast**：`CapabilityRegistry` 注册时强校验 `moduleId` 唯一、任意两模块不得声明重名 `method`、不得覆盖保留方法 `getHostInfo`；
   - **一次编写、终身自动扫描的架构守卫单测（`CapabilityArchitectureTest`，已接入 CI）**：自动扫描 `app/src/main/kotlin` 下所有 `NativeCapabilityModule` 实现类，强制与 `CapabilityCatalog.REGISTERED_MODULES` 双向一致，并禁止 `AndroidBridgeHost.kt` 反向耦合具体业务类或旧 `@JavascriptInterface`。

### 2.5 安全门禁（强制约束）

- **精准 Origin 白名单**：仅放行「本机嵌入式引擎当前监听的 `http://127.0.0.1:<port>`」或「用户显式连接/配对的远端服务器 `scheme://host[:port]`」；
- **Token 同源隔离**：每个已配对服务器的 `device_token` 按精确 Origin 隔离保存，**严禁跨 Origin 注入或读取**；
- **切换模式即时刷新**：从本机切远程或更换远程地址时，先移除旧 `WebMessageListener` 再用新 Origin 白名单重新注册。

---

## 3. 各模块技术设计

### 模块 1：WebView 内核体检 & 移动端轻量渲染档位

#### A. Android 端启动体检（`WebViewHealthChecker.kt`）
- 调用 `WebViewCompat.getCurrentWebViewPackage(context)` 读取真实 WebView 包名与版本号，解析 Chromium 主版本号：
  - `>= 119`（`optimal`）：静默放行，全功能满血运行；
  - `111 ~ 118`（`polyfill`）：依靠 [android_server.py](file:///C:/Users/yuxin/code/diceframe-android/app/src/main/python/android_server.py) 同步注入的 ES2024 Polyfill 正常使用；
  - `< 111`（`outdated`）：首次启动（按当前 WebView 版本号去重，不重复骚扰）弹出非阻断友好提示，说明 Tailwind v4 / 现代 JS 在旧内核可能出现样式异常，并提供一键跳转系统应用商店更新 WebView（支持 `market://details?id=...` 兜底常见国产应用市场）。

#### B. `frontend-v3` 轻量性能模式（后续主仓对接）
- 提供「轻量视觉模式」开关：收敛重度 `backdrop-filter: blur()` 与全屏动态氛围动效、长对局时间线默认折叠早期回合、Three.js 3D 骰子可选 2D 轻量降级。

---

### 模块 2：3 档自适应 HD 震动引擎（`HapticsManager.kt`）

对标 Switch HD 震动的物理颗粒感，采用 **Android 原生 3 档硬件自动分级**（零闭源商业 SDK 依赖），统一承接 11 种跑团语义事件（优先级由强到弱：`fumble` > `critical` > `damage` > `check-fail` > `check-pass` > `combat` > `dice` > `reward` > `decision` > `submit` > `select`）：

| 档位 | 触发条件 | 实现方式 | 典型跑团物理手感 |
|---|---|---|---|
| **Tier 1 · `hd_primitives`** | Android 11+ (API 30+) 且硬件支持对应 `PRIMITIVE_*` | `VibrationEffect.startComposition()` 组合硬件精密原语（`TICK` / `LOW_TICK` / `CLICK` / `THUD` / `SPIN` / `QUICK_RISE` / `SLOW_RISE` / `QUICK_FALL`），逐原语精调 `0.0–1.0` 力度与毫秒间隔 | 🎲 `dice`：渐慢衰减的四连弹跳滚停感<br>✨ `critical`：蓄力拉升→清脆绽放→重击收尾<br>💀 `fumble`：重击→旋转撕裂→下坠感<br>🩸 `damage`：沉闷重击 + 余震衰减 |
| **Tier 2 · `amplitude_waveform`** | API 26+ 且 `vibrator.hasAmplitudeControl()` | `VibrationEffect.createWaveform(timings, amplitudes, -1)` | 通过逐拍振幅衰减（如 `190 → 130 → 75 → 40`）模拟弹跳和重轻拍 |
| **Tier 3 · `basic_duration`** | 老式转子马达（不支持调幅） | `VibrationEffect.createWaveform(timings, -1)` | 短促克制的节奏脉冲，避免嗡嗡拖泥带水 |

- **实现细节**：
  - API 31+ 使用 `VibratorManager.defaultVibrator`，API 26–30 使用 `Vibrator`；
  - 对每个事件先逐项校验 `vibrator.areAllPrimitivesSupported(...)`，即使厂商只实现了部分原语也能按事件独立降级到 Tier 2，不会因缺失某个原语崩溃；
  - 所有震动调用包 `runCatching`，无马达/静音限制时静默不报错；
  - `DF` 浮标菜单内置「触觉反馈（HD 震动试震与开关）」，在 `frontend-v3` 尚未接入前即可在真机上逐一试震验收全部 11 种手感。

---

### 模块 3：原生扫码（CameraX + ZXing 零 GMS + 相册识码 + Deep Link）

#### 选型与依赖
- **零 GMS 依赖**：使用 `androidx.camera`（CameraX）+ `com.google.zxing:core`（约 500 KB，100% 离线，华米 OV 全机型通吃）；
- **独立全屏 Activity（`QrScanActivity.kt`）**：返回键、横竖屏、相机 Surface 生命周期彻底独立，不出现浮层撕裂；
- **防误扫与防重放**：
  - ZXing 仅解码 `BarcodeFormat.QR_CODE`；
  - `AtomicBoolean` 单次命中自锁，防止连续帧对一次性配对码重复发起兑换导致第二次 401；
  - 命中后自动触发一次 `submit` 轻震反馈。
- **相册识码（脱离相机权限）**：
  - 底部居中常驻「从相册识别」入口，使用系统 Photo Picker（`ActivityResultContracts.PickVisualMedia`），**拒绝相机权限仍可正常识别微信/QQ 群聊截图**；
  - 解码前按 `inSampleSize` 缩放图片至长边 ≤ 1600px，防止高像素截图 OOM。

#### 4 类码分流协议（`QrLinkParser.kt` + `PairingClient.kt`）

| 扫码载荷格式 | 识别结果与处理动作 |
|---|---|
| `diceframe://pair?s=<url>&c=<code>` | 后台调 `POST <url>/api/pairing/claim`（携带持久化 `install_id` 与设备型号，老服务端报 `INSTALL_ID_INVALID` / `INSTALL_ID_IN_USE` 时自动降级无 `install_id` 重试）换取 `device_token`；按精确 Origin 持久化保存，弹窗二选一：**① 立即连入该服务器游玩**（同源安全注入 `trpg_access_token`）或 **② 仅保存为配对节点（留在本机，后续用于同步）** |
| `http(s)://.../#/join?...`（含 `share` / `seat`） | 询问/直接切远程模式打开该入座链接 |
| P2P 房间链接（`#/peer/...` 或 `?peer=`） | 留在**本机全量引擎**，直接在当前 WebView 跳至对应路由 |
| 其他 `http(s)://` 地址 | 确认后切换至该远程服务器 |

- 同时在 `AndroidManifest.xml` 注册 `diceframe://pair` 的 `ACTION_VIEW` Deep Link Intent Filter，支持从系统相机或聊天软件直接拉起。

---

### 模块 4：车卡流转（M2–M3，三层全路径，不维护第二套 SQLite）

1. **路径 A · 跨 Origin 本机角色卡库桥（M2）**：
   - 真相源即本机 `filesDir/diceframe_data/character_cards.json`；
   - **单写者约束**：本机引擎运行态走 loopback HTTP API（带本地 owner token）；仅当切到远程模式且 `DiceFrameService` 已停止时，Kotlin 才允许直接读取或用「临时文件 + 原子 `renameTo`」写入 `character_cards.json`，彻底杜绝并发写损坏；
   - `frontend-v3` 在远程入座页自动聚合手机本机卡库，结团后可一键把成长后的角色卡存回手机。
2. **路径 B · 系统分享与外部文件导入（M2）**：
   - `shareFile` 走 `FileProvider` + `Intent.ACTION_SEND` 一键发给微信/QQ；
   - `MainActivity` 接收外部 `.json` / 酒馆 PNG 卡（`ACTION_VIEW` / `ACTION_SEND`，限制 ≤ 8MB）投递 `incoming_file` 事件导入。
3. **路径 C · 手机本机 ↔ PC / 云服务器双向同步（M3）**：
   - 复用主仓已有的 `/api/content/import/preview|commit`、`/export`、`/status`、`/list` 与扫码换得的 `device_token + install_id`；
   - 由**本机 Python 后端作为 HTTP Client** 请求远端服务器，彻底免疫浏览器 CORS，且 PC ↔ 云服务器双机用户同样受益。

---

### 模块 5：局域网原生录音桥（M2）

- 解决远程连局域网明文 HTTP（如 `http://192.168.1.5:18000`）时 WebView 禁用 `getUserMedia` 的痛点；
- Android 端 `NativeAudioRecorder.kt` 绑定前台 `MainActivity` 生命周期（避免触发 Android 14+ `FOREGROUND_SERVICE_TYPE_MICROPHONE` 限制），使用 `MediaRecorder` 录制 `MPEG_4 / AAC`（16kHz / 单声道 / 32kbps，单次上限 120s），实时回调 `audio_level` 音量振幅，停止后回传 Base64 音频并立刻删除临时文件，由 `frontend-v3` 经现有 `/api/asr/test` 或 `/transcription` 转写。

---

### 模块 6：NFC 近场通信（M4，实体卡 + 手机碰一碰）

> Android 10+ 已移除旧版 Android Beam，因此采用现代双轨方案：

1. **实体 NFC 标签读写（NTAG215/216）**：
   - 写入标准 NDEF External Record（`urn:nfc:ext:diceframe.app:card`）+ 兜底 URI，支持实体角色卡（精简属性 / 拉取码）与面团私密线索卡；
   - 读取统一采用前台 `NfcAdapter.enableReaderMode`（避开 Android 12+ `PendingIntent` 可变性坑，不弹系统杂乱菜单）。
2. **手机 ↔ 手机「碰一碰」（HCE + ReaderMode ISO-DEP 分包）**：
   - 发送方打开分享弹窗时激活自定义 AID 的 `HostApduService` 并调用 `CardEmulation.setPreferredService(activity, ...)`（**防止被华为钱包/小米钱包/门禁卡抢占**），关闭弹窗或 60s 超时自动注销释放；
   - 接收方前台 `enableReaderMode` 走 ISO-DEP APDU 分包（每帧 ~240B），0.5 秒内离线传完几十 KB 完整角色卡 JSON；
   - 不支持 NFC 或对方为 iPhone 时，同弹窗一键降级为二维码或系统分享。

---

### 模块 7：摇一摇掷骰子（M4，传感器 + HD 震动联动）

- 优先使用 `Sensor.TYPE_LINEAR_ACCELERATION`（自动剔除重力），按需激活（仅前端存在待掷骰检定卡/自由掷骰窗时开启，`onPause` 立即注销，零后台耗电）；
- 两段状态机：摇晃中高频触发轻度 `TICK` 模拟骰盅碰撞 + 推送 `shake_progress` 驱动骰子抖动；静止 350ms 触发 `shake_commit`（带 1.5s 冷却锁防重复提交），出目后按结果联动大成功/大失败 HD 震动。

---

### 模块 8：PC 调试为主下的移动端交互防退化（M3 主仓落地）

1. **组件层输入能力分流**：统一用 `@media (hover: hover) and (pointer: fine)` 与 `@media (pointer: coarse)`，消除仅靠 hover 可见的功能按钮/提示，触屏下按钮热区经透明 `::after` 扩至 `44×44px`，窄屏 `DfModal` 自动转为底抽屉，画布统一走 Pointer Events + `touch-action: none`，全屏高度统一 `100dvh`。
2. **自动化防线**：
   - `frontend-v3/playwright.config.ts` 增加 `mobile-android-zh-CN`（`Pixel 7` + `hasTouch: true`）回归核心路径并校验无横向溢出；
   - `scripts/audit_v3_design_system.py` 新增 ratchet 护栏拦截无触屏兜底的 `group-hover:opacity-100`、裸写 `100vh` 与直接 `mousedown`。

---

## 4. 关键工程注意事项与避坑清单

1. **线程模型**：`@JavascriptInterface` 跑在 `JavaBridge` 线程，所有 UI/WebView 操作必须切回 `runOnUiThread`；所有磁盘 IO、图片解码、网络请求必须进 `ioExecutor`。
2. **`WebViewCompat` 特性探测**：永远先 `WebViewFeature.isFeatureSupported(...)` + `runCatching`，绝不假设国产魔改 ROM 100% 实现边界接口；不碰需 Chromium 116+ 的 `ArrayBuffer` 通道。
3. **文件并发安全**：`character_cards.json` 严格保证单写者（本机运行期走 HTTP API，远程停机期才原子文件替换）。
4. **权限最小化**：录音绑定前台 `MainActivity`；相册识码走系统 Photo Picker（不申请全局读写相册权限）；NFC HCE 仅在分享窗打开期间激活并抢占前台优先权，关闭即释放。
5. **跨端兼容**：`frontend-v3` 按 `capabilities` 特性探测调用，桥接 JSON 字段只增不删。

---

## 5. 分期实施路线图

| 阶段 | 核心交付 | 涉及仓库 | 验收目标 |
|---|---|---|---|
| **M1（本轮）· 适配层地基** | 纯 AndroidX `WebViewCompat.addWebMessageListener` 通信底座 + Origin 白名单、WebView 内核体检、**3 档自适应 HD 震动引擎（含试震面板）**、**CameraX + ZXing 原生扫码（含相册识码、配对兑换、`diceframe://pair` Deep Link）** | `diceframe-android` | APK 编译与单测通过；真机可在 `DF` 菜单体验全部 11 种 HD 震动、扫码配对免密连入远程/识别群聊截图、查看 WebView 健康度；`window.__DF_ANDROID__`（`postMessage`）契约就绪待主仓接入 |
| **M2 · 破除限制 + 车卡桥** | 局域网原生录音桥、跨 Origin 本机角色卡库桥、系统文件分享与外部打开导入 + 主仓前端接入 M1/M2 | `diceframe-android` + `diceframe` | 局域网 HTTP 语音输入畅通；本机车卡→远程入座直接选卡→结团存回本机；微信互传卡一键导入 |
| **M3 · 节点同步 + 防退化** | 本机↔远端节点 `/api/content/*` 双向同步、Playwright `mobile-android` 触控 E2E、设计系统移动端护栏 | `diceframe` | 手机本机与 PC 服务端角色卡/世界书无 CORS 双向同步；CI 自动守住移动端触控回归 |
| **M4 · 移动物理玩法** | 摇一摇掷骰子、NFC 实体卡读写（NTAG）+ 手机碰一碰（HCE + ReaderMode） | `diceframe-android` + `diceframe` | 摇手机出目联动 HD 震动；两台安卓机贴一下离线传完整角色卡；实体 NFC 卡一碰入座/解锁线索 |
