package com.lladlam.melox.playback

import android.content.Context
import com.lladlam.melox.ui.settings.MeloXSettingsPreferences

/**
 * Sleep-timer state shared by the player UI (writer) and playback service
 * (enforcer). Two modes:
 *  - minutes: wall-clock deadline; the countdown keeps running while paused
 *    (it is a "stop by this time" timer, not a listening-time budget), and
 *    playback fades out over the last [FADE_MS].
 *  - end of track: pause when the current track finishes (with a short fade).
 *
 * A deadline that passed while the app process was dead is cleared silently
 * on service start instead of pausing the next day's first playback.
 */
object MeloXSleepTimer {
    const val END_KEY = "playback_sleep_timer_end_epoch_ms"
    const val MODE_KEY = "playback_sleep_timer_mode"
    const val TARGET_ENTRY_KEY = "playback_sleep_timer_target_entry_id"
    const val TARGET_MEDIA_KEY = "playback_sleep_timer_target_media_id"
    const val MODE_MINUTES = "minutes"
    const val MODE_END_OF_TRACK = "end_of_track"
    const val FADE_MS = 10_000L
    const val END_OF_TRACK_FADE_MS = 5_000L

    fun endEpochMs(context: Context): Long =
        MeloXSettingsPreferences.long(context, END_KEY, 0L)

    fun isEndOfTrack(context: Context): Boolean =
        MeloXSettingsPreferences.string(context, MODE_KEY, "") == MODE_END_OF_TRACK

    fun setMinutes(context: Context, minutes: Int): Long {
        val end = System.currentTimeMillis() + minutes.coerceAtLeast(1) * 60_000L
        MeloXSettingsPreferences.setString(context, MODE_KEY, MODE_MINUTES)
        MeloXSettingsPreferences.setLong(context, END_KEY, end)
        return end
    }

    /**
     * Arms end-of-track for a specific queue entry when the caller knows
     * it ([entryId] occurrence identity preferred, [mediaId] fallback).
     * With a target recorded, repeat-one loops and AutoMix handovers of
     * *that* track stop playback, while a manual skip to another track
     * re-targets the timer to the new track instead of firing early.
     * Without a target (legacy callers) the next auto transition fires.
     */
    fun setEndOfTrack(context: Context, entryId: String? = null, mediaId: String? = null) {
        MeloXSettingsPreferences.setString(context, MODE_KEY, MODE_END_OF_TRACK)
        MeloXSettingsPreferences.setLong(context, END_KEY, 0L)
        MeloXSettingsPreferences.setString(context, TARGET_ENTRY_KEY, entryId.orEmpty())
        MeloXSettingsPreferences.setString(context, TARGET_MEDIA_KEY, mediaId.orEmpty())
    }

    fun targetEntryId(context: Context): String? =
        MeloXSettingsPreferences.string(context, TARGET_ENTRY_KEY, "")
            .takeIf(String::isNotBlank)

    fun targetMediaId(context: Context): String? =
        MeloXSettingsPreferences.string(context, TARGET_MEDIA_KEY, "")
            .takeIf(String::isNotBlank)

    fun clear(context: Context) {
        MeloXSettingsPreferences.setString(context, MODE_KEY, "")
        MeloXSettingsPreferences.setLong(context, END_KEY, 0L)
        MeloXSettingsPreferences.setString(context, TARGET_ENTRY_KEY, "")
        MeloXSettingsPreferences.setString(context, TARGET_MEDIA_KEY, "")
    }

    enum class EndOfTrackAction {
        /** Not armed, or this transition is not the armed track ending. */
        None,
        /** Pause now (and [clear] the timer, restore fade volume). */
        StopNow,
        /** Manual skip: keep the timer, now targeting the new track. */
        Retarget,
    }

    /** True when [entryId]/[mediaId] is the armed end-of-track occurrence. */
    fun isTarget(context: Context, entryId: String?, mediaId: String?): Boolean {
        val targetEntry = targetEntryId(context)
        val targetMedia = targetMediaId(context)
        if (targetEntry == null && targetMedia == null) return true // legacy arm
        if (targetEntry != null && entryId != null) return targetEntry == entryId
        return targetMedia != null && targetMedia == mediaId
    }

    /**
     * Decision for a media-item transition. Wire from the service's
     * `onMediaItemTransition`: [reason] is the Media3 transition reason
     * (AUTO / REPEAT / SEEK / PLAYLIST_CHANGED constants passed as Int
     * to keep this file Media3-free). Repeat-one produces a REPEAT
     * transition (or an AUTO transition back to the same entry) — both
     * stop instead of looping forever. SEEK is a manual skip: the
     * timer re-targets to the track the user skipped to.
     */
    fun onTrackTransition(
        context: Context,
        fromEntryId: String?,
        fromMediaId: String?,
        toEntryId: String?,
        toMediaId: String?,
        reason: Int,
    ): EndOfTrackAction {
        if (!isEndOfTrack(context)) return EndOfTrackAction.None
        return when (reason) {
            TRANSITION_REASON_AUTO, TRANSITION_REASON_REPEAT ->
                if (isTarget(context, fromEntryId, fromMediaId)) {
                    EndOfTrackAction.StopNow
                } else EndOfTrackAction.None
            TRANSITION_REASON_SEEK -> {
                if (isTarget(context, toEntryId, toMediaId) &&
                    (fromEntryId != null || fromMediaId != null) &&
                    fromEntryId == toEntryId && fromMediaId == toMediaId
                ) {
                    // Seek within the same track: keep target as-is.
                    EndOfTrackAction.None
                } else {
                    setEndOfTrack(context, toEntryId, toMediaId)
                    EndOfTrackAction.Retarget
                }
            }
            else -> EndOfTrackAction.None
        }
    }

    /**
     * Decision at AutoMix handover, *before* the incoming deck is
     * promoted: if the outgoing track is the armed end-of-track target,
     * playback must stop at the handover instead of playing the whole
     * incoming track. Caller cancels the mix / pauses and clears.
     */
    fun onAutoMixHandover(
        context: Context,
        outgoingEntryId: String?,
        outgoingMediaId: String?,
    ): EndOfTrackAction {
        if (!isEndOfTrack(context)) return EndOfTrackAction.None
        return if (isTarget(context, outgoingEntryId, outgoingMediaId)) {
            EndOfTrackAction.StopNow
        } else EndOfTrackAction.None
    }

    /**
     * Whether the periodic enforcer should pause immediately. Covers
     * repeat-one, where the position wraps before an AUTO transition
     * to a different track ever happens: pause inside the last
     * [STOP_THRESHOLD_MS] of the armed track.
     */
    fun shouldPauseNow(
        context: Context,
        currentEntryId: String?,
        currentMediaId: String?,
        remainingMs: Long,
    ): Boolean =
        isEndOfTrack(context) &&
            remainingMs in 0..STOP_THRESHOLD_MS &&
            isTarget(context, currentEntryId, currentMediaId)

    /** Fade gain fraction for the enforcer (1 = full volume). */
    fun fadeFraction(remainingMs: Long, fadeMs: Long): Float =
        if (fadeMs <= 0L) 0f
        else (remainingMs.toFloat() / fadeMs.toFloat()).coerceIn(0f, 1f)

    const val STOP_THRESHOLD_MS = 750L
    // Mirrors androidx.media3.common.Player.MEDIA_ITEM_TRANSITION_REASON_*.
    const val TRANSITION_REASON_REPEAT = 0
    const val TRANSITION_REASON_AUTO = 1
    const val TRANSITION_REASON_SEEK = 2
    const val TRANSITION_REASON_PLAYLIST_CHANGED = 3

    /**
     * Called from playback-service creation. A timer left over from a previous
     * process life whose deadline already passed (or an end-of-track arm from
     * that life) is discarded silently; a still-future deadline survives.
     */
    fun clearStaleOnServiceStart(context: Context) {
        val end = endEpochMs(context)
        if (isEndOfTrack(context) || (end in 1..System.currentTimeMillis())) {
            clear(context)
        }
    }

    /** Remaining whole minutes, rounded up (14:59 left shows 15, not 14). */
    fun remainingMinutesCeil(endEpochMs: Long, nowMs: Long = System.currentTimeMillis()): Int {
        val remaining = endEpochMs - nowMs
        if (remaining <= 0L) return 0
        return ((remaining + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
    }
}
