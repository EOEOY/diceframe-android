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
    private lateinit var floatingMenuButton: TextView

    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var pendingWebPermission: PermissionRequest? = null
    private var pendingInstallApk: File? = null
    private var loadedOrigin: String = ""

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

        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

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
        ServerStateBus.unsubscribe(stateListener)
        ioExecutor.shutdownNow()
        webView.destroy()
        super.onDestroy()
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

        remoteButton = Button(this).apply {
            text = "连接远程服务器"
            setOnClickListener { showHostOptionsDialog() }
        }
        buttonRow.addView(remoteButton)
        overlayView.addView(buttonRow)
        rootContainer.addView(overlayView)

        // Compact draggable pill to access engine menu without blocking top/bottom UI bars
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
            installDraggableClick(this) { showHostOptionsDialog() }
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

        // Stable JSBridge contract for future frontend-v3 direct integration (window.__DF_ANDROID__)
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

    private fun showHostOptionsDialog() {
        val subtitle = if (isRemoteMode()) {
            "当前连接：${getRemoteUrl()}"
        } else {
            val snap = ServerStateBus.current
            "内置核心 v${BuildConfig.CORE_VERSION} · ${snap.url.ifBlank { "本地引擎" }}"
        }
        val items = listOf(
            DfSheetDialog.ActionItem(
                title = "跨端接力同步",
                subtitle = "局域网 / 直连电脑，或 WebDAV 云端加密中转",
                badge = "PC ↔ 手机",
                accent = true,
            ) { openHandoffSyncDialog() },
            DfSheetDialog.ActionItem(
                title = "检查 App 更新",
                subtitle = "当前 v${BuildConfig.VERSION_NAME} · 支持直接覆盖升级",
                badge = "更新",
            ) { checkForApkUpdate() },
            DfSheetDialog.ActionItem(
                title = if (isRemoteMode()) "切回本机全量引擎" else "连接远程 DiceFrame 服务器",
                subtitle = if (isRemoteMode()) "停止远程连接，恢复使用手机内置 Python 引擎" else "仅作轻客户端接入家里的电脑或云服务器",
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
            DfSheetDialog.ActionItem(
                title = "重新加载当前页面",
                subtitle = "刷新前端界面（不重启本地 Python 引擎）",
            ) { webView.reload() },
            DfSheetDialog.ActionItem(
                title = "重启本机引擎",
                subtitle = "重新拉起内置 Python 服务（端口保持 18765）",
            ) {
                prefs.edit().putBoolean(KEY_REMOTE_MODE, false).apply()
                loadedOrigin = ""
                ServerStateBus.subscribe(stateListener)
                DiceFrameService.restart(this)
            },
            DfSheetDialog.ActionItem(
                title = "重置回内置前端",
                subtitle = "清除外部热更新包与 WebView 缓存（不影响存档）",
            ) { confirmResetUiBundle() },
            DfSheetDialog.ActionItem(
                title = "查看 Python 引擎日志",
                subtitle = "用于排查问题或一键复制诊断日志",
            ) { showPythonLogsDialog() },
        )
        DfSheetDialog.showActionSheet(
            activity = this,
            title = "DiceFrame 控制面板",
            subtitle = subtitle,
            items = items,
        )
    }

    private fun openHandoffSyncDialog() {
        HandoffSyncDialog(this, ioExecutor) {
            if (!isRemoteMode()) {
                webView.reload()
            }
        }.show()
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
                if (isRemoteMode()) {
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
            hint = "例如 http://192.168.1.10:8080 或 https://your-host"
            setText(getRemoteUrl())
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle("连接远程 DiceFrame 服务器")
            .setView(input)
            .setPositiveButton("连接") { _, _ ->
                val raw = input.text.toString().trim()
                val normalized = if (raw.startsWith("http://") || raw.startsWith("https://")) raw else "http://$raw"
                prefs.edit()
                    .putBoolean(KEY_REMOTE_MODE, true)
                    .putString(KEY_REMOTE_URL, normalized)
                    .apply()
                openRemoteServer(normalized)
            }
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
            runOnUiThread { checkForApkUpdate() }
        }

        @JavascriptInterface
        fun openHostMenu() {
            runOnUiThread { showHostOptionsDialog() }
        }

        @JavascriptInterface
        fun resetUiBundle() {
            runOnUiThread { confirmResetUiBundle() }
        }

        @JavascriptInterface
        fun openHandoffSync() {
            runOnUiThread { openHandoffSyncDialog() }
        }
    }

    companion object {
        private const val PREFS_NAME = "diceframe_android_prefs"
        private const val KEY_REMOTE_MODE = "remote_mode"
        private const val KEY_REMOTE_URL = "remote_url"
    }
}
