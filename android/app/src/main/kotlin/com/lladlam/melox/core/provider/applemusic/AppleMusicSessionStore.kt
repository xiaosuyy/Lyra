package com.lladlam.melox.core.provider.applemusic

import android.content.Context
import com.lladlam.melox.core.account.SecureSessionPreferences

/**
 * Local Apple Music API credentials.
 *
 * The developer token should normally be issued by the app's own backend. It
 * is intentionally entered/configured by the user here; MeloX never embeds an
 * Apple private key or extracts tokens from the Apple Music APK.
 */
data class AppleMusicSession(
    val developerToken: String,
    val musicUserToken: String,
    val storefront: String,
) {
    val isConfigured: Boolean
        get() = developerToken.isNotBlank()

    val hasUserAuthorization: Boolean
        get() = musicUserToken.isNotBlank()
}

object AppleMusicSessionStore {
    private const val PreferencesName = "melox_apple_music"
    private const val DeveloperTokenKey = "developer_token"
    private const val MusicUserTokenKey = "music_user_token"
    private const val StorefrontKey = "storefront"

    fun read(context: Context): AppleMusicSession {
        val preferences = preferences(context)
        return AppleMusicSession(
            developerToken = preferences.getString(DeveloperTokenKey, "").orEmpty(),
            musicUserToken = preferences.getString(MusicUserTokenKey, "").orEmpty(),
            storefront = preferences.getString(StorefrontKey, "us")
                .orEmpty()
                .ifBlank { "us" },
        )
    }

    fun write(
        context: Context,
        developerToken: String,
        musicUserToken: String,
        storefront: String,
    ) {
        // Switching accounts must not leave the previous account's MusicKit
        // audio playing under the new identity.
        val previous = read(context)
        if (previous.musicUserToken.isNotBlank() &&
            previous.musicUserToken != musicUserToken.trim()
        ) {
            AppleMusicSdkBridge.stopAndRelease()
        }
        preferences(context)
            .edit()
            .putString(DeveloperTokenKey, developerToken.trim())
            .putString(MusicUserTokenKey, musicUserToken.trim())
            .putString(StorefrontKey, storefront.trim().lowercase().ifBlank { "us" })
            .apply()
    }

    fun clear(context: Context) {
        // Logout stops MusicKit playback immediately; it does not keep
        // sounding (or double with Media3) after the tokens are gone.
        AppleMusicSdkBridge.onLogout()
        preferences(context)
            .edit()
            .clear()
            .apply()
    }

    // Encrypted at rest; legacy plaintext prefs migrate on first open.
    private fun preferences(context: Context) =
        SecureSessionPreferences.open(context, PreferencesName)
}
