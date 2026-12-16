package com.lladlam.melox.playback

import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.model.PlaybackResolution
import com.lladlam.melox.core.music.model.TrackAvailability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResolverCoreTest {

@Test
fun bracketedContentIsStrippedFromTitleCore() {
assertEquals("Song", CrossProviderTrackMatching.titleCore("Song (Live)"))
assertEquals("Song", CrossProviderTrackMatching.titleCore("Song (feat. Guest)"))
assertEquals("歌名", CrossProviderTrackMatching.titleCore("歌名"))
assertEquals("歌名", CrossProviderTrackMatching.titleCore("歌名（伴奏）"))
assertEquals("Song", CrossProviderTrackMatching.titleCore("Song ((Live))"))
assertEquals(
CrossProviderTrackMatching.normalizeTitle("Song (feat. Guest)"),
CrossProviderTrackMatching.normalizeTitle("Song"),
)
}

@Test
fun cjkVersionWordsNeedBoundary() {
// Legit titles containing the substring are not false-killed.
assertFalse(
CrossProviderTrackMatching.hasUnexpectedVersion("钢琴少女", "钢琴少女"),
)
assertFalse(
CrossProviderTrackMatching.hasUnexpectedVersion("现场直播间", "现场直播间"),
)
// Real version markers still reject.
assertTrue(
CrossProviderTrackMatching.hasUnexpectedVersion("歌名 现场", "歌名"),
)
assertTrue(
CrossProviderTrackMatching.hasUnexpectedVersion("歌名 钢琴版", "歌名"),
)
assertTrue(
CrossProviderTrackMatching.hasUnexpectedVersion("歌名翻唱", "歌名"),
)
assertTrue(
CrossProviderTrackMatching.hasUnexpectedVersion("Song (Live)", "Song"),
)
assertFalse(
CrossProviderTrackMatching.hasUnexpectedVersion("Alive", "Alive"),
)
}

@Test
fun knownSourceCapsAreNotDegraded() {
assertFalse(
PlaybackQualityHonesty.isDegraded(
MusicSource.Kuwo, AudioQualityTier.Lossless, AudioQualityTier.Standard,
),
)
assertFalse(
PlaybackQualityHonesty.isDegraded(
MusicSource.Bilibili, AudioQualityTier.Lossless, AudioQualityTier.High,
),
)
assertFalse(
PlaybackQualityHonesty.isDegraded(
MusicSource.Spotify, AudioQualityTier.Lossless, AudioQualityTier.High,
),
)
assertFalse(
PlaybackQualityHonesty.isDegraded(
MusicSource.Qishui, AudioQualityTier.Lossless, AudioQualityTier.High,
),
)
assertFalse(
PlaybackQualityHonesty.isDegraded(
MusicSource.YouTubeMusic, AudioQualityTier.Lossless, AudioQualityTier.High,
),
)
// Below the cap is still degradation.
assertTrue(
PlaybackQualityHonesty.isDegraded(
MusicSource.Bilibili, AudioQualityTier.Lossless, AudioQualityTier.Standard,
),
)
assertTrue(
PlaybackQualityHonesty.isDegraded(
MusicSource.QQMusic, AudioQualityTier.Lossless, AudioQualityTier.Standard,
),
)
// Unknown actual is never degraded.
assertFalse(
PlaybackQualityHonesty.isDegraded(
MusicSource.QQMusic, AudioQualityTier.Lossless, null,
),
)
}

@Test
fun unknownCandidateNeverBeatsKnownTier() {
assertFalse(
PlaybackQualityHonesty.candidateBeatsKnown(null, AudioQualityTier.Standard),
)
assertTrue(
PlaybackQualityHonesty.candidateBeatsKnown(
AudioQualityTier.High, AudioQualityTier.Standard,
),
)
assertFalse(
PlaybackQualityHonesty.candidateBeatsKnown(
AudioQualityTier.Standard, AudioQualityTier.Standard,
),
)
}

@Test
fun honestActualQualityRejectsBitrateContradiction() {
// Lossless claimed at 128k is Standard.
assertEquals(
AudioQualityTier.Standard,
PlaybackQualityHonesty.honestActualQuality(
MusicSource.QQMusic, AudioQualityTier.Lossless, 128_000, "mp3",
),
)
assertEquals(
AudioQualityTier.Lossless,
PlaybackQualityHonesty.honestActualQuality(
MusicSource.QQMusic, AudioQualityTier.Lossless, 900_000, "flac",
),
)
// Kuwo cap.
assertEquals(
AudioQualityTier.Standard,
PlaybackQualityHonesty.honestActualQuality(
MusicSource.Kuwo, AudioQualityTier.Lossless, null, null,
),
)
// Jellyfin transcode cannot exceed source media bitrate.
assertEquals(
AudioQualityTier.Standard,
PlaybackQualityHonesty.honestActualQuality(
MusicSource.Jellyfin, AudioQualityTier.High, 320_000, "mp3",
sourceBitrate = 128_000,
),
)
// Unknown stays unknown.
assertNull(
PlaybackQualityHonesty.honestActualQuality(
MusicSource.QQMusic, null, 320_000, "mp3",
),
)
}

@Test
fun lastPlayableKeyedFindIsExactAndCapped() {
LastPlayableSourceStore.clearAll()
val id = MusicResourceId(MusicSource.QQMusic, "song-1")
LastPlayableSourceStore.record(
id = id,
url = "https://audio.example/song-1",
headers = emptyMap(),
expiresAtMs = System.currentTimeMillis() + 60_000L,
requestedQuality = AudioQualityTier.Lossless,
actualQuality = null,
accountKey = "acct-a",
)
// Exact quality+account hits; actual stays unknown (null).
val hit = LastPlayableSourceStore.find(
id, requireFull = true,
requestedQuality = AudioQualityTier.Lossless, accountKey = "acct-a",
)
assertEquals("https://audio.example/song-1", hit?.url)
assertNull(hit?.actualQuality)
// Other quality/account never leaks.
assertNull(
LastPlayableSourceStore.find(
id, requireFull = true,
requestedQuality = AudioQualityTier.Standard, accountKey = "acct-a",
),
)
assertNull(
LastPlayableSourceStore.find(
id, requireFull = true,
requestedQuality = AudioQualityTier.Lossless, accountKey = "acct-b",
),
)
assertNull(LastPlayableSourceStore.find(id, requireFull = true))
LastPlayableSourceStore.clearAll()
}

@Test
fun noticePerTrackKeyAndReplayRenotifies() {
PlaybackResolutionNotice.clear()
val first = ResolvedPlaybackInfo(
trackKey = "qq_music:1", sourceLabel = "qq_music", isPreview = true,
)
PlaybackResolutionNotice.record(first)
val seq1 = PlaybackResolutionNotice.latest?.noticeSeq
// Prefetch of another track does not overwrite current notice.
PlaybackResolutionNotice.record(
ResolvedPlaybackInfo(trackKey = "qq_music:2", sourceLabel = "qq_music"),
current = false,
)
assertEquals("qq_music:1", PlaybackResolutionNotice.latest?.trackKey)
assertEquals("qq_music:2", PlaybackResolutionNotice.forTrack("qq_music:2")?.trackKey)
// Replay re-notifies with a new sequence.
PlaybackResolutionNotice.record(first)
assertTrue((PlaybackResolutionNotice.latest?.noticeSeq?: 0L) > (seq1?: 0L))
PlaybackResolutionNotice.clear()
}

@Test
fun lowConfidenceMatchPlaysAsLastResort() {
val chain = PlaybackFallbackChain(
crossProvider = null,
thirdParty = ThirdPartyPlaybackResolver(
enabledProvider = { true},
membershipOnlyProvider = { false},
sources = listOf(
ThirdPartySource { _, _ ->
ThirdPartyTrack(
"https://third.example/unverified",
sourceLabel = "chksz",
matchVerified = false,
)
},
),
validatePlaybackUrl = false,
),
)
val outcome = chain.resolveOutcome(
track(MusicSource.Netease), AudioQualityTier.High, membershipFailure = true,
)
// Revert-to-working (1.0.3): unverified full match plays as the
// last resort, labelled matchVerified=false.
assertEquals("https://third.example/unverified", outcome.resolution?.url)
assertEquals(false, outcome.resolution?.matchVerified)
}

@Test
fun cappedNativeDoesNotEnterFallback() {
var thirdPartyCalls = 0
val chain = PlaybackFallbackChain(
crossProvider = null,
thirdParty = ThirdPartyPlaybackResolver(
enabledProvider = { true},
membershipOnlyProvider = { false},
sources = listOf(
ThirdPartySource { _, _ ->
thirdPartyCalls++
ThirdPartyTrack("https://third.example/song", sourceLabel = "test")
},
),
validatePlaybackUrl = false,
),
)
val native = PlaybackResolution.Playable(
url = "https://official.example/high",
requestedQuality = AudioQualityTier.Lossless,
actualQuality = AudioQualityTier.High,
)
val outcome = chain.resolveNativeOutcome(
track(MusicSource.Bilibili), AudioQualityTier.Lossless, native,
)
assertEquals("https://official.example/high", outcome.resolution?.url)
assertEquals(0, thirdPartyCalls)
}

private fun track(source: MusicSource) = MusicTrack(
id = MusicResourceId(source, "${source.storageValue}-id"),
title = "A Song",
artists = listOf(MusicArtistRef(name = "The Artist")),
durationMs = 200_000L,
availability = TrackAvailability.Playable,
)
}
