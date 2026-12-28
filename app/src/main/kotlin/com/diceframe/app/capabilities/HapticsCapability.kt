package com.diceframe.app.capabilities

import com.diceframe.app.BridgeResponder
import com.diceframe.app.HapticsManager
import com.diceframe.app.HapticsTier
import com.diceframe.app.NativeCapabilityModule
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pluggable 3-tier adaptive HD haptics module.
 */
class HapticsCapability(
    private val haptics: HapticsManager,
) : NativeCapabilityModule {

    override val moduleId: String = "haptics"

    override fun capabilityTags(): List<String> {
        if (!haptics.isAvailable) return emptyList()
        return buildList {
            add("haptics")
            if (haptics.tier == HapticsTier.HD_PRIMITIVES) {
                add("haptics_hd")
            }
        }
    }

    override fun supportedMethods(): Set<String> = setOf(
        "hapticEvent",
        "vibratePattern",
        "getHapticsInfo",
        "setHapticsEnabled",
    )

    override fun hostInfoExtras(): Map<String, Any?> = mapOf(
        "haptics_tier" to haptics.tier.wireValue,
        "haptics_enabled" to haptics.isEnabled,
    )

    override fun handle(method: String, params: JSONObject, responder: BridgeResponder) {
        when (method) {
            "hapticEvent" -> {
                val ev = params.optString("event", "")
                val force = params.optBoolean("force", false)
                val fired = haptics.playEvent(ev, force = force)
                responder.ok(JSONObject().put("fired", fired))
            }
            "vibratePattern" -> {
                val timings = parseLongArray(params.optJSONArray("timings"))
                val amps = parseIntArray(params.optJSONArray("amplitudes"))
                val force = params.optBoolean("force", false)
                val fired = if (timings != null) {
                    haptics.playCustomPattern(timings, amps, force = force)
                } else {
                    false
                }
                responder.ok(JSONObject().put("fired", fired))
            }
            "getHapticsInfo" -> responder.ok(haptics.inspectInfo())
            "setHapticsEnabled" -> {
                haptics.setEnabled(params.optBoolean("enabled", true))
                responder.ok(haptics.inspectInfo())
            }
            else -> responder.error("Unhandled haptics method: $method")
        }
    }

    private fun parseLongArray(arr: JSONArray?): LongArray? {
        if (arr == null || arr.length() == 0) return null
        return LongArray(arr.length()) { idx -> arr.optLong(idx, 0L) }
    }

    private fun parseIntArray(arr: JSONArray?): IntArray? {
        if (arr == null || arr.length() == 0) return null
        return IntArray(arr.length()) { idx -> arr.optInt(idx, 0) }
    }
}
