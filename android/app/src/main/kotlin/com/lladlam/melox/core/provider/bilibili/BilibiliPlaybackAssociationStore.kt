package com.lladlam.melox.core.provider.bilibili

import android.content.Context
import org.json.JSONObject

data class BilibiliPlaybackAssociation(
    val originalBvid: String,
    val originalCid: Long,
    val replacementBvid: String,
    val replacementCid: Long,
    val title: String,
    val consensusDurationMs: Long,
    val replacementCatalogDurationMs: Long?,
    val algorithmVersion: Int = BilibiliPlaybackAssociationStore.AlgorithmVersion,
)

object BilibiliPlaybackAssociationStore {
    const val AlgorithmVersion = 2
    private const val PreferencesName = "melox_bilibili_playback_associations"
    private const val RevisionKey = "__revision"

    fun read(context: Context, bvid: String, cid: Long): BilibiliPlaybackAssociation? {
        if (isOptedOut(context, bvid, cid)) return null
        val raw = preferences(context).getString(key(bvid, cid), null) ?: return null
        return runCatching {
            JSONObject(raw).let { json ->
                if (json.optInt("algorithmVersion", 0) != AlgorithmVersion) return null
                BilibiliPlaybackAssociation(
                    // Original identity is persisted in the record (not only
                    // in the preference key) so the switch stays reversible
                    // and auditable even if keys are migrated.
                    json.optString("originalBvid").ifBlank { bvid },
                    json.optLong("originalCid").takeIf { it > 0L } ?: cid,
                    json.getString("replacementBvid"), json.getLong("replacementCid"),
                    json.optString("title"), json.optLong("consensusDurationMs"),
                    json.optLong("replacementCatalogDurationMs").takeIf { it > 0 }
                        ?: json.optLong("measuredDurationMs").takeIf { it > 0 },
                    json.optInt("algorithmVersion", AlgorithmVersion),
                )
            }
        }.getOrNull()
    }

    fun write(context: Context, association: BilibiliPlaybackAssociation) {
        writeIfChanged(context, association)
    }

    /** True when the user un-switched this track; the loader must not re-switch it. */
    fun isOptedOut(context: Context, bvid: String, cid: Long): Boolean =
        preferences(context).getBoolean(optOutKey(bvid, cid), false)

    /**
     * Sticky per-track opt-out: remove the association AND record that the
     * user rejected source switching for this exact track, so the lyrics
     * loader cannot silently re-create the same (or another) replacement
     * on the next play. Cleared only by [clear] (settings reset).
     */
    fun optOut(context: Context, bvid: String, cid: Long) = mutate(context) {
        remove(key(bvid, cid))
        putBoolean(optOutKey(bvid, cid), true)
    }

    /** Remove only the association, without opting out (dead replacement). */
    fun clearAssociation(context: Context, bvid: String, cid: Long) =
        mutate(context) { remove(key(bvid, cid)) }

    fun writeIfChanged(context: Context, association: BilibiliPlaybackAssociation): Boolean {
        // Loader respects the user's un-switch: never re-persist a
        // replacement for an opted-out track.
        if (isOptedOut(context, association.originalBvid, association.originalCid)) {
            return false
        }
        val current = read(context, association.originalBvid, association.originalCid)
        if (current?.replacementBvid == association.replacementBvid &&
            current.replacementCid == association.replacementCid &&
            current.algorithmVersion == association.algorithmVersion
        ) return false
        val json = JSONObject()
            .put("originalBvid", association.originalBvid)
            .put("originalCid", association.originalCid)
            .put("replacementBvid", association.replacementBvid)
            .put("replacementCid", association.replacementCid)
            .put("title", association.title)
            .put("consensusDurationMs", association.consensusDurationMs)
            .put("replacementCatalogDurationMs", association.replacementCatalogDurationMs)
            .put("algorithmVersion", association.algorithmVersion)
        mutate(context) { putString(key(association.originalBvid, association.originalCid), json.toString()) }
        return true
    }

    /**
     * Legacy remover wiring. It records the sticky opt-out: reverting must
     * stick. MeloXMusicProviders wires the split callbacks explicitly
     * (associationOptOut = [optOut] for user revert, associationClearer =
     * [clearAssociation] for a dead replacement, so re-matching a
     * different replacement stays possible); this remains the fallback
     * for any caller that only supplies associationRemover.
     */
    fun remove(context: Context, bvid: String, cid: Long) = optOut(context, bvid, cid)
    fun clear(context: Context) = mutate(context) { clear() }
    fun revision(context: Context): Long = preferences(context).getLong(RevisionKey, 0L)

    private fun mutate(context: Context, mutation: android.content.SharedPreferences.Editor.() -> Unit) {
        val preferences = preferences(context)
        preferences.edit().apply(mutation).putLong(RevisionKey, preferences.getLong(RevisionKey, 0L) + 1L).apply()
    }
    private fun preferences(context: Context) = context.applicationContext.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
    private fun key(bvid: String, cid: Long) = "$bvid:$cid"
    private fun optOutKey(bvid: String, cid: Long) = "optout:$bvid:$cid"
}
