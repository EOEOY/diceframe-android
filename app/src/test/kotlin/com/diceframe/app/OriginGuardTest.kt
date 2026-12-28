package com.diceframe.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OriginGuardTest {

    @Test
    fun normalizeOriginStripsPathQueryFragmentAndDefaultPorts() {
        assertEquals("http://127.0.0.1:18765", OriginGuard.normalizeOrigin("http://127.0.0.1:18765/#/play/abc?x=1"))
        assertEquals("http://192.168.1.5", OriginGuard.normalizeOrigin("http://192.168.1.5:80/api/config"))
        assertEquals("https://dice.example.com", OriginGuard.normalizeOrigin("HTTPS://Dice.Example.COM:443/app/"))
        assertEquals("https://dice.example.com:8443", OriginGuard.normalizeOrigin("https://dice.example.com:8443/"))
    }

    @Test
    fun normalizeOriginRejectsNonHttpOrCredentials() {
        assertNull(OriginGuard.normalizeOrigin(""))
        assertNull(OriginGuard.normalizeOrigin("javascript:alert(1)"))
        assertNull(OriginGuard.normalizeOrigin("file:///data/local/tmp"))
        assertNull(OriginGuard.normalizeOrigin("http://user:pass@192.168.1.5:18000"))
    }

    @Test
    fun normalizeBaseUrlAddsDefaultSchemeAndTrimsTrailingSlash() {
        assertEquals("http://192.168.1.5:18000", OriginGuard.normalizeBaseUrl("192.168.1.5:18000/"))
        assertEquals("https://host.example.com/df", OriginGuard.normalizeBaseUrl("https://host.example.com/df/"))
        assertNull(OriginGuard.normalizeBaseUrl("https://host.example.com/?bad=1"))
        assertNull(OriginGuard.normalizeBaseUrl("https://host.example.com/#frag"))
    }

    @Test
    fun isOriginAllowedMatchesExactSchemeHostPort() {
        val allowed = OriginGuard.buildAllowedOrigins("http://127.0.0.1:18765", null)
        assertTrue(OriginGuard.isOriginAllowed("http://127.0.0.1:18765/#/characters", allowed))
        assertFalse(OriginGuard.isOriginAllowed("http://127.0.0.1:18766/", allowed))
        assertFalse(OriginGuard.isOriginAllowed("https://evil.example.com/", allowed))
        assertFalse(OriginGuard.isOriginAllowed("http://127.0.0.1:18765.evil.com/", allowed))
    }
}
