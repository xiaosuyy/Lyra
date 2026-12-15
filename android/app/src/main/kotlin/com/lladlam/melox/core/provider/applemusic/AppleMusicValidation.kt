package com.lladlam.melox.core.provider.applemusic

import android.content.Context
import com.lladlam.melox.core.network.MeloXHttpClient
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * Validation state for user-supplied Apple Music tokens. A token that was
 * merely saved is NOT a login: [isVerified] is only true after a lightweight
 * catalog request succeeded with it. ProviderAccountManager's Apple branch
 * reports loggedIn = session.isConfigured && isVerified(context), with
 * AccountState.unverified surfacing the saved-but-unverified state.
 */
object AppleMusicValidation {
    private const val PreferencesName = "melox_apple_music_validation"
    private const val KeyVerified = "verified"
    private const val KeyTokenFingerprint = "token_fingerprint"

    fun isVerified(context: Context): Boolean {
        val prefs = context.applicationContext
            .getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KeyVerified, false)) return false
        val session = AppleMusicSessionStore
            .read(context)
        return prefs.getString(KeyTokenFingerprint, null) ==
            fingerprint(session.developerToken, session.musicUserToken)
    }

    fun markVerified(context: Context, developerToken: String, musicUserToken: String) {
        context.applicationContext
            .getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KeyVerified, true)
            .putString(KeyTokenFingerprint, fingerprint(developerToken, musicUserToken))
            .apply()
    }

    fun markUnverified(context: Context) {
        context.applicationContext
            .getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
            .edit().clear().apply()
    }

    private fun fingerprint(developerToken: String, musicUserToken: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest("$developerToken\n$musicUserToken".toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    sealed interface Result {
        data object Valid : Result
        data class Invalid(val message: String) : Result
        data class Unreachable(val message: String) : Result
    }

    /** Lightweight catalog probe; never sends the tokens anywhere else. */
    suspend fun validate(
        developerToken: String,
        musicUserToken: String,
        storefront: String,
    ): Result = withContext(Dispatchers.IO) {
        val sf = storefront.trim().lowercase().ifBlank { "us" }
        val builder = Request.Builder()
            .url("https://api.music.apple.com/v1/catalog/$sf/songs?limit=1")
            .header("Authorization", "Bearer ${developerToken.trim()}")
            .header("Accept", "application/json")
        if (musicUserToken.isNotBlank()) {
            builder.header("Music-User-Token", musicUserToken.trim())
        }
        try {
            MeloXHttpClient.shared.newCall(builder.build()).execute().use { response ->
                when {
                    response.isSuccessful -> Result.Valid
                    response.code == 401 || response.code == 403 ->
                        Result.Invalid("Token 验证失败（HTTP ${response.code}），请检查 Developer Token 是否有效")
                    response.code == 404 ->
                        Result.Invalid("Storefront「$sf」不存在，请检查地区代码")
                    else -> Result.Unreachable("验证请求失败：HTTP ${response.code}")
                }
            }
        } catch (failure: IOException) {
            Result.Unreachable("无法连接 Apple Music 验证 Token：${failure.message ?: "网络错误"}")
        }
    }
}
