package com.diceframe.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SheetThemePaletteTest {

    @Test
    fun parseHexColorAcceptsSixAndEightDigitHexOnly() {
        assertEquals(0xFF181410.toInt(), SheetThemePalette.parseHexColor("#181410"))
        assertEquals(0x80D8AD52.toInt(), SheetThemePalette.parseHexColor("#80D8AD52"))
        assertEquals(0xFF00FFAA.toInt(), SheetThemePalette.parseHexColor("  #00ffaa  "))
        assertNull(SheetThemePalette.parseHexColor(""))
        assertNull(SheetThemePalette.parseHexColor("181410"))
        assertNull(SheetThemePalette.parseHexColor("#FFF"))
        assertNull(SheetThemePalette.parseHexColor("#GGGGGG"))
    }

    @Test
    fun fallsBackToBuiltInDefaultsWhenNoTokensProvided() {
        val dark = SheetThemePalette.resolveSheetColors(PageThemeSnapshot(isLight = false))
        val light = SheetThemePalette.resolveSheetColors(PageThemeSnapshot(isLight = true))
        assertEquals(SheetThemePalette.DARK_DEFAULT, dark)
        assertEquals(SheetThemePalette.LIGHT_DEFAULT, light)
    }

    @Test
    fun adaptsNativePaletteToNonGoldSkinsSuchAsJadeAndCyber() {
        val jadeSnapshot = PageThemeSnapshot(
            bgHex = "#0B1614",
            isLight = false,
            surfaceHex = "#10211E",
            cardHex = "#172D29",
            accentHex = "#34D399",
            textHex = "#E6F4F0",
            borderHex = "#24433D",
        )
        val jade = SheetThemePalette.resolveSheetColors(jadeSnapshot)
        assertEquals(0xFF10211E.toInt(), jade.surface)
        assertEquals(0xFF172D29.toInt(), jade.card)
        assertEquals(0xFF34D399.toInt(), jade.accentText)
        assertEquals(0xFFE6F4F0.toInt(), jade.primaryText)
        assertEquals(0xFF24433D.toInt(), jade.border)
        assertNotEquals(SheetThemePalette.DARK_DEFAULT.accentText, jade.accentText)
        // Bright jade accent must receive dark button label for readable contrast.
        assertTrue(SheetThemePalette.relativeLuminance(jade.primaryButtonText) < 0.25)

        val floating = SheetThemePalette.resolveFloatingColors(jadeSnapshot)
        assertEquals(0xFF34D399.toInt(), floating.icon)
        assertEquals(0xFF10211E.toInt(), floating.badgeBorder)
    }

    @Test
    fun darkAccentGetsLightPrimaryButtonTextOnLightThemes() {
        val crimsonLight = PageThemeSnapshot(
            bgHex = "#FDF7F5",
            isLight = true,
            surfaceHex = "#FFF9F7",
            cardHex = "#FFFFFF",
            accentHex = "#8C1D2C",
            textHex = "#2A1619",
            borderHex = "#E8D2D5",
        )
        val resolved = SheetThemePalette.resolveSheetColors(crimsonLight)
        assertTrue(resolved.isLight)
        assertEquals(0xFF8C1D2C.toInt(), resolved.accentText)
        assertTrue(SheetThemePalette.relativeLuminance(resolved.primaryButtonText) > 0.85)
    }

    @Test
    fun derivesMissingTokensGracefullyWhenOnlyBgHexIsReported() {
        val minimalDark = SheetThemePalette.resolveSheetColors(
            PageThemeSnapshot(bgHex = "#101420", isLight = false),
        )
        assertEquals(SheetThemePalette.DARK_DEFAULT.accentText, minimalDark.accentText)
        assertEquals(SheetThemePalette.DARK_DEFAULT.primaryText, minimalDark.primaryText)
        assertNotEquals(SheetThemePalette.DARK_DEFAULT.surface, minimalDark.surface)
    }
}
