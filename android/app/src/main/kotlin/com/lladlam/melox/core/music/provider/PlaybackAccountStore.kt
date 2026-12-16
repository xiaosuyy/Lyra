package com.lladlam.melox.core.music.provider

import android.content.Context
import com.lladlam.melox.core.account.NeteaseSessionStore
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.provider.kugou.KugouSession
import com.lladlam.melox.core.provider.kugou.KugouSessionStore
import com.lladlam.melox.core.provider.kuwo.KuwoSession
import com.lladlam.melox.core.provider.kuwo.KuwoSessionStore
import com.lladlam.melox.core.provider.qqmusic.QQMusicSession
import com.lladlam.melox.core.provider.qqmusic.QQMusicSessionStore
import java.security.MessageDigest

/**
 * User-visible state for "the playback account stopped working".
 *
 * [fellBackToMain] is true when resolution was retried (and will keep being
 * served) with the main account because the playback slot failed auth. UI can
 * read [PlaybackAccountStore.notice] and offer re-login for the playback slot;
 * the notice clears itself when the slot credential changes (re-login) or via
 * [PlaybackAccountStore.clearNotice].
 */
data class PlaybackAccountNotice(
    val source: MusicSource,
    val message: String,
    val atEpochMs: Long,
    val fellBackToMain: Boolean,
)

/**
 * Optional second account used only while resolving playback URLs.
 *
 * Selection rule: the playback slot wins only while it is enabled, looks
 * logged in, AND has not failed auth. A non-blank-but-expired slot used to
 * shadow a valid main account forever ("主账号是 VIP 却播不了", no hint).
 * Now the resolver calls [markPlaybackSlotAuthFailure] on an auth/login
 * failure; that records a bypass keyed by the slot credential fingerprint, so
 * every subsequent session read returns the main account and the resolver can
 * retry the same track once. Re-logging into the slot changes the
 * fingerprint, which automatically lifts the bypass.
 *
 * Slot coverage: NetEase / QQ / Kugou / Kuwo playback slots are read by the
 * playback registry. The KugouLite （酷狗概念版） slot is exposed via
 * [kugouLiteSession]; the registry/auth-key wiring must call it instead of
 * `KugouSessionStore.readLite` for the slot to take effect. Kuwo's slot is
 * read here, but Kuwo playback itself currently ignores login state (128k
 * anonymous), so the slot only affects account-scoped calls until the Kuwo
 * client uses it.
 */
object PlaybackAccountStore {
    private const val PreferencesName = "melox_playback_account"
    private const val Enabled = "enabled"
    private const val NoticeSource = "notice_source"
    private const val NoticeMessage = "notice_message"
    private const val NoticeAt = "notice_at"
    private const val NoticeFellBack = "notice_fell_back"

    private fun prefs(context: Context) = context.applicationContext
        .getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)

    private fun bypassKey(source: MusicSource) = "bypass_${source.storageValue}"

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(Enabled, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(Enabled, enabled).apply()
        if (!enabled) clear(context)
    }

    fun neteaseCookie(context: Context): String = select(
        context, MusicSource.Netease,
        playback = NeteaseSessionStore.readPlaybackCookie(context),
        main = NeteaseSessionStore.readCookie(context),
        isValid = NeteaseSessionStore::containsMusicU,
        fingerprintOf = { it },
    )

    fun qqSession(context: Context): QQMusicSession = select(
        context, MusicSource.QQMusic,
        playback = QQMusicSessionStore.read(context, playback = true),
        main = QQMusicSessionStore.read(context),
        isValid = QQMusicSession::isLoggedIn,
        fingerprintOf = { "${it.uin}|${it.musicKey}" },
    )

    fun kugouSession(context: Context): KugouSession = select(
        context, MusicSource.Kugou,
        playback = KugouSessionStore.read(context, playback = true),
        main = KugouSessionStore.read(context),
        isValid = KugouSession::isLoggedIn,
        fingerprintOf = { "${it.userId}|${it.token}" },
    )

    /**
     * 酷狗概念版 playback slot. Previously dead: the lite provider and the
     * auth-key bridge read only the main lite session, so a lite playback
     * account could be saved but never used. Callers that construct the lite
     * playback provider / auth key must use this instead of
     * `KugouSessionStore.readLite(context)`.
     */
    fun kugouLiteSession(context: Context): KugouSession = select(
        context, MusicSource.KugouLite,
        playback = KugouSessionStore.readLite(context, playback = true),
        main = KugouSessionStore.readLite(context),
        isValid = KugouSession::isLoggedIn,
        fingerprintOf = { "${it.userId}|${it.token}|${it.auth}" },
    )

    fun kuwoSession(context: Context): KuwoSession = select(
        context, MusicSource.Kuwo,
        playback = KuwoSessionStore.read(context, playback = true),
        main = KuwoSessionStore.read(context),
        isValid = KuwoSession::isLoggedIn,
        fingerprintOf = { "${it.userId}|${it.token}" },
    )

    /** True when a playback slot is enabled, logged in and not bypassed. */
    fun hasUsablePlaybackSlot(context: Context, source: MusicSource): Boolean {
        if (!isEnabled(context)) return false
        val (valid, fingerprint) = slotState(context, source) ?: return false
        if (!valid) return false
        return prefs(context).getString(bypassKey(source), null) != fingerprint
    }

    /**
     * Record that resolving with the playback slot failed auth/login.
     *
     * Returns true when a usable playback slot was in effect and has now been
     * bypassed, meaning the caller should retry resolution once — session
     * reads now return the main account. Returns false when there was no
     * playback slot to fall back from (the failure is the main account's, or
     * the slot was already bypassed), so callers must not retry-loop.
     */
    fun markPlaybackSlotAuthFailure(context: Context, source: MusicSource): Boolean {
        if (!isEnabled(context)) return false
        val (valid, fingerprint) = slotState(context, source) ?: return false
        if (!valid) return false
        val preferences = prefs(context)
        if (preferences.getString(bypassKey(source), null) == fingerprint) return false
        preferences.edit()
            .putString(bypassKey(source), fingerprint)
            .putString(NoticeSource, source.storageValue)
            .putString(
                NoticeMessage,
                "${source.displayName}播放账号登录已失效，已改用主账号播放；请重新登录播放账号。",
            )
            .putLong(NoticeAt, System.currentTimeMillis())
            .putBoolean(NoticeFellBack, true)
            .apply()
        return true
    }

    /** Latest playback-account notice for UI, or null when there is none. */
    fun notice(context: Context): PlaybackAccountNotice? {
        val preferences = prefs(context)
        val source = MusicSource.entries
            .firstOrNull { it.storageValue == preferences.getString(NoticeSource, null) }
            ?: return null
        val message = preferences.getString(NoticeMessage, null)?.takeIf(String::isNotBlank)
            ?: return null
        return PlaybackAccountNotice(
            source = source,
            message = message,
            atEpochMs = preferences.getLong(NoticeAt, 0L),
            fellBackToMain = preferences.getBoolean(NoticeFellBack, false),
        )
    }

    fun clearNotice(context: Context) {
        prefs(context).edit()
            .remove(NoticeSource).remove(NoticeMessage)
            .remove(NoticeAt).remove(NoticeFellBack)
            .apply()
    }

    /** Lift the auth-failure bypass (e.g. after a successful slot re-login). */
    fun clearPlaybackSlotFailure(context: Context, source: MusicSource) {
        prefs(context).edit().remove(bypassKey(source)).apply()
        if (notice(context)?.source == source) clearNotice(context)
    }

    fun clear(context: Context) {
        NeteaseSessionStore.clearPlayback(context)
        QQMusicSessionStore.clear(context, clearWebCookies = false, playback = true)
        KugouSessionStore.clearLogin(context, playback = true)
        // The lite playback slot is a separate store; leaving it behind
        // resurrects that account when the slot is re-enabled.
        KugouSessionStore.clearLiteLogin(context, playback = true)
        KuwoSessionStore.clear(context, playback = true)
        val editor = prefs(context).edit()
        MusicSource.entries.forEach { editor.remove(bypassKey(it)) }
        editor.remove(NoticeSource).remove(NoticeMessage)
            .remove(NoticeAt).remove(NoticeFellBack)
            .apply()
    }

    private fun <T> select(
        context: Context,
        source: MusicSource,
        playback: T,
        main: T,
        isValid: (T) -> Boolean,
        fingerprintOf: (T) -> String,
    ): T {
        if (!isEnabled(context) || !isValid(playback)) return main
        val preferences = prefs(context)
        val bypass = preferences.getString(bypassKey(source), null) ?: return playback
        if (bypass == fingerprint(fingerprintOf(playback))) return main
        // Slot credential changed since the failure (re-login): lift bypass.
        preferences.edit().remove(bypassKey(source)).apply()
        if (notice(context)?.source == source) clearNotice(context)
        return playback
    }

    /** (looksLoggedIn, credentialFingerprint) for the playback slot, if any. */
    private fun slotState(context: Context, source: MusicSource): Pair<Boolean, String>? =
        when (source) {
            MusicSource.Netease -> NeteaseSessionStore.readPlaybackCookie(context)
                .let { NeteaseSessionStore.containsMusicU(it) to fingerprint(it) }
            MusicSource.QQMusic -> QQMusicSessionStore.read(context, playback = true)
                .let { it.isLoggedIn to fingerprint("${it.uin}|${it.musicKey}") }
            MusicSource.Kugou -> KugouSessionStore.read(context, playback = true)
                .let { it.isLoggedIn to fingerprint("${it.userId}|${it.token}") }
            MusicSource.KugouLite -> KugouSessionStore.readLite(context, playback = true)
                .let { it.isLoggedIn to fingerprint("${it.userId}|${it.token}|${it.auth}") }
            MusicSource.Kuwo -> KuwoSessionStore.read(context, playback = true)
                .let { it.isLoggedIn to fingerprint("${it.userId}|${it.token}") }
            else -> null
        }

    private fun fingerprint(raw: String): String =
        MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
            .take(32)
}

internal fun <T> selectPlaybackSession(enabled: Boolean, playback: T, main: T, isValid: (T) -> Boolean): T =
    playback.takeIf { enabled && isValid(it) } ?: main
