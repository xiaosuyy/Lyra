package com.lladlam.melox.playback

import android.util.Log
import androidx.media3.common.Player
import com.hchen.superlyricapi.SuperLyricData
import com.hchen.superlyricapi.SuperLyricHelper
import com.hchen.superlyricapi.SuperLyricLine
import com.hchen.superlyricapi.SuperLyricWord
import com.lladlam.melox.core.lyrics.LyricLine
import com.lladlam.melox.core.lyrics.LyricsDocument
import com.lladlam.melox.ui.player.LyricOffsetContext
import com.lladlam.melox.ui.player.lyricAdvanceMsForMediaId
import com.lladlam.melox.ui.settings.MeloXSettingsRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Adapts the shared lyric timeline to SuperLyricApi's current-line publishing
 * contract. Ported from Mei_MeloX_Android.
 */
internal class SuperLyricPublisher(
    initialPlayer: Player,
    private val scope: CoroutineScope,
) {
    @Volatile
    private var player: Player = initialPlayer
    @Volatile
    private var stopped = false
    @Volatile
    private var screenOffPaused = false
    private var songId: String? = null
    private var document: LyricsDocument? = null
    private var songName: String? = null
    private var artistName: String? = null
    private var albumName: String? = null
    private var displayTranslation = true
    private var displayRoma = true
    private var updateJob: Job? = null
    private var lastLineIndex = Int.MIN_VALUE
    private var lastAdvanceMs = Long.MIN_VALUE
    private var reportedFailure = false

    fun setSong(
        document: LyricsDocument?,
        songId: String?,
        songName: String?,
        artistName: String?,
        albumName: String?,
        translation: Boolean,
        roma: Boolean,
    ) {
        stopped = false
        this.document = document
        this.songId = songId
        this.songName = songName
        this.artistName = artistName
        this.albumName = albumName
        displayTranslation = translation
        displayRoma = roma
        lastLineIndex = Int.MIN_VALUE
    }

    /**
     * Re-points the publisher at the promoted deck after an AutoMix
     * handover. Without this it keeps polling the retired outgoing
     * player (paused/cleared) and lyrics stop after the first mix.
     * Safe to call with the same player, while stopped (no restart
     * until the next [setSong]), and while screen-off paused.
     */
    fun setPlayer(newPlayer: Player) {
        if (player === newPlayer) return
        player = newPlayer
        lastLineIndex = Int.MIN_VALUE
        if (!stopped && !screenOffPaused && document != null) {
            syncPlayback()
        }
    }

    fun currentPlayer(): Player = player

    /** Global advance + per-song offset, identical to the in-app panel. */
    private fun advanceMs(): Long = lyricAdvanceMsForMediaId(
        LyricOffsetContext.appContext,
        songId,
        MeloXSettingsRuntime.lyricAdvanceMs,
    )

    fun syncPlayback() {
        if (stopped) return
        screenOffPaused = false
        updateJob?.cancel()
        lastLineIndex = Int.MIN_VALUE
        if (!player.isPlaying || document == null) {
            publishCurrentLine()
            return
        }
        updateJob = scope.launch {
            while (isActive && player.isPlaying) {
                publishCurrentLine()
                val position = (player.currentPosition + advanceMs()).coerceAtLeast(0L)
                val nextBoundary = document?.lines.orEmpty().asSequence()
                    .flatMap { line ->
                        sequenceOf(line.timeMs, line.timeMs + (line.durationMs ?: 3_000L))
                    }
                    .filter { it > position }
                    .minOrNull()
                val waitMs = nextBoundary?.let {
                    ((it - position) / player.playbackParameters.speed.toDouble()).toLong()
                } ?: 1_000L
                delay(waitMs.coerceIn(20L, 1_000L))
            }
        }
    }

    private fun publishCurrentLine() {
        callApi {
            if (!SuperLyricHelper.isAvailable()) {
                lastLineIndex = Int.MIN_VALUE
                return@callApi
            }
            if (!SuperLyricHelper.isPublisherRegistered()) {
                SuperLyricHelper.registerPublisher()
                SuperLyricHelper.setSystemPlayStateListenerEnabled(true)
                lastLineIndex = Int.MIN_VALUE
            }
            val current = document
            val advance = advanceMs()
            val position = (player.currentPosition + advance).coerceAtLeast(0L)
            val lines = current?.lines.orEmpty()
            val index = if (player.isPlaying && current != null && !current.isUnsynchronized &&
                songId == player.currentMediaItem?.mediaId
            ) {
                lines.indexOfLast { position >= it.timeMs }
            } else {
                -1
            }
            if (index == lastLineIndex && advance == lastAdvanceMs) return@callApi
            lastAdvanceMs = advance
            val data = SuperLyricData()
                .setTitle(songName)
                .setArtist(artistName)
                .setAlbum(albumName)
            if (index < 0) {
                SuperLyricHelper.sendStop(data)
            } else {
                val line = lines[index]
                data.setLyric(line.toSuperLyricLine(advance))
                if (displayTranslation) {
                    line.translation?.takeIf { it.isNotBlank() }?.let {
                        data.setTranslation(SuperLyricLine(it, (line.timeMs - advance).coerceAtLeast(0L), (lineEndMs(line, lines, index) - advance).coerceAtLeast(1L)))
                    }
                }
                val secondary = line.romanization?.takeIf { displayRoma && it.isNotBlank() }
                secondary?.let {
                    data.setSecondary(SuperLyricLine(it, (line.timeMs - advance).coerceAtLeast(0L), (lineEndMs(line, lines, index) - advance).coerceAtLeast(1L)))
                }
                SuperLyricHelper.sendLyric(data)
            }
            lastLineIndex = index
        }
    }

    private fun lineEndMs(line: LyricLine, lines: List<LyricLine>, index: Int): Long =
        line.durationMs?.let { line.timeMs + it }
            ?: lines.getOrNull(index + 1)?.timeMs
            ?: (line.timeMs + 3_000L)

    /** 息屏时暂停定时轮询，保留当前歌词文档，亮屏后由 syncPlayback() 立即恢复。 */
    fun pauseForScreenOff() {
        screenOffPaused = true
        updateJob?.cancel()
        updateJob = null
    }

    fun stop() {
        stopped = true
        updateJob?.cancel()
        updateJob = null
        callApi {
            if (SuperLyricHelper.isAvailable() && SuperLyricHelper.isPublisherRegistered()) {
                SuperLyricHelper.sendStop(SuperLyricData())
                SuperLyricHelper.unregisterPublisher()
            }
        }
        document = null
        songId = null
        songName = null
        artistName = null
        albumName = null
        lastLineIndex = Int.MIN_VALUE
    }

    private inline fun callApi(block: () -> Unit) {
        try {
            block()
        } catch (error: Exception) {
            reportFailure(error)
        } catch (error: LinkageError) {
            // Missing platform API access must not interrupt the playback service.
            reportFailure(error)
        }
    }

    private fun reportFailure(error: Throwable) {
        lastLineIndex = Int.MIN_VALUE
        if (!reportedFailure) {
            reportedFailure = true
            Log.w("MeloXSuperLyric", "SuperLyricApi publication failed", error)
        }
    }
}

private fun LyricLine.toSuperLyricLine(advanceMs: Long = 0L): SuperLyricLine = SuperLyricLine(
    text,
    syllables
        .filter { it.text.isNotBlank() }
        .map {
            SuperLyricWord(
                it.text,
                (it.startTimeMs - advanceMs).coerceAtLeast(0L),
                (it.endTimeMs - advanceMs).coerceAtLeast(1L),
            )
        }
        .toTypedArray(),
    (timeMs - advanceMs).coerceAtLeast(0L),
    (lineEndMsForLine(this) - advanceMs).coerceAtLeast(1L),
)

private fun lineEndMsForLine(line: LyricLine): Long =
    line.durationMs?.let { line.timeMs + it } ?: (line.timeMs + 3_000L)
