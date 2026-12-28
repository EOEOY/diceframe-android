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
    fun onOpenHandoffSync()
    fun onSyncSystemBars(bgHex: String, isLight: Boolean)
    fun onSyncLocale(locale: String)
}

/**
 * Core Android shell actions: APK updater, control center, handoff sync, UI bundle
 * escape hatch, dynamic system bars, live locale sync, and paired node metadata.
 */
class CoreHostCapability(
    private val prefs: HostPrefs,
    private val actions: CoreHostActions,
) : NativeCapabilityModule {

    private var moduleHost: NativeModuleHost? = null

    override val moduleId: String = "core_host"

    override fun capabilityTags(): List<String> = listOf(
        "apk_update",
        "handoff_sync",
        "paired_nodes",
        "system_bars_sync",
        "locale_sync",
    )

    override fun supportedMethods(): Set<String> = setOf(
        "checkApkUpdate",
        "openHostMenu",
        "resetUiBundle",
        "openHandoffSync",
        "syncSystemBars",
        "syncLocale",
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
            "openHandoffSync" -> {
                runOnUi { actions.onOpenHandoffSync() }
                responder.ok(JSONObject().put("opened", true))
            }
            "syncSystemBars" -> {
                val bgHex = params.optString("bgHex", "").trim()
                val isLight = params.optBoolean("isLight", false)
                if (bgHex.isNotEmpty()) {
                    runOnUi { actions.onSyncSystemBars(bgHex, isLight) }
                }
                responder.ok(JSONObject().put("applied", bgHex.isNotEmpty()))
            }
            "syncLocale" -> {
                val locale = params.optString("locale", "").trim()
                if (locale.isNotEmpty()) {
                    actions.onSyncLocale(locale)
                }
                responder.ok(JSONObject().put("applied", locale.isNotEmpty()))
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
