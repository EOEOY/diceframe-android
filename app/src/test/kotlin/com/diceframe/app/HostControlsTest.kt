package com.diceframe.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostControlsTest {
    @Test
    fun progressMessagesShareOneDeadlineAndReadyCancelsIt() {
        val actions = StartupActions()
        assertEquals(4000L, actions.update(ServerPhase.STOPPED, 100))
        assertEquals(500L, actions.update(ServerPhase.EXTRACTING, 3600))
        assertEquals(0L, actions.update(ServerPhase.STARTING, 4100))
        assertTrue(actions.showConnections)
        assertFalse(actions.showRetry)
        assertEquals(null, actions.update(ServerPhase.READY, 4200))
        assertFalse(actions.showConnections)
        assertEquals(4000L, actions.update(ServerPhase.STARTING, 5100))
    }

    @Test
    fun errorImmediatelyOffersRecoveryAndRetryStartsFresh() {
        val actions = StartupActions()
        actions.update(ServerPhase.STARTING, 0)
        assertEquals(0L, actions.update(ServerPhase.ERROR, 300))
        assertTrue(actions.showConnections && actions.showRetry)
        assertEquals(4000L, actions.update(ServerPhase.STARTING, 400))
        assertFalse(actions.showConnections || actions.showRetry)
    }

    @Test
    fun dragAndDockRespectPaddedEdgesAndKeyboard() {
        val area = DockArea(12, 294, 36, 540)
        assertEquals(12, area.dockX(60f))
        assertEquals(294, area.dockX(210f))
        assertEquals(12f, area.clampX(-200f), 0f)
        assertEquals(294f, area.clampX(500f), 0f)
        assertEquals(36f, area.clampY(-5f), 0f)
        assertEquals(540f, area.clampY(620f), 0f)
        assertEquals(288f, area.yFor(0.5f), 0f)
        assertEquals(0.5f, area.fractionAt(288f), 0f)
        assertEquals(138f, area.copy(bottom = 240).yFor(0.5f), 0f)
    }

    @Test
    fun transientTinyLayoutsDoNotProduceInvalidCoordinates() {
        val area = DockArea(20, 5, 40, 10)
        assertEquals(20, area.dockX(500f))
        assertEquals(40f, area.yFor(0.75f), 0f)
        assertEquals(0.5f, area.fractionAt(5f), 0f)
    }
}
