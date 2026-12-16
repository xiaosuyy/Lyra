package com.lladlam.melox.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SsrfGuardTest {
    private val public = SsrfGuard.Policy.PublicOnly
    private val lan = SsrfGuard.Policy.LanPeer

    @Test
    fun publicOnlyBlocksLoopbackPrivateAndLinkLocalLiterals() {
        listOf(
            "http://127.0.0.1/audio",
            "http://127.1/audio",
            "http://2130706433/audio",
            "http://0x7f000001/audio",
            "http://0177.0.0.1/audio",
            "http://10.0.0.5/audio",
            "http://172.16.0.5/audio",
            "http://192.168.1.1/audio",
            "http://169.254.169.254/latest/meta-data",
            "http://[::1]/audio",
            "http://[::ffff:127.0.0.1]/audio",
            "http://[fd00::1]/audio",
            "http://[fe80::1]/audio",
            "http://localhost/audio",
            "http://api.localhost/audio",
            "http://0.0.0.0/audio",
        ).forEach { url ->
            assertFalse(url, SsrfGuard.isAllowedLiteralUrl(url, public))
        }
    }

    @Test
    fun publicOnlyAllowsPublicLiteralsAndNames() {
        assertTrue(SsrfGuard.isAllowedLiteralUrl("https://8.8.8.8/audio", public))
        assertTrue(SsrfGuard.isAllowedLiteralUrl("https://cdn.example.com/audio", public))
        assertTrue(SsrfGuard.isAllowedLiteralUrl("http://[2606:4700:4700::1111]/audio", public))
    }

    @Test
    fun lanPeerAllowsPrivateButBlocksLoopbackAndLinkLocal() {
        assertTrue(SsrfGuard.isAllowedLiteralUrl("http://192.168.1.20:8080", lan))
        assertTrue(SsrfGuard.isAllowedLiteralUrl("http://10.0.0.5:8080", lan))
        assertTrue(SsrfGuard.isAllowedLiteralUrl("http://172.16.0.5:8080", lan))
        assertTrue(SsrfGuard.isAllowedLiteralUrl("http://100.64.0.5:8080", lan))
        assertTrue(SsrfGuard.isAllowedLiteralUrl("http://[fd00::5]:8080", lan))
        listOf(
            "http://127.0.0.1:8080",
            "http://[::1]:8080",
            "http://[::ffff:127.0.0.1]:8080",
            "http://169.254.169.254",
            "http://[fe80::1]:8080",
            "http://localhost:8080",
            "http://0.0.0.0:8080",
        ).forEach { url ->
            assertFalse(url, SsrfGuard.isAllowedLiteralUrl(url, lan))
        }
    }

    @Test
    fun rejectsUserinfoAndNonHttpSchemes() {
        assertFalse(SsrfGuard.isAllowedLiteralUrl("http://cdn.example.com@127.0.0.1/audio", public))
        assertFalse(SsrfGuard.isAllowedLiteralUrl("file:///etc/passwd", public))
        assertFalse(SsrfGuard.isAllowedLiteralUrl("https://cdn.example.com:99999/audio", public))
    }

    @Test
    fun dnsAnswersAllowFakeIpRangesButNotRealLanUla() {
        // TUN fake-IP answers (Clash/Surge/sing-box defaults).
        assertTrue(SsrfGuard.isAllowedDnsAnswer(java.net.InetAddress.getByName("198.18.0.5")))
        assertTrue(SsrfGuard.isAllowedDnsAnswer(java.net.InetAddress.getByName("198.19.255.1")))
        assertTrue(SsrfGuard.isAllowedDnsAnswer(java.net.InetAddress.getByName("fc00::1")))
        assertTrue(SsrfGuard.isAllowedDnsAnswer(java.net.InetAddress.getByName("fc3f:ffff::1")))
        // Real LAN / loopback / CGNAT answers stay blocked, and literal
        // fake-IP hosts stay blocked even though DNS answers pass.
        assertFalse(SsrfGuard.isAllowedDnsAnswer(java.net.InetAddress.getByName("fd00::1")))
        assertFalse(SsrfGuard.isAllowedDnsAnswer(java.net.InetAddress.getByName("fc40::1")))
        assertFalse(SsrfGuard.isAllowedDnsAnswer(java.net.InetAddress.getByName("192.168.1.1")))
        assertFalse(SsrfGuard.isAllowedDnsAnswer(java.net.InetAddress.getByName("100.64.0.1")))
        assertFalse(SsrfGuard.isAllowedLiteralUrl("http://198.18.0.5/audio", public))
        assertFalse(SsrfGuard.isAllowedLiteralUrl("http://[fc00::1]/audio", public))
    }

    @Test
    fun dnsAnswerFilteringKeepsAllowedSubsetOfMixedAnswers() {
        val mixed = listOf("198.18.0.5", "fc00::5", "192.168.1.1", "8.8.8.8", "127.0.0.1")
            .map { java.net.InetAddress.getByName(it) }
        val allowed = SsrfGuard.filterAllowedDnsAnswers(mixed)
        assertEquals(3, allowed.size)
        assertTrue(allowed.all { SsrfGuard.isAllowedDnsAnswer(it) })
        assertTrue(
            SsrfGuard.filterAllowedDnsAnswers(
                listOf(java.net.InetAddress.getByName("10.0.0.1")),
            ).isEmpty(),
        )
    }

    @Test
    fun stripsSensitiveHeadersOnlyForCleartext() {
        val headers = mapOf("Cookie" to "a=b", "Authorization" to "Bearer x", "Referer" to "https://example.com")
        assertEquals(
            mapOf("Referer" to "https://example.com"),
            SsrfGuard.stripSensitiveHeaders("http://cdn.example.com/audio", headers),
        )
        assertEquals(headers, SsrfGuard.stripSensitiveHeaders("https://cdn.example.com/audio", headers))
    }
}
