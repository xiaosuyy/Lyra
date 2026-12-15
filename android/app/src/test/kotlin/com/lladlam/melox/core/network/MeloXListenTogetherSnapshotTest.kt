package com.lladlam.melox.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MeloXListenTogetherSnapshotTest {
    @Test
    fun randomModeUsesServerRandomOrder() {
        val snapshot = snapshot(
            display = listOf(1L, 2L, 3L),
            random = listOf(2L, 3L, 1L),
            playMode = "RANDOM",
        )
        assertTrue(snapshot.randomMode)
        assertEquals(listOf(2L, 3L, 1L), snapshot.playbackSongIds)
    }

    @Test
    fun normalModeUsesDisplayOrder() {
        val snapshot = snapshot(
            display = listOf(1L, 2L, 3L),
            random = listOf(3L, 1L, 2L),
            playMode = "ORDER",
        )
        assertFalse(snapshot.randomMode)
        assertEquals(listOf(1L, 2L, 3L), snapshot.playbackSongIds)
    }

    @Test
    fun randomModeFallsBackWhenRandomListIsEmpty() {
        val snapshot = snapshot(
            display = listOf(7L, 8L),
            random = emptyList(),
            playMode = "SHUFFLE",
        )
        assertEquals(listOf(7L, 8L), snapshot.playbackSongIds)
    }

    @Test
    fun commandWireValuesMatchNeteaseProtocol() {
        assertEquals("PLAY", MeloXListenTogetherCommandType.Play.wireValue)
        assertEquals("PAUSE", MeloXListenTogetherCommandType.Pause.wireValue)
        assertEquals("PREV", MeloXListenTogetherCommandType.Previous.wireValue)
        assertEquals("NEXT", MeloXListenTogetherCommandType.Next.wireValue)
        assertEquals("GOTO", MeloXListenTogetherCommandType.GoTo.wireValue)
        assertEquals("PROGRESS", MeloXListenTogetherCommandType.Progress.wireValue)
    }

    @Test
    fun clockEstimatorKeepsLowestRttOffset() {
        val estimator = TogetherClockEstimator()
        estimator.sample(serverTimeMs = 10_500L, requestStartedMs = 9_000L, responseReceivedMs = 10_000L)
        assertEquals(1_000L, estimator.offsetMs)
        // Higher-RTT sample does not replace the better one.
        estimator.sample(serverTimeMs = 30_000L, requestStartedMs = 20_000L, responseReceivedMs = 24_000L)
        assertEquals(1_000L, estimator.offsetMs)
    }

    @Test
    fun estimatedPositionAgesByServerClockAndCaps() {
        val playing = snapshot(listOf(1L), emptyList(), "ORDER").copy(
            progressMs = 5_000L,
            isPlaying = true,
            serverTimeMs = 100_000L,
            receivedAtMs = 99_000L,
            requestRttMs = 200L,
        )
        // local 101_000 + offset 1_000 - server 100_000 = 2_000ms of ageing.
        assertEquals(7_000L, estimateTogetherPositionMs(playing, 101_000L, 1_000L))
        val paused = playing.copy(isPlaying = false)
        assertEquals(5_000L, estimateTogetherPositionMs(paused, 200_000L, 1_000L))
    }

    private fun snapshot(
        display: List<Long>,
        random: List<Long>,
        playMode: String,
    ) = MeloXListenTogetherSnapshot(
        displaySongIds = display,
        randomSongIds = random,
        playMode = playMode,
        targetSongId = display.firstOrNull(),
        formerSongId = null,
        progressMs = 0L,
        isPlaying = true,
        commandUserId = null,
        clientSequence = 0L,
        serverSequence = 0L,
    )
}
