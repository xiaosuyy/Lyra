package com.lladlam.melox.core.lyrics

import android.content.Context
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.SourceId
import org.json.JSONObject

enum class BoundLyricSource { AmlL, Provider }

data class LyricBinding(
    val source: BoundLyricSource,
    val provider: MusicSource? = null,
    val resourceValue: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val providerSourceId: SourceId? = provider?.let(SourceId::fromBuiltIn),
) {
    fun stableKey(): String = listOf(source.name, providerSourceId?.value.orEmpty(), resourceValue).joinToString(":")
}

object LyricBindingStore {
    private const val PreferencesName = "melox_lyric_bindings"
    private const val KeyGeneration = "__generation"

    /** Strong bindings expire after 30 days so a wrong match self-heals. */
    const val TtlMs = 30L * 24 * 60 * 60 * 1_000

    fun read(context: Context, playbackId: MusicResourceId): LyricBinding? {
        val raw = preferences(context).getString(playbackId.key(), null) ?: return null
        return runCatching {
            val value = JSONObject(raw)
            val savedAt = value.optLong("savedAt")
            if (savedAt <= 0L || System.currentTimeMillis() - savedAt > TtlMs) {
                preferences(context).edit().remove(playbackId.key()).apply()
                return null
            }
            LyricBinding(
                source = BoundLyricSource.valueOf(value.getString("source")),
                provider = SourceId.parse(value.optString("provider"))?.builtIn,
                resourceValue = value.getString("resourceValue"),
                title = value.optString("title"),
                artist = value.optString("artist"),
                durationMs = value.optLong("durationMs"),
                providerSourceId = SourceId.parse(value.optString("provider")),
            )
        }.getOrNull()
    }

    /**
     * Monotonic clear generation. The loader folds this into its cache key,
     * so clearing bindings actually invalidates already-cached documents
     * instead of leaving the wrong lyrics on screen until process death.
     */
    fun generation(context: Context): Long =
        (preferences(context).all[KeyGeneration] as? Number)?.toLong() ?: 0L

    fun write(context: Context, playbackId: MusicResourceId, binding: LyricBinding) {
        // Absolute expiry: re-writing the SAME binding (every automatic
        // load re-remembers it) must not renew the TTL, or a wrong match
        // that keeps being shown would never expire. Only a different
        // binding identity starts a fresh clock.
        val now = System.currentTimeMillis()
        val existingSavedAt = preferences(context).getString(playbackId.key(), null)
            ?.let { raw -> runCatching { JSONObject(raw) }.getOrNull() }
            ?.takeIf { existing ->
                existing.optString("source") == binding.source.name &&
                    existing.optString("provider") == (binding.providerSourceId?.value ?: "") &&
                    existing.optString("resourceValue") == binding.resourceValue
            }
            ?.optLong("savedAt")
            ?.takeIf { it in 1..now }
        val value = JSONObject()
            .put("source", binding.source.name)
            .put("provider", binding.providerSourceId?.value ?: "")
            .put("resourceValue", binding.resourceValue)
            .put("title", binding.title)
            .put("artist", binding.artist)
            .put("durationMs", binding.durationMs)
            .put("savedAt", existingSavedAt ?: now)
        preferences(context).edit().putString(playbackId.key(), value.toString()).apply()
    }

    fun clear(context: Context) {
        val next = generation(context) + 1L
        preferences(context).edit().clear().putLong(KeyGeneration, next).apply()
    }

    fun clear(context: Context, playbackId: MusicResourceId) {
        preferences(context).edit()
            .remove(playbackId.key())
            .putLong(KeyGeneration, generation(context) + 1L)
            .apply()
    }

    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)

    private fun MusicResourceId.key(): String = "${sourceId.value}:$value"
}
