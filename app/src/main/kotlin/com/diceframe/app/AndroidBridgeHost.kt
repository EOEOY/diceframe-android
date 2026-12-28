package com.diceframe.app

import android.app.Activity
import android.content.Intent
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure AndroidX WebKit bridge socket (`WebViewCompat.addWebMessageListener`) backed
 * by a pluggable [CapabilityRegistry].
 *
 * Architectural invariant (enforced automatically by `CapabilityArchitectureTest`):
 * this class knows NOTHING about concrete feature modules (haptics, QR, audio, NFC, etc.).
 * It only handles:
 * - Chromium-enforced Origin allowlisting on `window.__DF_ANDROID__`
 * - `getHostInfo` aggregation from registered modules
 * - Method dispatch to [CapabilityRegistry] & async `postMessage` responses/events
 * - Activity lifecycle forwarding (`onResume`, `onPause`, `onDestroy`, `onNewIntent`)
 */
class AndroidBridgeHost(
    private val activity: Activity,
    private val webView: WebView,
    private val prefs: HostPrefs,
    private val currentModeProvider: () -> String,
    val registry: CapabilityRegistry = CapabilityRegistry(),
) : NativeModuleHost {

    @Volatile
    private var allowedOrigins: Set<String> = emptySet()

    @Volatile
    private var isRegistered: Boolean = false

    @Volatile
    private var activeReplyProxy: JavaScriptReplyProxy? = null

    init {
        registry.attachHost(this)
    }

    val isBridgeActive: Boolean
        get() = isRegistered

    fun register(module: NativeCapabilityModule) {
        registry.register(module)
    }

    fun unregister(moduleId: String): Boolean = registry.unregister(moduleId)

    /**
     * Re-binds the exact set of trusted origins whenever switching between local
     * embedded engine (`http://127.0.0.1:<port>`) and a remote server URL.
     */
    fun updateAllowedOrigins(origins: Set<String>) {
        allowedOrigins = origins
        activeReplyProxy = null

        val supported = runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
        }.getOrDefault(false)
        if (!supported) {
            isRegistered = false
            return
        }

        activity.runOnUiThread {
            runCatching {
                WebViewCompat.removeWebMessageListener(webView, JS_OBJECT_NAME)
            }
            if (origins.isEmpty()) {
                isRegistered = false
                return@runOnUiThread
            }
            isRegistered = runCatching {
                WebViewCompat.addWebMessageListener(
                    webView,
                    JS_OBJECT_NAME,
                    origins,
                ) { _, message, sourceOrigin, isMainFrame, replyProxy ->
                    if (!isMainFrame) return@addWebMessageListener
                    if (!OriginGuard.isOriginAllowed(sourceOrigin.toString(), allowedOrigins)) {
                        return@addWebMessageListener
                    }
                    activeReplyProxy = replyProxy
                    val raw = message.data ?: return@addWebMessageListener
                    handleMessage(raw, replyProxy)
                }
                true
            }.getOrDefault(false)
        }
    }

    fun buildHostInfoJson(): JSONObject {
        val caps = JSONArray().apply {
            for (tag in registry.allCapabilities()) {
                put(tag)
            }
        }
        return JSONObject().apply {
            put("platform", "android")
            put("platform_channel", "android-apk")
            put("transport", "androidx_web_message_listener")
            put("bridge_active", isRegistered)
            put("application_id", BuildConfig.APPLICATION_ID)
            put("version_code", BuildConfig.VERSION_CODE)
            put("version_name", BuildConfig.VERSION_NAME)
            put("core_version", BuildConfig.CORE_VERSION)
            put("update_repo", BuildConfig.UPDATE_REPO)
            put("allow_ui_hot_update", BuildConfig.ALLOW_UI_HOT_UPDATE)
            put("mode", currentModeProvider())
            put("install_id", prefs.getOrCreateInstallId())
            for ((key, value) in registry.mergedHostInfoExtras()) {
                if (value != null) put(key, value)
            }
            put("capabilities", caps)
        }
    }

    override fun dispatchEvent(eventName: String, data: JSONObject) {
        val proxy = activeReplyProxy ?: return
        val envelope = JSONObject().apply {
            put("type", "event")
            put("event", eventName)
            put("data", data)
        }
        activity.runOnUiThread {
            runCatching { proxy.postMessage(envelope.toString()) }
        }
    }

    override fun runOnUiThread(action: () -> Unit) {
        activity.runOnUiThread(action)
    }

    fun onResume() = registry.dispatchResume()

    fun onPause() = registry.dispatchPause()

    fun onDestroy() = registry.dispatchDestroy()

    fun onNewIntent(intent: Intent): Boolean = registry.dispatchNewIntent(intent)

    private fun handleMessage(raw: String, replyProxy: JavaScriptReplyProxy) {
        val req = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val requestId = req.optString("id", "").trim()
        val method = req.optString("method", "").trim()
        val params = req.optJSONObject("params") ?: JSONObject()
        if (method.isEmpty()) return

        val responder = OneShotReplyResponder(requestId, replyProxy)
        if (method == CapabilityRegistry.RESERVED_HOST_INFO_METHOD) {
            responder.ok(buildHostInfoJson())
            return
        }

        val module = registry.resolveMethod(method)
        if (module == null) {
            responder.error("Unsupported bridge method: $method")
            return
        }
        runCatching {
            module.handle(method, params, responder)
        }.onFailure { err ->
            responder.error(err.message ?: err.javaClass.simpleName)
        }
    }

    private inner class OneShotReplyResponder(
        private val requestId: String,
        private val replyProxy: JavaScriptReplyProxy,
    ) : BridgeResponder {
        private val sent = AtomicBoolean(false)

        override fun ok(data: Any?) {
            send(ok = true, payload = data ?: JSONObject())
        }

        override fun error(message: String) {
            send(ok = false, payload = message)
        }

        private fun send(ok: Boolean, payload: Any) {
            if (requestId.isEmpty() || !sent.compareAndSet(false, true)) return
            val envelope = JSONObject().apply {
                put("type", "response")
                put("id", requestId)
                put("ok", ok)
                if (ok) put("data", payload) else put("error", payload.toString())
            }
            activity.runOnUiThread {
                runCatching { replyProxy.postMessage(envelope.toString()) }
            }
        }
    }

    companion object {
        const val JS_OBJECT_NAME = "__DF_ANDROID__"
    }
}
