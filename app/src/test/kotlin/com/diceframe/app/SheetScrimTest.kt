package com.diceframe.app

import org.junit.Assert.assertEquals
import org.junit.Test

class SheetScrimTest {
    @Test
    fun scrimTracksCloseAndReversesWithCancelledDrag() {
        val positions = listOf(200, 400, 600, 800, 600, 200, 1000)
        val alpha = positions.map { sheetScrimAlpha(it, 200, 1000) }
        assertEquals(listOf(0.62f, 0.465f, 0.31f, 0.155f, 0.31f, 0.62f, 0f), alpha)
    }

    @Test
    fun smallSheetsAndOverscrollStayInBounds() {
        assertEquals(0.62f, sheetScrimAlpha(750, 800, 1000), 0f)
        assertEquals(0.31f, sheetScrimAlpha(900, 800, 1000), 0f)
        assertEquals(0f, sheetScrimAlpha(1010, 800, 1000), 0f)
        assertEquals(0f, sheetScrimAlpha(0, 0, 0), 0f)
    }
}
