package com.diceframe.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.chaquo.python.Python
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

class DiceFrameService : Service() {

    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "diceframe-service-worker").apply { isDaemon = true }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        HostStrings.init(applicationContext)
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopEmbeddedAsync()
                return START_NOT_STICKY
            }
            ACTION_RESTART -> {
                promoteForeground(getString(R.string.notif_text_starting))
                worker.execute {
                    runCatching { stopPythonServer() }
                    startEmbeddedSync()
                }
                return START_STICKY
            }
            else -> {
                promoteForeground(getString(R.string.notif_text_starting))
                worker.execute { startEmbeddedSync() }
                return START_STICKY
            }
        }
    }

    override fun onDestroy() {
        runCatching { stopPythonServer() }
        worker.shutdownNow()
        ServerStateBus.update(ServerSnapshot(phase = ServerPhase.STOPPED, message = HostStrings.t("engine_stopped")))
        super.onDestroy()
    }

    private fun startEmbeddedSync() {
        val current = ServerStateBus.current
        if (current.phase == ServerPhase.READY && current.url.isNotBlank()) {
            val freshBootstrap = runCatching { mintBootstrapUrl() }.getOrDefault(current.bootstrapUrl)
            ServerStateBus.update(current.copy(bootstrapUrl = freshBootstrap.ifBlank { current.url }))
            updateNotification(getString(R.string.notif_text_ready, current.url))
            return
        }

        try {
            ServerStateBus.update(
                ServerSnapshot(phase = ServerPhase.EXTRACTING, message = HostStrings.t("verifying_assets"))
            )
            val appRoot = AssetExtractor.ensureExtracted(applicationContext) { progress ->
                ServerStateBus.update(
                    ServerSnapshot(phase = ServerPhase.EXTRACTING, message = progress)
                )
            }
            val dataDir = dataDirFor(applicationContext)

            ServerStateBus.update(
                ServerSnapshot(phase = ServerPhase.STARTING, message = HostStrings.t("starting_engine"))
            )
            val py = Python.getInstance()
            val mod = py.getModule("android_server")
            // port = -1 -> stick to preferred stable port 18765 so WebView localStorage persists across restarts
            val rawJson = mod.callAttr(
                "start_server",
                appRoot.absolutePath,
                dataDir.absolutePath,
                "127.0.0.1",
                -1,
                true,
                BuildConfig.VERSION_CODE,
                BuildConfig.VERSION_NAME,
                BuildConfig.UPDATE_REPO,
            ).toString()

            val obj = JSONObject(rawJson)
            if (!obj.optBoolean("ok", false)) {
                throw IllegalStateException(obj.optString("error", "Unknown Python startup failure"))
            }
            val url = obj.getString("url")
            val bootstrapUrl = obj.optString("bootstrap_url", url)
            val version = obj.optString("version", "")

            ServerStateBus.update(
                ServerSnapshot(
                    phase = ServerPhase.READY,
                    url = url,
                    bootstrapUrl = bootstrapUrl,
                    version = version,
                    message = HostStrings.t("engine_ready", version),
                )
            )
            updateNotification(getString(R.string.notif_text_ready, url))
        } catch (t: Throwable) {
            val logs = runCatching { fetchRecentLogs(120) }.getOrDefault("")
            val detail = buildString {
                append(t.javaClass.name).append(": ").append(t.message ?: "(no message)")
                append("\n\n").append(t.stackTraceToString())
                if (logs.isNotBlank()) {
                    append("\n\n--- Python Logs ---\n").append(logs)
                }
            }
            ServerStateBus.update(
                ServerSnapshot(
                    phase = ServerPhase.ERROR,
                    message = HostStrings.t("engine_failed", t.message ?: t.javaClass.simpleName),
                    errorDetail = detail,
                )
            )
            updateNotification(HostStrings.t("engine_failed_short"))
        }
    }

    private fun stopEmbeddedAsync() {
        worker.execute {
            runCatching { stopPythonServer() }
            ServerStateBus.update(ServerSnapshot(phase = ServerPhase.STOPPED, message = HostStrings.t("engine_stopped")))
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun stopPythonServer() {
        if (!Python.isStarted()) return
        val mod = Python.getInstance().getModule("android_server")
        mod.callAttr("stop_server", 8.0)
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.notif_channel_desc)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingOpen = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(pendingOpen)
            .build()
    }

    private fun promoteForeground(text: String) {
        val notif = buildNotification(text)
        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIF_ID, notif, serviceType)
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
    }

    companion object {
        private const val CHANNEL_ID = "diceframe_engine"
        private const val NOTIF_ID = 1001
        const val ACTION_START = "com.diceframe.app.action.START"
        const val ACTION_RESTART = "com.diceframe.app.action.RESTART"
        const val ACTION_STOP = "com.diceframe.app.action.STOP"

        fun dataDirFor(context: Context): File = File(context.filesDir, "diceframe_data").apply { mkdirs() }

        fun start(context: Context) {
            val intent = Intent(context, DiceFrameService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun restart(context: Context) {
            val intent = Intent(context, DiceFrameService::class.java).setAction(ACTION_RESTART)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, DiceFrameService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }

        fun mintBootstrapUrl(): String {
            if (!Python.isStarted()) return ""
            return Python.getInstance().getModule("android_server").callAttr("mint_bootstrap_url").toString()
        }

        fun getLocalAuthToken(context: Context): String {
            if (Python.isStarted()) {
                val fromPy = runCatching {
                    Python.getInstance().getModule("android_server").callAttr("get_local_auth_token").toString()
                }.getOrDefault("")
                if (fromPy.isNotBlank()) return fromPy
            }
            val tokenFile = File(dataDirFor(context), ".android_local_owner_token")
            return runCatching { tokenFile.readText().trim() }.getOrDefault("")
        }

        fun resetUiBundle(context: Context): Boolean {
            val dataDir = dataDirFor(context)
            // Always clean on filesystem directly so escape hatch works even if Python failed to boot
            val bundlesDir = File(dataDir, "ui_bundles")
            File(bundlesDir, "active.json").delete()
            File(bundlesDir, ".remote_cache.json").delete()
            return true
        }

        fun fetchRecentLogs(maxLines: Int = 200): String {
            if (!Python.isStarted()) return ""
            return Python.getInstance().getModule("android_server").callAttr("get_recent_logs", maxLines).toString()
        }
    }
}
