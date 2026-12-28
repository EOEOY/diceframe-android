package com.diceframe.app

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class PairedNode(
    val origin: String,
    val baseUrl: String,
    val deviceToken: String,
    val label: String,
    val pairedAtMs: Long,
)

/**
 * Persistent host preferences, per-device install_id, and origin-scoped paired
 * server credentials for DiceFrame Android.
 *
 * Preserves existing SharedPreferences name and keys (`remote_mode`, `remote_url`)
 * for seamless upgrades from Phase 1 builds.
 */
class HostPrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var isRemoteMode: Boolean
        get() = prefs.getBoolean(KEY_REMOTE_MODE, false)
        set(value) {
            prefs.edit().putBoolean(KEY_REMOTE_MODE, value).apply()
        }

    var remoteUrl: String
        get() = prefs.getString(KEY_REMOTE_URL, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_REMOTE_URL, value.trim()).apply()
        }

    var hapticsEnabled: Boolean
        get() = prefs.getBoolean(KEY_HAPTICS_ENABLED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_HAPTICS_ENABLED, value).apply()
        }

    var shakeDiceEnabled: Boolean
        get() = prefs.getBoolean(KEY_SHAKE_DICE_ENABLED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_SHAKE_DICE_ENABLED, value).apply()
        }

    var lastWarnedWebViewVersion: String
        get() = prefs.getString(KEY_WEBVIEW_WARNED_VERSION, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_WEBVIEW_WARNED_VERSION, value).apply()
        }

    /**
     * Stable installation identifier sent during device pairing and content sync.
     * Matches DiceFrame server's ASCII/alphanumeric install_id contract.
     */
    fun getOrCreateInstallId(): String {
        val existing = prefs.getString(KEY_INSTALL_ID, "")?.trim().orEmpty()
        if (existing.isNotEmpty()) return existing
        val created = "android-${UUID.randomUUID()}"
        prefs.edit().putString(KEY_INSTALL_ID, created).apply()
        return created
    }

    fun savePairedNode(baseUrl: String, deviceToken: String, label: String = ""): PairedNode? {
        val cleanBase = OriginGuard.normalizeBaseUrl(baseUrl) ?: return null
        val origin = OriginGuard.normalizeOrigin(cleanBase) ?: return null
        val token = deviceToken.trim()
        if (token.isEmpty()) return null

        val root = readPairedNodesMap()
        val entry = JSONObject().apply {
            put("origin", origin)
            put("base_url", cleanBase)
            put("device_token", token)
            put("label", label.trim())
            put("paired_at_ms", System.currentTimeMillis())
        }
        root.put(origin, entry)
        prefs.edit().putString(KEY_PAIRED_NODES, root.toString()).apply()
        return PairedNode(
            origin = origin,
            baseUrl = cleanBase,
            deviceToken = token,
            label = label.trim(),
            pairedAtMs = entry.getLong("paired_at_ms"),
        )
    }

    fun getPairedTokenForUrl(url: String?): String? {
        val origin = OriginGuard.normalizeOrigin(url) ?: return null
        val entry = readPairedNodesMap().optJSONObject(origin) ?: return null
        return entry.optString("device_token", "").takeIf { it.isNotBlank() }
    }

    fun listPairedNodes(): List<PairedNode> {
        val root = readPairedNodesMap()
        val list = mutableListOf<PairedNode>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val origin = keys.next()
            val obj = root.optJSONObject(origin) ?: continue
            val token = obj.optString("device_token", "")
            val baseUrl = obj.optString("base_url", origin)
            if (token.isBlank()) continue
            list.add(
                PairedNode(
                    origin = origin,
                    baseUrl = baseUrl,
                    deviceToken = token,
                    label = obj.optString("label", ""),
                    pairedAtMs = obj.optLong("paired_at_ms", 0L),
                )
            )
        }
        return list.sortedByDescending { it.pairedAtMs }
    }

    /** Public metadata view without leaking raw device tokens across origins. */
    fun pairedNodesPublicJson(): JSONArray {
        val arr = JSONArray()
        for (node in listPairedNodes()) {
            arr.put(
                JSONObject().apply {
                    put("origin", node.origin)
                    put("base_url", node.baseUrl)
                    put("label", node.label)
                    put("paired_at_ms", node.pairedAtMs)
                }
            )
        }
        return arr
    }

    fun removePairedNode(originOrUrl: String): Boolean {
        val origin = OriginGuard.normalizeOrigin(originOrUrl) ?: originOrUrl
        val root = readPairedNodesMap()
        if (!root.has(origin)) return false
        root.remove(origin)
        prefs.edit().putString(KEY_PAIRED_NODES, root.toString()).apply()
        return true
    }

    private fun readPairedNodesMap(): JSONObject {
        val raw = prefs.getString(KEY_PAIRED_NODES, null) ?: return JSONObject()
        return runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
    }

    companion object {
        private const val PREFS_NAME = "diceframe_android_prefs"
        private const val KEY_REMOTE_MODE = "remote_mode"
        private const val KEY_REMOTE_URL = "remote_url"
        private const val KEY_HAPTICS_ENABLED = "haptics_enabled"
        private const val KEY_SHAKE_DICE_ENABLED = "shake_dice_enabled"
        private const val KEY_INSTALL_ID = "install_id"
        private const val KEY_WEBVIEW_WARNED_VERSION = "webview_warned_version"
        private const val KEY_PAIRED_NODES = "paired_nodes_v1"
    }
}
