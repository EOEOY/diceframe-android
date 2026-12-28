package com.diceframe.app.capabilities

import com.diceframe.app.BridgeResponder
import com.diceframe.app.HostPrefs
import com.diceframe.app.NativeCapabilityModule
import com.diceframe.app.NativeModuleHost
import org.json.JSONObject

interface CoreHostActions {
    fun onCheckApkUpdate()
    fun onOpenHostMenu()
    fun onResetUiBundle()
}

/**
 * Core Android shell actions: APK updater, host menu, UI bundle escape hatch,
 * and paired server node metadata management.
 */
class CoreHostCapability(
    private val prefs: HostPrefs,
    private val actions: CoreHostActions,
) : NativeCapabilityModule {

    private var moduleHost: NativeModuleHost? = null

    override val moduleId: String = "core_host"

    override fun capabilityTags(): List<String> = listOf("apk_update", "paired_nodes")

    override fun supportedMethods(): Set<String> = setOf(
        "checkApkUpdate",
        "openHostMenu",
        "resetUiBundle",
        "getPairedNodes",
        "removePairedNode",
    )

    override fun onAttach(host: NativeModuleHost) {
        moduleHost = host
    }

    override fun handle(method: String, params: JSONObject, responder: BridgeResponder) {
        when (method) {
            "checkApkUpdate" -> {
                runOnUi { actions.onCheckApkUpdate() }
                responder.ok(JSONObject().put("started", true))
            }
            "openHostMenu" -> {
                runOnUi { actions.onOpenHostMenu() }
                responder.ok(JSONObject().put("opened", true))
            }
            "resetUiBundle" -> {
                runOnUi { actions.onResetUiBundle() }
                responder.ok(JSONObject().put("opened", true))
            }
            "getPairedNodes" -> {
                responder.ok(JSONObject().put("nodes", prefs.pairedNodesPublicJson()))
            }
            "removePairedNode" -> {
                val removed = prefs.removePairedNode(params.optString("origin", ""))
                responder.ok(JSONObject().put("removed", removed))
            }
            else -> responder.error("Unhandled core_host method: $method")
        }
    }

    private fun runOnUi(block: () -> Unit) {
        val host = moduleHost
        if (host != null) host.runOnUiThread(block) else block()
    }
}
