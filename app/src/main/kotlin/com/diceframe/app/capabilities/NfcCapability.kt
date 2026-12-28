package com.diceframe.app.capabilities

import com.diceframe.app.BridgeResponder
import com.diceframe.app.NativeCapabilityModule
import com.diceframe.app.NativeModuleHost
import com.diceframe.app.NfcController
import com.diceframe.app.NfcEnvelope
import com.diceframe.app.NfcSessionMode
import org.json.JSONObject

/**
 * Pluggable Android NFC module (physical NTAG read/write + phone-to-phone HCE share).
 *
 * Automatically disables reader mode and releases HCE preferred service on `onPause` /
 * `onDestroy` so system wallets (Huawei/Mi/OPPO Pay) are never disrupted.
 */
class NfcCapability(
    private val controller: NfcController,
) : NativeCapabilityModule {

    private var moduleHost: NativeModuleHost? = null

    override val moduleId: String = "nfc"

    override fun capabilityTags(): List<String> {
        if (!controller.isSupported) return emptyList()
        return buildList {
            add("nfc_tag")
            if (controller.isHceSupported) add("nfc_hce")
        }
    }

    override fun supportedMethods(): Set<String> = setOf(
        "getNfcStatus",
        "nfcStartRead",
        "nfcWriteTag",
        "nfcStartHceShare",
        "nfcStopSession",
        "openNfcSettings",
    )

    override fun hostInfoExtras(): Map<String, Any?> = mapOf(
        "nfc_supported" to controller.isSupported,
        "nfc_enabled" to controller.isEnabled,
        "nfc_hce_supported" to controller.isHceSupported,
    )

    override fun onAttach(host: NativeModuleHost) {
        moduleHost = host
    }

    override fun onResume() {
        controller.onResume()
    }

    override fun onPause() {
        controller.onPause()
    }

    override fun onDestroy() {
        controller.onDestroy()
    }

    fun emitPayloadReceived(envelope: NfcEnvelope, source: String) {
        moduleHost?.dispatchEvent(
            "nfc_payload",
            envelope.toJson().put("source", source),
        )
    }

    fun emitWriteCompleted(result: Result<Int>) {
        val data = JSONObject().apply {
            put("ok", result.isSuccess)
            result.onSuccess { put("bytes_written", it) }
            result.onFailure { put("error", it.message ?: "NFC 写入失败") }
        }
        moduleHost?.dispatchEvent("nfc_write_result", data)
    }

    fun emitHceSent(label: String) {
        moduleHost?.dispatchEvent(
            "nfc_hce_sent",
            JSONObject().put("label", label),
        )
    }

    fun emitError(message: String) {
        moduleHost?.dispatchEvent(
            "nfc_error",
            JSONObject().put("error", message),
        )
    }

    fun emitSessionEnded(previousMode: NfcSessionMode, reason: String) {
        moduleHost?.dispatchEvent(
            "nfc_session_ended",
            JSONObject().apply {
                put("previous_mode", previousMode.wireValue)
                put("reason", reason)
            },
        )
    }

    override fun handle(method: String, params: JSONObject, responder: BridgeResponder) {
        when (method) {
            "getNfcStatus" -> responder.ok(controller.status().toJson())
            "nfcStartRead" -> {
                val timeoutSec = params.optInt("timeout_sec", NfcController.DEFAULT_READ_WRITE_TIMEOUT_SEC)
                runOnUi {
                    controller.startReadSession(timeoutSec)
                        .onSuccess { responder.ok(it.toJson()) }
                        .onFailure { responder.error(it.message ?: "无法开启 NFC 读取") }
                }
            }
            "nfcWriteTag" -> {
                val type = params.optString("type", "card").trim().ifEmpty { "card" }
                val payload = params.optString("payload", "")
                val fallbackUri = params.optString("fallback_uri", "").takeIf { it.isNotBlank() }
                val timeoutSec = params.optInt("timeout_sec", NfcController.DEFAULT_READ_WRITE_TIMEOUT_SEC)
                if (payload.isEmpty()) {
                    responder.error("缺少 NFC 写入载荷 (payload)")
                    return
                }
                runOnUi {
                    controller.startWriteTagSession(NfcEnvelope(type, payload), fallbackUri, timeoutSec)
                        .onSuccess { responder.ok(it.toJson()) }
                        .onFailure { responder.error(it.message ?: "无法进入 NFC 写卡模式") }
                }
            }
            "nfcStartHceShare" -> {
                val type = params.optString("type", "card").trim().ifEmpty { "card" }
                val payload = params.optString("payload", "")
                val ttlSec = params.optInt("ttl_sec", 60)
                val label = params.optString("label", "")
                if (payload.isEmpty()) {
                    responder.error("缺少碰一碰分享载荷 (payload)")
                    return
                }
                runOnUi {
                    controller.startHceShareSession(NfcEnvelope(type, payload), ttlSec, label)
                        .onSuccess { responder.ok(it.toJson()) }
                        .onFailure { responder.error(it.message ?: "无法开启 NFC 碰一碰分享") }
                }
            }
            "nfcStopSession" -> {
                runOnUi {
                    controller.stopSession()
                    responder.ok(controller.status().toJson())
                }
            }
            "openNfcSettings" -> {
                runOnUi {
                    val opened = controller.openNfcSettings()
                    responder.ok(JSONObject().put("opened", opened))
                }
            }
            else -> responder.error("Unhandled nfc method: $method")
        }
    }

    private fun runOnUi(block: () -> Unit) {
        val host = moduleHost
        if (host != null) host.runOnUiThread(block) else block()
    }
}
