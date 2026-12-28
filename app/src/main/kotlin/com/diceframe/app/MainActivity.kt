package com.diceframe.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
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
import android.webkit.JavascriptInterface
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
import android.widget.ImageView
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
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private lateinit var rootContainer: FrameLayout
    private lateinit var webView: WebView
    private lateinit var overlayView: LinearLayout
    private lateinit var statusTitle: TextView
    private lateinit var statusSubtitle: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var errorScroll: ScrollView
    private lateinit var errorText: TextView
    private lateinit var retryButton: Button
    private lateinit var remoteButton: Button
    private lateinit var floatingControlButton: FrameLayout
    private lateinit var floatingUpdateDot: View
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
    private var pendingInstallApk: File? = null
    private var loadedOrigin: String = ""
    @Volatile
    private var availableRelease: AndroidReleaseInfo? = null

    private val prefs by lazy { getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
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
        if (!isRemoteMode()) {
            renderLocalSnapshot(snap)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        configureImmersiveSystemBars()
        buildLayout()
        applySystemBarInsets()
        configureWebView()
        setupBackNavigation()
        requestOptionalNotificationPermission()

        if (isRemoteMode()) {
            openRemoteServer(getRemoteUrl())
        } else {
            ServerStateBus.subscribe(stateListener)
            DiceFrameService.start(this)
        }

        scheduleSilentUpdateCheck()
    }

    override fun onResume() {
        super.onResume()
        val pendingApk = pendingInstallApk
        if (pendingApk != null && pendingApk.isFile && AppUpdater.canRequestInstallPackages(this)) {
            pendingInstallApk = null
            AppUpdater.launchApkInstaller(this, pendingApk)
        }
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(dimFloatingButtonRunnable)
        ServerStateBus.unsubscribe(stateListener)
        ioExecutor.shutdownNow()
        webView.destroy()
        super.onDestroy()
    }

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

    private fun applyDynamicSystemBarTheme(bgHex: String, isLight: Boolean) {
        val parsed = runCatching { Color.parseColor(bgHex) }.getOrNull() ?: return
        rootContainer.setBackgroundColor(parsed)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = isLight
            isAppearanceLightNavigationBars = isLight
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
            text = "正在准备运行环境…"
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
            text = "重试启动"
            visibility = View.GONE
            setOnClickListener {
                loadedOrigin = ""
                DiceFrameService.restart(this@MainActivity)
            }
        }
        buttonRow.addView(retryButton)

        remoteButton = Button(this).apply {
            text = "控制中心 / 连接远程"
            setOnClickListener { showControlCenter() }
        }
        buttonRow.addView(remoteButton)
        overlayView.addView(buttonRow)
        rootContainer.addView(overlayView)

        // Compact draggable dark-gold gear icon floating button with update badge dot
        floatingControlButton = FrameLayout(this).apply {
            contentDescription = "DiceFrame 控制中心"
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#CC1B1611"))
                setStroke(dp(1), Color.parseColor("#88D8AD52"))
            }
            elevation = dp(4).toFloat()
            layoutParams = FrameLayout.LayoutParams(dp(42), dp(42), Gravity.CENTER_VERTICAL or Gravity.END).apply {
                marginEnd = dp(10)
            }

            val icon = ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_settings_gear)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                layoutParams = FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)
            }
            addView(icon)

            floatingUpdateDot = View(this@MainActivity).apply {
                visibility = View.GONE
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#EF4444"))
                    setStroke(dp(1), Color.parseColor("#181410"))
                }
                layoutParams = FrameLayout.LayoutParams(dp(9), dp(9), Gravity.TOP or Gravity.END).apply {
                    topMargin = dp(4)
                    marginEnd = dp(4)
                }
            }
            addView(floatingUpdateDot)

            installDraggableClick(this) { showControlCenter() }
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

        webView.addJavascriptInterface(AndroidHostBridge(), "__DF_ANDROID__")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                val targetHost = uri.host.orEmpty()
                val currentHost = runCatching { Uri.parse(loadedOrigin).host.orEmpty() }.getOrDefault("")
                val isSameHost = targetHost == currentHost || targetHost == "127.0.0.1" || targetHost == "localhost"
                if (isSameHost || uri.scheme == "blob" || uri.scheme == "data") {
                    return false
                }
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                return true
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

    private fun openRemoteServer(url: String) {
        val clean = url.trim().trimEnd('/')
        if (!clean.startsWith("http://") && !clean.startsWith("https://")) {
            prefs.edit().putBoolean(KEY_REMOTE_MODE, false).apply()
            ServerStateBus.subscribe(stateListener)
            DiceFrameService.start(this)
            return
        }
        ServerStateBus.unsubscribe(stateListener)
        DiceFrameService.stop(this)
        overlayView.visibility = View.GONE
        webView.visibility = View.VISIBLE
        loadedOrigin = clean
        webView.loadUrl(clean)
    }

    // ---- Control Center Sheet ----

    private fun showControlCenter() {
        val subtitle = if (isRemoteMode()) {
            "远程客户端 · ${getRemoteUrl()}"
        } else {
            val snap = ServerStateBus.current
            "本机全量引擎 v${BuildConfig.VERSION_NAME} · ${snap.url.ifBlank { "启动中" }}"
        }
        val foundUpdate = availableRelease
        val updateBadge = if (foundUpdate != null && foundUpdate.versionCode > BuildConfig.VERSION_CODE) {
            "有新版"
        } else {
            "v${BuildConfig.VERSION_NAME}"
        }

        val primaryCards = listOf(
            DfSheetDialog.ActionItem(
                title = "跨端接力同步",
                subtitle = "局域网直连电脑或 WebDAV 端到端加密中转",
                badge = "PC ↔ 手机",
                accent = true,
            ) { openHandoffSyncDialog() },
            DfSheetDialog.ActionItem(
                title = "检查 App 更新",
                subtitle = if (foundUpdate != null && foundUpdate.versionCode > BuildConfig.VERSION_CODE) {
                    "发现新版 ${foundUpdate.versionName}，支持原地覆盖升级"
                } else {
                    "核验官方发布通道，支持原地覆盖保留全部存档"
                },
                badge = updateBadge,
                accent = foundUpdate != null && foundUpdate.versionCode > BuildConfig.VERSION_CODE,
            ) { checkForApkUpdate(silent = false) },
        )

        val quickTiles = listOf(
            DfSheetDialog.TileItem(
                title = if (isRemoteMode()) "切回本机引擎" else "连接远程主机",
                subtitle = if (isRemoteMode()) "恢复手机内置后端" else "作为轻客户端连电脑",
            ) {
                if (isRemoteMode()) {
                    prefs.edit().putBoolean(KEY_REMOTE_MODE, false).apply()
                    loadedOrigin = ""
                    ServerStateBus.subscribe(stateListener)
                    DiceFrameService.start(this)
                } else {
                    promptRemoteUrlDialog()
                }
            },
            DfSheetDialog.TileItem(
                title = "刷新当前页面",
                subtitle = "重载界面，不重启引擎",
            ) { webView.reload() },
            DfSheetDialog.TileItem(
                title = "重启本机引擎",
                subtitle = "保持端口 18765 重拉",
            ) {
                prefs.edit().putBoolean(KEY_REMOTE_MODE, false).apply()
                loadedOrigin = ""
                ServerStateBus.subscribe(stateListener)
                DiceFrameService.restart(this)
            },
            DfSheetDialog.TileItem(
                title = "重置内置前端",
                subtitle = "清热更缓存，保存档",
            ) { confirmResetUiBundle() },
        )

        val logRow = DfSheetDialog.ActionItem(
            title = "查看 Python 引擎日志",
            subtitle = "排查问题或一键复制诊断日志",
            badge = "诊断",
        ) { showPythonLogsDialog() }

        DfSheetDialog.showControlCenter(
            activity = this,
            title = "DiceFrame 控制中心",
            subtitle = subtitle,
            primaryCards = primaryCards,
            quickTiles = quickTiles,
            secondaryRow = logRow,
        )
    }

    private fun openHandoffSyncDialog() {
        HandoffSyncDialog(this, ioExecutor) {
            if (!isRemoteMode()) {
                webView.reload()
            }
        }.show()
    }

    // ---- Automatic & Manual APK Updates ----

    private fun scheduleSilentUpdateCheck() {
        val lastCheck = prefs.getLong(KEY_LAST_UPDATE_CHECK_MS, 0L)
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
                title = "检查 App 更新",
                message = "正在连接更新通道（${BuildConfig.UPDATE_REPO}）…",
            )
        } else {
            null
        }

        ioExecutor.execute {
            val result = AppUpdater.checkLatestRelease()
            runOnUiThread {
                progress?.dismiss()
                if (isFinishing || isDestroyed) return@runOnUiThread

                result.onFailure { err ->
                    if (!silent) {
                        DfSheetDialog.showConfirm(
                            activity = this,
                            title = "检查更新失败",
                            message = "当前版本：${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})\n\n原因：${err.message}",
                            positiveText = "确定",
                        )
                    }
                }.onSuccess { rel ->
                    prefs.edit().putLong(KEY_LAST_UPDATE_CHECK_MS, System.currentTimeMillis()).apply()
                    if (rel.versionCode <= BuildConfig.VERSION_CODE) {
                        availableRelease = null
                        floatingUpdateDot.visibility = View.GONE
                        if (!silent) {
                            DfSheetDialog.showConfirm(
                                activity = this,
                                title = "已是最新版本",
                                message = "当前版本：${BuildConfig.VERSION_NAME}\n最新线上版本：${rel.versionName}",
                                positiveText = "确定",
                            )
                        }
                    } else {
                        availableRelease = rel
                        floatingUpdateDot.visibility = View.VISIBLE
                        val skippedCode = prefs.getInt(KEY_SKIPPED_VERSION_CODE, 0)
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
        val sizeMb = if (rel.sizeBytes > 0) String.format("%.1f MB", rel.sizeBytes / 1048576.0) else "未知大小"
        val msg = buildString {
            append("当前版本：${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE})\n")
            append("发现新版：${rel.versionName} (code ${rel.versionCode})\n")
            if (rel.coreVersion.isNotBlank()) append("内置核心：v${rel.coreVersion}\n")
            append("包体大小：$sizeMb\n")
            if (rel.notes.isNotBlank()) append("\n更新说明：\n${rel.notes}")
            append("\n\n支持原地覆盖升级，本地存档与配置将完整保留。")
        }
        DfSheetDialog.showConfirm(
            activity = this,
            title = "发现新版本 ${rel.versionName}",
            message = msg,
            positiveText = "立即下载并安装",
            onPositive = { downloadAndInstallApk(rel) },
            neutralText = if (allowSkip) "忽略此版本" else null,
            onNeutral = if (allowSkip) {
                {
                    prefs.edit().putInt(KEY_SKIPPED_VERSION_CODE, rel.versionCode).apply()
                    Toast.makeText(this, "已忽略 ${rel.versionName}，可随时在控制中心手动更新", Toast.LENGTH_SHORT).show()
                }
            } else {
                null
            },
            negativeText = "稍后提醒",
        )
    }

    private fun downloadAndInstallApk(release: AndroidReleaseInfo) {
        val progress = DfSheetDialog.showProgress(
            activity = this,
            title = "下载 ${release.versionName}",
            message = "正在连接镜像节点…",
            determinate = true,
        )

        ioExecutor.execute {
            val result = AppUpdater.downloadAndVerifyApk(this, release) { done, total ->
                runOnUiThread {
                    if (total > 0) {
                        val pct = (done * 100 / total).coerceIn(0, 100).toInt()
                        progress.setPercent(pct)
                        progress.updateMessage(
                            String.format("已下载 %.1f / %.1f MB (%d%%)", done / 1048576.0, total / 1048576.0, pct)
                        )
                    } else {
                        progress.updateMessage(String.format("已下载 %.1f MB…", done / 1048576.0))
                    }
                }
            }
            runOnUiThread {
                progress.dismiss()
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onFailure { err ->
                    DfSheetDialog.showConfirm(
                        activity = this,
                        title = "下载失败",
                        message = err.message ?: "未知错误",
                        positiveText = "在浏览器打开下载页",
                        onPositive = {
                            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.releasePageUrl))) }
                        },
                        negativeText = "取消",
                        danger = true,
                    )
                }.onSuccess { apkFile ->
                    if (!AppUpdater.canRequestInstallPackages(this)) {
                        pendingInstallApk = apkFile
                        DfSheetDialog.showConfirm(
                            activity = this,
                            title = "需要允许安装应用",
                            message = "安装包校验通过！请在系统设置中允许 DiceFrame 安装更新包，返回后将自动继续覆盖升级。",
                            positiveText = "去开启权限",
                            onPositive = { AppUpdater.openInstallPermissionSettings(this) },
                            negativeText = "取消",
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
            title = "重置回内置前端",
            message = "将清除外部下载的前端热更新包指向与 WebView 缓存，恢复到随 APK 内置的界面（不影响任何游戏存档与配置）。",
            positiveText = "立即重置",
            onPositive = {
                DiceFrameService.resetUiBundle(this)
                webView.clearCache(true)
                loadedOrigin = ""
                if (isRemoteMode()) {
                    webView.reload()
                } else {
                    DiceFrameService.restart(this)
                }
                Toast.makeText(this, "已重置回内置前端，正在重载…", Toast.LENGTH_SHORT).show()
            },
            negativeText = "取消",
            danger = true,
        )
    }

    private fun promptRemoteUrlDialog() {
        DfSheetDialog.showFormSheet(
            activity = this,
            title = "连接远程 DiceFrame 服务器",
            subtitle = "作为轻客户端接入你电脑或云服务器上的 DiceFrame 实例，随时可在控制中心切回本机全量引擎。",
            fields = listOf(
                DfSheetDialog.FormField(
                    key = "url",
                    label = "服务器地址",
                    hint = "例如 http://192.168.1.10:8080 或 https://your-host",
                    initialValue = getRemoteUrl(),
                ),
            ),
            submitText = "连接",
        ) { values, _ ->
            val raw = values["url"].orEmpty().trim()
            if (raw.isBlank()) {
                Toast.makeText(this, "请输入服务器地址", Toast.LENGTH_SHORT).show()
                return@showFormSheet
            }
            val normalized = if (raw.startsWith("http://") || raw.startsWith("https://")) raw else "http://$raw"
            prefs.edit()
                .putBoolean(KEY_REMOTE_MODE, true)
                .putString(KEY_REMOTE_URL, normalized)
                .apply()
            openRemoteServer(normalized)
        }
    }

    private fun showPythonLogsDialog() {
        val logs = runCatching { DiceFrameService.fetchRecentLogs(200) }
            .getOrDefault("(Python 引擎尚未启动)")
            .ifBlank { "(暂无日志)" }
        DfSheetDialog.showTextViewer(
            activity = this,
            title = "DiceFrame Python 日志",
            content = logs,
            monospace = true,
            actionText = "复制日志",
            onAction = {
                val cm = getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("diceframe-logs", logs))
                Toast.makeText(this, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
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

    private fun isRemoteMode(): Boolean = prefs.getBoolean(KEY_REMOTE_MODE, false)

    private fun getRemoteUrl(): String = prefs.getString(KEY_REMOTE_URL, "") ?: ""

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private inner class AndroidHostBridge {
        @JavascriptInterface
        fun getHostInfo(): String {
            return JSONObject().apply {
                put("platform", "android")
                put("platform_channel", "android-apk")
                put("application_id", BuildConfig.APPLICATION_ID)
                put("version_code", BuildConfig.VERSION_CODE)
                put("version_name", BuildConfig.VERSION_NAME)
                put("core_version", BuildConfig.CORE_VERSION)
                put("update_repo", BuildConfig.UPDATE_REPO)
                put("allow_ui_hot_update", BuildConfig.ALLOW_UI_HOT_UPDATE)
            }.toString()
        }

        @JavascriptInterface
        fun checkApkUpdate() {
            runOnUiThread { checkForApkUpdate(silent = false) }
        }

        @JavascriptInterface
        fun openHostMenu() {
            runOnUiThread { showControlCenter() }
        }

        @JavascriptInterface
        fun resetUiBundle() {
            runOnUiThread { confirmResetUiBundle() }
        }

        @JavascriptInterface
        fun openHandoffSync() {
            runOnUiThread { openHandoffSyncDialog() }
        }

        @JavascriptInterface
        fun syncSystemBars(bgHex: String, isLight: Boolean) {
            runOnUiThread { applyDynamicSystemBarTheme(bgHex, isLight) }
        }
    }

    companion object {
        private const val PREFS_NAME = "diceframe_android_prefs"
        private const val KEY_REMOTE_MODE = "remote_mode"
        private const val KEY_REMOTE_URL = "remote_url"
        private const val KEY_LAST_UPDATE_CHECK_MS = "last_update_check_ms"
        private const val KEY_SKIPPED_VERSION_CODE = "skipped_version_code"
        private const val AUTO_UPDATE_COOLDOWN_MS = 12L * 60L * 60L * 1000L
        private const val FLOATING_IDLE_ALPHA = 0.28f
        private const val FLOATING_ACTIVE_ALPHA = 0.95f
        private const val FLOATING_IDLE_DELAY_MS = 3000L
    }
}
