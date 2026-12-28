package com.diceframe.app.capabilities

import android.app.Activity
import android.content.Intent
import android.util.Base64
import com.diceframe.app.BridgeResponder
import com.diceframe.app.FileShareBridge
import com.diceframe.app.IncomingFilePayload
import com.diceframe.app.NativeCapabilityModule
import com.diceframe.app.NativeModuleHost
import org.json.JSONObject
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicReference

/**
 * Pluggable system share & external file import module.
 *
 * - Outbound: shares character card JSON / PNG or plain text via AndroidX `ShareCompat`.
 * - Inbound: intercepts `ACTION_VIEW` / `ACTION_SEND` files from WeChat/QQ/File Manager,
 *   pushes `incoming_file` events to WebView AND retains the latest payload for cold-start
 *   retrieval via `consumePendingIncomingFile`.
 */
class FileShareCapability(
    private val activity: Activity,
    private val ioExecutor: ExecutorService,
    private val onNativeIncomingFile: ((IncomingFilePayload) -> Unit)? = null,
) : NativeCapabilityModule {

    private var moduleHost: NativeModuleHost? = null
    private val pendingIncoming = AtomicReference<IncomingFilePayload?>(null)

    override val moduleId: String = "file_share"

    override fun capabilityTags(): List<String> = listOf("file_share", "incoming_file")

    override fun supportedMethods(): Set<String> = setOf(
        "shareFile",
        "shareText",
        "consumePendingIncomingFile",
    )

    override fun onAttach(host: NativeModuleHost) {
        moduleHost = host
    }

    override fun onNewIntent(intent: Intent): Boolean = inspectIncomingIntent(intent)

    /** Called during Activity cold start so files opened before launch are also captured. */
    fun inspectIncomingIntent(intent: Intent?): Boolean {
        val uri = FileShareBridge.extractIncomingUri(intent) ?: return false
        val hintMime = intent?.type
        ioExecutor.execute {
            FileShareBridge.readIncomingUri(activity, uri, hintMime)
                .onSuccess { payload ->
                    pendingIncoming.set(payload)
                    moduleHost?.dispatchEvent("incoming_file", payload.toJson())
                    val cb = onNativeIncomingFile
                    if (cb != null) {
                        val host = moduleHost
                        if (host != null) host.runOnUiThread { cb(payload) } else cb(payload)
                    }
                }
        }
        return true
    }

    override fun handle(method: String, params: JSONObject, responder: BridgeResponder) {
        when (method) {
            "shareText" -> {
                val title = params.optString("title", "").takeIf { it.isNotBlank() }
                val text = params.optString("text", "")
                runOnUi {
                    FileShareBridge.shareText(activity, title, text)
                        .onSuccess { responder.ok(JSONObject().put("shared", true)) }
                        .onFailure { responder.error(it.message ?: "系统分享失败") }
                }
            }
            "shareFile" -> {
                val filename = params.optString("filename", "diceframe-export.json")
                val mimeType = params.optString("mime_type", "application/json")
                val title = params.optString("title", "").takeIf { it.isNotBlank() }
                val base64 = params.optString("base64", "")
                val text = if (params.has("text") && !params.isNull("text")) params.optString("text", "") else null

                ioExecutor.execute {
                    val bytesResult = runCatching {
                        when {
                            base64.isNotBlank() -> Base64.decode(base64, Base64.DEFAULT)
                            text != null -> text.toByteArray(Charsets.UTF_8)
                            else -> throw IllegalArgumentException("缺少 base64 或 text 内容")
                        }
                    }
                    bytesResult.onFailure { err ->
                        responder.error(err.message ?: "无法解码分享文件内容")
                    }.onSuccess { bytes ->
                        runOnUi {
                            FileShareBridge.shareFileBytes(activity, filename, mimeType, bytes, title)
                                .onSuccess { responder.ok(JSONObject().put("shared", true)) }
                                .onFailure { responder.error(it.message ?: "文件分享失败") }
                        }
                    }
                }
            }
            "consumePendingIncomingFile" -> {
                val pending = pendingIncoming.getAndSet(null)
                val out = JSONObject().apply {
                    put("has_file", pending != null)
                    if (pending != null) put("file", pending.toJson())
                }
                responder.ok(out)
            }
            else -> responder.error("Unhandled file_share method: $method")
        }
    }

    private fun runOnUi(block: () -> Unit) {
        val host = moduleHost
        if (host != null) host.runOnUiThread(block) else block()
    }
}
