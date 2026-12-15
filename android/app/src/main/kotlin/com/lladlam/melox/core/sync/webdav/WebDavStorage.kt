@file:Suppress("DEPRECATION")

package com.lladlam.melox.core.sync.webdav

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.lladlam.melox.core.account.SecureSessionPreferences
import java.security.MessageDigest

/**
 * Encrypted WebDAV credentials + sync bookkeeping.
 *
 * Account isolation: synced local data (favorites/history/artists/stats/cloud
 * mirror) is bound to an account fingerprint = SHA-256(server + basePath +
 * username). Saving a *different* account while data is bound to the old one
 * does not silently merge the old account's data into the new one: the new
 * fingerprint is parked as "pending", sync pauses, and the UI must ask the
 * user to choose merge / replace / start-fresh (see
 * [WebDavSyncManager.resolveAccountChange]). The bound fingerprint survives
 * logout ([clearAll]) so logging into a different account afterwards is
 * still detected.
 */
/** Why sync is paused pending the user's merge/replace/start-fresh choice. */
enum class WebDavAccountChangeState {
    NONE,
    /** First WebDAV bind while local synced data already exists. */
    FIRST_BIND_WITH_LOCAL_DATA,
    /** Configured account differs from the account owning local data. */
    ACCOUNT_SWITCH,
}

class WebDavStorage(private val context: Context) {
    // Same recovery path as every other session store: retry transient
    // keystore failures, never delete the shared master key, never wipe
    // other stores because this one hiccuped.
    private val encryptedPrefs: SharedPreferences =
        SecureSessionPreferences.openEncrypted(context.applicationContext, PREFS_NAME)

    companion object {
        private const val PREFS_NAME = "lyra_webdav_secure_prefs"
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_BASE_PATH = "base_path"
        private const val KEY_USERNAME = "username"
        private const val KEY_PASSWORD = "password"
        private const val KEY_LAST_SYNC_TIME = "last_sync_time"
        private const val KEY_AUTO_SYNC_ENABLED = "auto_sync_enabled"
        private const val KEY_ALLOW_INSECURE_TLS = "allow_insecure_tls"
        private const val KEY_LAST_REMOTE_FINGERPRINT = "last_remote_fingerprint"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_BOUND_ACCOUNT = "bound_account_fingerprint"
        private const val KEY_PENDING_ACCOUNT = "pending_account_fingerprint"
        private const val KEY_SYNC_DIRTY = "sync_dirty"
        private const val KEY_SYNC_DIRTY_GENERATION = "sync_dirty_generation"
        private const val KEY_LAST_SYNC_WARNING = "last_sync_warning"

        const val DEFAULT_AUTO_SYNC_ENABLED = true

        /**
         * Bound-account sentinel for "local data exists but was never bound
         * to any account" (first bind). Never a real fingerprint.
         */
        const val LOCAL_UNBOUND_ACCOUNT = "local-unbound"

        /** Stable identity of a WebDAV account (server + path + username). */
        fun accountFingerprint(serverUrl: String, basePath: String, username: String): String {
            val material = listOf(
                serverUrl.trim().trimEnd('/').lowercase(),
                basePath.trim().trim('/'),
                username.trim(),
            ).joinToString("\n")
            return MessageDigest.getInstance("SHA-256")
                .digest(material.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }
    }

    fun saveConfiguration(serverUrl: String, username: String, password: String, basePath: String) {
        val normalizedServer = normalizeServerUrl(serverUrl)
        val normalizedBase = normalizeBasePath(basePath)
        val newFingerprint = accountFingerprint(normalizedServer, normalizedBase, username)
        val oldFingerprint = currentAccountFingerprint()
        val bound = boundAccountFingerprint()
        encryptedPrefs.edit {
            putString(KEY_SERVER_URL, normalizedServer)
            putString(KEY_BASE_PATH, normalizedBase)
            putString(KEY_USERNAME, username)
            putString(KEY_PASSWORD, password)
            when {
                // First ever configuration. With no local synced data the
                // account simply binds; with existing local data it must go
                // through the same 3-choice pending flow as an account
                // switch — silently assuming the data belongs to this
                // account auto-merges it on the first auto/quick sync even
                // if the user picks "暂不同步".
                bound == null && oldFingerprint == null -> {
                    if (WebDavSyncPayload.hasLocalSyncedData(context)) {
                        putString(KEY_BOUND_ACCOUNT, LOCAL_UNBOUND_ACCOUNT)
                        putString(KEY_PENDING_ACCOUNT, newFingerprint)
                    } else {
                        putString(KEY_BOUND_ACCOUNT, newFingerprint)
                    }
                }
                // Legacy install without a bound fingerprint but with an old
                // configuration: the old account owns the local data.
                bound == null && oldFingerprint != null -> {
                    putString(KEY_BOUND_ACCOUNT, oldFingerprint)
                    if (newFingerprint != oldFingerprint) {
                        putString(KEY_PENDING_ACCOUNT, newFingerprint)
                    } else {
                        remove(KEY_PENDING_ACCOUNT)
                    }
                }
                // Switching back to the bound account cancels the pending change.
                newFingerprint == bound -> remove(KEY_PENDING_ACCOUNT)
                // Re-saving the same pending account keeps it pending.
                bound == LOCAL_UNBOUND_ACCOUNT &&
                    newFingerprint == pendingAccountFingerprint() ->
                    putString(KEY_PENDING_ACCOUNT, newFingerprint)
                // Different account while data is bound elsewhere: park it and
                // pause sync until the user chooses what happens to the data.
                else -> putString(KEY_PENDING_ACCOUNT, newFingerprint)
            }
        }
    }

    fun getServerUrl(): String? = encryptedPrefs.getString(KEY_SERVER_URL, null)

    fun getBasePath(): String = encryptedPrefs.getString(KEY_BASE_PATH, null).orEmpty()

    fun getUsername(): String? = encryptedPrefs.getString(KEY_USERNAME, null)

    fun getPassword(): String? = encryptedPrefs.getString(KEY_PASSWORD, null)

    fun getRemoteFileUrl(): String? {
        val serverUrl = getServerUrl()?.takeIf { it.isNotBlank() } ?: return null
        return WebDavApiClient.buildRemoteFileUrl(serverUrl, getBasePath())
    }

    /** Fingerprint of the currently configured account, or null if unconfigured. */
    fun currentAccountFingerprint(): String? {
        val server = getServerUrl()?.takeIf { it.isNotBlank() } ?: return null
        val username = getUsername()?.takeIf { it.isNotBlank() } ?: return null
        return accountFingerprint(server, getBasePath(), username)
    }

    /** Account the local synced data belongs to. */
    fun boundAccountFingerprint(): String? =
        encryptedPrefs.getString(KEY_BOUND_ACCOUNT, null)?.takeIf { it.isNotBlank() }

    /** Different account waiting for the user's merge/replace/clear choice. */
    fun pendingAccountFingerprint(): String? =
        encryptedPrefs.getString(KEY_PENDING_ACCOUNT, null)?.takeIf { it.isNotBlank() }

    /** True while an account change is unresolved: sync must not run. */
    fun isSyncPausedForAccountChange(): Boolean {
        val pending = pendingAccountFingerprint() ?: return false
        return pending != boundAccountFingerprint()
    }

    /** Pending-change kind for UI copy; [WebDavAccountChangeState.NONE] if resolved. */
    fun accountChangeState(): WebDavAccountChangeState {
        if (!isSyncPausedForAccountChange()) return WebDavAccountChangeState.NONE
        return if (boundAccountFingerprint() == LOCAL_UNBOUND_ACCOUNT) {
            WebDavAccountChangeState.FIRST_BIND_WITH_LOCAL_DATA
        } else {
            WebDavAccountChangeState.ACCOUNT_SWITCH
        }
    }

    /**
     * Re-park a pending account after a failed resolve attempt. Resolve
     * only consumes pending on success; this is the belt-and-braces restore
     * if anything cleared it mid-flight.
     */
    fun restorePendingAccount(fingerprint: String?) {
        val pending = fingerprint?.takeIf(String::isNotBlank) ?: return
        if (pending == boundAccountFingerprint()) return
        encryptedPrefs.edit { putString(KEY_PENDING_ACCOUNT, pending) }
    }

    /**
     * Legacy installs have data + configuration but no bound fingerprint.
     * Bind them to the configured account (their data already belongs to it).
     */
    fun bindLegacyAccountIfNeeded() {
        if (boundAccountFingerprint() != null) return
        if (pendingAccountFingerprint() != null) return
        val current = currentAccountFingerprint() ?: return
        encryptedPrefs.edit { putString(KEY_BOUND_ACCOUNT, current) }
    }

    /** User resolved the account change: the pending account now owns local data. */
    fun acceptPendingAccount() {
        val pending = pendingAccountFingerprint() ?: return
        encryptedPrefs.edit {
            putString(KEY_BOUND_ACCOUNT, pending)
            remove(KEY_PENDING_ACCOUNT)
            remove(KEY_LAST_SYNC_TIME)
            remove(KEY_LAST_REMOTE_FINGERPRINT)
        }
    }

    fun saveLastSyncTime(timestamp: Long) {
        encryptedPrefs.edit { putLong(KEY_LAST_SYNC_TIME, timestamp) }
    }

    fun getLastSyncTime(): Long {
        val value = encryptedPrefs.getLong(KEY_LAST_SYNC_TIME, 0L)
        // A future timestamp (clock was set ahead) must not suppress
        // auto-sync for days; treat it as "never synced".
        return if (value > System.currentTimeMillis() + 5 * 60_000L) 0L else value
    }

    fun setAutoSyncEnabled(enabled: Boolean) {
        encryptedPrefs.edit { putBoolean(KEY_AUTO_SYNC_ENABLED, enabled) }
    }

    fun isAutoSyncEnabled(): Boolean =
        encryptedPrefs.getBoolean(KEY_AUTO_SYNC_ENABLED, DEFAULT_AUTO_SYNC_ENABLED)

    /**
     * Explicit opt-in for self-signed WebDAV servers. Defaults to false for
     * every existing configuration too: previously trust-all was implicit,
     * so nobody has consented yet — the settings toggle is the consent.
     */
    fun isAllowInsecureTls(): Boolean =
        encryptedPrefs.getBoolean(KEY_ALLOW_INSECURE_TLS, false)

    fun setAllowInsecureTls(allow: Boolean) {
        encryptedPrefs.edit { putBoolean(KEY_ALLOW_INSECURE_TLS, allow) }
    }

    fun saveLastRemoteFingerprint(fingerprint: String) {
        encryptedPrefs.edit { putString(KEY_LAST_REMOTE_FINGERPRINT, fingerprint) }
    }

    fun getLastRemoteFingerprint(): String? =
        encryptedPrefs.getString(KEY_LAST_REMOTE_FINGERPRINT, null)

    fun isConfigured(): Boolean =
        !getServerUrl().isNullOrBlank() &&
            !getUsername().isNullOrBlank() &&
            !getPassword().isNullOrBlank()

    /**
     * 本机同步身份：首次取值时生成随机 UUID 并持久化，用于快照里标识数据来源
     * 设备（对齐 Lyra 的 deviceId）。deviceName 用机型（Build.MODEL）。
     */
    fun getDeviceId(): String {
        val existing = encryptedPrefs.getString(KEY_DEVICE_ID, null)
        if (!existing.isNullOrBlank()) return existing
        val generated = java.util.UUID.randomUUID().toString()
        encryptedPrefs.edit { putString(KEY_DEVICE_ID, generated) }
        return generated
    }

    fun getDeviceName(): String = android.os.Build.MODEL ?: "Android"

    // —— Dirty flag: local changes that still need uploading. Persisted so a
    // change made during a sync (or while the sync lock was busy, or before
    // process death) is retried instead of silently dropped. ——

    // Read-modify-write of the generation must be atomic across threads
    // (quick-sync, UI edits, playback stats all mark dirty concurrently);
    // a lost increment makes clearSyncDirtyIfUnchanged clear a flag whose
    // change was never uploaded. commit=true so process death cannot lose it.
    private val dirtyLock = Any()

    /** Marks local synced data changed; returns the new dirty generation. */
    fun markSyncDirty(): Long = synchronized(dirtyLock) {
        val generation = encryptedPrefs.getLong(KEY_SYNC_DIRTY_GENERATION, 0L) + 1
        encryptedPrefs.edit(commit = true) {
            putBoolean(KEY_SYNC_DIRTY, true)
            putLong(KEY_SYNC_DIRTY_GENERATION, generation)
        }
        generation
    }

    fun isSyncDirty(): Boolean = encryptedPrefs.getBoolean(KEY_SYNC_DIRTY, false)

    fun syncDirtyGeneration(): Long = synchronized(dirtyLock) {
        encryptedPrefs.getLong(KEY_SYNC_DIRTY_GENERATION, 0L)
    }

    /**
     * Clears the dirty flag only if no new change arrived since [generation]
     * was captured at sync start. Returns true when cleared.
     */
    fun clearSyncDirtyIfUnchanged(generation: Long): Boolean = synchronized(dirtyLock) {
        if (encryptedPrefs.getLong(KEY_SYNC_DIRTY_GENERATION, 0L) != generation) {
            return@synchronized false
        }
        encryptedPrefs.edit(commit = true) { putBoolean(KEY_SYNC_DIRTY, false) }
        true
    }

    // —— Last sync warning (non-fatal: .bak write failed, unconditional write
    // because the server gave no ETag, remote restored from backup, …).
    // Persisted so the UI can surface it instead of it dying in Logcat. ——

    fun saveLastSyncWarning(warning: String?) {
        encryptedPrefs.edit {
            if (warning.isNullOrBlank()) remove(KEY_LAST_SYNC_WARNING)
            else putString(KEY_LAST_SYNC_WARNING, warning)
        }
    }

    fun getLastSyncWarning(): String? =
        encryptedPrefs.getString(KEY_LAST_SYNC_WARNING, null)?.takeIf { it.isNotBlank() }

    /**
     * Logout: drop credentials but keep the bound account fingerprint and
     * device id, so logging into a *different* account afterwards is still
     * detected instead of silently inheriting this account's local data.
     */
    fun clearAll() {
        val bound = boundAccountFingerprint() ?: currentAccountFingerprint()
        val pending = pendingAccountFingerprint()
        val deviceId = encryptedPrefs.getString(KEY_DEVICE_ID, null)
        encryptedPrefs.edit {
            clear()
            if (bound != null) putString(KEY_BOUND_ACCOUNT, bound)
            if (pending != null && pending != bound) putString(KEY_PENDING_ACCOUNT, pending)
            if (!deviceId.isNullOrBlank()) putString(KEY_DEVICE_ID, deviceId)
        }
    }

    private fun normalizeServerUrl(value: String): String = value.trim().trimEnd('/')

    private fun normalizeBasePath(value: String): String = value.trim().trim('/')
}
