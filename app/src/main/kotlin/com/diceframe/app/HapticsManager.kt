package com.diceframe.app

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.annotation.RequiresApi
import org.json.JSONArray
import org.json.JSONObject

enum class HapticsTier(val wireValue: String) {
    HD_PRIMITIVES("hd_primitives"),
    AMPLITUDE_WAVEFORM("amplitude_waveform"),
    BASIC_DURATION("basic_duration"),
    NONE("none"),
}

data class HapticCatalogItem(
    val id: String,
    val label: String,
)

/**
 * 3-tier adaptive Android haptics engine for DiceFrame.
 *
 * - Tier 1 (`hd_primitives`, API 30+ X-axis linear motors): composes hardware IC
 *   primitives (`TICK`, `LOW_TICK`, `CLICK`, `THUD`, `SPIN`, `QUICK_RISE`, `SLOW_RISE`,
 *   `QUICK_FALL`) with per-primitive 0..1 intensity & ms delays to approximate Switch
 *   HD rumble physical texture (bouncing dice deceleration, critical surge, fumble drop).
 * - Tier 2 (`amplitude_waveform`, API 26+ with amplitude control): decaying/crescendo
 *   amplitude waveforms via `VibrationEffect.createWaveform(timings, amplitudes, -1)`.
 * - Tier 3 (`basic_duration`, legacy ERM motors): crisp, restrained timing rhythms.
 *
 * Per-event primitive support is verified via `areAllPrimitivesSupported`, so OEMs that
 * implement only a subset of primitives seamlessly fall back per event without crashing.
 */
class HapticsManager(
    context: Context,
    private val prefs: HostPrefs,
) {
    private val appContext = context.applicationContext

    private val vibrator: Vibrator? by lazy {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                appContext.getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                appContext.getSystemService(Vibrator::class.java)
            }
        }.getOrNull()
    }

    val tier: HapticsTier by lazy { detectTier() }

    val isAvailable: Boolean
        get() = tier != HapticsTier.NONE

    val isEnabled: Boolean
        get() = prefs.hapticsEnabled

    fun setEnabled(enabled: Boolean) {
        prefs.hapticsEnabled = enabled
    }

    fun inspectInfo(): JSONObject {
        val v = vibrator
        val supportedPrimitives = JSONArray()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && v != null && v.hasVibrator()) {
            for ((name, id) in allKnownPrimitives()) {
                if (runCatching { v.areAllPrimitivesSupported(id) }.getOrDefault(false)) {
                    supportedPrimitives.put(name)
                }
            }
        }
        return JSONObject().apply {
            put("tier", tier.wireValue)
            put("has_vibrator", v?.hasVibrator() == true)
            put("has_amplitude_control", v?.hasAmplitudeControl() == true)
            put("enabled", prefs.hapticsEnabled)
            put("supported_primitives", supportedPrimitives)
        }
    }

    /**
     * Play one of DiceFrame's 11 semantic haptic events.
     *
     * @param force bypasses the user toggle (used only by explicit preview buttons).
     */
    fun playEvent(eventName: String, force: Boolean = false): Boolean {
        if (!force && !prefs.hapticsEnabled) return false
        val v = vibrator ?: return false
        if (!runCatching { v.hasVibrator() }.getOrDefault(false)) return false

        val normalized = eventName.trim().lowercase()
        return runCatching {
            val effect = buildHdEffect(v, normalized)
                ?: buildAmplitudeEffect(v, normalized)
                ?: buildBasicDurationEffect(normalized)
                ?: return false
            v.vibrate(effect)
            true
        }.getOrDefault(false)
    }

    /**
     * Play a custom waveform `[wait, on, wait, on, ...]` with optional amplitudes
     * (`0..255`), clamped to safe limits so malformed payloads cannot lock the motor.
     */
    fun playCustomPattern(timings: LongArray, amplitudes: IntArray? = null, force: Boolean = false): Boolean {
        if (!force && !prefs.hapticsEnabled) return false
        val v = vibrator ?: return false
        if (!runCatching { v.hasVibrator() }.getOrDefault(false)) return false
        if (timings.isEmpty() || timings.size > MAX_PATTERN_SEGMENTS) return false

        var totalMs = 0L
        val safeTimings = LongArray(timings.size) { idx ->
            val clamped = timings[idx].coerceIn(0L, MAX_SINGLE_SEGMENT_MS)
            totalMs += clamped
            clamped
        }
        if (totalMs <= 0L || totalMs > MAX_TOTAL_PATTERN_MS) return false

        return runCatching {
            val effect = if (
                amplitudes != null &&
                amplitudes.size == safeTimings.size &&
                v.hasAmplitudeControl()
            ) {
                val safeAmps = IntArray(amplitudes.size) { idx ->
                    amplitudes[idx].coerceIn(0, 255)
                }
                VibrationEffect.createWaveform(safeTimings, safeAmps, -1)
            } else {
                VibrationEffect.createWaveform(safeTimings, -1)
            }
            v.vibrate(effect)
            true
        }.getOrDefault(false)
    }

    private fun detectTier(): HapticsTier {
        val v = vibrator ?: return HapticsTier.NONE
        if (!runCatching { v.hasVibrator() }.getOrDefault(false)) return HapticsTier.NONE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val coreSupported = runCatching {
                v.areAllPrimitivesSupported(
                    VibrationEffect.Composition.PRIMITIVE_CLICK,
                    VibrationEffect.Composition.PRIMITIVE_TICK,
                )
            }.getOrDefault(false)
            if (coreSupported) return HapticsTier.HD_PRIMITIVES
        }
        if (runCatching { v.hasAmplitudeControl() }.getOrDefault(false)) {
            return HapticsTier.AMPLITUDE_WAVEFORM
        }
        return HapticsTier.BASIC_DURATION
    }

    private fun buildHdEffect(v: Vibrator, event: String): VibrationEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return buildHdEffectApi30(v, event)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    // uniqueIds is exclusively populated from Composition.PRIMITIVE_* constants above.
    @SuppressLint("WrongConstant")
    private fun buildHdEffectApi30(v: Vibrator, event: String): VibrationEffect? {
        val click = VibrationEffect.Composition.PRIMITIVE_CLICK
        val tick = VibrationEffect.Composition.PRIMITIVE_TICK
        val thud = VibrationEffect.Composition.PRIMITIVE_THUD
        val spin = VibrationEffect.Composition.PRIMITIVE_SPIN
        val quickRise = VibrationEffect.Composition.PRIMITIVE_QUICK_RISE
        val slowRise = VibrationEffect.Composition.PRIMITIVE_SLOW_RISE
        val quickFall = VibrationEffect.Composition.PRIMITIVE_QUICK_FALL
        val lowTick = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            VibrationEffect.Composition.PRIMITIVE_LOW_TICK
        } else {
            tick
        }

        fun composeIfSupported(steps: List<Triple<Int, Float, Int>>): VibrationEffect? {
            val uniqueIds = steps.map { it.first }.distinct().toIntArray()
            if (!runCatching { v.areAllPrimitivesSupported(*uniqueIds) }.getOrDefault(false)) {
                return null
            }
            val comp = VibrationEffect.startComposition()
            for ((primitive, scale, delayMs) in steps) {
                comp.addPrimitive(primitive, scale.coerceIn(0f, 1f), delayMs.coerceAtLeast(0))
            }
            return comp.compose()
        }

        return when (event) {
            // 骰子滚动：轻微起势 + 间隔逐渐拉长、力度衰减的四连弹跳停稳
            "dice" -> composeIfSupported(
                listOf(
                    Triple(quickRise, 0.30f, 0),
                    Triple(tick, 0.58f, 35),
                    Triple(lowTick, 0.44f, 55),
                    Triple(tick, 0.30f, 80),
                    Triple(lowTick, 0.18f, 105),
                )
            ) ?: composeIfSupported(
                listOf(
                    Triple(tick, 0.60f, 0),
                    Triple(tick, 0.42f, 55),
                    Triple(tick, 0.25f, 85),
                )
            )

            // 受伤 / 负面状态：沉闷重击 + 余震下坠
            "damage" -> composeIfSupported(
                listOf(
                    Triple(thud, 1.00f, 0),
                    Triple(quickFall, 0.55f, 45),
                )
            )

            // 战斗交锋：金属清脆双击 + 闷响收尾
            "combat" -> composeIfSupported(
                listOf(
                    Triple(click, 0.85f, 0),
                    Triple(click, 0.70f, 65),
                    Triple(thud, 0.65f, 55),
                )
            )

            // 拾获 / 增益：轻快上行三连
            "reward" -> composeIfSupported(
                listOf(
                    Triple(tick, 0.35f, 0),
                    Triple(tick, 0.60f, 45),
                    Triple(click, 0.85f, 55),
                )
            )

            // 关键决策 / 私密感知：轻敲提醒 + 柔和渐起
            "decision" -> composeIfSupported(
                listOf(
                    Triple(lowTick, 0.48f, 0),
                    Triple(slowRise, 0.50f, 40),
                )
            ) ?: composeIfSupported(
                listOf(
                    Triple(tick, 0.50f, 0),
                    Triple(click, 0.55f, 70),
                )
            )

            // 检定成功：干脆上扬双拍
            "check-pass" -> composeIfSupported(
                listOf(
                    Triple(tick, 0.55f, 0),
                    Triple(click, 0.90f, 65),
                )
            )

            // 检定失败：低沉下坠
            "check-fail" -> composeIfSupported(
                listOf(
                    Triple(thud, 0.75f, 0),
                    Triple(quickFall, 0.65f, 35),
                )
            )

            // 大成功：蓄力拉升 → 清脆爆发 → 扎实收尾
            "critical" -> composeIfSupported(
                listOf(
                    Triple(quickRise, 0.68f, 0),
                    Triple(click, 0.92f, 40),
                    Triple(tick, 0.72f, 45),
                    Triple(slowRise, 0.95f, 35),
                    Triple(thud, 0.88f, 40),
                )
            ) ?: composeIfSupported(
                listOf(
                    Triple(tick, 0.60f, 0),
                    Triple(click, 0.85f, 45),
                    Triple(click, 1.00f, 55),
                )
            )

            // 大失败 / SAN 狂掉：重击 + 旋转撕裂 + 强烈下坠
            "fumble" -> composeIfSupported(
                listOf(
                    Triple(thud, 1.00f, 0),
                    Triple(spin, 0.78f, 45),
                    Triple(quickFall, 1.00f, 65),
                    Triple(thud, 0.80f, 80),
                )
            )

            // 行动提交确认：极轻清脆一击
            "submit" -> composeIfSupported(
                listOf(Triple(click, 0.50f, 0))
            )

            // 标签 / 选项刻度：微颗粒轻触
            "select" -> composeIfSupported(
                listOf(Triple(tick, 0.35f, 0))
            )

            else -> null
        }
    }

    private fun buildAmplitudeEffect(v: Vibrator, event: String): VibrationEffect? {
        if (!runCatching { v.hasAmplitudeControl() }.getOrDefault(false)) return null
        val spec = AMPLITUDE_PATTERNS[event] ?: return null
        return VibrationEffect.createWaveform(spec.first, spec.second, -1)
    }

    private fun buildBasicDurationEffect(event: String): VibrationEffect? {
        val pattern = BASIC_PATTERNS[event] ?: return null
        return VibrationEffect.createWaveform(pattern, -1)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun allKnownPrimitives(): List<Pair<String, Int>> {
        val items = mutableListOf(
            "click" to VibrationEffect.Composition.PRIMITIVE_CLICK,
            "thud" to VibrationEffect.Composition.PRIMITIVE_THUD,
            "spin" to VibrationEffect.Composition.PRIMITIVE_SPIN,
            "quick_rise" to VibrationEffect.Composition.PRIMITIVE_QUICK_RISE,
            "slow_rise" to VibrationEffect.Composition.PRIMITIVE_SLOW_RISE,
            "quick_fall" to VibrationEffect.Composition.PRIMITIVE_QUICK_FALL,
            "tick" to VibrationEffect.Composition.PRIMITIVE_TICK,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            items.add("low_tick" to VibrationEffect.Composition.PRIMITIVE_LOW_TICK)
        }
        return items
    }

    companion object {
        private const val MAX_PATTERN_SEGMENTS = 32
        private const val MAX_SINGLE_SEGMENT_MS = 1000L
        private const val MAX_TOTAL_PATTERN_MS = 3000L

        val PREVIEW_CATALOG: List<HapticCatalogItem> = listOf(
            HapticCatalogItem("dice", "骰子滚动（渐停弹跳）"),
            HapticCatalogItem("critical", "大成功（蓄力绽放）"),
            HapticCatalogItem("fumble", "大失败 / 掉 SAN（重击下坠）"),
            HapticCatalogItem("check-pass", "检定成功（上扬双拍）"),
            HapticCatalogItem("check-fail", "检定失败（低沉下坠）"),
            HapticCatalogItem("damage", "受伤掉血（重击余震）"),
            HapticCatalogItem("combat", "战斗交锋（金属对撞）"),
            HapticCatalogItem("reward", "拾获奖励（轻快三连）"),
            HapticCatalogItem("decision", "私密感知 / 抉择提醒"),
            HapticCatalogItem("submit", "行动提交确认"),
            HapticCatalogItem("select", "刻度轻触"),
        )

        // Tier 2: timings + per-step amplitudes (0..255) for linear motors without API 30 primitives
        private val AMPLITUDE_PATTERNS: Map<String, Pair<LongArray, IntArray>> = mapOf(
            "dice" to (longArrayOf(0, 22, 45, 22, 65, 20, 85, 18) to intArrayOf(0, 190, 0, 140, 0, 90, 0, 48)),
            "damage" to (longArrayOf(0, 150, 65, 85) to intArrayOf(0, 245, 0, 130)),
            "combat" to (longArrayOf(0, 45, 60, 45, 50, 75) to intArrayOf(0, 210, 0, 175, 0, 220)),
            "reward" to (longArrayOf(0, 28, 45, 32, 45, 55) to intArrayOf(0, 95, 0, 155, 0, 225)),
            "decision" to (longArrayOf(0, 35, 55, 70) to intArrayOf(0, 110, 0, 150)),
            "check-pass" to (longArrayOf(0, 35, 60, 50) to intArrayOf(0, 130, 0, 215)),
            "check-fail" to (longArrayOf(0, 190, 40, 80) to intArrayOf(0, 200, 0, 95)),
            "critical" to (longArrayOf(0, 35, 40, 40, 40, 45, 45, 130) to intArrayOf(0, 110, 0, 165, 0, 210, 0, 255)),
            "fumble" to (longArrayOf(0, 220, 90, 250) to intArrayOf(0, 255, 0, 230)),
            "submit" to (longArrayOf(0, 18) to intArrayOf(0, 120)),
            "select" to (longArrayOf(0, 12) to intArrayOf(0, 80)),
        )

        // Tier 3: crisp timing-only patterns (matches diceframe-mobile/src/lib/haptics.ts)
        private val BASIC_PATTERNS: Map<String, LongArray> = mapOf(
            "dice" to longArrayOf(0, 30, 60, 30, 60, 30),
            "damage" to longArrayOf(0, 200, 80, 90),
            "combat" to longArrayOf(0, 60, 70, 60),
            "reward" to longArrayOf(0, 35, 50, 35, 50, 70),
            "decision" to longArrayOf(0, 90),
            "check-pass" to longArrayOf(0, 45, 70, 45),
            "check-fail" to longArrayOf(0, 280),
            "critical" to longArrayOf(0, 40, 50, 40, 50, 40, 50, 140),
            "fumble" to longArrayOf(0, 300, 120, 300),
            "submit" to longArrayOf(0, 20),
            "select" to longArrayOf(0, 15),
        )
    }
}
