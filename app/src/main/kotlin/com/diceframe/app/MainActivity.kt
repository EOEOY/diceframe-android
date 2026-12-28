package com.diceframe.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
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
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.diceframe.app.capabilities.CapabilityCatalog
import com.diceframe.app.capabilities.CapabilityDependencies
import com.diceframe.app.capabilities.CoreHostActions
import org.json.JSONObject
import java.io.File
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
    private lateinit var floatingMenuButton: TextView

    private lateinit var hostPrefs: HostPrefs
    private lateinit var hapticsManager: HapticsManager
    private lateinit var webViewHealth: WebViewHealthInfo
    private lateinit var bridgeHost: AndroidBridgeHost

    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var pendingWebPermission: PermissionRequest? = null
    private var pendingInstallApk: File? = null
    private var pendingJsQrResponder: BridgeResponder? = null
    private var pendingForceTokenOrigin: String? = null
    private val injectedTokenOrigins = mutableSetOf<String>()

    private var loadedOrigin: String = ""
    private var activeLocalOrigin: String = ""
    private var pendingPeerRouteHash: String? = null

    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "diceframe-ui-io").apply { isDaemon = true }
    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = fileChooserCallback
        fileChooserCallback = null
        if (callback == null) return@registerForActivityResult
        val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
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

        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        hostPrefs = HostPrefs(this)
        hapticsManager = HapticsManager(this, hostPrefs)
        webViewHealth = WebViewHealthChecker.inspect(this)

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

        handleIncomingIntent(intent)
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
        bridgeHost.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        bridgeHost.onDestroy()
        ServerStateBus.unsubscribe(stateListener)
        ioExecutor.shutdownNow()
        webView.destroy()
        super.onDestroy()
    }

    // --- CoreHostActions ---

    override fun onCheckApkUpdate() = checkForApkUpdate()

    override fun onOpenHostMenu() = showHostOptionsDialog()

    override fun onResetUiBundle() = confirmResetUiBundle()

    // --- Layout & WebView Setup ---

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
            setTextColor(Color.parseColor("#F8FAFC"))
            gravity = Gravity.CENTER
        }
        overlayView.addView(statusTitle)

        statusSubtitle = TextView(this).apply {
            text = "正在准备运行环境…"
            textSize = 14f
            setTextColor(Color.parseColor("#94A3B8"))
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
            setBackgroundColor(Color.parseColor("#1E293B"))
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
            text = "重试启动"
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
            text = "远程服务器"
            setOnClickListener { showHostOptionsDialog() }
        }
        buttonRow.addView(remoteButton)
        overlayView.addView(buttonRow)
        rootContainer.addView(overlayView)

        // Compact draggable pill to access host menu without blocking top/bottom UI bars
        floatingMenuButton = TextView(this).apply {
            text = "DF"
            textSize = 11f
            setTextColor(Color.parseColor("#E2E8F0"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#B31E293B"))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Color.parseColor("#66475569"))
            }
            setPadding(dp(11), dp(7), dp(11), dp(7))
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_VERTICAL or Gravity.END,
            ).apply {
                marginEnd = dp(8)
            }
            installDraggableClick(this) {
                hapticsManager.playEvent("select")
                showHostOptionsDialog()
            }
        }
        rootContainer.addView(floatingMenuButton)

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
                    if (!dragging) {
                        onClick()
                    }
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

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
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
                val intent = runCatching { fileChooserParams?.createIntent() }.getOrNull()
                    ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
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
                val req = DownloadManager.Request(Uri.parse(url)).apply {
                    setMimeType(mimeType)
                    addRequestHeader("User-Agent", userAgent)
                    val cookies = CookieManager.getInstance().getCookie(url)
                    if (!cookies.isNullOrBlank()) addRequestHeader("Cookie", cookies)
                    setTitle(filename)
                    setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, filename)
                }
                runCatching {
                    getSystemService(DownloadManager::class.java).enqueue(req)
                    Toast.makeText(this, "开始下载：$filename", Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(this, "下载失败：${it.message}", Toast.LENGTH_LONG).show()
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
                statusSubtitle.text = snap.message.ifBlank { "正在启动本地引擎…" }
            }
            ServerPhase.READY -> {
                overlayView.visibility = View.GONE
                webView.visibility = View.VISIBLE
                activeLocalOrigin = OriginGuard.normalizeOrigin(snap.url).orEmpty()
                bridgeHost.updateAllowedOrigins(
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
        bridgeHost.updateAllowedOrigins(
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
        val progress = AlertDialog.Builder(this)
            .setTitle("正在配对设备")
            .setMessage("正在连接 ${target.baseUrl} 验证一次性配对码…")
            .setCancelable(false)
            .show()

        val installId = hostPrefs.getOrCreateInstallId()
        ioExecutor.execute {
            val result = PairingClient.claim(
                baseUrl = target.baseUrl,
                code = target.code,
                installId = installId,
            )
            runOnUiThread {
                progress.dismiss()
                result.onFailure { err ->
                    hapticsManager.playEvent("check-fail")
                    AlertDialog.Builder(this)
                        .setTitle("扫码配对失败")
                        .setMessage("目标服务器：${target.baseUrl}\n\n原因：${err.message ?: "未知错误"}")
                        .setPositiveButton("重新扫码") { _, _ -> launchQrScanner() }
                        .setNegativeButton("关闭", null)
                        .show()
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
                    AlertDialog.Builder(this)
                        .setTitle("配对成功")
                        .setMessage(note)
                        .setPositiveButton("立即连接游玩") { _, _ ->
                            hostPrefs.isRemoteMode = true
                            hostPrefs.remoteUrl = outcome.baseUrl
                            openRemoteServer(outcome.baseUrl, forceInjectToken = true)
                        }
                        .setNegativeButton("仅保存节点（留在本机）") { _, _ ->
                            Toast.makeText(this, "已保存配对节点：${outcome.origin}", Toast.LENGTH_SHORT).show()
                        }
                        .show()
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
        AlertDialog.Builder(this)
            .setTitle("加入远程对局")
            .setMessage(desc)
            .setPositiveButton("立即进入") { _, _ ->
                hostPrefs.isRemoteMode = true
                hostPrefs.remoteUrl = target.baseUrl
                openRemoteServer(target.fullUrl)
            }
            .setNegativeButton("取消", null)
            .show()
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
        AlertDialog.Builder(this)
            .setTitle("连接到服务器")
            .setMessage("识别到地址：\n${target.fullUrl}\n\n是否以远程模式打开？")
            .setPositiveButton("连接") { _, _ ->
                hostPrefs.isRemoteMode = true
                hostPrefs.remoteUrl = target.baseUrl
                openRemoteServer(target.fullUrl)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showUnknownQrDialog(raw: String) {
        AlertDialog.Builder(this)
            .setTitle("未识别为 DiceFrame 链接")
            .setMessage(raw)
            .setPositiveButton("复制内容") { _, _ ->
                val cm = getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("diceframe-qr", raw))
                Toast.makeText(this, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun parsedTypeName(parsed: ParsedQrTarget?): String = when (parsed) {
        is ParsedQrTarget.PairDevice -> "pair_device"
        is ParsedQrTarget.JoinRemoteGame -> "join_remote_game"
        is ParsedQrTarget.PeerRoom -> "peer_room"
        is ParsedQrTarget.RemoteServer -> "remote_server"
        is ParsedQrTarget.Unknown -> "unknown"
        null -> "none"
    }

    // --- Host Options, HD Haptics Preview & WebView Diagnostics ---

    private fun showHostOptionsDialog() {
        val modeLabel = if (hostPrefs.isRemoteMode) {
            "远程模式 (${hostPrefs.remoteUrl})"
        } else {
            "本机全量引擎 v${BuildConfig.VERSION_NAME}"
        }
        val items = arrayOf(
            "扫一扫（配对 / 加入对局）",
            "触觉反馈（HD 震动试震与开关）",
            "检查 App 更新（覆盖升级）",
            "切换到本机全量引擎",
            "连接到远程 DiceFrame 服务器…",
            "管理已配对服务器",
            "WebView 内核与宿主信息",
            "重置回内置前端（清除热更与缓存）",
            "重新加载当前页面",
            "重启本机引擎",
            "查看 Python 引擎日志",
        )
        AlertDialog.Builder(this)
            .setTitle(modeLabel)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> launchQrScanner()
                    1 -> showHapticsTestDialog()
                    2 -> checkForApkUpdate()
                    3 -> {
                        hostPrefs.isRemoteMode = false
                        loadedOrigin = ""
                        ServerStateBus.subscribe(stateListener)
                        DiceFrameService.start(this)
                    }
                    4 -> promptRemoteUrlDialog()
                    5 -> showPairedNodesDialog()
                    6 -> showWebViewHealthDialog()
                    7 -> confirmResetUiBundle()
                    8 -> webView.reload()
                    9 -> {
                        hostPrefs.isRemoteMode = false
                        loadedOrigin = ""
                        ServerStateBus.subscribe(stateListener)
                        DiceFrameService.restart(this)
                    }
                    10 -> showPythonLogsDialog()
                }
            }
            .show()
    }

    private fun showHapticsTestDialog() {
        val tierLabel = when (hapticsManager.tier) {
            HapticsTier.HD_PRIMITIVES -> "Tier 1 · HD 硬件原语（线性马达）"
            HapticsTier.AMPLITUDE_WAVEFORM -> "Tier 2 · 振幅渐变波形"
            HapticsTier.BASIC_DURATION -> "Tier 3 · 基础时长节奏"
            HapticsTier.NONE -> "当前设备无可用振动器"
        }
        val toggleLabel = if (hapticsManager.isEnabled) "当前状态：已开启（点击关闭）" else "当前状态：已关闭（点击开启）"
        val entries = mutableListOf(toggleLabel)
        entries.addAll(HapticsManager.PREVIEW_CATALOG.map { "试震 · ${it.label}" })

        AlertDialog.Builder(this)
            .setTitle("触觉反馈 · $tierLabel")
            .setItems(entries.toTypedArray()) { _, idx ->
                if (idx == 0) {
                    val next = !hapticsManager.isEnabled
                    hapticsManager.setEnabled(next)
                    if (next) hapticsManager.playEvent("submit", force = true)
                    Toast.makeText(this, if (next) "已开启触觉反馈" else "已关闭触觉反馈", Toast.LENGTH_SHORT).show()
                } else {
                    val item = HapticsManager.PREVIEW_CATALOG[idx - 1]
                    val ok = hapticsManager.playEvent(item.id, force = true)
                    if (!ok) {
                        Toast.makeText(this, "当前设备无法触发震动", Toast.LENGTH_SHORT).show()
                    }
                    // Re-open so user can rapidly compare multiple rumble patterns
                    showHapticsTestDialog()
                }
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun showPairedNodesDialog() {
        val nodes = hostPrefs.listPairedNodes()
        if (nodes.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("已配对服务器")
                .setMessage("暂无已配对的 DiceFrame 服务器。\n\n可在 PC/服务端设置页生成配对二维码后点击「扫一扫」完成免密配对。")
                .setPositiveButton("去扫一扫") { _, _ -> launchQrScanner() }
                .setNegativeButton("关闭", null)
                .show()
            return
        }
        val labels = nodes.map { it.baseUrl }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("已配对服务器（点击操作）")
            .setItems(labels) { _, which ->
                val node = nodes[which]
                AlertDialog.Builder(this)
                    .setTitle(node.baseUrl)
                    .setItems(arrayOf("连接此服务器游玩", "移除此配对记录")) { _, action ->
                        when (action) {
                            0 -> {
                                hostPrefs.isRemoteMode = true
                                hostPrefs.remoteUrl = node.baseUrl
                                openRemoteServer(node.baseUrl, forceInjectToken = true)
                            }
                            1 -> {
                                hostPrefs.removePairedNode(node.origin)
                                Toast.makeText(this, "已移除 ${node.origin}", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    .show()
            }
            .setPositiveButton("新增扫码配对") { _, _ -> launchQrScanner() }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun maybeWarnOutdatedWebView() {
        if (webViewHealth.status != WebViewHealthStatus.OUTDATED) return
        val marker = "${webViewHealth.packageName}:${webViewHealth.versionName}"
        if (marker.isNotBlank() && hostPrefs.lastWarnedWebViewVersion == marker) return
        hostPrefs.lastWarnedWebViewVersion = marker

        AlertDialog.Builder(this)
            .setTitle("检测到系统 WebView 内核较旧")
            .setMessage(
                "当前系统 WebView 版本为 ${webViewHealth.versionName.ifBlank { "未知" }}（Chromium ${webViewHealth.chromeMajor}）。\n\n" +
                    "低于 Chromium 111 时，部分现代界面样式（Tailwind v4 配色/边框）可能显示异常。\n" +
                    "建议前往应用商店更新「Android System WebView / 系统 WebView」以获得最佳体验。"
            )
            .setPositiveButton("前往商店更新") { _, _ ->
                if (!WebViewHealthChecker.openWebViewStorePage(this, webViewHealth.packageName)) {
                    Toast.makeText(this, "未能自动打开应用商店，请在商店搜索 WebView 更新", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("先继续使用", null)
            .show()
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
        AlertDialog.Builder(this)
            .setTitle("宿主与 WebView 诊断")
            .setMessage(msg)
            .setPositiveButton("更新系统 WebView") { _, _ ->
                WebViewHealthChecker.openWebViewStorePage(this, webViewHealth.packageName)
            }
            .setNeutralButton("复制信息") { _, _ ->
                val cm = getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("diceframe-host-info", msg))
                Toast.makeText(this, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun checkForApkUpdate() {
        val checkingDialog = AlertDialog.Builder(this)
            .setTitle("检查 App 更新")
            .setMessage("正在连接更新通道（${BuildConfig.UPDATE_REPO}）…")
            .setCancelable(false)
            .show()

        ioExecutor.execute {
            val result = AppUpdater.checkLatestRelease()
            runOnUiThread {
                checkingDialog.dismiss()
                result.onFailure { err ->
                    AlertDialog.Builder(this)
                        .setTitle("检查更新失败")
                        .setMessage("当前版本：${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})\n\n原因：${err.message}")
                        .setPositiveButton("确定", null)
                        .show()
                }.onSuccess { rel ->
                    if (rel.versionCode <= BuildConfig.VERSION_CODE) {
                        AlertDialog.Builder(this)
                            .setTitle("已是最新版本")
                            .setMessage("当前版本：${BuildConfig.VERSION_NAME}\n最新线上版本：${rel.versionName}")
                            .setPositiveButton("确定", null)
                            .show()
                    } else {
                        val sizeMb = if (rel.sizeBytes > 0) String.format("%.1f MB", rel.sizeBytes / 1048576.0) else "未知大小"
                        val msg = buildString {
                            append("当前版本：${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})\n")
                            append("发现新版：${rel.versionName} (code ${rel.versionCode})\n")
                            if (rel.coreVersion.isNotBlank()) append("内置核心：v${rel.coreVersion}\n")
                            append("包体大小：$sizeMb\n")
                            if (rel.notes.isNotBlank()) append("\n更新说明：\n${rel.notes}")
                            append("\n\n支持直接覆盖升级，本地存档与配置将完整保留。")
                        }
                        AlertDialog.Builder(this)
                            .setTitle("发现新版本")
                            .setMessage(msg)
                            .setPositiveButton("下载并安装") { _, _ -> downloadAndInstallApk(rel) }
                            .setNegativeButton("暂不更新", null)
                            .show()
                    }
                }
            }
        }
    }

    private fun downloadAndInstallApk(release: AndroidReleaseInfo) {
        val progressText = TextView(this).apply {
            text = "正在连接镜像下载…"
            setPadding(dp(24), dp(16), dp(24), dp(8))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("下载 ${release.versionName}")
            .setView(progressText)
            .setCancelable(false)
            .show()

        ioExecutor.execute {
            val result = AppUpdater.downloadAndVerifyApk(this, release) { done, total ->
                val text = if (total > 0) {
                    val pct = (done * 100 / total).coerceIn(0, 100)
                    String.format("已下载 %.1f / %.1f MB (%d%%)", done / 1048576.0, total / 1048576.0, pct)
                } else {
                    String.format("已下载 %.1f MB…", done / 1048576.0)
                }
                runOnUiThread { progressText.text = text }
            }
            runOnUiThread {
                dialog.dismiss()
                result.onFailure { err ->
                    AlertDialog.Builder(this)
                        .setTitle("下载失败")
                        .setMessage(err.message ?: "未知错误")
                        .setPositiveButton("在浏览器打开下载页") { _, _ ->
                            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.releasePageUrl))) }
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }.onSuccess { apkFile ->
                    if (!AppUpdater.canRequestInstallPackages(this)) {
                        pendingInstallApk = apkFile
                        AlertDialog.Builder(this)
                            .setTitle("需要允许安装应用")
                            .setMessage("校验通过！请在系统设置中允许 DiceFrame 安装更新包，返回后将自动继续覆盖升级。")
                            .setPositiveButton("去开启") { _, _ ->
                                AppUpdater.openInstallPermissionSettings(this)
                            }
                            .setNegativeButton("取消") { _, _ -> pendingInstallApk = null }
                            .show()
                    } else {
                        AppUpdater.launchApkInstaller(this, apkFile)
                    }
                }
            }
        }
    }

    private fun confirmResetUiBundle() {
        AlertDialog.Builder(this)
            .setTitle("重置回内置前端")
            .setMessage("将清除外部下载的前端热更新包指向与 WebView 缓存，恢复到随 APK 内置的界面（不影响任何游戏存档与配置）。")
            .setPositiveButton("立即重置") { _, _ ->
                DiceFrameService.resetUiBundle(this)
                webView.clearCache(true)
                loadedOrigin = ""
                if (hostPrefs.isRemoteMode) {
                    webView.reload()
                } else {
                    DiceFrameService.restart(this)
                }
                Toast.makeText(this, "已重置回内置前端，正在重载…", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun promptRemoteUrlDialog() {
        val input = EditText(this).apply {
            hint = "例如 http://192.168.1.10:18000 或 https://your-host"
            setText(hostPrefs.remoteUrl)
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle("连接远程 DiceFrame 服务器")
            .setView(input)
            .setPositiveButton("连接") { _, _ ->
                val raw = input.text.toString().trim()
                val normalized = OriginGuard.normalizeBaseUrl(raw)
                if (normalized == null) {
                    Toast.makeText(this, "请输入有效的 http:// 或 https:// 服务器地址", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                hostPrefs.isRemoteMode = true
                hostPrefs.remoteUrl = normalized
                openRemoteServer(normalized)
            }
            .setNeutralButton("扫码配对") { _, _ -> launchQrScanner() }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showPythonLogsDialog() {
        val logs = runCatching { DiceFrameService.fetchRecentLogs(200) }
            .getOrDefault("(Python 引擎尚未启动)")
            .ifBlank { "(暂无日志)" }
        val tv = TextView(this).apply {
            text = logs
            textSize = 11f
            setTextIsSelectable(true)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val scroll = ScrollView(this).apply { addView(tv) }
        AlertDialog.Builder(this)
            .setTitle("DiceFrame Python 日志")
            .setView(scroll)
            .setPositiveButton("复制日志") { _, _ ->
                val cm = getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("diceframe-logs", logs))
                Toast.makeText(this, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("关闭", null)
            .show()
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
}
