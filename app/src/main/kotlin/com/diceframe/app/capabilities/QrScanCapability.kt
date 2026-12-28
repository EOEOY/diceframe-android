package com.diceframe.app.capabilities

import com.diceframe.app.BridgeResponder
import com.diceframe.app.NativeCapabilityModule
import com.diceframe.app.NativeModuleHost
import org.json.JSONObject

/**
 * Pluggable offline QR scanner module (CameraX + ZXing + album picker).
 */
class QrScanCapability(
    private val launchScan: (title: String?, hint: String?, responder: BridgeResponder) -> Unit,
) : NativeCapabilityModule {

    private var moduleHost: NativeModuleHost? = null

    override val moduleId: String = "qr_scan"

    override fun capabilityTags(): List<String> = listOf(
        "qr_scan",
        "qr_album",
        "deep_link_pair",
    )

    override fun supportedMethods(): Set<String> = setOf("scanQrCode")

    override fun onAttach(host: NativeModuleHost) {
        moduleHost = host
    }

    override fun handle(method: String, params: JSONObject, responder: BridgeResponder) {
        when (method) {
            "scanQrCode" -> {
                val title = params.optString("title", "").takeIf { it.isNotBlank() }
                val hint = params.optString("hint", "").takeIf { it.isNotBlank() }
                val host = moduleHost
                if (host != null) {
                    host.runOnUiThread { launchScan(title, hint, responder) }
                } else {
                    launchScan(title, hint, responder)
                }
            }
            else -> responder.error("Unhandled qr_scan method: $method")
        }
    }
}
