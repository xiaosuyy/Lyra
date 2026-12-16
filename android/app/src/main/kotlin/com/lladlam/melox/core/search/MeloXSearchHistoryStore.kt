package com.lladlam.melox.core.search

import android.content.Context
import androidx.compose.runtime.mutableIntStateOf
import org.json.JSONArray

/**
 * App-local search history, mirroring Lyra's Explore hint row: the idle search
 * page shows only the keywords the user actually searched, newest first.
 */
internal object MeloXSearchHistoryStore {
    private const val PreferencesName = "melox_search_history"
    private const val KeyQueries = "queries"
    private const val MaxEntries = 15

    private val revisionState = mutableIntStateOf(0)

    /** Observable for Compose screens that render the history row. */
    val revision: Int get() = revisionState.intValue

    /** External wholesale replacement (local backup import): refresh UI. */
    fun notifyExternalChange() { revisionState.intValue++ }

    fun entries(context: Context): List<String> {
        val raw = prefs(context.applicationContext).getString(KeyQueries, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val value = array.optString(index).trim()
                if (value.isNotBlank()) add(value)
            }
        }
    }

    @Synchronized
    fun record(context: Context, query: String) {
        val normalized = query.trim()
        if (normalized.isBlank()) return
        val app = context.applicationContext
        val current = entries(app)
        val updated = buildList {
            add(normalized)
            current.forEach { item ->
                if (!item.equals(normalized, ignoreCase = true)) add(item)
            }
        }.take(MaxEntries)
        if (updated == current) return
        val array = JSONArray()
        updated.forEach(array::put)
        prefs(app).edit().putString(KeyQueries, array.toString()).apply()
        revisionState.intValue++
    }

    @Synchronized
    fun clear(context: Context) {
        val app = context.applicationContext
        prefs(app).edit().remove(KeyQueries).apply()
        revisionState.intValue++
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
}