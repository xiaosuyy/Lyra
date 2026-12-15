package com.lladlam.melox.core.provider.lxuser

import android.content.Context
import com.lladlam.melox.core.account.SecureSessionPreferences

/** Encrypted at rest; shares its legacy prefs name with ResolverSettingsStore (CHKSZ). */
object ChkszApiKeyStore {
    private const val PreferencesName = "melox_chksz_api"
    private const val KeyApiKey = "apikey"

    fun read(context: Context): String =
        preferences(context).getString(KeyApiKey, "").orEmpty()

    fun write(context: Context, value: String) {
        preferences(context)
            .edit().putString(KeyApiKey, value.trim()).apply()
    }

    fun clear(context: Context) {
        preferences(context)
            .edit().remove(KeyApiKey).apply()
    }

    private fun preferences(context: Context) =
        SecureSessionPreferences.open(context, PreferencesName)
}
