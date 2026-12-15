package com.lladlam.melox.playback

import android.content.Context
import android.content.SharedPreferences
import android.media.audiofx.Equalizer
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lladlam.melox.ui.settings.MeloXSettingsPreferences
import kotlin.math.ln

/**
 * Owns the Android DSP effect attached to the active ExoPlayer audio session.
 *
 * Failure contract: creating or updating the vendor [Equalizer] can throw on
 * devices whose AudioEffect implementation is broken. That failure must never
 * re-enter attach/apply (the old attach -> applySettings -> attach cycle
 * recursed until StackOverflow on exactly those devices). Attach attempts are
 * therefore:
 *  - guarded against re-entry ([attaching]),
 *  - bounded per audio session ([MAX_ATTACH_ATTEMPTS]) with backoff, and
 *  - latched into a failure state ([isFailed]) until the session changes, EQ
 *    is toggled off/on, or [resetFailureState] is called.
 * A failed EQ degrades to "no EQ"; it must never take playback down with it.
 */
class MeloXEqualizerController(private val context: Context) {
    private val lock = Any()
    private var effect: Equalizer? = null
    private var sessionId = 0
    /** Last session reported by the player, kept even while EQ is disabled so
     *  enabling EQ mid-playback can attach immediately instead of waiting for
     *  the next audio-session change (which may never come during a track). */
    private var lastKnownSessionId = 0
    private var appliedSettings: Settings? = null

    /** Re-entry guard: true while an attach attempt is on the stack. Any
     *  nested attach/applySettings (preference listener, failure path) is a
     *  no-op instead of recursing. */
    private var attaching = false
    /** Session the failure latch applies to; a different session resets it. */
    private var failedSessionId = 0
    private var consecutiveFailures = 0
    private var nextRetryAtMs = 0L

    /** True when EQ is enabled but the effect could not be created/applied
     *  for the current session and the retry budget is exhausted (or backing
     *  off). UI/diagnostics may surface this; playback continues without EQ. */
    val isFailed: Boolean
        get() = synchronized(lock) {
            effect == null && consecutiveFailures > 0 && failedSessionId == lastKnownSessionId
        }

    /** True while a live effect is attached to [lastKnownSessionId]. */
    val isAttached: Boolean
        get() = synchronized(lock) { effect != null }

    /** Consecutive create/apply failures for the current session. */
    val attachFailureCount: Int
        get() = synchronized(lock) { consecutiveFailures }

    // Apply preset/slider/preamp changes the moment settings write them,
    // instead of waiting for the playback maintenance tick (~1 s).
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key != null && key.startsWith("equalizer_")) applySettings()
    }

    init {
        context.applicationContext
            .getSharedPreferences(SETTINGS_PREFERENCES_NAME, Context.MODE_PRIVATE)
            .registerOnSharedPreferenceChangeListener(preferenceListener)
    }

    fun attach(newSessionId: Int) {
        if (newSessionId <= 0) return
        synchronized(lock) {
            if (attaching) return
            if (newSessionId != lastKnownSessionId) {
                // New session (new track/deck): previous failure latch and
                // retry budget do not carry over.
                lastKnownSessionId = newSessionId
                resetFailureStateLocked()
            }
            if (!eqEnabled()) {
                if (effect != null) releaseEffectLocked()
                // Toggling EQ off clears the latch so re-enabling retries
                // from a clean budget.
                resetFailureStateLocked()
                return
            }
            if (newSessionId == sessionId && effect != null) return
            if (!retryAllowedLocked(newSessionId)) return
            attaching = true
            try {
                releaseEffectLocked()
                val created = runCatching { Equalizer(0, newSessionId) }
                    .onFailure { Log.w("MeloXPlayback", "Equalizer unavailable", it) }
                    .getOrNull()
                if (created == null) {
                    // Record and stop. Deliberately do NOT call applySettings
                    // here: with effect == null it would try to attach again.
                    recordFailureLocked(newSessionId)
                    return
                }
                effect = created
                sessionId = newSessionId
                // Apply directly to the new effect; this path never attaches.
                if (!applyToEffectLocked(force = true)) {
                    // applyToEffectLocked already released + latched failure.
                    return
                }
                resetFailureStateLocked()
            } finally {
                attaching = false
            }
        }
    }

    fun applySettings(force: Boolean = false) {
        synchronized(lock) {
            if (attaching) return
            if (!eqEnabled()) {
                if (effect != null) releaseEffectLocked()
                resetFailureStateLocked()
                return
            }
            if (effect == null) {
                // Enabled mid-playback: attach to the current session right
                // away. attach() is bounded/latched, and its failure path
                // never calls back into applySettings, so this cannot loop.
                val target = lastKnownSessionId
                if (target <= 0) return
                // attach() re-acquires the (reentrant) lock and applies
                // settings itself on success; nothing more to do here.
                attach(target)
                return
            }
            if (!applyToEffectLocked(force)) {
                // Failure latched with backoff; the next maintenance tick may
                // retry within budget. Never re-attach in this same call.
                return
            }
            if (consecutiveFailures > 0) resetFailureStateLocked()
        }
    }

    /**
     * Clears the failure latch/retry budget without touching a live effect.
     * Call after e.g. an explicit user retry. The next [applySettings] or
     * [attach] will make a fresh bounded attempt.
     */
    fun resetFailureState() {
        synchronized(lock) { resetFailureStateLocked() }
    }

    /** Full teardown (service destroy): also stops listening for settings. */
    fun release() {
        context.applicationContext
            .getSharedPreferences(SETTINGS_PREFERENCES_NAME, Context.MODE_PRIVATE)
            .unregisterOnSharedPreferenceChangeListener(preferenceListener)
        synchronized(lock) {
            releaseEffectLocked()
            lastKnownSessionId = 0
            resetFailureStateLocked()
        }
    }

    private fun eqEnabled(): Boolean =
        MeloXSettingsPreferences.boolean(context, "equalizer_enabled", false)

    /**
     * Writes current settings to the live effect. Returns false on failure
     * (effect released, failure latched). Never attaches.
     */
    private fun applyToEffectLocked(force: Boolean): Boolean {
        val equalizer = effect ?: return false
        val failedSession = sessionId
        return runCatching {
            val enabled = eqEnabled()
            val preset = MeloXSettingsPreferences.string(context, "equalizer_preset", "Flat")
            val preamp = MeloXSettingsPreferences.number(context, "equalizer_preamp_db", 0f).coerceIn(-12f, 12f)
            val gains = if (preset == "Custom") {
                List(TARGET_FREQUENCIES_HZ.size) { index ->
                    MeloXSettingsPreferences.number(context, "equalizer_custom_band_$index", 0f).coerceIn(-12f, 12f)
                }
            } else {
                (PRESETS[preset] ?: PRESETS.getValue("Flat")).toList()
            }
            val settings = Settings(enabled, preset, preamp, gains)
            if (!force && settings == appliedSettings) return true
            val range = equalizer.bandLevelRange
            repeat(equalizer.numberOfBands.toInt()) { index ->
                val centerHz = equalizer.getCenterFreq(index.toShort()).toFloat() / 1_000f
                val gain = interpolatedGain(centerHz, gains)
                // Preamp is a broadband gain, not another band boost: run the
                // summed gain through a soft knee so +12 dB preamp on top of a
                // boosted preset compresses instead of hard-clipping.
                val level = (softLimitedGainDb(gain + preamp) * 100f).toInt()
                    .coerceIn(range[0].toInt(), range[1].toInt())
                equalizer.setBandLevel(index.toShort(), level.toShort())
            }
            equalizer.enabled = enabled
            appliedSettings = settings
            true
        }.onFailure {
            Log.w("MeloXPlayback", "Equalizer update failed; releasing effect", it)
            releaseEffectLocked()
            recordFailureLocked(failedSession)
        }.getOrDefault(false)
    }

    private fun retryAllowedLocked(targetSessionId: Int): Boolean {
        if (failedSessionId != targetSessionId) return true
        if (consecutiveFailures >= MAX_ATTACH_ATTEMPTS) return false
        return SystemClock.elapsedRealtime() >= nextRetryAtMs
    }

    private fun recordFailureLocked(targetSessionId: Int) {
        if (targetSessionId <= 0) return
        isFailedState = true
        if (failedSessionId != targetSessionId) {
            failedSessionId = targetSessionId
            consecutiveFailures = 0
        }
        consecutiveFailures += 1
        val backoffMs = RETRY_BACKOFF_MS[
            (consecutiveFailures - 1).coerceIn(0, RETRY_BACKOFF_MS.lastIndex)
        ]
        nextRetryAtMs = SystemClock.elapsedRealtime() + backoffMs
        Log.w(
            "MeloXPlayback",
            "Equalizer attach/apply failed for session $targetSessionId " +
                "(attempt $consecutiveFailures/$MAX_ATTACH_ATTEMPTS); " +
                if (consecutiveFailures >= MAX_ATTACH_ATTEMPTS) {
                    "giving up until session change or EQ toggle"
                } else {
                    "retry no earlier than ${backoffMs}ms"
                },
        )
    }

    private fun resetFailureStateLocked() {
        isFailedState = false
        failedSessionId = 0
        consecutiveFailures = 0
        nextRetryAtMs = 0L
    }

    private fun releaseEffectLocked() {
        runCatching { effect?.release() }
        effect = null
        sessionId = 0
        appliedSettings = null
    }

    private data class Settings(
        val enabled: Boolean,
        val preset: String,
        val preamp: Float,
        val gains: List<Float>,
    )

    companion object {
        // Must match MeloXSettingsPreferences' private preferences file name.
        private const val SETTINGS_PREFERENCES_NAME = "melox_app_settings"

        /**
         * Process-visible mirror of the live controller's [isFailed], for
         * the EQ settings hint (the controller instance itself lives in the
         * playback service). Set on attach/apply failure, cleared on
         * success, session change, EQ toggle-off and service teardown.
         */
        var isFailedState by mutableStateOf(false)
            private set

        /** Bounded retries per audio session before latching [isFailed]. */
        const val MAX_ATTACH_ATTEMPTS = 3

        // Backoff before retry #2, #3 (index clamped); attempt #1 is immediate.
        private val RETRY_BACKOFF_MS = longArrayOf(2_000L, 10_000L, 30_000L)

        /**
         * Soft-knee limiter for summed band+preamp gain: linear up to 6 dB,
         * then 2:1 compression, so extreme settings approach ~15 dB
         * asymptotically instead of slamming into the band ceiling/clipping.
         * Negative gain passes through unchanged (attenuation never clips).
         */
        internal fun softLimitedGainDb(totalDb: Float): Float =
            if (totalDb <= 6f) totalDb else 6f + (totalDb - 6f) * 0.5f

        val TARGET_FREQUENCIES_HZ = floatArrayOf(31f, 62f, 125f, 250f, 500f, 1_000f, 2_000f, 4_000f, 8_000f, 16_000f)

        val PRESETS = linkedMapOf(
            "Flat" to floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
            "Bass" to floatArrayOf(6f, 5f, 4f, 2f, 1f, 0f, -1f, -1f, 0f, 0f),
            "Vocal" to floatArrayOf(-2f, -1f, 0f, 1f, 3f, 4f, 4f, 2f, 0f, -1f),
            "Treble" to floatArrayOf(-2f, -2f, -1f, 0f, 0f, 1f, 2f, 4f, 5f, 6f),
            "Electronic" to floatArrayOf(5f, 4f, 2f, 0f, -1f, 1f, 2f, 3f, 4f, 5f),
            "Rock" to floatArrayOf(4f, 3f, 2f, 0f, -1f, 0f, 2f, 3f, 4f, 4f),
            "Classical" to floatArrayOf(3f, 2f, 1f, 0f, 0f, 0f, -1f, 1f, 2f, 3f),
            "Custom" to floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
        )

        internal fun interpolatedGain(centerHz: Float, gains: List<Float>): Float {
            if (centerHz <= TARGET_FREQUENCIES_HZ.first()) return gains.first()
            if (centerHz >= TARGET_FREQUENCIES_HZ.last()) return gains.last()
            val upper = TARGET_FREQUENCIES_HZ.indexOfFirst { it >= centerHz }.coerceAtLeast(1)
            val lower = upper - 1
            val lowerLog = ln(TARGET_FREQUENCIES_HZ[lower])
            val upperLog = ln(TARGET_FREQUENCIES_HZ[upper])
            val fraction = ((ln(centerHz) - lowerLog) / (upperLog - lowerLog)).coerceIn(0f, 1f)
            return gains[lower] + (gains[upper] - gains[lower]) * fraction
        }
    }
}
