package com.lladlam.melox.core.music.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * Android's org.json optString returns the literal "null" for JSONObject.NULL,
 * which passes isNotBlank() and leaks into persisted ids like "netease:null".
 */
internal fun JSONObject.optJsonString(name: String): String? {
    if (!has(name) || isNull(name)) return null
    return optString(name).cleanTrackId()
}

internal fun JSONArray.optJsonString(index: Int): String? {
    if (index < 0 || index >= length() || isNull(index)) return null
    return optString(index).cleanTrackId()
}

internal fun String?.cleanTrackId(): String? =
    this?.trim()?.takeIf { value ->
        value.isNotEmpty() && !value.equals("null", ignoreCase = true) && !value.equals("undefined", ignoreCase = true)
    }
