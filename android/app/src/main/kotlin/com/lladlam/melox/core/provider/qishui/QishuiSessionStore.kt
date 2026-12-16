package com.lladlam.melox.core.provider.qishui

import android.content.Context
import com.lladlam.melox.core.account.SecureSessionPreferences
import java.security.SecureRandom

data class QishuiSession(
    val sessionId: String = "",
    /** Full passport cookie header (sessionid + sid_tt/uid_tt/...), when available. */
    val cookie: String = "",
    val userId: String = "",
    val nickname: String = "",
    val deviceId: String = "",
    val installId: String = "",
) {
    val isLoggedIn: Boolean get() = sessionId.isNotBlank() || cookie.isNotBlank()
}

/** Qishui credentials never share another provider's cookie jar or preferences. */
object QishuiSessionStore {
    // Reuse the app-wide recovery path: some OEM keystores (notably older
    // EMUI builds) can reject an otherwise valid master key after an update.
    // A direct EncryptedSharedPreferences.create() then threw during startup
    // instead of degrading to a signed-out provider.
    private fun preferences(context: Context) = SecureSessionPreferences.openEncrypted(
        context.applicationContext,
        "melox_qishui_session",
    )

    // Identity minted while the encrypted store is on its in-memory
    // fallback. It must never be written through: the fallback replay
    // would overwrite the real device/install id once the keystore
    // recovers, silently rotating this device's identity.
    private val ephemeralIdentity = mutableMapOf<String, String>()

    @Synchronized
    fun read(context: Context): QishuiSession {
        val prefs = preferences(context)
        fun identity(key: String): String {
            prefs.getString(key, null)?.takeIf(String::isNotBlank)?.let {
                ephemeralIdentity.remove(key)
                return it
            }
            val random = SecureRandom()
            val fresh = buildString { repeat(16) { append(random.nextInt(10)) } }
            if (!SecureSessionPreferences.isDurable(prefs)) {
                return ephemeralIdentity.getOrPut(key) { fresh }
            }
            ephemeralIdentity.remove(key)
            prefs.edit().putString(key, fresh).apply()
            return fresh
        }
        return QishuiSession(
            sessionId = prefs.getString("sessionid", "").orEmpty(),
            cookie = prefs.getString("cookie", "").orEmpty(),
            userId = prefs.getString("user_id", "").orEmpty(),
            nickname = prefs.getString("nickname", "").orEmpty(),
            deviceId = identity("device_id"),
            installId = identity("install_id"),
        )
    }

    fun save(
        context: Context,
        sessionId: String,
        cookie: String,
        userId: String,
        nickname: String,
    ) {
        require(sessionId.isNotBlank() && sessionId.none { it.isWhitespace() || it == ';' })
        val safeCookie = cookie.takeIf { it.isNotBlank() && cookie.none { ch -> ch == '\n' || ch == '\r' } }.orEmpty()
        preferences(context).edit()
            .putString("sessionid", sessionId)
            .putString("cookie", safeCookie)
            .putString("user_id", userId)
            .putString("nickname", nickname)
            .apply()
    }

    fun clear(context: Context) {
        preferences(context).edit().remove("sessionid").remove("cookie").remove("user_id").remove("nickname").apply()
    }
}
