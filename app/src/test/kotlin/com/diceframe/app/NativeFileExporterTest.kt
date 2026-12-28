package com.diceframe.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeFileExporterTest {

    @Test
    fun sanitizeStripsUnixAndWindowsTraversalPaths() {
        assertEquals("passwd", NativeFileExporter.sanitizeFilename("../../etc/passwd"))
        assertEquals("save.zip", NativeFileExporter.sanitizeFilename("C:\\Users\\demo\\save.zip"))
    }

    @Test
    fun sanitizeReplacesIllegalAndControlChars() {
        assertEquals(
            "card_a_b_c_.json",
            NativeFileExporter.sanitizeFilename("card:a*b?c\n.json"),
        )
    }

    @Test
    fun sanitizeFallsBackOnBlankOrDotOnlyInput() {
        assertEquals("diceframe-export.bin", NativeFileExporter.sanitizeFilename(""))
        assertEquals("diceframe-export.bin", NativeFileExporter.sanitizeFilename("   "))
        assertEquals("diceframe-export.bin", NativeFileExporter.sanitizeFilename("..."))
    }

    @Test
    fun sanitizeCapsLengthAt120Chars() {
        val longName = "a".repeat(200) + ".zip"
        val result = NativeFileExporter.sanitizeFilename(longName)
        assertTrue(result.length <= 120)
    }
}
