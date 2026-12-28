package com.diceframe.app

import com.diceframe.app.capabilities.ShakeDiceCapability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShakeStateMachineTest {

    @Test
    fun singleBumpDoesNotTriggerFalseShake() {
        val sm = ShakeStateMachine(ShakeSensitivity.NORMAL)
        assertNull(sm.onLinearAcceleration(15.0f, 1000L))
        assertNull(sm.onLinearAcceleration(1.0f, 1200L))
        assertNull(sm.onLinearAcceleration(0.5f, 1700L))
    }

    @Test
    fun twoPeaksThenSettleEmitsProgressAndSingleCommitWithCooldown() {
        val sm = ShakeStateMachine(ShakeSensitivity.NORMAL)
        // Peak 1
        assertNull(sm.onLinearAcceleration(14.0f, 1000L))
        // Peak 2 within window -> enters SHAKING + Progress
        val p1 = sm.onLinearAcceleration(16.5f, 1180L)
        assertTrue(p1 is ShakeSignal.Progress)

        // Continued shaking emits throttled Progress
        assertNull(sm.onLinearAcceleration(15.0f, 1240L))
        val p2 = sm.onLinearAcceleration(18.0f, 1320L)
        assertTrue(p2 is ShakeSignal.Progress)

        // Calm down: not settled yet at +200ms
        assertNull(sm.onLinearAcceleration(1.0f, 1520L))
        // Settled after >= 350ms -> fires Commit
        val commit = sm.onLinearAcceleration(0.8f, 1700L)
        assertTrue(commit is ShakeSignal.Commit)
        val committed = commit as ShakeSignal.Commit
        assertEquals(18.0f, committed.peakAccel, 0.01f)
        assertTrue(committed.durationMs >= 700L)

        // During 1500ms cooldown, strong shakes are ignored
        assertNull(sm.onLinearAcceleration(22.0f, 2000L))
        assertNull(sm.onLinearAcceleration(22.0f, 2100L))

        // After cooldown expires, shaking works again
        assertNull(sm.onLinearAcceleration(15.0f, 3500L))
        assertTrue(sm.onLinearAcceleration(16.0f, 3650L) is ShakeSignal.Progress)
    }

    @Test
    fun shakeCommitPayloadIncludesUniqueNonceEventIdAndTimestamp() {
        val signal = ShakeSignal.Commit(peakAccel = 19.2f, durationMs = 640L)
        val p1 = ShakeDiceCapability.buildCommitPayload(signal, seq = 1L, timestampMs = 1700000001000L)
        val p2 = ShakeDiceCapability.buildCommitPayload(signal, seq = 2L, timestampMs = 1700000002000L)

        assertTrue(p1.getString("event_id").startsWith("shake_1_"))
        assertEquals(p1.getString("event_id"), p1.getString("nonce"))
        assertEquals(1700000001000L, p1.getLong("timestamp_ms"))
        assertEquals(640L, p1.getLong("duration_ms"))
        assertEquals(19.2, p1.getDouble("peak_accel"), 0.01)
        assertNotEquals(p1.getString("nonce"), p2.getString("nonce"))
    }
}
