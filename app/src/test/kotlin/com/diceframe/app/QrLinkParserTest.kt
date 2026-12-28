package com.diceframe.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QrLinkParserTest {

    @Test
    fun parsesDevicePairingDeepLink() {
        val raw = "diceframe://pair?s=http%3A%2F%2F192.168.1.5%3A18000&c=k4m9-qx27"
        val parsed = QrLinkParser.parse(raw)
        assertTrue(parsed is ParsedQrTarget.PairDevice)
        val pair = parsed as ParsedQrTarget.PairDevice
        assertEquals("http://192.168.1.5:18000", pair.baseUrl)
        assertEquals("K4M9QX27", pair.code)
    }

    @Test
    fun rejectsMalformedPairCode() {
        val parsed = QrLinkParser.parse("diceframe://pair?s=http://192.168.1.5:18000&c=01IO")
        assertTrue(parsed is ParsedQrTarget.Unknown)
    }

    @Test
    fun parsesRemoteJoinLinkWithShareOrSeatToken() {
        val raw = "http://192.168.1.5:18000/#/join?game=coc_arkham&seat=st_secret123"
        val parsed = QrLinkParser.parse(raw)
        assertTrue(parsed is ParsedQrTarget.JoinRemoteGame)
        val join = parsed as ParsedQrTarget.JoinRemoteGame
        assertEquals("http://192.168.1.5:18000", join.baseUrl)
        assertEquals("coc_arkham", join.gameKey)
        assertTrue(join.hasSeatToken)
    }

    @Test
    fun parsesPeerRoomLinkAsLocalEngineRoute() {
        val raw = "https://diceframe.example.com/#/peer/join?room=abc123"
        val parsed = QrLinkParser.parse(raw)
        assertTrue(parsed is ParsedQrTarget.PeerRoom)
        val peer = parsed as ParsedQrTarget.PeerRoom
        assertEquals("#/peer/join?room=abc123", peer.routeHash)
    }

    @Test
    fun parsesPlainRemoteServerUrl() {
        val raw = "https://my-dice.example.com/df/"
        val parsed = QrLinkParser.parse(raw)
        assertTrue(parsed is ParsedQrTarget.RemoteServer)
        val srv = parsed as ParsedQrTarget.RemoteServer
        assertEquals("https://my-dice.example.com/df", srv.baseUrl)
    }

    @Test
    fun rejectsUnrecognizedPayload() {
        val parsed = QrLinkParser.parse("hello world")
        assertTrue(parsed is ParsedQrTarget.Unknown)
        assertFalse(QrLinkParser.isValidPairCode("123"))
    }
}
