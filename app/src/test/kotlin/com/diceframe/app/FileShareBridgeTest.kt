package com.diceframe.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FileShareBridgeTest {

    @Test
    fun sanitizesPathTraversalAndReservedCharacters() {
        assertEquals("evil.json", FileShareBridge.sanitizeFilename("../../etc/evil.json"))
        assertEquals("card_1_.json", FileShareBridge.sanitizeFilename("card:1?.json"))
        assertEquals("diceframe-export.json", FileShareBridge.sanitizeFilename("..."))
        assertEquals("diceframe-export.json", FileShareBridge.sanitizeFilename("   "))
        assertEquals("艾琳_角色卡.json", FileShareBridge.sanitizeFilename("艾琳_角色卡.json"))
    }

    @Test
    fun truncatesExcessivelyLongFilenames() {
        val longName = "a".repeat(200) + ".json"
        val clean = FileShareBridge.sanitizeFilename(longName)
        assertTrue(clean.length <= 96)
    }
}
