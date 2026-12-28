package com.diceframe.app

import org.junit.Assert.assertEquals
import org.junit.Test

class WebViewHealthCheckerTest {

    @Test
    fun parsesStandardAndOemChromiumVersionStrings() {
        assertEquals(128, WebViewHealthChecker.parseChromeMajor("128.0.6613.127"))
        assertEquals(114, WebViewHealthChecker.parseChromeMajor("114.0.5735.196"))
        assertEquals(99, WebViewHealthChecker.parseChromeMajor("HuaweiWebView 99.0.4844.88"))
        assertEquals(-1, WebViewHealthChecker.parseChromeMajor("unknown"))
        assertEquals(-1, WebViewHealthChecker.parseChromeMajor(null))
    }

    @Test
    fun classifiesChromiumMajorVersionsAccurately() {
        assertEquals(WebViewHealthStatus.OPTIMAL, WebViewHealthChecker.classifyMajor(128))
        assertEquals(WebViewHealthStatus.OPTIMAL, WebViewHealthChecker.classifyMajor(119))
        assertEquals(WebViewHealthStatus.POLYFILL, WebViewHealthChecker.classifyMajor(118))
        assertEquals(WebViewHealthStatus.POLYFILL, WebViewHealthChecker.classifyMajor(111))
        assertEquals(WebViewHealthStatus.OUTDATED, WebViewHealthChecker.classifyMajor(110))
        assertEquals(WebViewHealthStatus.OUTDATED, WebViewHealthChecker.classifyMajor(91))
        assertEquals(WebViewHealthStatus.UNKNOWN, WebViewHealthChecker.classifyMajor(-1))
    }
}
