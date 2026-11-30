package com.lladlam.melox.playback

import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 第三方竞速：first-success-wins、失败语义、开关门控。 */
class ThirdPartyRacingTest {
    private val quality = AudioQualityTier.entries.first()

    private fun track() = MusicTrack(
        id = MusicResourceId(MusicSource.Netease, "1"),
        title = "t",
        artists = listOf(MusicArtistRef(name = "a")),
    )

    private fun source(label: String, delayMs: Long, url: String?): ThirdPartySource =
        ThirdPartySource { _, _ ->
            if (delayMs > 0) Thread.sleep(delayMs)
            url?.let { ThirdPartyTrack(url = it, sourceLabel = label) }
        }

    private fun resolver(
        vararg sources: ThirdPartySource,
        enabled: Boolean = true,
        membershipOnly: Boolean = false,
    ) = ThirdPartyPlaybackResolver(
        { enabled },
        { membershipOnly },
        sources.toList(),
        validatePlaybackUrl = false,
    )

    @Test
    fun fastestSourceWins() {
        val outcome = resolver(
            source("slow", 1_200, "https://slow.example/a.mp3"),
            source("fast", 50, "https://fast.example/a.mp3"),
            source("failing", 10, null),
        ).resolveOutcome(track(), quality, membershipFailure = false)
        assertEquals("https://fast.example/a.mp3", outcome.result?.url)
    }

    @Test
    fun allFailReturnsNull() {
        val outcome = resolver(
            source("a", 10, null),
            source("b", 20, null),
        ).resolveOutcome(track(), quality, membershipFailure = false)
        assertNull(outcome.result)
    }

    @Test
    fun networkErrorIsReported() {
        val failing = ThirdPartySource { _, _ -> throw IOException("boom") }
        val outcome = resolver(failing).resolveOutcome(track(), quality, membershipFailure = false)
        assertNull(outcome.result)
        assertNotNull(outcome.error)
        assertTrue(outcome.error is IOException)
    }

    @Test
    fun membershipOnlyGateSkipsNonMembershipFailures() {
        val resolver = resolver(source("fast", 0, "https://fast.example/a.mp3"), membershipOnly = true)
        assertNull(resolver.resolveOutcome(track(), quality, membershipFailure = false).result)
        assertEquals(
            "https://fast.example/a.mp3",
            resolver.resolveOutcome(track(), quality, membershipFailure = true).result?.url,
        )
    }

    @Test
    fun disabledResolverDoesNothing() {
        val resolver = resolver(source("fast", 0, "https://fast.example/a.mp3"), enabled = false)
        assertNull(resolver.resolveOutcome(track(), quality, membershipFailure = true).result)
    }
}
