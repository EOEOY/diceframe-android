package com.diceframe.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.diceframe.app.capabilities.CapabilityCatalog
import com.diceframe.app.capabilities.CapabilityDependencies
import com.diceframe.app.capabilities.CoreHostActions
import com.diceframe.app.capabilities.NfcCapability
import com.diceframe.app.capabilities.ShakeDiceCapability
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : AppCompatActivity(), CoreHostActions {

    private lateinit var rootContainer: FrameLayout
    private lateinit var webView: WebView
    private lateinit var overlayView: LinearLayout
    private lateinit var statusTitle: TextView
    private lateinit var statusSubtitle: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var errorScroll: ScrollView
    private lateinit var errorText: TextView
    private lateinit var retryButton: Button
    private lateinit var scanButton: Button
    private lateinit var remoteButton: Button
    private lateinit var floatingControlButton: FloatingControlButton

    private lateinit var hostPrefs: HostPrefs
    private lateinit var hapticsManager: HapticsManager
    private lateinit var webViewHealth: WebViewHealthInfo
    private lateinit var nativeAudioRecorder: NativeAudioRecorder
    private lateinit var localCardVault: LocalCardVaultBridge
    private lateinit var shakeDiceDetector: ShakeDiceDetector
    private lateinit var nfcController: NfcController
    private lateinit var bridgeHost: AndroidBridgeHost
    private var shakeTestProgress: DfSheetDialog.ProgressHandle? = null
    private var nfcSessionProgress: DfSheetDialog.ProgressHandle? = null
    private var controlCenterDialog: Dialog? = null
    private var legacyCompatScriptHandler: ScriptHandler? = null
    private val pageThemeScript by lazy { assets.open("webview-theme.js").bufferedReader().use { it.readText() } }

    private val uiHandler = Handler(Looper.getMainLooper())
    private val dimFloatingButtonRunnable = Runnable {
        if (::floatingControlButton.isInitialized) {
            floatingControlButton.animate()
                .alpha(FLOATING_IDLE_ALPHA)
                .setDuration(420L)
                .start()
        }
    }

    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var pendingWebPermission: PermissionRequest? = null
    private var pendingNativeAudioPermCallback: ((Boolean) -> Unit)? = null
    private var pendingInstallApk: File? = null
    private var pendingJsQrResponder: BridgeResponder? = null
    private var pendingForceTokenOrigin: String? = null
    private val injectedTokenOrigins = mutableSetOf<String>()

    private var loadedOrigin: String = ""
    private var activeLocalOrigin: String = ""
    private var pageIsLight = false
    private var pendingPeerRouteHash: String? = null
    @Volatile
    private var availableRelease: AndroidReleaseInfo? = null

    private val legacyPrefs by lazy { getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "diceframe-ui-io").apply { isDaemon = true }
    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = fileChooserCallback
        fileChooserCallback = null
        if (callback == null) return@registerForActivityResult
        val data = result.data
        val uris = if (result.resultCode == RESULT_OK && data?.clipData != null) {
            val clip = data.clipData!!
            Array(clip.itemCount) { i -> clip.getItemAt(i).uri }
        } else {
            WebChromeClient.FileChooserParams.parseResult(result.resultCode, data)
        }
        callback.onReceiveValue(uris)
    }

    private val qrScanLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val jsResponder = pendingJsQrResponder
        pendingJsQrResponder = null

        val raw = if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getStringExtra(QrScanActivity.EXTRA_RESULT_RAW).orEmpty().trim()
        } else {
            ""
        }
        val fromAlbum = result.data?.getBooleanExtra(QrScanActivity.EXTRA_RESULT_FROM_ALBUM, false) ?: false

        if (jsResponder != null) {
            val parsed = if (raw.isNotEmpty()) QrLinkParser.parse(raw) else null
            val payload = JSONObject().apply {
                put("cancelled", raw.isEmpty())
                put("raw", raw)
                put("from_album", fromAlbum)
                put("parsed_type", parsedTypeName(parsed))
            }
            jsResponder.ok(payload)
            return@registerForActivityResult
        }

        if (raw.isNotEmpty()) {
            handleScannedOrDeepLinkPayload(raw)
        }
    }

    private val audioPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val req = pendingWebPermission
        pendingWebPermission = null
        if (req != null) {
            if (granted) req.grant(req.resources) else req.deny()
        }
        val nativeCb = pendingNativeAudioPermCallback
        pendingNativeAudioPermCallback = null
        nativeCb?.invoke(granted)
    }

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* optional */ }

    private val stateListener: (ServerSnapshot) -> Unit = { snap ->
        if (!hostPrefs.isRemoteMode) {
            renderLocalSnapshot(snap)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        HostStrings.init(this)
        hostPrefs = HostPrefs(this)
        hapticsManager = HapticsManager(this, hostPrefs)
        webViewHealth = WebViewHealthChecker.inspect(this)
        localCardVault = LocalCardVaultBridge(
            dataDir = DiceFrameService.dataDirFor(this),
            localServerUrlProvider = {
                val snap = ServerStateBus.current
                if (snap.phase == ServerPhase.READY && snap.url.isNotBlank()) snap.url else null
            },
        )
        nativeAudioRecorder = NativeAudioRecorder(
            context = this,
            ioExecutor = ioExecutor,
            onLevelUpdate = { level, elapsedMs ->
                if (::bridgeHost.isInitialized) {
                    bridgeHost.dispatchEvent(
                        "audio_level",
                        JSONObject().apply {
                            put("level", level)
                            put("elapsed_ms", elapsedMs)
                        },
                    )
                }
            },
            onAutoStopped = { result ->
                if (::bridgeHost.isInitialized) {
                    result.onSuccess { audio ->
                        bridgeHost.dispatchEvent("audio_auto_stopped", audio.toJson())
                    }.onFailure { err ->
                        bridgeHost.dispatchEvent(
                            "audio_auto_stopped",
                            JSONObject().put("error", err.message ?: "录音自动停止失败"),
                        )
                    }
                }
            },
        )
        shakeDiceDetector = ShakeDiceDetector(this) { signal ->
            runOnUiThread {
                val cap = if (::bridgeHost.isInitialized) {
                    bridgeHost.registry.modules().filterIsInstance<ShakeDiceCapability>().firstOrNull()
                } else {
                    null
                }
                cap?.handleSensorSignal(signal)
                if (shakeTestProgress != null) {
                    when (signal) {
                        is ShakeSignal.Progress -> {
                            shakeTestProgress?.updateMessage(
                                String.format(Locale.ROOT, "感受到骰子摇晃…（峰值 %.1f m/s²）", signal.peakAccel)
                            )
                        }
                        is ShakeSignal.Commit -> {
                            shakeDiceDetector.setArmed(false)
                            shakeTestProgress?.dismiss()
                            shakeTestProgress = null
                            val rolled = (1..20).random()
                            if (rolled == 20) hapticsManager.playEvent("critical", force = true)
                            else if (rolled == 1) hapticsManager.playEvent("fumble", force = true)
                            DfSheetDialog.showConfirm(
                                activity = this,
                                title = "摇骰出目：d20 = $rolled",
                                message = String.format(
                                    Locale.ROOT,
                                    "峰值加速度：%.1f m/s²\n持续时长：%d ms\n\n摇一摇传感器与 HD 震动联动正常！",
                                    signal.peakAccel,
                                    signal.durationMs,
                                ),
                                positiveText = "再摇一次",
                                onPositive = { launchShakeTestSession() },
                                negativeText = HostStrings.t("close"),
                            )
                        }
                    }
                }
            }
        }
        nfcController = NfcController(
            activity = this,
            ioExecutor = ioExecutor,
            haptics = hapticsManager,
            onPayloadReceived = { envelope, source ->
                nfcSessionProgress?.dismiss()
                nfcSessionProgress = null
                val cap = if (::bridgeHost.isInitialized) {
                    bridgeHost.registry.modules().filterIsInstance<NfcCapability>().firstOrNull()
                } else {
                    null
                }
                cap?.emitPayloadReceived(envelope, source)
                handleNativeNfcEnvelope(envelope, source)
            },
            onWriteCompleted = { res ->
                nfcSessionProgress?.dismiss()
                nfcSessionProgress = null
                val cap = if (::bridgeHost.isInitialized) {
                    bridgeHost.registry.modules().filterIsInstance<NfcCapability>().firstOrNull()
                } else {
                    null
                }
                cap?.emitWriteCompleted(res)
                res.onSuccess { bytes ->
                    Toast.makeText(this, "NFC 实体卡写入成功（$bytes 字节）", Toast.LENGTH_LONG).show()
                }.onFailure { err ->
                    DfSheetDialog.showConfirm(
                        activity = this,
                        title = "NFC 写入失败",
                        message = err.message ?: HostStrings.t("unknown_error"),
                        positiveText = HostStrings.t("ok"),
                        danger = true,
                    )
                }
            },
            onHceSent = { label ->
                nfcSessionProgress?.dismiss()
                nfcSessionProgress = null
                val cap = if (::bridgeHost.isInitialized) {
                    bridgeHost.registry.modules().filterIsInstance<NfcCapability>().firstOrNull()
                } else {
                    null
                }
                cap?.emitHceSent(label)
                Toast.makeText(
                    this,
                    if (label.isNotBlank()) "碰一碰发送完成：$label" else "NFC 碰一碰发送完成",
                    Toast.LENGTH_LONG,
                ).show()
            },
            onSessionError = { errMsg ->
                val cap = if (::bridgeHost.isInitialized) {
                    bridgeHost.registry.modules().filterIsInstance<NfcCapability>().firstOrNull()
                } else {
                    null
                }
                cap?.emitError(errMsg)
                Toast.makeText(this, errMsg, Toast.LENGTH_LONG).show()
            },
            onSessionEnded = { previousMode, reason ->
                nfcSessionProgress?.dismiss()
                nfcSessionProgress = null
                val cap = if (::bridgeHost.isInitialized) {
                    bridgeHost.registry.modules().filterIsInstance<NfcCapability>().firstOrNull()
                } else {
                    null
                }
                cap?.emitSessionEnded(previousMode, reason)
            },
        )

        configureImmersiveSystemBars()
        buildLayout()
        applySystemBarInsets()
        configureWebView()
        setupBackNavigation()
        requestOptionalNotificationPermission()
        maybeWarnOutdatedWebView()

        if (hostPrefs.isRemoteMode) {
            openRemoteServer(hostPrefs.remoteUrl)
        } else {
            ServerStateBus.subscribe(stateListener)
            DiceFrameService.start(this)
        }

        scheduleSilentUpdateCheck()
        if (intent != null && !bridgeHost.onNewIntent(intent)) {
            handleIncomingIntent(intent)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!bridgeHost.onNewIntent(intent)) {
            handleIncomingIntent(intent)
        }
    }

    override fun onResume() {
        super.onResume()
        bridgeHost.onResume()
        val pendingApk = pendingInstallApk
        if (pendingApk != null && pendingApk.isFile && AppUpdater.canRequestInstallPackages(this)) {
            pendingInstallApk = null
            AppUpdater.launchApkInstaller(this, pendingApk)
        }
    }

    override fun onPause() {
        shakeTestProgress?.dismiss()
        shakeTestProgress = null
        nfcSessionProgress?.dismiss()
        nfcSessionProgress = null
        bridgeHost.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        val pendingAudioCb = pendingNativeAudioPermCallback
        pendingNativeAudioPermCallback = null
        pendingAudioCb?.invoke(false)
        runCatching { legacyCompatScriptHandler?.remove() }
        legacyCompatScriptHandler = null
        bridgeHost.onDestroy()
        uiHandler.removeCallbacks(dimFloatingButtonRunnable)
        ServerStateBus.unsubscribe(stateListener)
        ioExecutor.shutdownNow()
        webView.destroy()
        super.onDestroy()
    }

    // --- CoreHostActions ---

    override fun onCheckApkUpdate() = checkForApkUpdate(silent = false)

    override fun onOpenHostMenu() = showControlCenter()

    override fun onRestartApp() {
        if (hostPrefs.isRemoteMode) {
            webView.reload()
        } else {
            loadedOrigin = ""
            ServerStateBus.subscribe(stateListener)
            DiceFrameService.restart(this)
        }
    }

    override fun onResetUiBundle() = confirmResetUiBundle()

    override fun onOpenHandoffSync() = openUnifiedHandoffPage()

    override fun onSaveBase64File(filename: String, mimeType: String, base64Data: String) {
        NativeFileExporter.saveBase64Async(
            activity = this,
            executor = ioExecutor,
            rawFilename = filename,
            rawMimeType = mimeType,
            base64Data = base64Data,
        )
    }

    override fun onSyncSystemBars(bgHex: String, isLight: Boolean) =
        applyDynamicSystemBarTheme(PageThemeSnapshot(bgHex = bgHex, isLight = isLight))

    override fun onSyncPageTheme(theme: PageThemeSnapshot) =
        applyDynamicSystemBarTheme(theme)

    override fun onSyncLocale(locale: String) {
        HostStrings.setLocale(applicationContext, locale)
        runOnUiThread {
            if (::floatingControlButton.isInitialized) {
                floatingControlButton.contentDescription = HostStrings.t("cc_cdesc")
            }
        }
    }

    // --- System Bars & Layout ---

    @Suppress("DEPRECATION")
    private fun configureImmersiveSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
    }

    private fun applyDynamicSystemBarTheme(theme: PageThemeSnapshot) {
        val parsed = runCatching { Color.parseColor(theme.bgHex) }.getOrNull() ?: return
        pageIsLight = theme.isLight
        DfSheetDialog.setPageTheme(theme)
        rootContainer.setBackgroundColor(parsed)
        floatingControlButton.applyTheme(theme)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = theme.isLight
            isAppearanceLightNavigationBars = theme.isLight
        }
    }

    private fun buildLayout() {
        rootContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#120F0C"))
        }

        webView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
            visibility = View.INVISIBLE
        }
        rootContainer.addView(webView)

        overlayView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(36), dp(24), dp(24))
            setBackgroundColor(Color.parseColor("#120F0C"))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }

        statusTitle = TextView(this).apply {
            text = "DiceFrame"
            textSize = 24f
            setTextColor(Color.parseColor("#D8AD52"))
            gravity = Gravity.CENTER
        }
        overlayView.addView(statusTitle)

        statusSubtitle = TextView(this).apply {
            text = HostStrings.t("preparing_env")
            textSize = 14f
            setTextColor(Color.parseColor("#A69B8A"))
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(16))
        }
        overlayView.addView(statusSubtitle)

        progressBar = ProgressBar(this)
        overlayView.addView(progressBar)

        errorText = TextView(this).apply {
            textSize = 11f
            setTextColor(Color.parseColor("#FCA5A5"))
            setTextIsSelectable(true)
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        errorScroll = ScrollView(this).apply {
            visibility = View.GONE
            setBackgroundColor(Color.parseColor("#1A1510"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ).apply {
                topMargin = dp(12)
                bottomMargin = dp(12)
            }
            addView(errorText)
        }
        overlayView.addView(errorScroll)

        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, 0)
        }

        retryButton = Button(this).apply {
            text = HostStrings.t("retry_start")
            visibility = View.GONE
            setOnClickListener {
                loadedOrigin = ""
                DiceFrameService.restart(this@MainActivity)
            }
        }
        buttonRow.addView(retryButton)

        scanButton = Button(this).apply {
            text = "扫一扫"
            setOnClickListener { launchQrScanner() }
        }
        buttonRow.addView(scanButton)

        remoteButton = Button(this).apply {
            text = HostStrings.t("control_or_remote")
            setOnClickListener { showControlCenter() }
        }
        buttonRow.addView(remoteButton)
        overlayView.addView(buttonRow)
        rootContainer.addView(overlayView)

        floatingControlButton = FloatingControlButton(this).apply {
            contentDescription = HostStrings.t("cc_cdesc")
            layoutParams = FrameLayout.LayoutParams(dp(42), dp(42), Gravity.CENTER_VERTICAL or Gravity.END).apply {
                marginEnd = dp(10)
            }

            installDraggableClick(this) {
                hapticsManager.playEvent("select")
                showControlCenter()
            }
            alpha = FLOATING_IDLE_ALPHA
        }
        rootContainer.addView(floatingControlButton)

        setContentView(rootContainer)
    }

    private fun applySystemBarInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { view, windowInsets ->
            val safeBars = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = windowInsets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(
                safeBars.left,
                safeBars.top,
                safeBars.right,
                maxOf(safeBars.bottom, ime.bottom),
            )
            windowInsets
        }
        ViewCompat.requestApplyInsets(rootContainer)
    }

    private fun wakeFloatingButton(autoDimDelayMs: Long = FLOATING_IDLE_DELAY_MS) {
        uiHandler.removeCallbacks(dimFloatingButtonRunnable)
        if (::floatingControlButton.isInitialized) {
            floatingControlButton.animate().cancel()
            floatingControlButton.animate()
                .alpha(FLOATING_ACTIVE_ALPHA)
                .setDuration(140L)
                .start()
            if (autoDimDelayMs > 0L) {
                uiHandler.postDelayed(dimFloatingButtonRunnable, autoDimDelayMs)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun installDraggableClick(target: View, onClick: () -> Unit) {
        var downRawX = 0f
        var downRawY = 0f
        var startTx = 0f
        var startTy = 0f
        var dragging = false
        val slop = dp(6).toFloat()

        target.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    wakeFloatingButton(autoDimDelayMs = 0L)
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startTx = v.translationX
                    startTy = v.translationY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
                        dragging = true
                    }
                    if (dragging) {
                        v.translationX = startTx + dx
                        v.translationY = startTy + dy
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    wakeFloatingButton()
                    if (!dragging) {
                        onClick()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    wakeFloatingButton()
                    true
                }
                else -> false
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.allowFileAccess = false
        settings.allowContentAccess = true
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        bridgeHost = AndroidBridgeHost(
            activity = this,
            webView = webView,
            prefs = hostPrefs,
            currentModeProvider = { if (hostPrefs.isRemoteMode) "remote" else "local" },
        )
        CapabilityCatalog.registerAll(
            registry = bridgeHost.registry,
            deps = CapabilityDependencies(
                activity = this,
                ioExecutor = ioExecutor,
                prefs = hostPrefs,
                haptics = hapticsManager,
                webViewHealth = webViewHealth,
                hostActions = this,
                openWebViewStore = {
                    WebViewHealthChecker.openWebViewStorePage(this, webViewHealth.packageName)
                },
                launchQrScan = { title, hint, responder ->
                    if (pendingJsQrResponder != null) {
                        responder.error("QR scanner already active")
                    } else {
                        pendingJsQrResponder = responder
                        launchQrScanner(title, hint)
                    }
                },
                audioRecorder = nativeAudioRecorder,
                ensureRecordAudioPermission = { onResult ->
                    ensureNativeRecordAudioPermission(onResult)
                },
                localCardVault = localCardVault,
                onNativeIncomingFile = { payload ->
                    handleNativeIncomingFile(payload)
                },
                shakeDiceDetector = shakeDiceDetector,
                nfcController = nfcController,
            ),
        )

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                if (uri.scheme.equals("diceframe", ignoreCase = true)) {
                    handleScannedOrDeepLinkPayload(uri.toString())
                    return true
                }
                val targetHost = uri.host.orEmpty()
                val currentHost = runCatching { Uri.parse(loadedOrigin).host.orEmpty() }.getOrDefault("")
                val isSameHost = targetHost == currentHost || targetHost == "127.0.0.1" || targetHost == "localhost"
                if (isSameHost || uri.scheme == "blob" || uri.scheme == "data") {
                    return false
                }
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                return true
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (::shakeDiceDetector.isInitialized && shakeTestProgress == null) {
                    shakeDiceDetector.setArmed(false)
                }
                if (::nfcController.isInitialized && nfcSessionProgress == null) {
                    nfcController.stopSession(reason = "page_navigation")
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val pageOrigin = OriginGuard.normalizeOrigin(url)
                if (legacyCompatScriptHandler == null && pageOrigin != null &&
                    pageOrigin == OriginGuard.normalizeOrigin(loadedOrigin)
                ) {
                    view?.evaluateJavascript(pageThemeScript, null)
                }
                if (hostPrefs.isRemoteMode && !url.isNullOrBlank()) {
                    maybeInjectPairedTokenForRemoteOrigin(url)
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?,
            ): Boolean {
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = filePathCallback
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    // Always allow */* so OEM Android file pickers never grey out .dfhandoff.zip / .json files.
                    type = "*/*"
                    if (fileChooserParams?.mode == FileChooserParams.MODE_OPEN_MULTIPLE) {
                        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    }
                }
                return try {
                    fileChooserLauncher.launch(intent)
                    true
                } catch (_: Throwable) {
                    fileChooserCallback = null
                    false
                }
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                if (request == null) return
                val needsAudio = request.resources.any { it == PermissionRequest.RESOURCE_AUDIO_CAPTURE }
                if (!needsAudio) {
                    request.deny()
                    return
                }
                val granted = ContextCompat.checkSelfPermission(
                    this@MainActivity,
                    Manifest.permission.RECORD_AUDIO,
                ) == PackageManager.PERMISSION_GRANTED
                if (granted) {
                    request.grant(request.resources)
                } else {
                    pendingWebPermission = request
                    audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
        }

        webView.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            if (url.startsWith("http://") || url.startsWith("https://")) {
                val filename = URLUtil.guessFileName(url, contentDisposition, mimeType)
                val cookies = CookieManager.getInstance().getCookie(url)
                val host = runCatching { Uri.parse(url).host.orEmpty() }.getOrDefault("")
                if (host == "127.0.0.1" || host == "localhost" || host == "::1") {
                    NativeFileExporter.downloadLocalUrlAsync(
                        activity = this,
                        executor = ioExecutor,
                        url = url,
                        userAgent = userAgent,
                        cookies = cookies,
                        fallbackFilename = filename,
                        rawMimeType = mimeType,
                    )
                    return@setDownloadListener
                }
                val req = DownloadManager.Request(Uri.parse(url)).apply {
                    setMimeType(mimeType)
                    addRequestHeader("User-Agent", userAgent)
                    if (!cookies.isNullOrBlank()) addRequestHeader("Cookie", cookies)
                    setTitle(filename)
                    setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, filename)
                }
                runCatching {
                    getSystemService(DownloadManager::class.java).enqueue(req)
                    Toast.makeText(this, HostStrings.t("download_started", filename), Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(this, HostStrings.t("download_failed_toast", it.message ?: ""), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.visibility == View.VISIBLE && webView.canGoBack()) {
                    webView.goBack()
                } else {
                    moveTaskToBack(true)
                }
            }
        })
    }

    // --- Local & Remote Mode Lifecycle ---

    private fun renderLocalSnapshot(snap: ServerSnapshot) {
        when (snap.phase) {
            ServerPhase.STOPPED, ServerPhase.EXTRACTING, ServerPhase.STARTING -> {
                overlayView.visibility = View.VISIBLE
                webView.visibility = View.INVISIBLE
                progressBar.visibility = View.VISIBLE
                errorScroll.visibility = View.GONE
                retryButton.visibility = View.GONE
                statusSubtitle.text = snap.message.ifBlank { HostStrings.t("starting_engine") }
            }
            ServerPhase.READY -> {
                overlayView.visibility = View.GONE
                webView.visibility = View.VISIBLE
                activeLocalOrigin = OriginGuard.normalizeOrigin(snap.url).orEmpty()
                updateBridgeAllowedOrigins(
                    OriginGuard.buildAllowedOrigins(localOrigin = activeLocalOrigin, remoteUrl = null)
                )

                val peerHash = pendingPeerRouteHash
                if (peerHash != null && activeLocalOrigin.isNotEmpty()) {
                    pendingPeerRouteHash = null
                    loadedOrigin = snap.url
                    webView.loadUrl("${snap.url.trimEnd('/')}/$peerHash")
                    return
                }

                if (loadedOrigin != snap.url) {
                    loadedOrigin = snap.url
                    val target = snap.bootstrapUrl.ifBlank { snap.url }
                    webView.loadUrl(target)
                }
            }
            ServerPhase.ERROR -> {
                overlayView.visibility = View.VISIBLE
                webView.visibility = View.INVISIBLE
                progressBar.visibility = View.GONE
                errorScroll.visibility = View.VISIBLE
                retryButton.visibility = View.VISIBLE
                statusSubtitle.text = snap.message
                errorText.text = snap.errorDetail
            }
        }
    }

    private fun openRemoteServer(url: String, forceInjectToken: Boolean = false) {
        val clean = url.trim().trimEnd('/')
        val origin = OriginGuard.normalizeOrigin(clean)
        if (origin == null) {
            hostPrefs.isRemoteMode = false
            ServerStateBus.subscribe(stateListener)
            DiceFrameService.start(this)
            return
        }
        ServerStateBus.unsubscribe(stateListener)
        DiceFrameService.stop(this)
        overlayView.visibility = View.GONE
        webView.visibility = View.VISIBLE
        loadedOrigin = origin
        if (forceInjectToken) {
            pendingForceTokenOrigin = origin
            injectedTokenOrigins.remove(origin)
        }
        updateBridgeAllowedOrigins(
            OriginGuard.buildAllowedOrigins(localOrigin = null, remoteUrl = origin)
        )
        webView.loadUrl(clean)
    }

    private fun maybeInjectPairedTokenForRemoteOrigin(currentUrl: String) {
        val origin = OriginGuard.normalizeOrigin(currentUrl) ?: return
        val expectedRemoteOrigin = OriginGuard.normalizeOrigin(loadedOrigin) ?: return
        if (origin != expectedRemoteOrigin) return
        val token = hostPrefs.getPairedTokenForUrl(origin) ?: return

        val force = pendingForceTokenOrigin == origin
        if (!force && injectedTokenOrigins.contains(origin)) return
        pendingForceTokenOrigin = null
        injectedTokenOrigins.add(origin)

        val tokenLit = JSONObject.quote(token)
        val js = if (force) {
            "(function(){try{var k='trpg_access_token';if(localStorage.getItem(k)!==$tokenLit){localStorage.setItem(k,$tokenLit);location.reload();}}catch(e){}})();"
        } else {
            "(function(){try{var k='trpg_access_token';if(!localStorage.getItem(k)){localStorage.setItem(k,$tokenLit);location.reload();}}catch(e){}})();"
        }
        webView.evaluateJavascript(js, null)
    }

    // --- QR Scanning, Deep Links & Device Pairing ---

    private fun handleIncomingIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme.equals("diceframe", ignoreCase = true)) {
            handleScannedOrDeepLinkPayload(data.toString())
        }
    }

    private fun launchQrScanner(title: String? = null, hint: String? = null) {
        val intent = Intent(this, QrScanActivity::class.java).apply {
            if (!title.isNullOrBlank()) putExtra(QrScanActivity.EXTRA_TITLE, title)
            if (!hint.isNullOrBlank()) putExtra(QrScanActivity.EXTRA_HINT, hint)
        }
        qrScanLauncher.launch(intent)
    }

    private fun handleScannedOrDeepLinkPayload(raw: String) {
        when (val parsed = QrLinkParser.parse(raw)) {
            is ParsedQrTarget.PairDevice -> confirmAndClaimPairing(parsed)
            is ParsedQrTarget.JoinRemoteGame -> confirmOpenRemoteJoin(parsed)
            is ParsedQrTarget.PeerRoom -> openPeerRoomOnLocalEngine(parsed)
            is ParsedQrTarget.RemoteServer -> confirmSwitchRemoteServer(parsed)
            is ParsedQrTarget.Unknown -> showUnknownQrDialog(raw)
        }
    }

    private fun confirmAndClaimPairing(target: ParsedQrTarget.PairDevice) {
        val progress = DfSheetDialog.showProgress(
            activity = this,
            title = "正在配对设备",
            message = "正在连接 ${target.baseUrl} 验证一次性配对码…",
        )
        val installId = hostPrefs.getOrCreateInstallId()
        ioExecutor.execute {
            val result = PairingClient.claim(
                baseUrl = target.baseUrl,
                code = target.code,
                installId = installId,
            )
            runOnUiThread {
                progress.dismiss()
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onFailure { err ->
                    hapticsManager.playEvent("check-fail")
                    DfSheetDialog.showConfirm(
                        activity = this,
                        title = "扫码配对失败",
                        message = "目标服务器：${target.baseUrl}\n\n原因：${err.message ?: HostStrings.t("unknown_error")}",
                        positiveText = "重新扫码",
                        onPositive = { launchQrScanner() },
                        negativeText = HostStrings.t("close"),
                        danger = true,
                    )
                }.onSuccess { outcome ->
                    hapticsManager.playEvent("check-pass")
                    hostPrefs.savePairedNode(
                        baseUrl = outcome.baseUrl,
                        deviceToken = outcome.deviceToken,
                        label = outcome.origin,
                    )
                    val note = buildString {
                        append("已成功获取设备令牌并绑定到：\n${outcome.baseUrl}\n")
                        if (outcome.replacedDeviceId.isNotBlank()) {
                            append("\n已自动替换该设备的旧配对记录。")
                        }
                        if (outcome.installIdFallbackUsed) {
                            append("\n（检测到旧版服务端，已兼容完成配对。）")
                        }
                        append("\n\n你可以立即切换连入该服务器游玩，或仅保存为配对节点留在本机引擎。")
                    }
                    DfSheetDialog.showConfirm(
                        activity = this,
                        title = "配对成功",
                        message = note,
                        positiveText = "立即连接游玩",
                        onPositive = {
                            hostPrefs.isRemoteMode = true
                            hostPrefs.remoteUrl = outcome.baseUrl
                            openRemoteServer(outcome.baseUrl, forceInjectToken = true)
                        },
                        negativeText = "仅保存节点",
                        onNegative = {
                            Toast.makeText(this, "已保存配对节点：${outcome.origin}", Toast.LENGTH_SHORT).show()
                        },
                    )
                }
            }
        }
    }

    private fun confirmOpenRemoteJoin(target: ParsedQrTarget.JoinRemoteGame) {
        val desc = buildString {
            append("识别到联机邀请链接：\n${target.baseUrl}")
            if (target.gameKey.isNotBlank()) append("\n房间：${target.gameKey}")
            if (target.hasSeatToken) append("\n包含专属席位接管凭证")
            append("\n\n是否切换到该远程服务器并进入入座页面？")
        }
        DfSheetDialog.showConfirm(
            activity = this,
            title = "加入远程对局",
            message = desc,
            positiveText = "立即进入",
            onPositive = {
                hostPrefs.isRemoteMode = true
                hostPrefs.remoteUrl = target.baseUrl
                openRemoteServer(target.fullUrl)
            },
            negativeText = HostStrings.t("cancel"),
        )
    }

    private fun openPeerRoomOnLocalEngine(target: ParsedQrTarget.PeerRoom) {
        Toast.makeText(this, "检测到 P2P 房间码，正在通过本机全量引擎打开…", Toast.LENGTH_SHORT).show()
        pendingPeerRouteHash = target.routeHash
        if (hostPrefs.isRemoteMode) {
            hostPrefs.isRemoteMode = false
            loadedOrigin = ""
            ServerStateBus.subscribe(stateListener)
            DiceFrameService.start(this)
        } else if (activeLocalOrigin.isNotEmpty()) {
            pendingPeerRouteHash = null
            webView.loadUrl("$activeLocalOrigin/${target.routeHash}")
        }
    }

    private fun confirmSwitchRemoteServer(target: ParsedQrTarget.RemoteServer) {
        DfSheetDialog.showConfirm(
            activity = this,
            title = "连接到服务器",
            message = "识别到地址：\n${target.fullUrl}\n\n是否以远程模式打开？",
            positiveText = HostStrings.t("remote_connect"),
            onPositive = {
                hostPrefs.isRemoteMode = true
                hostPrefs.remoteUrl = target.baseUrl
                openRemoteServer(target.fullUrl)
            },
            negativeText = HostStrings.t("cancel"),
        )
    }

    private fun showUnknownQrDialog(raw: String) {
        DfSheetDialog.showTextViewer(
            activity = this,
            title = "未识别为 DiceFrame 链接",
            content = raw,
            monospace = false,
            actionText = "复制内容",
            onAction = {
                val cm = getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("diceframe-qr", raw))
                Toast.makeText(this, HostStrings.t("copied"), Toast.LENGTH_SHORT).show()
            },
        )
    }

    private fun parsedTypeName(parsed: ParsedQrTarget?): String = when (parsed) {
        is ParsedQrTarget.PairDevice -> "pair_device"
        is ParsedQrTarget.JoinRemoteGame -> "join_remote_game"
        is ParsedQrTarget.PeerRoom -> "peer_room"
        is ParsedQrTarget.RemoteServer -> "remote_server"
        is ParsedQrTarget.Unknown -> "unknown"
        null -> "none"
    }

    // --- Control Center Sheet ---

    private fun dismissControlCenter(animate: Boolean = true) {
        val dialog = controlCenterDialog
        controlCenterDialog = null
        runCatching {
            if (animate) dialog?.cancel() else dialog?.dismiss()
        }
    }

    private fun showControlCenter() {
        dismissControlCenter(animate = false)
        val subtitle = if (hostPrefs.isRemoteMode) {
            HostStrings.t("cc_sub_remote", hostPrefs.remoteUrl)
        } else {
            val snap = ServerStateBus.current
            HostStrings.t("cc_sub_local", BuildConfig.VERSION_NAME, snap.url.ifBlank { HostStrings.t("cc_starting") })
        }
        val foundUpdate = availableRelease
        val hasNew = foundUpdate != null && foundUpdate.versionCode > BuildConfig.VERSION_CODE
        val updateBadge = if (hasNew) {
            HostStrings.t("cc_update_badge_new")
        } else {
            "v${BuildConfig.VERSION_NAME}"
        }

        val connectSection = DfSheetDialog.ControlSection(
            title = HostStrings.t("cc_section_connect"),
            rows = listOf(
                DfSheetDialog.ActionItem(
                    title = HostStrings.t("cc_scan_title"),
                    subtitle = HostStrings.t("cc_scan_sub"),
                    badge = HostStrings.t("cc_scan_badge"),
                    accent = true,
                    closePanelOnClick = true,
                ) { launchQrScanner() },
                DfSheetDialog.ActionItem(
                    title = HostStrings.t("cc_handoff_title"),
                    subtitle = HostStrings.t("cc_handoff_sub"),
                    badge = HostStrings.t("cc_handoff_badge"),
                    accent = true,
                    closePanelOnClick = true,
                ) { openUnifiedHandoffPage() },
            ),
            tiles = listOf(
                DfSheetDialog.TileItem(
                    title = if (hostPrefs.isRemoteMode) HostStrings.t("cc_tile_back_local") else HostStrings.t("cc_tile_remote"),
                    subtitle = {
                        if (hostPrefs.isRemoteMode) HostStrings.t("cc_tile_back_local_sub") else HostStrings.t("cc_tile_remote_sub")
                    },
                    closePanelOnClick = hostPrefs.isRemoteMode,
                ) {
                    if (hostPrefs.isRemoteMode) {
                        hostPrefs.isRemoteMode = false
                        loadedOrigin = ""
                        ServerStateBus.subscribe(stateListener)
                        DiceFrameService.start(this)
                    } else {
                        promptRemoteUrlDialog()
                    }
                },
                DfSheetDialog.TileItem(
                    title = HostStrings.t("cc_tile_paired"),
                    subtitle = { HostStrings.t("cc_tile_paired_sub", hostPrefs.listPairedNodes().size) },
                ) { showPairedNodesSheet() },
            ),
        )

        val deviceSection = DfSheetDialog.ControlSection(
            title = HostStrings.t("cc_section_device"),
            tiles = listOf(
                DfSheetDialog.TileItem(
                    title = HostStrings.t("cc_tile_haptics"),
                    subtitle = {
                        if (hapticsManager.isEnabled) {
                            HostStrings.t("cc_tile_haptics_on", hapticsManager.tier.wireValue)
                        } else {
                            HostStrings.t("cc_tile_haptics_off")
                        }
                    },
                ) { showHapticsTestSheet() },
                DfSheetDialog.TileItem(
                    title = HostStrings.t("cc_tile_shake"),
                    subtitle = {
                        when {
                            !shakeDiceDetector.isHardwareAvailable -> HostStrings.t("cc_tile_shake_no_sensor")
                            hostPrefs.shakeDiceEnabled -> HostStrings.t("cc_tile_shake_on")
                            else -> HostStrings.t("cc_tile_shake_off")
                        }
                    },
                ) { showShakeDiceSheet() },
                DfSheetDialog.TileItem(
                    title = HostStrings.t("cc_tile_nfc"),
                    subtitle = {
                        when {
                            !nfcController.isSupported -> HostStrings.t("cc_tile_nfc_unsupported")
                            !nfcController.isEnabled -> HostStrings.t("cc_tile_nfc_disabled")
                            else -> HostStrings.t("cc_tile_nfc_ready")
                        }
                    },
                ) { showNfcToolsSheet() },
                DfSheetDialog.TileItem(
                    title = HostStrings.t("cc_tile_cards"),
                    subtitle = { HostStrings.t("cc_tile_cards_sub") },
                ) { showLocalCardVaultSheet() },
            ),
        )

        val systemSection = DfSheetDialog.ControlSection(
            title = HostStrings.t("cc_section_system"),
            rows = listOf(
                DfSheetDialog.ActionItem(
                    title = HostStrings.t("cc_update_title"),
                    subtitle = if (hasNew && foundUpdate != null) {
                        HostStrings.t("cc_update_sub_new", foundUpdate.versionName)
                    } else {
                        HostStrings.t("cc_update_sub_default")
                    },
                    badge = updateBadge,
                    accent = hasNew,
                ) { checkForApkUpdate(silent = false) },
            ),
            tiles = listOf(
                DfSheetDialog.TileItem(
                    title = HostStrings.t("cc_tile_webview"),
                    subtitle = {
                        if (webViewHealth.chromeMajor > 0) {
                            HostStrings.t("cc_tile_webview_status", webViewHealth.chromeMajor, webViewHealth.status.wireValue)
                        } else {
                            HostStrings.t("cc_tile_webview_sub")
                        }
                    },
                ) { showWebViewHealthDialog() },
                DfSheetDialog.TileItem(
                    title = HostStrings.t("cc_tile_reload"),
                    subtitle = { HostStrings.t("cc_tile_reload_sub") },
                    closePanelOnClick = true,
                ) { webView.reload() },
                DfSheetDialog.TileItem(
                    title = HostStrings.t("cc_tile_restart"),
                    subtitle = { HostStrings.t("cc_tile_restart_sub") },
                    closePanelOnClick = true,
                ) {
                    hostPrefs.isRemoteMode = false
                    loadedOrigin = ""
                    ServerStateBus.subscribe(stateListener)
                    DiceFrameService.restart(this)
                },
                DfSheetDialog.TileItem(
                    title = HostStrings.t("cc_tile_reset_ui"),
                    subtitle = { HostStrings.t("cc_tile_reset_ui_sub") },
                ) { confirmResetUiBundle() },
            ),
            footerRows = listOf(
                DfSheetDialog.ActionItem(
                    title = HostStrings.t("cc_logs_title"),
                    subtitle = HostStrings.t("cc_logs_sub"),
                    badge = HostStrings.t("cc_logs_badge"),
                ) { showPythonLogsDialog() },
            ),
        )

        val dialog = DfSheetDialog.showControlCenter(
            activity = this,
            title = HostStrings.t("cc_title"),
            subtitle = subtitle,
            sections = listOf(connectSection, deviceSection, systemSection),
            isLight = pageIsLight,
        )
        controlCenterDialog = dialog
        dialog.setOnDismissListener {
            if (controlCenterDialog === dialog) controlCenterDialog = null
        }
    }

    private fun showShakeDiceSheet() {
        val items = mutableListOf(
            DfSheetDialog.ActionItem(
                title = if (hostPrefs.shakeDiceEnabled) "摇一摇掷骰开关：已开启" else "摇一摇掷骰开关：已关闭",
                subtitle = "检定卡激活时摇动手机掷骰，退后台自动关闭零耗电",
                badge = if (hostPrefs.shakeDiceEnabled) "ON" else "OFF",
                accent = hostPrefs.shakeDiceEnabled,
            ) {
                hostPrefs.shakeDiceEnabled = !hostPrefs.shakeDiceEnabled
                if (!hostPrefs.shakeDiceEnabled) shakeDiceDetector.setArmed(false)
                showShakeDiceSheet()
            }
        )
        if (shakeDiceDetector.isHardwareAvailable) {
            items.add(
                DfSheetDialog.ActionItem(
                    title = "立刻试摇一枚 d20",
                    subtitle = "实测线性加速度识别 + 骰盅滚动震动 + 出目反馈",
                    badge = "试摇",
                    accent = true,
                ) { launchShakeTestSession() }
            )
        }
        DfSheetDialog.showActionSheet(
            activity = this,
            title = "摇一摇掷骰",
            subtitle = if (shakeDiceDetector.isHardwareAvailable) "传感器就绪 · 灵敏度 ${shakeDiceDetector.sensitivity.wireValue}" else "当前设备无加速度传感器",
            items = items,
        )
    }

    private fun launchShakeTestSession() {
        if (!shakeDiceDetector.isHardwareAvailable) {
            Toast.makeText(this, "当前设备不支持加速度传感器", Toast.LENGTH_SHORT).show()
            return
        }
        shakeDiceDetector.setArmed(true, isForeground = true)
        shakeTestProgress?.dismiss()
        shakeTestProgress = DfSheetDialog.showProgress(
            activity = this,
            title = "摇一摇试掷 d20",
            message = "请握稳手机轻摇两下后停手…",
        )
    }

    private fun showNfcToolsSheet() {
        val st = nfcController.status()
        if (!st.supported) {
            DfSheetDialog.showConfirm(
                activity = this,
                title = "NFC 不可用",
                message = "当前设备硬件不支持 NFC。你仍可使用「扫一扫」或「本机角色卡库 → 系统分享」跨设备传卡。",
                positiveText = HostStrings.t("ok"),
            )
            return
        }
        if (!st.enabled) {
            DfSheetDialog.showConfirm(
                activity = this,
                title = "请先开启系统 NFC",
                message = "检测到设备支持 NFC，但系统 NFC 开关尚未打开。",
                positiveText = "前往系统 NFC 设置",
                onPositive = { nfcController.openNfcSettings() },
                negativeText = HostStrings.t("cancel"),
            )
            return
        }
        val items = mutableListOf(
            DfSheetDialog.ActionItem(
                title = "读取实体 NFC 卡 / 接收碰一碰",
                subtitle = "贴近实体 NTAG 角色卡、线索卡，或另一台正在分享的 DiceFrame 手机",
                badge = "读取",
                accent = true,
            ) { startNativeNfcRead() },
        )
        if (st.hceSupported) {
            items.add(
                DfSheetDialog.ActionItem(
                    title = "碰一碰分享本机角色卡（手机 ↔ 手机）",
                    subtitle = "离线 HCE 分包传输完整角色卡，自动防系统钱包抢占",
                    badge = "HCE",
                ) { pickLocalCardForNfc(writePhysicalTag = false) }
            )
        }
        items.add(
            DfSheetDialog.ActionItem(
                title = "写入实体 NFC 角色卡（NTAG215/216）",
                subtitle = "将精简角色卡写入实体贴纸或立牌底座，面团一碰入座",
                badge = "写卡",
            ) { pickLocalCardForNfc(writePhysicalTag = true) }
        )
        DfSheetDialog.showActionSheet(
            activity = this,
            title = "NFC 近场玩法",
            subtitle = if (st.hceSupported) "支持实体 NTAG 读写与手机 HCE 碰一碰" else "支持实体 NTAG 读写",
            items = items,
        )
    }

    private fun startNativeNfcRead() {
        nfcController.startReadSession()
            .onFailure { err ->
                Toast.makeText(this, err.message ?: "无法开启 NFC 读取", Toast.LENGTH_LONG).show()
            }
            .onSuccess {
                nfcSessionProgress?.dismiss()
                nfcSessionProgress = DfSheetDialog.showProgress(
                    activity = this,
                    title = "等待 NFC 贴近…",
                    message = "请将手机背面 NFC 感应区贴近实体卡片或另一台 DiceFrame 手机。",
                )
            }
    }

    private fun pickLocalCardForNfc(writePhysicalTag: Boolean) {
        ioExecutor.execute {
            val result = localCardVault.listCards()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onFailure { err ->
                    Toast.makeText(this, "读取本机角色卡库失败：${err.message}", Toast.LENGTH_LONG).show()
                }.onSuccess { listRes ->
                    val arr = listRes.cards
                    if (arr.length() == 0) {
                        Toast.makeText(this, "本机角色卡库为空，请先建卡或导入角色卡", Toast.LENGTH_LONG).show()
                        return@onSuccess
                    }
                    val items = mutableListOf<DfSheetDialog.ActionItem>()
                    for (i in 0 until arr.length()) {
                        val card = arr.optJSONObject(i) ?: continue
                        val name = card.optString("character_name", "").ifBlank { "未命名角色" }
                        items.add(
                            DfSheetDialog.ActionItem(
                                title = name,
                                subtitle = if (writePhysicalTag) "点击后贴近空白 NTAG215/216 标签写入" else "点击开启 60 秒碰一碰分享",
                                badge = if (writePhysicalTag) "写卡" else "碰一碰",
                            ) {
                                val envelope = NfcEnvelope(type = "card", payload = card.toString())
                                if (writePhysicalTag) {
                                    nfcController.startWriteTagSession(envelope)
                                        .onFailure { err -> Toast.makeText(this, err.message ?: "写卡失败", Toast.LENGTH_LONG).show() }
                                        .onSuccess {
                                            nfcSessionProgress?.dismiss()
                                            nfcSessionProgress = DfSheetDialog.showProgress(
                                                activity = this,
                                                title = "等待贴近实体 NFC 卡…",
                                                message = "准备写入角色「$name」，请将手机贴近 NTAG 标签并保持 1 秒。",
                                            )
                                        }
                                } else {
                                    nfcController.startHceShareSession(envelope, ttlSec = 60, label = name)
                                        .onFailure { err -> Toast.makeText(this, err.message ?: "开启碰一碰失败", Toast.LENGTH_LONG).show() }
                                        .onSuccess {
                                            nfcSessionProgress?.dismiss()
                                            nfcSessionProgress = DfSheetDialog.showProgress(
                                                activity = this,
                                                title = "碰一碰分享中（60 秒）",
                                                message = "角色「$name」已就绪！请让对方打开「NFC 碰一碰 → 读取」后两机背靠背贴近。",
                                            )
                                        }
                                }
                            }
                        )
                    }
                    DfSheetDialog.showActionSheet(
                        activity = this,
                        title = if (writePhysicalTag) "选择要写入实体卡的角色" else "选择要碰一碰分享的角色",
                        subtitle = "共 ${items.size} 张本机角色卡",
                        items = items,
                    )
                }
            }
        }
    }

    private fun handleNativeNfcEnvelope(envelope: NfcEnvelope, source: String) {
        val srcLabel = if (source == "hce_peer") "手机碰一碰" else "实体 NFC 卡"
        when (envelope.type) {
            "invite" -> handleScannedOrDeepLinkPayload(envelope.payload)
            "card" -> {
                val parsed = runCatching { JSONObject(envelope.payload) }.getOrNull()
                val name = parsed?.optString("character_name", "")?.trim()
                    ?.ifEmpty { parsed.optString("name", "").trim() }
                    .orEmpty()
                if (parsed == null || name.isEmpty()) {
                    Toast.makeText(this, "收到来自$srcLabel 的 NFC 数据", Toast.LENGTH_SHORT).show()
                    return
                }
                DfSheetDialog.showConfirm(
                    activity = this,
                    title = "收到 NFC 角色卡",
                    message = "来源：$srcLabel\n角色名：$name\n\n是否保存到手机本机角色卡库？",
                    positiveText = "存入本机库",
                    onPositive = {
                        ioExecutor.execute {
                            val res = localCardVault.saveCard(parsed)
                            runOnUiThread {
                                res.onSuccess {
                                    hapticsManager.playEvent("check-pass")
                                    Toast.makeText(this, "已存入本机角色卡库：$name", Toast.LENGTH_SHORT).show()
                                }.onFailure { err ->
                                    Toast.makeText(this, "保存失败：${err.message}", Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    },
                    negativeText = HostStrings.t("cancel"),
                )
            }
            else -> {
                DfSheetDialog.showTextViewer(
                    activity = this,
                    title = "NFC 数据（$srcLabel · ${envelope.type}）",
                    content = envelope.payload,
                    monospace = false,
                    actionText = "复制内容",
                    onAction = {
                        val cm = getSystemService(ClipboardManager::class.java)
                        cm.setPrimaryClip(ClipData.newPlainText("diceframe-nfc", envelope.payload))
                        Toast.makeText(this, HostStrings.t("copied"), Toast.LENGTH_SHORT).show()
                    },
                )
            }
        }
    }

    private fun showHapticsTestSheet() {
        val tierLabel = when (hapticsManager.tier) {
            HapticsTier.HD_PRIMITIVES -> "Tier 1 · HD 硬件原语（线性马达）"
            HapticsTier.AMPLITUDE_WAVEFORM -> "Tier 2 · 振幅渐变波形"
            HapticsTier.BASIC_DURATION -> "Tier 3 · 基础时长节奏"
            HapticsTier.NONE -> "当前设备无可用振动器"
        }
        val items = mutableListOf(
            DfSheetDialog.ActionItem(
                title = if (hapticsManager.isEnabled) "触觉反馈总开关：已开启" else "触觉反馈总开关：已关闭",
                subtitle = "点击切换总开关状态（下方试震随时可体验）",
                badge = if (hapticsManager.isEnabled) "ON" else "OFF",
                accent = hapticsManager.isEnabled,
            ) {
                val next = !hapticsManager.isEnabled
                hapticsManager.setEnabled(next)
                if (next) hapticsManager.playEvent("submit", force = true)
                Toast.makeText(this, if (next) "已开启触觉反馈" else "已关闭触觉反馈", Toast.LENGTH_SHORT).show()
                showHapticsTestSheet()
            }
        )
        for (item in HapticsManager.PREVIEW_CATALOG) {
            items.add(
                DfSheetDialog.ActionItem(
                    title = item.label,
                    subtitle = "点击试震 · ${item.id}",
                    badge = "试震",
                ) {
                    if (!hapticsManager.playEvent(item.id, force = true)) {
                        Toast.makeText(this, "当前设备无法触发震动", Toast.LENGTH_SHORT).show()
                    }
                    showHapticsTestSheet()
                }
            )
        }
        DfSheetDialog.showActionSheet(
            activity = this,
            title = "HD 触觉反馈试震",
            subtitle = tierLabel,
            items = items,
        )
    }

    private fun ensureNativeRecordAudioPermission(onResult: (Boolean) -> Unit) {
        runOnUiThread {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
            if (granted) {
                onResult(true)
                return@runOnUiThread
            }
            val previous = pendingNativeAudioPermCallback
            pendingNativeAudioPermCallback = onResult
            previous?.invoke(false)
            runCatching {
                audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }.onFailure {
                val cb = pendingNativeAudioPermCallback
                pendingNativeAudioPermCallback = null
                cb?.invoke(false)
            }
        }
    }

    private fun handleNativeIncomingFile(payload: IncomingFilePayload) {
        val rawText = payload.text?.trim().orEmpty()
        if (rawText.isEmpty()) {
            Toast.makeText(this, "已接收外部文件：${payload.filename}", Toast.LENGTH_SHORT).show()
            return
        }
        val parsedObj = runCatching { JSONObject(rawText) }.getOrNull()
        val charName = parsedObj?.optString("character_name", "")?.trim()
            ?.ifEmpty { parsedObj.optString("name", "").trim() }
            .orEmpty()
        if (parsedObj == null || charName.isEmpty()) {
            Toast.makeText(this, "已接收外部文件：${payload.filename}", Toast.LENGTH_SHORT).show()
            return
        }
        DfSheetDialog.showConfirm(
            activity = this,
            title = "导入角色卡到本机库",
            message = "收到外部角色卡文件「${payload.filename}」\n角色名：$charName\n\n是否立即保存到手机本机角色卡库？",
            positiveText = "存入本机库",
            onPositive = {
                ioExecutor.execute {
                    val res = localCardVault.saveCard(parsedObj)
                    runOnUiThread {
                        res.onSuccess {
                            hapticsManager.playEvent("reward")
                            Toast.makeText(this, "已存入本机角色卡库：$charName", Toast.LENGTH_SHORT).show()
                        }.onFailure { err ->
                            Toast.makeText(this, "保存失败：${err.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            },
            negativeText = HostStrings.t("cancel"),
        )
    }

    private fun showLocalCardVaultSheet() {
        ioExecutor.execute {
            val result = localCardVault.listCards()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onFailure { err ->
                    Toast.makeText(this, "读取本机角色卡库失败：${err.message}", Toast.LENGTH_LONG).show()
                }.onSuccess { listResult ->
                    val arr = listResult.cards
                    if (arr.length() == 0) {
                        DfSheetDialog.showConfirm(
                            activity = this,
                            title = "本机角色卡库（空）",
                            message = "手机本机还没有已保存的角色卡。\n\n在本机引擎建卡，或从微信/QQ 分享角色卡 JSON 给 DiceFrame，即可跨端流转使用。",
                            positiveText = HostStrings.t("ok"),
                        )
                        return@onSuccess
                    }
                    val items = mutableListOf<DfSheetDialog.ActionItem>()
                    for (i in 0 until arr.length()) {
                        val card = arr.optJSONObject(i) ?: continue
                        val name = card.optString("character_name", "").ifBlank { "未命名角色" }
                        val role = listOf(card.optString("race", ""), card.optString("class", ""))
                            .filter { it.isNotBlank() }
                            .joinToString(" · ")
                        val ruleId = card.optString("rule_name", "").ifBlank { card.optString("rule_id", "") }
                        val cardId = LocalCardVaultBridge.cardIdOf(card)
                        items.add(
                            DfSheetDialog.ActionItem(
                                title = name,
                                subtitle = listOf(ruleId, role).filter { it.isNotBlank() }.joinToString(" · ")
                                    .ifBlank { "点击分享到微信/QQ 或管理" },
                                badge = "分享",
                            ) {
                                val safeFile = FileShareBridge.sanitizeFilename("$name.json")
                                FileShareBridge.shareFileBytes(
                                    activity = this,
                                    filename = safeFile,
                                    mimeType = "application/json",
                                    bytes = card.toString(2).toByteArray(Charsets.UTF_8),
                                    chooserTitle = "分享角色卡 · $name",
                                ).onFailure { err ->
                                    Toast.makeText(this, "分享失败：${err.message}", Toast.LENGTH_LONG).show()
                                }
                                if (cardId.isNotEmpty()) {
                                    hapticsManager.playEvent("submit")
                                }
                            }
                        )
                    }
                    DfSheetDialog.showActionSheet(
                        activity = this,
                        title = "本机角色卡库（${items.size} 张）",
                        subtitle = "来源：${listResult.source} · 点击角色卡直接通过系统分享发给微信/QQ",
                        items = items,
                    )
                }
            }
        }
    }

    private fun showPairedNodesSheet() {
        val nodes = hostPrefs.listPairedNodes()
        if (nodes.isEmpty()) {
            DfSheetDialog.showConfirm(
                activity = this,
                title = "已配对服务器",
                message = "暂无已配对的 DiceFrame 服务器。\n\n可在 PC/服务端设置页生成配对二维码后点击「扫一扫」完成免密配对。",
                positiveText = "去扫一扫",
                onPositive = {
                    dismissControlCenter()
                    launchQrScanner()
                },
                negativeText = HostStrings.t("close"),
            )
            return
        }
        lateinit var nodesDialog: Dialog
        val items = nodes.map { node ->
            DfSheetDialog.ActionItem(
                title = node.baseUrl,
                subtitle = "点击连接游玩或移除配对凭据",
                badge = "已配对",
            ) {
                DfSheetDialog.showConfirm(
                    activity = this,
                    title = node.baseUrl,
                    message = "选择对此已配对服务器执行的操作：",
                    positiveText = "连接游玩",
                    onPositive = {
                        nodesDialog.cancel()
                        dismissControlCenter()
                        hostPrefs.isRemoteMode = true
                        hostPrefs.remoteUrl = node.baseUrl
                        openRemoteServer(node.baseUrl, forceInjectToken = true)
                    },
                    neutralText = "移除配对",
                    onNeutral = {
                        hostPrefs.removePairedNode(node.origin)
                        Toast.makeText(this, "已移除 ${node.origin}", Toast.LENGTH_SHORT).show()
                        nodesDialog.dismiss()
                        showPairedNodesSheet()
                    },
                    negativeText = HostStrings.t("cancel"),
                )
            }
        }
        nodesDialog = DfSheetDialog.showActionSheet(
            activity = this,
            title = "已配对服务器",
            subtitle = "设备令牌按精确 Origin 隔离保存",
            items = items,
            dismissOnItemClick = false,
        )
    }

    private fun maybeWarnOutdatedWebView() {
        if (webViewHealth.status != WebViewHealthStatus.OUTDATED) return
        val marker = "${webViewHealth.packageName}:${webViewHealth.versionName}"
        if (marker.isNotBlank() && hostPrefs.lastWarnedWebViewVersion == marker) return
        hostPrefs.lastWarnedWebViewVersion = marker

        DfSheetDialog.showConfirm(
            activity = this,
            title = "检测到系统 WebView 内核较旧",
            message = "当前系统 WebView 版本为 ${webViewHealth.versionName.ifBlank { "未知" }}（Chromium ${webViewHealth.chromeMajor}）。\n\n" +
                "低于 Chromium 111 时，部分现代界面样式（Tailwind v4 配色/边框）可能显示异常。\n" +
                "建议前往应用商店更新「Android System WebView / 系统 WebView」以获得最佳体验。",
            positiveText = "前往商店更新",
            onPositive = {
                if (!WebViewHealthChecker.openWebViewStorePage(this, webViewHealth.packageName)) {
                    Toast.makeText(this, "未能自动打开应用商店，请在商店搜索 WebView 更新", Toast.LENGTH_LONG).show()
                }
            },
            negativeText = "先继续使用",
        )
    }

    private fun showWebViewHealthDialog() {
        val statusText = when (webViewHealth.status) {
            WebViewHealthStatus.OPTIMAL -> "优秀（原生支持 ES2024 & Tailwind v4）"
            WebViewHealthStatus.POLYFILL -> "良好（已启用 ES2024 Polyfill 兼容层）"
            WebViewHealthStatus.OUTDATED -> "偏旧（建议升级至 Chromium 111+）"
            WebViewHealthStatus.UNKNOWN -> "未知"
        }
        val info = bridgeHost.buildHostInfoJson()
        val msg = buildString {
            append("App 版本：${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})\n")
            append("内置核心：v${BuildConfig.CORE_VERSION}\n")
            append("桥接通道：${info.optString("transport")} (active=${info.optBoolean("bridge_active")})\n")
            append("设备标识：${hostPrefs.getOrCreateInstallId()}\n\n")
            append("WebView 包名：${webViewHealth.packageName.ifBlank { "(未知)" }}\n")
            append("WebView 版本：${webViewHealth.versionName.ifBlank { "(未知)" }}\n")
            append("Chromium 主版本：${if (webViewHealth.chromeMajor > 0) webViewHealth.chromeMajor else "未知"}\n")
            append("健康评级：$statusText\n\n")
            append("震动档位：${hapticsManager.tier.wireValue}\n")
            append("已启用能力：${info.optJSONArray("capabilities")}")
        }
        DfSheetDialog.showTextViewer(
            activity = this,
            title = "宿主与 WebView 诊断",
            content = msg,
            monospace = true,
            actionText = "复制信息",
            onAction = {
                val cm = getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("diceframe-host-info", msg))
                Toast.makeText(this, HostStrings.t("copied"), Toast.LENGTH_SHORT).show()
            },
        )
    }

    private fun openUnifiedHandoffPage() {
        if (webView.visibility != View.VISIBLE || loadedOrigin.isBlank()) {
            Toast.makeText(this, HostStrings.t("local_not_ready"), Toast.LENGTH_SHORT).show()
            return
        }
        webView.evaluateJavascript("window.location.hash = '#/settings?section=handoff';", null)
    }

    // ---- Automatic & Manual APK Updates ----

    private fun scheduleSilentUpdateCheck() {
        val lastCheck = legacyPrefs.getLong(KEY_LAST_UPDATE_CHECK_MS, 0L)
        val now = System.currentTimeMillis()
        if (now - lastCheck < AUTO_UPDATE_COOLDOWN_MS) {
            return
        }
        checkForApkUpdate(silent = true)
    }

    private fun checkForApkUpdate(silent: Boolean) {
        val progress = if (!silent) {
            DfSheetDialog.showProgress(
                activity = this,
                title = HostStrings.t("cc_update_title"),
                message = HostStrings.t("upd_checking_msg", BuildConfig.UPDATE_REPO),
            )
        } else {
            null
        }

        ioExecutor.execute {
            val channel = AppUpdater.readConfiguredChannel(File(filesDir, "diceframe_data/config.json"))
            val result = AppUpdater.checkLatestRelease(channel = channel)
            runOnUiThread {
                progress?.dismiss()
                if (isFinishing || isDestroyed) return@runOnUiThread

                result.onFailure { err ->
                    if (!silent) {
                        DfSheetDialog.showConfirm(
                            activity = this,
                            title = HostStrings.t("upd_check_failed"),
                            message = HostStrings.t(
                                "upd_check_failed_body",
                                BuildConfig.VERSION_NAME,
                                BuildConfig.VERSION_CODE,
                                err.message ?: HostStrings.t("unknown_error"),
                            ),
                            positiveText = HostStrings.t("ok"),
                        )
                    }
                }.onSuccess { rel ->
                    legacyPrefs.edit().putLong(KEY_LAST_UPDATE_CHECK_MS, System.currentTimeMillis()).apply()
                    if (rel.versionCode <= BuildConfig.VERSION_CODE) {
                        availableRelease = null
                        floatingControlButton.showUpdateBadge(false)
                        if (!silent) {
                            DfSheetDialog.showConfirm(
                                activity = this,
                                title = HostStrings.t("upd_latest_title"),
                                message = HostStrings.t("upd_latest_body", BuildConfig.VERSION_NAME, rel.versionName),
                                positiveText = HostStrings.t("ok"),
                            )
                        }
                    } else {
                        availableRelease = rel
                        floatingControlButton.showUpdateBadge(true)
                        val skippedCode = legacyPrefs.getInt(KEY_SKIPPED_VERSION_CODE, 0)
                        if (silent && skippedCode == rel.versionCode) {
                            return@onSuccess
                        }
                        showReleaseAvailableDialog(rel, allowSkip = silent)
                    }
                }
            }
        }
    }

    private fun showReleaseAvailableDialog(rel: AndroidReleaseInfo, allowSkip: Boolean) {
        val sizeMb = if (rel.sizeBytes > 0) {
            String.format(Locale.ROOT, "%.1f MB", rel.sizeBytes / 1048576.0)
        } else {
            HostStrings.t("upd_size_unknown")
        }
        val msg = buildString {
            append(HostStrings.t("upd_found_body_base", BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, rel.versionName, rel.versionCode))
            if (rel.coreVersion.isNotBlank()) append(HostStrings.t("upd_core_line", rel.coreVersion))
            append(HostStrings.t("upd_size_line", sizeMb))
            if (rel.notes.isNotBlank()) append(HostStrings.t("upd_notes_header", rel.notes))
            append(HostStrings.t("upd_preserve_note"))
        }
        DfSheetDialog.showConfirm(
            activity = this,
            title = HostStrings.t("upd_found_title", rel.versionName),
            message = msg,
            positiveText = HostStrings.t("upd_install_now"),
            onPositive = { downloadAndInstallApk(rel) },
            neutralText = if (allowSkip) HostStrings.t("upd_skip_version") else null,
            onNeutral = if (allowSkip) {
                {
                    legacyPrefs.edit().putInt(KEY_SKIPPED_VERSION_CODE, rel.versionCode).apply()
                    Toast.makeText(this, HostStrings.t("upd_skipped_toast", rel.versionName), Toast.LENGTH_SHORT).show()
                }
            } else {
                null
            },
            negativeText = HostStrings.t("upd_later"),
        )
    }

    private fun downloadAndInstallApk(release: AndroidReleaseInfo) {
        val progress = DfSheetDialog.showProgress(
            activity = this,
            title = HostStrings.t("upd_dl_title", release.versionName),
            message = HostStrings.t("upd_dl_connecting"),
            determinate = true,
        )

        ioExecutor.execute {
            val result = AppUpdater.downloadAndVerifyApk(this, release) { done, total ->
                runOnUiThread {
                    if (total > 0) {
                        val pct = (done * 100 / total).coerceIn(0, 100).toInt()
                        progress.setPercent(pct)
                        progress.updateMessage(
                            HostStrings.t("upd_dl_progress", done / 1048576.0, total / 1048576.0, pct)
                        )
                    } else {
                        progress.updateMessage(HostStrings.t("upd_dl_progress_indet", done / 1048576.0))
                    }
                }
            }
            runOnUiThread {
                progress.dismiss()
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onFailure { err ->
                    DfSheetDialog.showConfirm(
                        activity = this,
                        title = HostStrings.t("upd_dl_failed_title"),
                        message = err.message ?: HostStrings.t("unknown_error"),
                        positiveText = HostStrings.t("upd_open_browser"),
                        onPositive = {
                            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.releasePageUrl))) }
                        },
                        negativeText = HostStrings.t("cancel"),
                        danger = true,
                    )
                }.onSuccess { apkFile ->
                    if (!AppUpdater.canRequestInstallPackages(this)) {
                        pendingInstallApk = apkFile
                        DfSheetDialog.showConfirm(
                            activity = this,
                            title = HostStrings.t("upd_perm_title"),
                            message = HostStrings.t("upd_perm_body"),
                            positiveText = HostStrings.t("upd_perm_open"),
                            onPositive = { AppUpdater.openInstallPermissionSettings(this) },
                            negativeText = HostStrings.t("cancel"),
                            onNegative = { pendingInstallApk = null },
                        )
                    } else {
                        AppUpdater.launchApkInstaller(this, apkFile)
                    }
                }
            }
        }
    }

    private fun confirmResetUiBundle() {
        DfSheetDialog.showConfirm(
            activity = this,
            title = HostStrings.t("reset_ui_title"),
            message = HostStrings.t("reset_ui_body"),
            positiveText = HostStrings.t("reset_ui_confirm"),
            onPositive = {
                dismissControlCenter()
                DiceFrameService.resetUiBundle(this)
                webView.clearCache(true)
                loadedOrigin = ""
                if (hostPrefs.isRemoteMode) {
                    webView.reload()
                } else {
                    DiceFrameService.restart(this)
                }
                Toast.makeText(this, HostStrings.t("reset_ui_toast"), Toast.LENGTH_SHORT).show()
            },
            negativeText = HostStrings.t("cancel"),
            danger = true,
        )
    }

    private fun promptRemoteUrlDialog() {
        DfSheetDialog.showFormSheet(
            activity = this,
            title = HostStrings.t("remote_title"),
            subtitle = HostStrings.t("remote_sub"),
            fields = listOf(
                DfSheetDialog.FormField(
                    key = "url",
                    label = HostStrings.t("remote_url_label"),
                    hint = HostStrings.t("remote_url_hint"),
                    initialValue = hostPrefs.remoteUrl,
                ),
            ),
            submitText = HostStrings.t("remote_connect"),
        ) { values, _ ->
            val raw = values["url"].orEmpty().trim()
            val normalized = OriginGuard.normalizeBaseUrl(raw)
            if (normalized == null) {
                Toast.makeText(this, HostStrings.t("remote_url_empty"), Toast.LENGTH_SHORT).show()
                return@showFormSheet
            }
            dismissControlCenter()
            hostPrefs.isRemoteMode = true
            hostPrefs.remoteUrl = normalized
            openRemoteServer(normalized)
        }
    }

    private fun showPythonLogsDialog() {
        val logs = runCatching { DiceFrameService.fetchRecentLogs(200) }
            .getOrDefault(HostStrings.t("logs_not_started"))
            .ifBlank { HostStrings.t("logs_empty") }
        DfSheetDialog.showTextViewer(
            activity = this,
            title = HostStrings.t("logs_title"),
            content = logs,
            monospace = true,
            actionText = HostStrings.t("logs_copy"),
            onAction = {
                val cm = getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("diceframe-logs", logs))
                Toast.makeText(this, HostStrings.t("copied"), Toast.LENGTH_SHORT).show()
            },
        )
    }

    private fun requestOptionalNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    /**
     * Re-binds both the AndroidX `WebMessageListener` bridge and an origin-scoped
     * legacy direct-method shim on `window.__DF_ANDROID__` so older WebUI bundles
     * calling `window.__DF_ANDROID__.checkApkUpdate()` / `openHostMenu()` / `getHostInfo()`
     * continue working alongside the `postMessage` protocol. The same origins
     * receive the page theme observer.
     */
    private fun updateBridgeAllowedOrigins(origins: Set<String>) {
        if (::nativeAudioRecorder.isInitialized && nativeAudioRecorder.isRecording()) {
            nativeAudioRecorder.cancel()
        }
        if (::shakeDiceDetector.isInitialized) {
            shakeDiceDetector.setArmed(false)
        }
        if (::nfcController.isInitialized) {
            nfcController.stopSession(reason = "origin_changed")
        }
        bridgeHost.updateAllowedOrigins(origins)
        val supportsDocStart = runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        }.getOrDefault(false)
        if (!supportsDocStart) return

        runOnUiThread {
            runCatching { legacyCompatScriptHandler?.remove() }
            legacyCompatScriptHandler = null
            if (origins.isEmpty()) return@runOnUiThread
            val script = buildLegacyBridgeCompatScript(bridgeHost.buildHostInfoJson().toString()) + "\n" + pageThemeScript
            legacyCompatScriptHandler = runCatching {
                WebViewCompat.addDocumentStartJavaScript(webView, script, origins)
            }.getOrNull()
        }
    }

    private fun buildLegacyBridgeCompatScript(hostInfoJson: String): String {
        val infoLit = JSONObject.quote(hostInfoJson)
        return """
            (function(){
              try {
                var b = window.__DF_ANDROID__;
                if (!b || typeof b.postMessage !== 'function') return;
                var def = function(name, fn) {
                  try {
                    if (typeof b[name] !== 'function') {
                      Object.defineProperty(b, name, { value: fn, configurable: true, writable: false });
                    }
                  } catch (e) {}
                };
                var send = function(method, params) {
                  b.postMessage(JSON.stringify({ method: method, params: params || {} }));
                };
                def('getHostInfo', function() { return $infoLit; });
                def('checkApkUpdate', function() { send('checkApkUpdate'); });
                def('openHostMenu', function() { send('openHostMenu'); });
                def('restartApp', function() { send('restartApp'); });
                def('resetUiBundle', function() { send('resetUiBundle'); });
                def('openHandoffSync', function() { send('openHandoffSync'); });
                def('saveBase64File', function(filename, mimeType, base64Data) {
                  send('saveBase64File', { filename: String(filename || ''), mimeType: String(mimeType || ''), base64Data: String(base64Data || '') });
                });
                def('syncSystemBars', function(bgHex, isLight) {
                  send('syncSystemBars', { bgHex: String(bgHex || ''), isLight: Boolean(isLight) });
                });
                def('syncLocale', function(locale) {
                  send('syncLocale', { locale: String(locale || '') });
                });
              } catch (e) {}
            })();
        """.trimIndent()
    }

    companion object {
        private const val PREFS_NAME = "diceframe_android_prefs"
        private const val KEY_LAST_UPDATE_CHECK_MS = "last_update_check_ms"
        private const val KEY_SKIPPED_VERSION_CODE = "skipped_version_code"
        private const val AUTO_UPDATE_COOLDOWN_MS = 12L * 60L * 60L * 1000L
        private const val FLOATING_IDLE_ALPHA = 0.28f
        private const val FLOATING_ACTIVE_ALPHA = 0.95f
        private const val FLOATING_IDLE_DELAY_MS = 3000L
    }
}
