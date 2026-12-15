package com.lladlam.melox.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MeloXNetworkQualityPolicyTest {
    private val fallback = MusicQuality.Standard
    private val wifi = MusicQuality.Lossless
    private val mobile = MusicQuality.High

    @Test
    fun disabledPolicyUsesTheExplicitDefault() {
        assertEquals(
            fallback,
            MeloXNetworkQualityPolicy.resolveEffectiveQuality(false, true, wifi, mobile, fallback),
        )
    }

    @Test
    fun enabledPolicySelectsTheActiveTransportPreset() {
        assertEquals(
            wifi,
            MeloXNetworkQualityPolicy.resolveEffectiveQuality(true, false, wifi, mobile, fallback),
        )
        assertEquals(
            mobile,
            MeloXNetworkQualityPolicy.resolveEffectiveQuality(true, true, wifi, mobile, fallback),
        )
    }

    @Test
    fun meteredWifiCountsAsMobile() {
        // Hotspot Wi-Fi: wifi transport but metered -> mobile tier.
        assertEquals(true, MeloXNetworkQualityPolicy.classifyTransport(wifi = true, cellular = false, metered = true))
        assertEquals(false, MeloXNetworkQualityPolicy.classifyTransport(wifi = true, cellular = false, metered = false))
        assertEquals(true, MeloXNetworkQualityPolicy.classifyTransport(wifi = false, cellular = true, metered = false))
    }

    @Test
    fun unknownTransportMeteredFallbackCanBeDisabled() {
        assertEquals(true, MeloXNetworkQualityPolicy.classifyTransport(wifi = false, cellular = false, metered = true))
        assertNull(
            MeloXNetworkQualityPolicy.classifyTransport(
                wifi = false, cellular = false, metered = true, allowMeteredFallback = false,
            ),
        )
        // Known metered Wi-Fi counts even when the fallback is disabled.
        assertEquals(
            true,
            MeloXNetworkQualityPolicy.classifyTransport(
                wifi = true, cellular = false, metered = true, allowMeteredFallback = false,
            ),
        )
    }

    @Test
    fun unknownTransportKeepsTheExplicitDefault() {
        assertEquals(
            fallback,
            MeloXNetworkQualityPolicy.resolveEffectiveQuality(true, null, wifi, mobile, fallback),
        )
    }
}
