package com.diceframe.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class NfcProtocolTest {

    @Test
    fun compactCodecRoundTripsShortAndGzippedCharacterCardPayloads() {
        val shortEnv = NfcEnvelope("invite", "diceframe://pair?s=http://192.168.1.5:18000&c=K4M9QX27")
        val shortEncoded = NfcProtocol.encodeCompact(shortEnv)
        assertEquals(shortEnv, NfcProtocol.decodeCompact(shortEncoded))

        val richCardJson = """{"character_name":"艾琳·卡特","rule_id":"coc7e","background":"${"调查员笔记记录了阿卡姆图书馆的异常事件。".repeat(40)}"}"""
        val richEnv = NfcEnvelope("card", richCardJson)
        val richEncoded = NfcProtocol.encodeCompact(richEnv)
        // GZIP should shrink repetitive text dramatically
        assertTrue(richEncoded.size < richCardJson.toByteArray(Charsets.UTF_8).size / 2)
        assertEquals(richEnv, NfcProtocol.decodeCompact(richEncoded))
    }

    @Test
    fun hceChunkedApduTransferRoundTripsFullCharacterCard() {
        val uniqueItems = (1..80).joinToString(",") { i ->
            """{"id":"item_${i}_${(i * 7919) % 10000}","name":"遗物#$i-${(i * 3571).toString(36)}","note":"卷宗${(i * 104729).toString(16)}"}"""
        }
        val bigCard = """{"character_name":"格雷戈里","class":"圣武士","inventory":[$uniqueItems]}"""
        val env = NfcEnvelope("card", bigCard)
        val session = NfcProtocol.createHceSession(env, ttlMs = 60_000L, label = "格雷戈里", nowMs = 10_000L)
        assertTrue("Expected multi-chunk payload, got ${session.data.size} bytes", session.totalChunks >= 3)

        // 1. SELECT AID
        val selectRes = NfcProtocol.processApdu(session, NfcProtocol.buildSelectAidApdu(), nowMs = 10_100L)
        val header = NfcProtocol.parseSelectHeader(selectRes.response)
        assertNotNull(header)
        header!!
        assertEquals(session.data.size, header.totalLength)

        // 2. Fetch all chunks
        val out = ByteArrayOutputStream(header.totalLength)
        var completedSeen = false
        for (idx in 0 until session.totalChunks) {
            val res = NfcProtocol.processApdu(session, NfcProtocol.buildGetChunkApdu(idx), nowMs = 10_200L + idx * 10L)
            val slice = NfcProtocol.extractChunkPayload(res.response)
            assertNotNull(slice)
            out.write(slice!!)
            if (idx == session.totalChunks - 1) {
                assertTrue(res.completedTransfer)
                completedSeen = true
            } else {
                assertFalse(res.completedTransfer)
            }
        }
        assertTrue(completedSeen)

        val full = out.toByteArray()
        assertEquals(header.totalLength, full.size)
        assertTrue(NfcProtocol.verifyShaPrefix(full, header.sha256Prefix))
        assertEquals(env, NfcProtocol.decodeCompact(full))
    }

    @Test
    fun expiredOrMissingHceSessionReturnsNotFoundSilently() {
        val session = NfcProtocol.createHceSession(NfcEnvelope("text", "hi"), ttlMs = 5_000L, nowMs = 1_000L)
        val expiredRes = NfcProtocol.processApdu(session, NfcProtocol.buildSelectAidApdu(), nowMs = 10_000L)
        assertTrue(expiredRes.response.contentEquals(NfcProtocol.SW_NOT_FOUND))

        val nullRes = NfcProtocol.processApdu(null, NfcProtocol.buildSelectAidApdu(), nowMs = 1_500L)
        assertTrue(nullRes.response.contentEquals(NfcProtocol.SW_NOT_FOUND))
        assertNull(NfcProtocol.parseSelectHeader(nullRes.response))
    }

    @Test
    fun hceServiceClearsExpiredAndExplicitlyStoppedSessions() {
        DiceFrameHceService.clearSession()
        assertFalse(DiceFrameHceService.hasActiveSession())

        val active = NfcProtocol.createHceSession(
            NfcEnvelope("text", "active"),
            ttlMs = 60_000L,
            nowMs = System.currentTimeMillis(),
        )
        DiceFrameHceService.setSession(active)
        assertTrue(DiceFrameHceService.hasActiveSession())

        DiceFrameHceService.clearSession()
        assertFalse(DiceFrameHceService.hasActiveSession())

        val expired = NfcProtocol.createHceSession(
            NfcEnvelope("text", "expired"),
            ttlMs = 1_000L,
            nowMs = System.currentTimeMillis() - 10_000L,
        )
        DiceFrameHceService.setSession(expired)
        assertFalse(DiceFrameHceService.hasActiveSession())
    }
}
