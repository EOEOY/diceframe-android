package com.diceframe.app

import com.diceframe.app.capabilities.CoreHostActions
import com.diceframe.app.capabilities.CoreHostCapability
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreHostCapabilityTest {

    private class RecordingResponder : BridgeResponder {
        var okData: JSONObject? = null
        var errorMsg: String? = null

        override fun ok(data: Any?) {
            okData = data as? JSONObject ?: JSONObject()
        }

        override fun error(message: String) {
            errorMsg = message
        }
    }

    @Test
    fun dispatchesUpdateRestartExportAndShellActions() {
        var updateCount = 0
        var menuCount = 0
        var restartCount = 0
        var resetUiCount = 0
        var handoffCount = 0
        var exported: Triple<String, String, String>? = null
        var bars: Pair<String, Boolean>? = null
        var syncedTheme: PageThemeSnapshot? = null
        var syncedLocale = ""
        var removedOrigin = ""

        val actions = object : CoreHostActions {
            override fun onCheckApkUpdate() { updateCount += 1 }
            override fun onOpenHostMenu() { menuCount += 1 }
            override fun onRestartApp() { restartCount += 1 }
            override fun onResetUiBundle() { resetUiCount += 1 }
            override fun onOpenHandoffSync() { handoffCount += 1 }
            override fun onSaveBase64File(filename: String, mimeType: String, base64Data: String) {
                exported = Triple(filename, mimeType, base64Data)
            }
            override fun onSyncSystemBars(bgHex: String, isLight: Boolean) {
                bars = bgHex to isLight
            }
            override fun onSyncPageTheme(theme: PageThemeSnapshot) {
                syncedTheme = theme
                bars = theme.bgHex to theme.isLight
            }
            override fun onSyncLocale(locale: String) {
                syncedLocale = locale
            }
        }

        val cap = CoreHostCapability(
            actions = actions,
            pairedNodesProvider = { JSONArray().put(JSONObject().put("origin", "http://192.168.1.10:8080")) },
            removePairedNodeHandler = { origin ->
                removedOrigin = origin
                origin == "http://192.168.1.10:8080"
            },
        )

        val r1 = RecordingResponder()
        cap.handle("checkApkUpdate", JSONObject(), r1)
        assertEquals(1, updateCount)
        assertTrue(r1.okData?.optBoolean("started") == true)

        val r2 = RecordingResponder()
        cap.handle("openHostMenu", JSONObject(), r2)
        assertEquals(1, menuCount)
        assertTrue(r2.okData?.optBoolean("opened") == true)

        val r3 = RecordingResponder()
        cap.handle("restartApp", JSONObject(), r3)
        assertEquals(1, restartCount)
        assertTrue(r3.okData?.optBoolean("restarting") == true)

        val r4 = RecordingResponder()
        cap.handle("resetUiBundle", JSONObject(), r4)
        assertEquals(1, resetUiCount)

        val r5 = RecordingResponder()
        cap.handle("openHandoffSync", JSONObject(), r5)
        assertEquals(1, handoffCount)

        val r6 = RecordingResponder()
        cap.handle(
            "saveBase64File",
            JSONObject()
                .put("filename", "save.json")
                .put("mimeType", "application/json")
                .put("base64Data", "e30="),
            r6,
        )
        assertEquals(Triple("save.json", "application/json", "e30="), exported)
        assertTrue(r6.okData?.optBoolean("started") == true)

        val r6Bad = RecordingResponder()
        cap.handle("saveBase64File", JSONObject().put("filename", "empty.json"), r6Bad)
        assertFalse(r6Bad.errorMsg.isNullOrBlank())

        val r7 = RecordingResponder()
        cap.handle("syncSystemBars", JSONObject().put("bgHex", "#120F0C").put("isLight", false), r7)
        assertEquals("#120F0C" to false, bars)
        cap.handle(
            "syncSystemBars",
            JSONObject()
                .put("bgHex", "#0B1614")
                .put("isLight", false)
                .put("surfaceHex", "#10211E")
                .put("cardHex", "#172D29")
                .put("accentHex", "#34D399")
                .put("textHex", "#E6F4F0")
                .put("borderHex", "#24433D"),
            RecordingResponder(),
        )
        assertEquals("#0B1614" to false, bars)
        assertEquals("#34D399", syncedTheme?.accentHex)
        assertEquals("#10211E", syncedTheme?.surfaceHex)
        cap.handle("syncSystemBars", JSONObject().put("bgHex", "#F4F1EA").put("isLight", true), RecordingResponder())
        assertEquals("#F4F1EA" to true, bars)

        val r8 = RecordingResponder()
        cap.handle("syncLocale", JSONObject().put("locale", "zh-CN"), r8)
        assertEquals("zh-CN", syncedLocale)

        val r9 = RecordingResponder()
        cap.handle("getPairedNodes", JSONObject(), r9)
        assertEquals(1, r9.okData?.optJSONArray("nodes")?.length())

        val r10 = RecordingResponder()
        cap.handle("removePairedNode", JSONObject().put("origin", "http://192.168.1.10:8080"), r10)
        assertEquals("http://192.168.1.10:8080", removedOrigin)
        assertTrue(r10.okData?.optBoolean("removed") == true)

        assertTrue(cap.capabilityTags().contains("apk_update"))
        assertTrue(cap.capabilityTags().contains("app_restart"))
        assertTrue(cap.capabilityTags().contains("file_export"))
    }
}
