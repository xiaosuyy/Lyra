package com.lladlam.melox.ui.player

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.provider.bilibili.BilibiliLyricOffsetStore
import com.lladlam.melox.playback.PlaybackTrackIdentity
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Per-track lyric timing offset for EVERY source (previously Bilibili only).
 * Keyed by `source:value` so the same numeric id on two services never
 * collides. Legacy Bilibili offsets (stored by bare resource value) are read
 * as a fallback and migrated on first write.
 *
 * Floating-lyrics service: call [lyricOffsetMsForMediaId] and add it to the
 * global advance, exactly like the in-app panels do.
 */
object LyricOffsetStore {
    const val MinOffsetMs = -30_000
    const val MaxOffsetMs = 30_000
    private const val PreferencesName = "melox_lyric_offsets"
    private val states = ConcurrentHashMap<String, androidx.compose.runtime.MutableIntState>()

    fun normalizeOffset(offsetMs: Int): Int = offsetMs.coerceIn(MinOffsetMs, MaxOffsetMs)

    private fun key(id: MusicResourceId): String =
        "track_" + sha256("${id.sourceId.value}:${id.value}")

    fun read(context: Context, id: MusicResourceId): Int {
        val prefs = context.applicationContext
            .getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
        val stored = prefs.getInt(key(id), Int.MIN_VALUE)
        if (stored != Int.MIN_VALUE) return normalizeOffset(stored)
        // Legacy Bilibili-only store keyed by bare value.
        if (id.sourceId.builtIn == MusicSource.Bilibili) {
            return BilibiliLyricOffsetStore.read(context, id.value)
        }
        return 0
    }

    fun state(context: Context, id: MusicResourceId): State<Int> =
        states.getOrPut(key(id)) { mutableIntStateOf(read(context, id)) }

    fun write(context: Context, id: MusicResourceId, offsetMs: Int) {
        val normalized = normalizeOffset(offsetMs)
        val prefs = context.applicationContext
            .getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
        prefs.edit().apply {
            if (normalized == 0) remove(key(id)) else putInt(key(id), normalized)
        }.apply()
        states.getOrPut(key(id)) { mutableIntStateOf(normalized) }.intValue = normalized
        // Keep the legacy Bilibili store in sync for Lyricon/floating readers
        // that still consult it.
        if (id.sourceId.builtIn == MusicSource.Bilibili) {
            BilibiliLyricOffsetStore.write(context, id.value, normalized)
        }
    }

    fun effectiveAdvance(globalAdvanceMs: Int, trackOffsetMs: Int): Long =
        globalAdvanceMs.toLong() + normalizeOffset(trackOffsetMs)

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
}

/**
 * Process-wide application context for publishers that are constructed
 * without one (SuperLyric). Registered by the lyrics loader / floating /
 * Lyricon entry points before any song is published.
 */
object LyricOffsetContext {
    @Volatile
    var appContext: Context? = null
        private set

    fun register(context: Context) {
        appContext = context.applicationContext
    }
}

/**
 * The one advance every lyric surface must apply: global advance + per-song
 * offset, for every source. Panels, system lyrics, Lyricon, SuperLyric,
 * ColorOS and floating lyrics all resolve through here (or the equivalent
 * [effectiveLyricAdvance] with a remembered per-song offset).
 */
internal fun lyricAdvanceMsForMediaId(context: Context?, mediaId: String?, globalAdvanceMs: Int): Long {
    val perSong = context?.let { lyricOffsetMsForMediaId(it, mediaId) } ?: 0
    return effectiveLyricAdvance(globalAdvanceMs, perSong)
}

/** Non-composable lookup for services (floating lyrics, Lyricon, PiP). */
internal fun lyricOffsetMsForMediaId(context: Context, mediaId: String?): Int {
    val identity = mediaId?.let(PlaybackTrackIdentity::decode) ?: return 0
    return LyricOffsetStore.read(context, identity)
}

@Composable
internal fun rememberLyricOffset(mediaId: String?): Int {
    val context = LocalContext.current.applicationContext
    val identity = remember(mediaId) { mediaId?.let(PlaybackTrackIdentity::decode) }
        ?: return 0
    val offset by LyricOffsetStore.state(context, identity)
    return offset
}

internal fun effectiveLyricAdvance(globalAdvanceMs: Int, trackOffsetMs: Int): Long =
    LyricOffsetStore.effectiveAdvance(globalAdvanceMs, trackOffsetMs)

// --- Legacy names kept for existing call sites; now source-general. ---

@Composable
internal fun rememberBilibiliLyricOffset(mediaId: String?): Int = rememberLyricOffset(mediaId)

internal fun effectiveBilibiliLyricAdvance(globalAdvanceMs: Int, trackOffsetMs: Int): Long =
    effectiveLyricAdvance(globalAdvanceMs, trackOffsetMs)

internal fun isBilibiliMediaId(mediaId: String?): Boolean =
    mediaId?.let(PlaybackTrackIdentity::decode)?.sourceId?.builtIn == MusicSource.Bilibili
