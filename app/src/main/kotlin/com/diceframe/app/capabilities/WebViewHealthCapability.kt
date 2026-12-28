package com.diceframe.app.capabilities

import com.diceframe.app.BridgeResponder
import com.diceframe.app.NativeCapabilityModule
import com.diceframe.app.NativeModuleHost
import com.diceframe.app.WebViewHealthInfo
import org.json.JSONObject

/**
 * Exposes system WebView Chromium version diagnostics and store upgrade shortcut.
 */
class WebViewHealthCapability(
    private val healthInfo: WebViewHealthInfo,
    private val openWebViewStore: () -> Unit,
) : NativeCapabilityModule {

    private var moduleHost: NativeModuleHost? = null

    override val moduleId: String = "webview_health"

    override fun capabilityTags(): List<String> = listOf("webview_health")

    override fun supportedMethods(): Set<String> = setOf(
        "getWebViewHealth",
        "openWebViewStore",
    )

    override fun hostInfoExtras(): Map<String, Any?> = mapOf(
        "webview_package" to healthInfo.packageName,
        "webview_version" to healthInfo.versionName,
        "webview_chrome_major" to healthInfo.chromeMajor,
        "webview_status" to healthInfo.status.wireValue,
    )

    override fun onAttach(host: NativeModuleHost) {
        moduleHost = host
    }

    override fun handle(method: String, params: JSONObject, responder: BridgeResponder) {
        when (method) {
            "getWebViewHealth" -> responder.ok(healthInfo.toJson())
            "openWebViewStore" -> {
                val host = moduleHost
                if (host != null) host.runOnUiThread(openWebViewStore) else openWebViewStore()
                responder.ok(JSONObject().put("opened", true))
            }
            else -> responder.error("Unhandled webview_health method: $method")
        }
    }
}
