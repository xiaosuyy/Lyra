package com.lladlam.melox.playback

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Thrown when analysis work is requested while AutoMix/smart queue are off
 *  and the request was not an explicit user action. Callers should treat it
 *  as a skip, not a failure. */
open class MeloXAnalysisNotOptedInException :
    IllegalStateException("Audio analysis is disabled (AutoMix/smart queue off); not downloading/decoding full track")

object MeloXAudioAnalysisPreferences {
    private const val NAME = "melox_audio_analysis"
    private const val PERSISTENT = "persistent_cache"
    private const val INDEPENDENT = "independent_line"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun persistentEnabled(context: Context): Boolean =
        runCatching { prefs(context).getBoolean(PERSISTENT, true) }.getOrDefault(true)

    fun independentLineEnabled(context: Context): Boolean =
        runCatching { prefs(context).getBoolean(INDEPENDENT, false) }.getOrDefault(false)

    fun setPersistentEnabled(context: Context, value: Boolean) = prefs(context).edit().putBoolean(PERSISTENT, value).apply()
    fun setIndependentLineEnabled(context: Context, value: Boolean) = prefs(context).edit().putBoolean(INDEPENDENT, value).apply()

    /**
     * Opt-in gate for full-track analysis downloads/decodes: analysis only
     * has a consumer when AutoMix or the smart queue is on. Read defensively
     * (any prefs failure or type corruption fails closed = no download),
     * because the old behaviour — download+decode every track 10 s in,
     * regardless of either switch — is exactly what this gate exists to stop.
     *
     * Explicit user requests (analyze-this-playlist) and other opted-in
     * features (AutoSync) bypass this via their own entry points; background
     * scheduling must check it before materializing anything.
     */
    fun analysisOptedIn(context: Context): Boolean = runCatching {
        MeloXPlaybackModePreferences.autoMix(context) ||
            MeloXPlaybackModePreferences.smartQueue(context)
    }.getOrDefault(false)

    /**
     * Whether background (non-user-requested) analysis may run at all:
     * opted in via AutoMix/smart queue AND persistent analysis cache enabled.
     * The service's background scheduler should check this instead of
     * [persistentEnabled] alone.
     */
    fun backgroundAnalysisAllowed(context: Context): Boolean =
        analysisOptedIn(context) && persistentEnabled(context)

    fun clearAll(context: Context) {
        prefs(context).edit().clear().apply()
        File(context.applicationContext.filesDir, "automix_analysis_index.json").delete()
        File(context.applicationContext.filesDir, "automix_analysis").deleteRecursively()
        File(context.applicationContext.cacheDir, "automix_analysis").deleteRecursively()
    }
}

/**
 * Durable index for completed AutoMix analysis; audio files are never retained here.
 *
 * Entries are addressed by SHA-256 of the caller's stable identity key (see
 * MeloXAutoMixAudioAnalyzer's String-identity APIs — never a 32-bit hashCode).
 * The store is bounded by entry count and per-entry bytes; oversize or
 * corrupt entries are dropped rather than read into memory.
 */
class MeloXAudioAnalysisStore(context: Context) {
    private val legacyFile = File(context.applicationContext.filesDir, "automix_analysis_index.json")
    private val directory = File(context.applicationContext.filesDir, "automix_analysis").apply { mkdirs() }
    private val lock = Any()

    fun get(key: String): MeloXAutoMixTrackAnalysis? = synchronized(lock) {
        val entry = File(directory, "${digest(key)}.json")
        if (!entry.isFile) return@synchronized null
        if (entry.length() !in 1..MAX_ENTRY_BYTES) {
            // Corrupt/oversize entry: drop it so the track can re-analyze
            // instead of failing (or OOMing) on every play.
            entry.delete()
            return@synchronized null
        }
        runCatching { JSONObject(entry.readText()).toAnalysis() }
            .onFailure {
                Log.w(TAG, "Dropping corrupt audio analysis entry", it)
                entry.delete()
            }
            .getOrNull()
    }

    /**
     * Stores [analysis] under [key]. Returns false (storing nothing) when the
     * serialized entry exceeds [MAX_ENTRY_BYTES] — e.g. a multi-hour track —
     * rather than letting one entry crowd out the whole index. The in-memory
     * analysis remains usable for the current session.
     */
    fun put(key: String, analysis: MeloXAutoMixTrackAnalysis): Boolean = synchronized(lock) {
        directory.mkdirs()
        val payload = analysis.toJson().toString()
        if (payload.length > MAX_ENTRY_BYTES) {
            Log.w(TAG, "Audio analysis entry too large to persist (${payload.length} chars); skipping")
            return@synchronized false
        }
        val entry = File(directory, "${digest(key)}.json")
        // Unique staging file: concurrent puts (playlist + AutoMix) must not
        // share a ".part" and publish each other's half-written JSON.
        val temporary = File.createTempFile("${entry.name}.", ".part", directory)
        try {
            temporary.writeText(payload)
            if (!temporary.renameTo(entry)) {
                entry.delete()
                check(temporary.renameTo(entry)) { "Unable to publish audio analysis entry" }
            }
        } finally {
            temporary.delete()
        }
        trimLocked()
        true
    }

    /** Removes one entry by identity key. Returns true if one was present. */
    fun remove(key: String): Boolean = synchronized(lock) {
        File(directory, "${digest(key)}.json").delete()
    }

    fun entryCount(): Int = synchronized(lock) {
        directory.listFiles()?.count { it.isFile && it.name.endsWith(".json") } ?: 0
    }

    /** Bounds the index to [maxEntries] newest entries; also sweeps stale
     *  staging files left by a killed process. */
    fun trim(maxEntries: Int = MAX_ENTRIES) = synchronized(lock) { trimLocked(maxEntries) }

    fun clear() = synchronized(lock) {
        legacyFile.delete()
        directory.deleteRecursively()
    }

    private fun trimLocked(maxEntries: Int = MAX_ENTRIES) {
        val files = directory.listFiles()?.filter(File::isFile) ?: return
        val now = System.currentTimeMillis()
        files.filter { it.name.endsWith(".part") && now - it.lastModified() > STALE_PART_MS }
            .forEach(File::delete)
        files.filter { it.name.endsWith(".json") }
            .sortedByDescending(File::lastModified)
            .drop(maxEntries.coerceAtLeast(0))
            .forEach(File::delete)
    }

    private fun digest(value: String): String = sha256Hex(value)

    companion object {
        private const val TAG = "MeloXPlayback"

        /** Newest entries kept; older analyses are recomputed on demand. */
        const val MAX_ENTRIES = 512
        /** Per-entry serialized cap (~a long track's frame timeline). */
        const val MAX_ENTRY_BYTES = 4L * 1024L * 1024L
        private const val STALE_PART_MS = 30L * 60L * 1_000L

        /** SHA-256 hex of a stable identity string. The one identity hash
         *  analysis code should use; 32-bit hashCode identities collide and
         *  silently serve one track's BPM/beat grid for another. */
        internal fun sha256Hex(value: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(value.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}

private fun MeloXAutoMixTrackAnalysis.toJson(): JSONObject = JSONObject().apply {
    put("bpm", bpm)
    put("confidence", confidence)
    put("firstAudibleMs", firstAudibleMs)
    put("lastAudibleMs", lastAudibleMs)
    put("beatTimesMs", JSONArray(beatTimesMs.toList()))
    put("downbeatTimesMs", JSONArray(downbeatTimesMs.toList()))
    put("phraseBoundariesMs", JSONArray(phraseBoundariesMs.toList()))
    put("frames", JSONArray(frames.map { frame ->
        JSONObject().apply {
            put("timeMs", frame.timeMs)
            put("energy", frame.energy)
            put("lowRatio", frame.lowRatio)
            put("midRatio", frame.midRatio)
            put("highRatio", frame.highRatio)
            put("novelty", frame.novelty)
            put("onset", frame.onset)
        }
    }))
}

private fun JSONObject.toAnalysis(): MeloXAutoMixTrackAnalysis {
    fun longArray(key: String) = LongArray(optJSONArray(key)?.length() ?: 0) { index ->
        optJSONArray(key)?.optLong(index) ?: 0L
    }
    val frameArray = optJSONArray("frames")
    val frames = List(frameArray?.length() ?: 0) { index ->
        val item = frameArray?.optJSONObject(index) ?: JSONObject()
        MeloXAutoMixFrame(
            timeMs = item.optLong("timeMs"),
            energy = item.optDouble("energy").toFloat(),
            lowRatio = item.optDouble("lowRatio").toFloat(),
            midRatio = item.optDouble("midRatio").toFloat(),
            highRatio = item.optDouble("highRatio").toFloat(),
            novelty = item.optDouble("novelty").toFloat(),
            onset = item.optDouble("onset").toFloat(),
        )
    }
    return MeloXAutoMixTrackAnalysis(
        bpm = optDouble("bpm"),
        confidence = optDouble("confidence"),
        firstAudibleMs = optLong("firstAudibleMs"),
        lastAudibleMs = optLong("lastAudibleMs"),
        beatTimesMs = longArray("beatTimesMs"),
        downbeatTimesMs = longArray("downbeatTimesMs"),
        phraseBoundariesMs = longArray("phraseBoundariesMs"),
        frames = frames,
    )
}
