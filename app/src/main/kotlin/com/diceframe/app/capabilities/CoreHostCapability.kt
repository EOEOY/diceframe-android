package com.diceframe.app.capabilities

import com.diceframe.app.BridgeResponder
import com.diceframe.app.HostPrefs
import com.diceframe.app.NativeCapabilityModule
import com.diceframe.app.NativeModuleHost
import com.diceframe.app.PageThemeSnapshot
import org.json.JSONArray
import org.json.JSONObject

interface CoreHostActions {
    fun onCheckApkUpdate()
    fun onOpenHostMenu()
    fun onRestartApp()
    fun onResetUiBundle()
    fun onOpenHandoffSync()
    fun onSaveBase64File(filename: String, mimeType: String, base64Data: String)
    fun onSyncSystemBars(bgHex: String, isLight: Boolean)
    fun onSyncPageTheme(theme: PageThemeSnapshot) {
        onSyncSystemBars(theme.bgHex, theme.isLight)
    }
    fun onSyncLocale(locale: String)
}

/**
 * Core Android shell actions: APK updater, control center, app restart, handoff sync,
 * native file export, UI bundle escape hatch, dynamic system bars, live locale sync,
 * and paired node metadata.
 */
class CoreHostCapability(
    private val actions: CoreHostActions,
    private val pairedNodesProvider: () -> JSONArray,
    private val removePairedNodeHandler: (origin: String) -> Boolean,
) : NativeCapabilityModule {

    constructor(
        prefs: HostPrefs,
        actions: CoreHostActions,
    ) : this(
        actions = actions,
        pairedNodesProvider = { prefs.pairedNodesPublicJson() },
        removePairedNodeHandler = { origin -> prefs.removePairedNode(origin) },
    )

    private var moduleHost: NativeModuleHost? = null

    override val moduleId: String = "core_host"

    override fun capabilityTags(): List<String> = listOf(
        "apk_update",
        "app_restart",
        "handoff_sync",
        "file_export",
        "paired_nodes",
        "system_bars_sync",
        "locale_sync",
    )

    override fun supportedMethods(): Set<String> = setOf(
        "checkApkUpdate",
        "openHostMenu",
        "restartApp",
        "resetUiBundle",
        "openHandoffSync",
        "saveBase64File",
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
            "restartApp" -> {
                runOnUi { actions.onRestartApp() }
                responder.ok(JSONObject().put("restarting", true))
            }
            "resetUiBundle" -> {
                runOnUi { actions.onResetUiBundle() }
                responder.ok(JSONObject().put("opened", true))
            }
            "openHandoffSync" -> {
                runOnUi { actions.onOpenHandoffSync() }
                responder.ok(JSONObject().put("opened", true))
            }
            "saveBase64File" -> {
                val base64Data = params.optString("base64Data", "").ifBlank {
                    params.optString("base64", "")
                }
                if (base64Data.isBlank()) {
                    responder.error("Missing base64Data")
                    return
                }
                val filename = params.optString("filename", "diceframe-export.bin")
                val mimeType = params.optString("mimeType", "").ifBlank {
                    params.optString("mime_type", "application/octet-stream")
                }
                actions.onSaveBase64File(filename, mimeType, base64Data)
                responder.ok(JSONObject().put("started", true))
            }
            "syncSystemBars" -> {
                val bgHex = params.optString("bgHex", "").trim()
                val isLight = params.optBoolean("isLight", false)
                if (bgHex.isNotEmpty()) {
                    val snapshot = PageThemeSnapshot(
                        bgHex = bgHex,
                        isLight = isLight,
                        surfaceHex = params.optString("surfaceHex", "").trim(),
                        cardHex = params.optString("cardHex", "").trim(),
                        accentHex = params.optString("accentHex", "").trim(),
                        textHex = params.optString("textHex", "").trim(),
                        borderHex = params.optString("borderHex", "").trim(),
                    )
                    runOnUi { actions.onSyncPageTheme(snapshot) }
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
                responder.ok(JSONObject().put("nodes", pairedNodesProvider()))
            }
            "removePairedNode" -> {
                val removed = removePairedNodeHandler(params.optString("origin", ""))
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
