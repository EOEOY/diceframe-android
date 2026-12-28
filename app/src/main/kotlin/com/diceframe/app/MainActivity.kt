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
import java.util.Locale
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
        val data = result.data
        val uris = if (result.resultCode == RESULT_OK && data?.clipData != null) {
            val clip = data.clipData!!
            Array(clip.itemCount) { i -> clip.getItemAt(i).uri }
        } else {
            WebChromeClient.FileChooserParams.parseResult(result.resultCode, data)
        }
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

        HostStrings.init(this)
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

        remoteButton = Button(this).apply {
            text = HostStrings.t("control_or_remote")
            setOnClickListener { showControlCenter() }
        }
        buttonRow.addView(remoteButton)
        overlayView.addView(buttonRow)
        rootContainer.addView(overlayView)

        // Compact draggable dark-gold gear icon floating button with update badge dot
        floatingControlButton = FrameLayout(this).apply {
            contentDescription = HostStrings.t("cc_cdesc")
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
            HostStrings.t("cc_sub_remote", getRemoteUrl())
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

        val primaryCards = listOf(
            DfSheetDialog.ActionItem(
                title = HostStrings.t("cc_handoff_title"),
                subtitle = HostStrings.t("cc_handoff_sub"),
                badge = HostStrings.t("cc_handoff_badge"),
                accent = true,
            ) { openUnifiedHandoffPage() },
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
        )

        val quickTiles = listOf(
            DfSheetDialog.TileItem(
                title = if (isRemoteMode()) HostStrings.t("cc_tile_back_local") else HostStrings.t("cc_tile_remote"),
                subtitle = if (isRemoteMode()) HostStrings.t("cc_tile_back_local_sub") else HostStrings.t("cc_tile_remote_sub"),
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
                title = HostStrings.t("cc_tile_reload"),
                subtitle = HostStrings.t("cc_tile_reload_sub"),
            ) { webView.reload() },
            DfSheetDialog.TileItem(
                title = HostStrings.t("cc_tile_restart"),
                subtitle = HostStrings.t("cc_tile_restart_sub"),
            ) {
                prefs.edit().putBoolean(KEY_REMOTE_MODE, false).apply()
                loadedOrigin = ""
                ServerStateBus.subscribe(stateListener)
                DiceFrameService.restart(this)
            },
            DfSheetDialog.TileItem(
                title = HostStrings.t("cc_tile_reset_ui"),
                subtitle = HostStrings.t("cc_tile_reset_ui_sub"),
            ) { confirmResetUiBundle() },
        )

        val logRow = DfSheetDialog.ActionItem(
            title = HostStrings.t("cc_logs_title"),
            subtitle = HostStrings.t("cc_logs_sub"),
            badge = HostStrings.t("cc_logs_badge"),
        ) { showPythonLogsDialog() }

        DfSheetDialog.showControlCenter(
            activity = this,
            title = HostStrings.t("cc_title"),
            subtitle = subtitle,
            primaryCards = primaryCards,
            quickTiles = quickTiles,
            secondaryRow = logRow,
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
                title = HostStrings.t("cc_update_title"),
                message = HostStrings.t("upd_checking_msg", BuildConfig.UPDATE_REPO),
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
                    prefs.edit().putLong(KEY_LAST_UPDATE_CHECK_MS, System.currentTimeMillis()).apply()
                    if (rel.versionCode <= BuildConfig.VERSION_CODE) {
                        availableRelease = null
                        floatingUpdateDot.visibility = View.GONE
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
                    prefs.edit().putInt(KEY_SKIPPED_VERSION_CODE, rel.versionCode).apply()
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
                DiceFrameService.resetUiBundle(this)
                webView.clearCache(true)
                loadedOrigin = ""
                if (isRemoteMode()) {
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
                    initialValue = getRemoteUrl(),
                ),
            ),
            submitText = HostStrings.t("remote_connect"),
        ) { values, _ ->
            val raw = values["url"].orEmpty().trim()
            if (raw.isBlank()) {
                Toast.makeText(this, HostStrings.t("remote_url_empty"), Toast.LENGTH_SHORT).show()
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
            runOnUiThread { openUnifiedHandoffPage() }
        }

        @JavascriptInterface
        fun saveBase64File(filename: String, mimeType: String, base64Data: String) {
            NativeFileExporter.saveBase64Async(
                activity = this@MainActivity,
                executor = ioExecutor,
                rawFilename = filename,
                rawMimeType = mimeType,
                base64Data = base64Data,
            )
        }

        @JavascriptInterface
        fun syncSystemBars(bgHex: String, isLight: Boolean) {
            runOnUiThread { applyDynamicSystemBarTheme(bgHex, isLight) }
        }

        @JavascriptInterface
        fun syncLocale(locale: String) {
            HostStrings.setLocale(applicationContext, locale)
            runOnUiThread {
                if (::floatingControlButton.isInitialized) {
                    floatingControlButton.contentDescription = HostStrings.t("cc_cdesc")
                }
            }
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
