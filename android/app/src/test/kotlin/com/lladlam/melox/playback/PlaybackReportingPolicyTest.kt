package com.lladlam.melox.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackReportingPolicyTest {
    @Test fun thresholdIsThirtySecondsOrHalfTrackWhicheverFirst() {
        assertEquals(30_000L, PlaybackReportPolicy.thresholdMs(600_000L))
        assertEquals(20_000L, PlaybackReportPolicy.thresholdMs(40_000L))
        assertEquals(30_000L, PlaybackReportPolicy.thresholdMs(null))
        assertEquals(30_000L, PlaybackReportPolicy.thresholdMs(0L))
    }

    @Test fun skipsBeforeThresholdDoNotCount() {
        assertFalse(PlaybackReportPolicy.reachedThreshold(100L, 240_000L))
        assertFalse(PlaybackReportPolicy.reachedThreshold(29_999L, 240_000L))
        assertTrue(PlaybackReportPolicy.reachedThreshold(30_000L, 240_000L))
        assertTrue(PlaybackReportPolicy.reachedThreshold(20_000L, 40_000L))
        assertFalse(PlaybackReportPolicy.reachedThreshold(0L, 40_000L))
    }

    @Test fun reportedSecondsCapAtTrackDuration() {
        assertEquals(240, PlaybackReportPolicy.reportedSeconds(900_000L, 240_000L))
        assertEquals(95, PlaybackReportPolicy.reportedSeconds(95_400L, 240_000L))
        assertEquals(95, PlaybackReportPolicy.reportedSeconds(95_400L, null))
    }

    @Test fun backoffGrowsAndCaps() {
        assertEquals(30_000L, PlaybackReportPolicy.backoffMs(0))
        assertEquals(60_000L, PlaybackReportPolicy.backoffMs(1))
        assertEquals(15L * 60L * 1_000L, PlaybackReportPolicy.backoffMs(20))
    }

    @Test fun accumulatorCreditsPlayedProgressOnly() {
        val acc = PlayProgressAccumulator()
        // Playing 0 -> 10s in 1s samples.
        for (pos in 0L..10_000L step 1_000L) {
            assertEquals(
                PlayProgressAccumulator.Event.None,
                acc.onProgress(pos, isPlaying = true),
            )
        }
        assertEquals(10_000L, acc.accumulatedMs)
        // Paused samples at the same position credit nothing.
        acc.onProgress(10_000L, isPlaying = false)
        acc.onProgress(10_000L, isPlaying = false)
        assertEquals(10_000L, acc.accumulatedMs)
        // A forward seek is not listening time.
        acc.onProgress(120_000L, isPlaying = true)
        assertEquals(10_000L, acc.accumulatedMs)
        // Resuming after the seek credits normal motion again.
        acc.onProgress(121_000L, isPlaying = true)
        assertEquals(11_000L, acc.accumulatedMs)
    }

    @Test fun accumulatorDetectsSeekToStartReplay() {
        val acc = PlayProgressAccumulator()
        for (pos in 0L..60_000L step 1_000L) acc.onProgress(pos, isPlaying = true)
        assertEquals(60_000L, acc.accumulatedMs)
        assertEquals(
            PlayProgressAccumulator.Event.Replay,
            acc.onProgress(0L, isPlaying = true),
        )
    }

    @Test fun accumulatorSpeedAwarePlausibility() {
        val acc = PlayProgressAccumulator()
        acc.onProgress(0L, isPlaying = true, speed = 2f)
        // 2s of position in one sample gap is plausible at 2x.
        acc.onProgress(2_000L, isPlaying = true, speed = 2f)
        assertEquals(2_000L, acc.accumulatedMs)
    }
}
