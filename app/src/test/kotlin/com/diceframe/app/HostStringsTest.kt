package com.diceframe.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HostStringsTest {

    @Test
    fun normalizeMapsAllFiveRegisteredLocalesAndDefaultsToEnglish() {
        assertEquals(HostStrings.Lang.ZH, HostStrings.normalize("zh-CN"))
        assertEquals(HostStrings.Lang.ZH, HostStrings.normalize("zh_Hans_CN"))
        assertEquals(HostStrings.Lang.JA, HostStrings.normalize("ja-JP"))
        assertEquals(HostStrings.Lang.DE, HostStrings.normalize("de-DE"))
        assertEquals(HostStrings.Lang.RU, HostStrings.normalize("ru-RU"))
        assertEquals(HostStrings.Lang.EN, HostStrings.normalize("en-US"))
        assertEquals(HostStrings.Lang.EN, HostStrings.normalize("fr-FR"))
        assertEquals(HostStrings.Lang.EN, HostStrings.normalize(null))
    }

    @Test
    fun translateFormatsPlaceholdersAndFallsBackOnUnknownKey() {
        assertEquals("Extracting assets (400 files)…", HostStrings.translate(HostStrings.Lang.EN, "extracting_count", 400))
        assertEquals("正在解压资源文件（已处理 400 项）…", HostStrings.translate(HostStrings.Lang.ZH, "extracting_count", 400))
        assertEquals("missing_test_key", HostStrings.translate(HostStrings.Lang.EN, "missing_test_key"))
    }

    @Test
    fun startupNamesTheDiceFrameEngineInEveryLocale() {
        assertEquals("正在启动 DiceFrame 引擎…", HostStrings.translate(HostStrings.Lang.ZH, "starting_engine"))
        for (lang in HostStrings.Lang.entries) {
            val message = HostStrings.translate(lang, "starting_engine")
            assertTrue(message.contains("DiceFrame"))
        }
    }

    @Test
    fun englishBaselineFallsBackCleanlyWhenOptionalLocalesAreOmitted() {
        val englishOnly = HostStrings.tr(en = "Clear cache")
        for (lang in HostStrings.Lang.entries) {
            assertEquals("Clear cache", HostStrings.resolveTemplate(englishOnly, lang, "clear_cache"))
        }

        val bilingual = HostStrings.tr(zh = "清理缓存", en = "Clear cache")
        assertEquals("清理缓存", HostStrings.resolveTemplate(bilingual, HostStrings.Lang.ZH, "clear_cache"))
        assertEquals("Clear cache", HostStrings.resolveTemplate(bilingual, HostStrings.Lang.EN, "clear_cache"))
        assertEquals("Clear cache", HostStrings.resolveTemplate(bilingual, HostStrings.Lang.JA, "clear_cache"))
        assertEquals("Clear cache", HostStrings.resolveTemplate(bilingual, HostStrings.Lang.DE, "clear_cache"))
        assertEquals("Clear cache", HostStrings.resolveTemplate(bilingual, HostStrings.Lang.RU, "clear_cache"))
    }
}
