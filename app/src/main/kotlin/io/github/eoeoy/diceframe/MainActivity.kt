package io.github.eoeoy.diceframe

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
    private var loadedOrigin: String = ""

    private val prefs by lazy { getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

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
    ) { /* optional: foreground service works even if user declines notification */ }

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

    override fun onDestroy() {
        ServerStateBus.unsubscribe(stateListener)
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
        WebView.setWebContentsDebuggingEnabled(true)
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

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                val targetHost = uri.host.orEmpty()
                val currentHost = runCatching { Uri.parse(loadedOrigin).host.orEmpty() }.getOrDefault("")
                val isSameHost = targetHost == currentHost || targetHost == "127.0.0.1" || targetHost == "localhost"
                if (isSameHost || uri.scheme == "blob" || uri.scheme == "data") {
                    return false
                }
                // External links (docs, GitHub, etc.) open in the system browser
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
        val modeLabel = if (isRemoteMode()) "当前：远程模式 (${getRemoteUrl()})" else "当前：本机全量引擎 (${ServerStateBus.current.url.ifBlank { "启动中" }})"
        val items = arrayOf(
            "切换到本机全量引擎",
            "连接到远程 DiceFrame 服务器…",
            "重新加载当前页面",
            "重启本机引擎",
            "查看 Python 引擎日志",
        )
        AlertDialog.Builder(this)
            .setTitle(modeLabel)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        prefs.edit().putBoolean(KEY_REMOTE_MODE, false).apply()
                        loadedOrigin = ""
                        ServerStateBus.subscribe(stateListener)
                        DiceFrameService.start(this)
                    }
                    1 -> promptRemoteUrlDialog()
                    2 -> webView.reload()
                    3 -> {
                        prefs.edit().putBoolean(KEY_REMOTE_MODE, false).apply()
                        loadedOrigin = ""
                        ServerStateBus.subscribe(stateListener)
                        DiceFrameService.restart(this)
                    }
                    4 -> showPythonLogsDialog()
                }
            }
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

    companion object {
        private const val PREFS_NAME = "diceframe_android_prefs"
        private const val KEY_REMOTE_MODE = "remote_mode"
        private const val KEY_REMOTE_URL = "remote_url"
    }
}
