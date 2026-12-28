package com.diceframe.app.capabilities

import com.diceframe.app.BridgeResponder
import com.diceframe.app.HapticsManager
import com.diceframe.app.HostPrefs
import com.diceframe.app.NativeCapabilityModule
import com.diceframe.app.NativeModuleHost
import com.diceframe.app.ShakeDiceDetector
import com.diceframe.app.ShakeSensitivity
import com.diceframe.app.ShakeSignal
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * Pluggable shake-to-roll dice capability coupled with HD haptics feedback.
 *
 * Frontend explicitly arms/disarms shake detection only when a manual roll card
 * or free-roll modal is active; Activity pause automatically unregisters the sensor.
 */
class ShakeDiceCapability(
    private val prefs: HostPrefs,
    private val haptics: HapticsManager,
    private val detector: ShakeDiceDetector,
) : NativeCapabilityModule {

    private var moduleHost: NativeModuleHost? = null
    private val commitSeq = AtomicLong(0L)

    @Volatile
    private var foreground = true

    override val moduleId: String = "shake_dice"

    override fun capabilityTags(): List<String> =
        if (detector.isHardwareAvailable) listOf("shake_dice") else emptyList()

    override fun supportedMethods(): Set<String> = setOf(
        "setShakeDiceEnabled",
        "getShakeDiceState",
        "setShakeDiceUserPreference",
    )

    override fun hostInfoExtras(): Map<String, Any?> = mapOf(
        "shake_dice_available" to detector.isHardwareAvailable,
        "shake_dice_preference" to prefs.shakeDiceEnabled,
    )

    override fun onAttach(host: NativeModuleHost) {
        moduleHost = host
    }

    override fun onResume() {
        foreground = true
        if (prefs.shakeDiceEnabled) {
            detector.onResume()
        } else {
            detector.setArmed(false, false)
        }
    }

    override fun onPause() {
        foreground = false
        detector.onPause()
    }

    override fun onDestroy() {
        detector.onDestroy()
    }

    fun handleSensorSignal(signal: ShakeSignal) {
        when (signal) {
            is ShakeSignal.Progress -> {
                haptics.playEvent("select")
                moduleHost?.dispatchEvent(
                    "shake_progress",
                    JSONObject().apply {
                        put("intensity", signal.intensity.toDouble())
                        put("peak_accel", signal.peakAccel.toDouble())
                    },
                )
            }
            is ShakeSignal.Commit -> {
                haptics.playEvent("dice")
                val payload = buildCommitPayload(
                    signal = signal,
                    seq = commitSeq.incrementAndGet(),
                )
                moduleHost?.dispatchEvent("shake_commit", payload)
            }
        }
    }

    override fun handle(method: String, params: JSONObject, responder: BridgeResponder) {
        when (method) {
            "setShakeDiceEnabled" -> {
                val enable = params.optBoolean("enabled", false)
                val sensRaw = params.optString("sensitivity", "").takeIf { it.isNotBlank() }
                if (sensRaw != null) {
                    detector.sensitivity = ShakeSensitivity.fromWire(sensRaw)
                }
                if (enable && !prefs.shakeDiceEnabled) {
                    detector.setArmed(false, foreground)
                    responder.ok(stateJson().put("blocked_by_user_preference", true))
                    return
                }
                detector.setArmed(enable, foreground)
                responder.ok(stateJson())
            }
            "getShakeDiceState" -> responder.ok(stateJson())
            "setShakeDiceUserPreference" -> {
                val enabled = params.optBoolean("enabled", true)
                prefs.shakeDiceEnabled = enabled
                if (!enabled) {
                    detector.setArmed(false, foreground)
                }
                responder.ok(stateJson())
            }
            else -> responder.error("Unhandled shake_dice method: $method")
        }
    }

    private fun stateJson(): JSONObject = JSONObject().apply {
        put("available", detector.isHardwareAvailable)
        put("user_enabled", prefs.shakeDiceEnabled)
        put("armed", detector.isArmed)
        put("listening", detector.isListening)
        put("sensitivity", detector.sensitivity.wireValue)
    }

    companion object {
        fun buildCommitPayload(
            signal: ShakeSignal.Commit,
            seq: Long,
            timestampMs: Long = System.currentTimeMillis(),
            randomHex: String = UUID.randomUUID().toString().replace("-", "").take(12),
        ): JSONObject {
            val eventId = "shake_${seq}_$randomHex"
            return JSONObject().apply {
                put("event_id", eventId)
                put("nonce", eventId)
                put("timestamp_ms", timestampMs)
                put("peak_accel", signal.peakAccel.toDouble())
                put("duration_ms", signal.durationMs)
            }
        }
    }
}
