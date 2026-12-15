package com.lladlam.melox.core.provider.jellyfin

import android.content.Context
import java.util.UUID

/**
 * Per-install Jellyfin settings that are not credentials.
 *
 * [deviceId] is a persisted random UUID: the previous hard-coded
 * `melox-android` made every install share one server session identity, so
 * devices kicked each other off / merged playback state.
 *
 * [forceTranscode] asks the server to transcode every track (useful for
 * ALAC/APE/DSD libraries or weak networks); honoured in PlaybackInfo
 * negotiation.
 */
object JellyfinPreferences {
    private const val PreferencesName = "melox_jellyfin_prefs"
    private const val KeyDeviceId = "device_id"
    private const val KeyForceTranscode = "force_transcode"

    fun deviceId(context: Context): String {
        val prefs = preferences(context)
        prefs.getString(KeyDeviceId, null)?.takeIf(String::isNotBlank)?.let { return it }
        return synchronized(this) {
            prefs.getString(KeyDeviceId, null)?.takeIf(String::isNotBlank)
                ?: UUID.randomUUID().toString().also { generated ->
                    prefs.edit().putString(KeyDeviceId, generated).apply()
                }
        }
    }

    fun forceTranscode(context: Context): Boolean =
        preferences(context).getBoolean(KeyForceTranscode, false)

    fun setForceTranscode(context: Context, enabled: Boolean) {
        preferences(context).edit().putBoolean(KeyForceTranscode, enabled).apply()
    }

    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
}
