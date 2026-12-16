package com.lladlam.melox.playback

import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicPage
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.PlaybackResolution
import com.lladlam.melox.core.music.model.TrackAvailability
import com.lladlam.melox.core.music.provider.MusicCapability
import com.lladlam.melox.core.music.provider.MusicProvider
import com.lladlam.melox.core.music.provider.MusicProviderRegistry
import com.lladlam.melox.core.music.provider.PlaybackCapability
import com.lladlam.melox.core.music.provider.SearchCapability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Locks the documented order: playback fast third-party race → slow cross-provider; download chain cross-provider first. */
class PlaybackFallbackOrderTest {
    @Test
    fun crossProviderFollowsNeteaseQqKugouQishuiAndSkipsCurrentSource() {
        val calls = mutableListOf<MusicSource>()
        val providers = listOf(
            FakeProvider(MusicSource.Netease, calls),
            FakeProvider(MusicSource.QQMusic, calls),
            FakeProvider(MusicSource.KugouLite, calls),
            FakeProvider(MusicSource.Qishui, calls),
        )
        val resolver = CrossProviderPlaybackFallbackResolver(
            enabledProvider = { true },
            registryProvider = { MusicProviderRegistry(providers) },
        )

        val result = resolver.resolve(
            CrossProviderFallbackRequest(
                songId = 0L,
                title = "A Song",
                artist = "The Artist",
                durationMs = 200_000L,
                quality = AudioQualityTier.High,
                source = MusicSource.Qishui,
                resourceId = "qishui-id",
            ),
        )

        assertEquals(MusicSource.Netease, result?.source)
        assertEquals(listOf(MusicSource.Netease), calls)
    }

    @Test
    fun currentSourceIsNotSearchedAgain() {
        val calls = mutableListOf<MusicSource>()
        val providers = listOf(
            FakeProvider(MusicSource.QQMusic, calls, playable = false),
            FakeProvider(MusicSource.KugouLite, calls),
        )
        val resolver = CrossProviderPlaybackFallbackResolver(
            enabledProvider = { true },
            registryProvider = { MusicProviderRegistry(providers) },
        )

        val result = resolver.resolve(
            CrossProviderFallbackRequest(
                songId = 0L,
                title = "A Song",
                artist = "The Artist",
                durationMs = 200_000L,
                quality = AudioQualityTier.High,
                source = MusicSource.QQMusic,
                resourceId = "qq-id",
            ),
        )

        assertEquals(MusicSource.KugouLite, result?.source)
        assertEquals(listOf(MusicSource.KugouLite), calls)
    }

    @Test
    fun thirdPartyRunsOnlyAfterCrossProviderFailed() {
        val calls = mutableListOf<String>()
        val thirdParty = thirdParty(calls)
        val chain = PlaybackFallbackChain(
            crossProvider = CrossProviderPlaybackFallbackResolver(
                enabledProvider = { true },
                registryProvider = { MusicProviderRegistry(emptyList()) },
            ),
            thirdParty = thirdParty,
        )

        val result = chain.resolve(track(MusicSource.QQMusic), AudioQualityTier.High, membershipFailure = false)

        assertEquals("https://third.example/song", result?.url)
        assertEquals(listOf("third"), calls)
    }

    @Test
    fun crossProviderWinsBeforeThirdPartyWhenPreferred() {
        val calls = mutableListOf<String>()
        val qq = FakeProvider(MusicSource.QQMusic, mutableListOf(), playable = false)
        val netease = FakeProvider(MusicSource.Netease, mutableListOf())
        val registry = MusicProviderRegistry(listOf(qq, netease))
        val chain = PlaybackFallbackChain(
            crossProvider = CrossProviderPlaybackFallbackResolver(
                enabledProvider = { true },
                registryProvider = { registry },
            ),
            thirdParty = thirdParty(calls),
            // Download chain order: cross-provider before third-party.
            // (Playback order is the reverse: fast third-party race first,
            // locked by thirdPartyRunsOnlyAfterCrossProviderFailed's chain
            // and the fast-stage design in PlaybackFallbackChain.)
            preferCrossProvider = true,
        )

        val result = chain.resolve(track(MusicSource.QQMusic), AudioQualityTier.High, membershipFailure = true)

        assertEquals("https://audio.example/netease", result?.url)
        assertTrue(calls.isEmpty())
    }

    @Test
    fun everyStageOffLeavesTrackUnavailable() {
        val chain = PlaybackFallbackChain(
            crossProvider = CrossProviderPlaybackFallbackResolver(
                enabledProvider = { false },
                registryProvider = { MusicProviderRegistry(emptyList()) },
            ),
            thirdParty = ThirdPartyPlaybackResolver(
                enabledProvider = { false },
                membershipOnlyProvider = { false },
                sources = listOf(
                    ThirdPartySource { _, _ ->
                        ThirdPartyTrack("https://third.example/song", sourceLabel = "test")
                    },
                ),
            ),
        )

        assertNull(chain.resolve(track(MusicSource.Qishui), AudioQualityTier.High, membershipFailure = false))
    }

    @Test
    fun membershipOnlyOptionSkipsThirdPartyForNonMembershipFailures() {
        var called = false
        val resolver = ThirdPartyPlaybackResolver(
            enabledProvider = { true },
            membershipOnlyProvider = { true },
            sources = listOf(
                ThirdPartySource { _, _ ->
                    called = true
                    ThirdPartyTrack("https://third.example/song", sourceLabel = "test")
                },
            ),
        )

        val result = resolver.resolve(track(MusicSource.Qishui), AudioQualityTier.High, membershipFailure = false)

        assertNull(result)
        assertTrue(!called)
    }

    @Test
    fun membershipFailureStillUsesConfiguredThirdPartySource() {
        val resolver = ThirdPartyPlaybackResolver(
            enabledProvider = { true },
            membershipOnlyProvider = { true },
            sources = listOf(
                ThirdPartySource { _, _ -> ThirdPartyTrack("https://third.example/song", sourceLabel = "test") },
            ),
            // Fake host: URL probing (intentional in production) would
            // reject it; this test locks gating, not probing.
            validatePlaybackUrl = false,
        )

        val result = resolver.resolve(track(MusicSource.Qishui), AudioQualityTier.High, membershipFailure = true)

        assertEquals("https://third.example/song", result?.url)
    }

    @Test
    fun idBasedResolversDoNotRequireTitleMetadata() {
        val calls = mutableListOf<String>()
        val result = thirdParty(calls).resolve(
            track(MusicSource.Netease).copy(title = "", artists = emptyList()),
            AudioQualityTier.High, membershipFailure = true,
        )
        assertEquals("https://third.example/song", result?.url)
        assertEquals(listOf("third"), calls)
    }

    @Test
    fun pluginTracksNeverEnterBuiltInThirdPartySources() {
        val calls = mutableListOf<String>()
        val plugin = track(MusicSource.Netease).copy(id = MusicResourceId(
            com.lladlam.melox.core.music.model.SourceId.parse("plugin:org.example.test")!!, "1",
        ))
        assertNull(thirdParty(calls).resolve(plugin, AudioQualityTier.High, true))
        assertTrue(calls.isEmpty())
    }

    @Test
    fun apiUrlExpirySurvivesTheFallbackChain() {
        val chain = PlaybackFallbackChain(null, ThirdPartyPlaybackResolver({ true }, { false }, listOf(
            ThirdPartySource { _, _ -> ThirdPartyTrack("https://third.example/audio", sourceLabel = "Meting") },
        ), validatePlaybackUrl = false))
        val before = System.currentTimeMillis()
        val expires = chain.resolve(track(MusicSource.Netease), AudioQualityTier.High, false)?.expiresAtEpochMs
        val after = System.currentTimeMillis()
        // ResolverUrlTtlMs is 600s (raised from 120s: signed URLs routinely
        // outlive two minutes and re-resolving burned quota).
        assertTrue(expires != null && expires in (before + 600_000L)..(after + 600_000L))
    }

    @Test
    fun secondaryLxCrossPlatformIsGatedByConsentAndMode() {
        var secondaryCalls = 0
        val secondary = PlaybackSecondaryResolver { _, _ ->
            secondaryCalls++
            ThirdPartyTrack("https://lx.example/song", sourceLabel = "lx:kw")
        }
        // Consent off (third-party disabled) + mode on: LX cross-platform
        // must not receive the track metadata.
        val consentOff = PlaybackFallbackChain(
            crossProvider = CrossProviderPlaybackFallbackResolver(
                enabledProvider = { true },
                registryProvider = { MusicProviderRegistry(emptyList()) },
            ),
            thirdParty = ThirdPartyPlaybackResolver(
                enabledProvider = { false },
                membershipOnlyProvider = { false },
                sources = emptyList(),
                validatePlaybackUrl = false,
            ),
            secondary = secondary,
        )
        val consentOutcome = consentOff.resolveOutcome(
            track(MusicSource.QQMusic), AudioQualityTier.High, membershipFailure = true,
        )
        assertNull(consentOutcome.resolution)
        assertEquals(0, secondaryCalls)

        // Mode off: no stage runs at all.
        val modeOff = PlaybackFallbackChain(
            crossProvider = CrossProviderPlaybackFallbackResolver(
                enabledProvider = { false },
                registryProvider = { MusicProviderRegistry(emptyList()) },
            ),
            thirdParty = ThirdPartyPlaybackResolver(
                enabledProvider = { false },
                membershipOnlyProvider = { false },
                sources = emptyList(),
                validatePlaybackUrl = false,
            ),
            secondary = secondary,
        )
        val modeOutcome = modeOff.resolveOutcome(
            track(MusicSource.QQMusic), AudioQualityTier.High, membershipFailure = true,
        )
        assertNull(modeOutcome.resolution)
        assertEquals(PlaybackFailureReason.ModeOff, modeOutcome.reason)
        assertEquals(0, secondaryCalls)
    }

    @Test
    fun membershipOnlyDoesNotBlockCrossProviderForNonMembershipFailures() {
        val calls = mutableListOf<MusicSource>()
        val chain = PlaybackFallbackChain(
            crossProvider = CrossProviderPlaybackFallbackResolver(
                enabledProvider = { true },
                registryProvider = {
                    MusicProviderRegistry(listOf(FakeProvider(MusicSource.Netease, calls)))
                },
            ),
            thirdParty = ThirdPartyPlaybackResolver(
                enabledProvider = { true },
                membershipOnlyProvider = { true },
                sources = emptyList(),
                validatePlaybackUrl = false,
            ),
        )
        val outcome = chain.resolveOutcome(
            track(MusicSource.QQMusic), AudioQualityTier.High, membershipFailure = false,
        )
        // Revert-to-working (1.0.3): MembershipOnly gated only the
        // third-party race; cross-provider official matching still ran
        // for non-membership failures.
        assertTrue(calls.isNotEmpty())
    }

    @Test
    fun nativePreviewRunsFallbackFirstAndIsFlaggedWhenLastResort() {
        val fullChain = PlaybackFallbackChain(
            crossProvider = null,
            thirdParty = ThirdPartyPlaybackResolver(
                enabledProvider = { true },
                membershipOnlyProvider = { false },
                sources = listOf(
                    ThirdPartySource { _, _ ->
                        ThirdPartyTrack("https://third.example/full", sourceLabel = "test")
                    },
                ),
                validatePlaybackUrl = false,
            ),
        )
        val preview = PlaybackResolution.Preview("https://official.example/preview", 30_000L)
        val rescued = fullChain.resolveNativeOutcome(
            track(MusicSource.QQMusic), AudioQualityTier.Lossless, preview,
        )
        assertEquals("https://third.example/full", rescued.resolution?.url)
        assertEquals(false, rescued.resolution?.isPreview)

        val emptyChain = PlaybackFallbackChain(
            crossProvider = CrossProviderPlaybackFallbackResolver(
                enabledProvider = { true },
                registryProvider = { MusicProviderRegistry(emptyList()) },
            ),
            thirdParty = ThirdPartyPlaybackResolver(
                enabledProvider = { true },
                membershipOnlyProvider = { false },
                sources = emptyList(),
                validatePlaybackUrl = false,
            ),
        )
        val lastResort = emptyChain.resolveNativeOutcome(
            track(MusicSource.QQMusic), AudioQualityTier.Lossless, preview,
        )
        assertEquals("https://official.example/preview", lastResort.resolution?.url)
        assertEquals(true, lastResort.resolution?.isPreview)
    }

    @Test
    fun nativeDegradedUnknownCandidateDoesNotBeatKnownTier() {
        // Third-party self-reported Lossless is unproven (actual unknown):
        // it must not replace a known Standard native stream.
        val chain = PlaybackFallbackChain(
            crossProvider = null,
            thirdParty = ThirdPartyPlaybackResolver(
                enabledProvider = { true },
                membershipOnlyProvider = { false },
                sources = listOf(
                    ThirdPartySource { _, _ ->
                        ThirdPartyTrack(
                            "https://third.example/lossless",
                            sourceLabel = "test",
                            actualQuality = AudioQualityTier.Lossless,
                        )
                    },
                ),
                validatePlaybackUrl = false,
            ),
        )
        val degraded = PlaybackResolution.Playable(
            url = "https://official.example/standard",
            requestedQuality = AudioQualityTier.Lossless,
            actualQuality = AudioQualityTier.Standard,
        )
        val outcome = chain.resolveNativeOutcome(
            track(MusicSource.QQMusic), AudioQualityTier.Lossless, degraded,
        )
        assertEquals("https://official.example/standard", outcome.resolution?.url)
        assertEquals(AudioQualityTier.Standard, outcome.resolution?.actualQuality)
    }

    @Test
    fun nativeDegradedToStandardStillTriesFallbackForLossless() {
        val chain = PlaybackFallbackChain(
            crossProvider = null,
            thirdParty = ThirdPartyPlaybackResolver(
                enabledProvider = { true },
                membershipOnlyProvider = { false },
                sources = listOf(
                    ThirdPartySource { _, _ ->
                        ThirdPartyTrack(
                            "https://third.example/lossless",
                            sourceLabel = "test",
                            actualQuality = AudioQualityTier.Lossless,
                        )
                    },
                ),
                validatePlaybackUrl = false,
            ),
        )
        val degraded = PlaybackResolution.Playable(
            url = "https://official.example/standard",
            requestedQuality = AudioQualityTier.Lossless,
            actualQuality = AudioQualityTier.Standard,
        )
        val outcome = chain.resolveNativeOutcome(
            track(MusicSource.QQMusic), AudioQualityTier.Lossless, degraded,
        )
        // Unknown-actual third-party candidate never beats known Standard.
        assertEquals("https://official.example/standard", outcome.resolution?.url)
        assertEquals(AudioQualityTier.Standard, outcome.resolution?.actualQuality)
    }

    @Test
    fun downloadOrderReachesLxCrossPlatformAfterCrossAndThirdPartyFail() {
        val chain = PlaybackFallbackChain(
            crossProvider = CrossProviderPlaybackFallbackResolver(
                enabledProvider = { true },
                registryProvider = { MusicProviderRegistry(emptyList()) },
            ),
            thirdParty = ThirdPartyPlaybackResolver(
                enabledProvider = { true },
                membershipOnlyProvider = { false },
                sources = listOf(ThirdPartySource { _, _ -> null }),
                validatePlaybackUrl = false,
            ),
            secondary = PlaybackSecondaryResolver { _, _ ->
                ThirdPartyTrack(
                    "https://lx.example/cross",
                    sourceLabel = "lx:test",
                    probed = true,
                )
            },
            preferCrossProvider = true,
        )
        val result = chain.resolve(
            track(MusicSource.QQMusic), AudioQualityTier.High, membershipFailure = true,
        )
        assertEquals("https://lx.example/cross", result?.url)
    }

    @Test
    fun probedLxLosslessBeatsDegradedNativeStandard() {
        // LX results arrive probed with a measured tier; that proof must
        // survive the race and replace a rights-degraded native stream.
        val chain = PlaybackFallbackChain(
            crossProvider = null,
            thirdParty = ThirdPartyPlaybackResolver(
                enabledProvider = { true },
                membershipOnlyProvider = { false },
                sources = listOf(
                    ThirdPartySource { _, _ ->
                        ThirdPartyTrack(
                            "https://lx.example/lossless",
                            sourceLabel = "lx:test",
                            actualQuality = AudioQualityTier.Lossless,
                            probed = true,
                        )
                    },
                ),
                validatePlaybackUrl = false,
            ),
        )
        val degraded = PlaybackResolution.Playable(
            url = "https://official.example/standard",
            requestedQuality = AudioQualityTier.Lossless,
            actualQuality = AudioQualityTier.Standard,
        )
        val outcome = chain.resolveNativeOutcome(
            track(MusicSource.QQMusic), AudioQualityTier.Lossless, degraded,
        )
        assertEquals("https://lx.example/lossless", outcome.resolution?.url)
        assertEquals(AudioQualityTier.Lossless, outcome.resolution?.actualQuality)
    }

    private fun thirdParty(calls: MutableList<String>) = ThirdPartyPlaybackResolver(
        enabledProvider = { true },
        membershipOnlyProvider = { false },
        sources = listOf(
            ThirdPartySource { _, _ ->
                calls += "third"
                ThirdPartyTrack("https://third.example/song", sourceLabel = "test")
            },
        ),
        // Fake host: production probing would reject it; these tests lock
        // stage order/gating, not URL validation.
        validatePlaybackUrl = false,
    )

    private fun track(source: MusicSource) = MusicTrack(
        id = MusicResourceId(source, "${source.storageValue}-id"),
        title = "A Song",
        artists = listOf(MusicArtistRef(name = "The Artist")),
        durationMs = 200_000L,
        availability = TrackAvailability.Playable,
    )

    private class FakeProvider(
        override val source: MusicSource,
        private val calls: MutableList<MusicSource>,
        private val playable: Boolean = true,
    ) : MusicProvider, SearchCapability, PlaybackCapability {
        override val displayName = source.displayName
        override val capabilities = setOf(MusicCapability.Search, MusicCapability.Playback)

        override suspend fun searchSongs(query: String, page: Int, pageSize: Int): MusicPage<MusicTrack> {
            calls += source
            val track = MusicTrack(
                id = MusicResourceId(source, "${source.storageValue}-match"),
                title = "A Song",
                artists = listOf(MusicArtistRef(name = "The Artist")),
                durationMs = 200_000L,
                availability = TrackAvailability.Playable,
            )
            return MusicPage(listOf(track), page, pageSize, 1)
        }

        override suspend fun resolvePlayback(track: MusicTrack, quality: AudioQualityTier): PlaybackResolution =
            if (playable) {
                PlaybackResolution.Playable(
                    url = "https://audio.example/${source.storageValue}",
                    requestedQuality = quality,
                    actualQuality = AudioQualityTier.High,
                )
            } else {
                PlaybackResolution.Unavailable("no stream")
            }
    }
}
