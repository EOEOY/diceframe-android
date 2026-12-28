package com.diceframe.app

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.sqrt

enum class ShakeSensitivity(
    val wireValue: String,
    val peakThreshold: Float,
    val calmThreshold: Float,
) {
    LOW("low", peakThreshold = 16.0f, calmThreshold = 4.5f),
    NORMAL("normal", peakThreshold = 12.5f, calmThreshold = 4.0f),
    HIGH("high", peakThreshold = 9.5f, calmThreshold = 3.2f);

    companion object {
        fun fromWire(raw: String?): ShakeSensitivity = when (raw?.trim()?.lowercase()) {
            "low" -> LOW
            "high" -> HIGH
            else -> NORMAL
        }
    }
}

sealed class ShakeSignal {
    data class Progress(val intensity: Float, val peakAccel: Float) : ShakeSignal()
    data class Commit(val peakAccel: Float, val durationMs: Long) : ShakeSignal()
}

/**
 * Pure Kotlin two-stage shake-to-roll state machine (100% JVM unit-testable):
 * - Requires 2 acceleration peaks within [PEAK_WINDOW_MS] to enter SHAKING (prevents
 *   false triggers when setting the phone down or tapping the screen).
 * - Emits throttled [ShakeSignal.Progress] events while shaking for dice-cup tick haptics.
 * - Fires one [ShakeSignal.Commit] once calm for [SETTLE_MS], then enforces [COOLDOWN_MS].
 */
class ShakeStateMachine(
    var sensitivity: ShakeSensitivity = ShakeSensitivity.NORMAL,
) {
    private var hitCount = 0
    private var firstHitAtMs = 0L
    private var shaking = false
    private var shakeStartedAtMs = 0L
    private var lastPeakAtMs = 0L
    private var lastProgressAtMs = 0L
    private var peakAccel = 0f
    private var cooldownUntilMs = 0L

    fun reset() {
        hitCount = 0
        firstHitAtMs = 0L
        shaking = false
        shakeStartedAtMs = 0L
        lastPeakAtMs = 0L
        lastProgressAtMs = 0L
        peakAccel = 0f
        cooldownUntilMs = 0L
    }

    fun onLinearAcceleration(magnitude: Float, nowMs: Long): ShakeSignal? {
        if (nowMs < cooldownUntilMs) return null

        val peakLimit = sensitivity.peakThreshold
        val calmLimit = sensitivity.calmThreshold

        if (!shaking) {
            if (magnitude >= peakLimit) {
                if (hitCount == 0 || nowMs - firstHitAtMs > PEAK_WINDOW_MS) {
                    hitCount = 1
                    firstHitAtMs = nowMs
                    peakAccel = magnitude
                } else {
                    hitCount += 1
                    if (magnitude > peakAccel) peakAccel = magnitude
                }
                if (hitCount >= REQUIRED_PEAKS) {
                    shaking = true
                    shakeStartedAtMs = firstHitAtMs
                    lastPeakAtMs = nowMs
                    lastProgressAtMs = nowMs
                    return ShakeSignal.Progress(
                        intensity = ((magnitude - peakLimit) / peakLimit).coerceIn(0.2f, 1.0f),
                        peakAccel = peakAccel,
                    )
                }
            } else if (hitCount > 0 && nowMs - firstHitAtMs > PEAK_WINDOW_MS) {
                hitCount = 0
                peakAccel = 0f
            }
            return null
        }

        // Currently in SHAKING state
        if (magnitude > peakAccel) peakAccel = magnitude

        if (magnitude >= calmLimit) {
            lastPeakAtMs = nowMs
            if (nowMs - lastProgressAtMs >= PROGRESS_INTERVAL_MS) {
                lastProgressAtMs = nowMs
                val norm = (magnitude / (peakLimit * 1.6f)).coerceIn(0.25f, 1.0f)
                return ShakeSignal.Progress(intensity = norm, peakAccel = peakAccel)
            }
            return null
        }

        // Calm reading: commit once settled for SETTLE_MS
        if (nowMs - lastPeakAtMs >= SETTLE_MS) {
            val committedPeak = peakAccel
            val duration = (nowMs - shakeStartedAtMs).coerceAtLeast(1L)
            shaking = false
            hitCount = 0
            peakAccel = 0f
            cooldownUntilMs = nowMs + COOLDOWN_MS
            return ShakeSignal.Commit(peakAccel = committedPeak, durationMs = duration)
        }
        return null
    }

    companion object {
        const val REQUIRED_PEAKS = 2
        const val PEAK_WINDOW_MS = 550L
        const val PROGRESS_INTERVAL_MS = 120L
        const val SETTLE_MS = 350L
        const val COOLDOWN_MS = 1500L
    }
}

/**
 * On-demand Android accelerometer / linear-acceleration shake-to-roll detector.
 *
 * Zero background battery drain: only registers a sensor listener while explicitly
 * enabled AND the Activity is in the foreground (`onResume`..`onPause`).
 */
class ShakeDiceDetector(
    context: Context,
    private val onSignal: (ShakeSignal) -> Unit,
) : SensorEventListener {

    private val sensorManager: SensorManager? =
        context.applicationContext.getSystemService(SensorManager::class.java)

    private val linearSensor: Sensor? =
        sensorManager?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)

    private val fallbackAccelSensor: Sensor? =
        if (linearSensor == null) sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) else null

    private val activeSensor: Sensor? = linearSensor ?: fallbackAccelSensor
    private val usesFallbackGravityFilter: Boolean = (linearSensor == null && fallbackAccelSensor != null)

    private val stateMachine = ShakeStateMachine()
    private val gravity = FloatArray(3)
    private var gravityInitialized = false

    @Volatile
    private var armed = false

    @Volatile
    private var listening = false

    val isHardwareAvailable: Boolean
        get() = activeSensor != null

    val isArmed: Boolean
        get() = armed

    val isListening: Boolean
        get() = listening

    var sensitivity: ShakeSensitivity
        get() = stateMachine.sensitivity
        set(value) {
            stateMachine.sensitivity = value
        }

    fun setArmed(enable: Boolean, isForeground: Boolean = true) {
        armed = enable
        if (enable && isForeground) {
            startListening()
        } else {
            stopListening()
        }
    }

    fun onResume() {
        if (armed) startListening()
    }

    fun onPause() {
        stopListening()
    }

    fun onDestroy() {
        armed = false
        stopListening()
    }

    private fun startListening() {
        if (listening) return
        val mgr = sensorManager ?: return
        val sensor = activeSensor ?: return
        stateMachine.reset()
        gravityInitialized = false
        listening = runCatching {
            mgr.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        }.getOrDefault(false)
    }

    private fun stopListening() {
        if (!listening) return
        runCatching { sensorManager?.unregisterListener(this) }
        listening = false
        stateMachine.reset()
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null || !listening) return
        val x: Float
        val y: Float
        val z: Float
        if (usesFallbackGravityFilter) {
            if (!gravityInitialized) {
                gravity[0] = event.values[0]
                gravity[1] = event.values[1]
                gravity[2] = event.values[2]
                gravityInitialized = true
                return
            }
            val alpha = 0.8f
            gravity[0] = alpha * gravity[0] + (1 - alpha) * event.values[0]
            gravity[1] = alpha * gravity[1] + (1 - alpha) * event.values[1]
            gravity[2] = alpha * gravity[2] + (1 - alpha) * event.values[2]
            x = event.values[0] - gravity[0]
            y = event.values[1] - gravity[1]
            z = event.values[2] - gravity[2]
        } else {
            x = event.values[0]
            y = event.values[1]
            z = event.values[2]
        }

        val magnitude = sqrt(x * x + y * y + z * z)
        val signal = stateMachine.onLinearAcceleration(magnitude, System.currentTimeMillis())
        if (signal != null) {
            onSignal(signal)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // No-op
    }
}
