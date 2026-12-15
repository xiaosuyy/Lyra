@file:Suppress("DEPRECATION")

package com.lladlam.melox.core.sync.webdav

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Encrypted WebDAV credentials + sync bookkeeping.
 * Ported from Lyra's `WebDavStorage`; on devices whose keystore rejects the
 * encrypted file it is discarded and recreated instead of crashing.
 */
class WebDavStorage(private val context: Context) {
    private val encryptedPrefs: SharedPreferences = openEncryptedPrefsWithRecovery()

    companion object {
        private const val TAG = "LyraWebDavStorage"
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

        const val DEFAULT_AUTO_SYNC_ENABLED = true
    }

    private fun openEncryptedPrefsWithRecovery(): SharedPreferences = runCatching {
        createEncryptedPrefs()
    }.getOrElse { error ->
        Log.w(TAG, "WebDAV 加密存储损坏，清空后重建", error)
        runCatching { context.deleteSharedPreferences(PREFS_NAME) }
        createEncryptedPrefs()
    }

    private fun createEncryptedPrefs(): SharedPreferences {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            context,
            PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    fun saveConfiguration(serverUrl: String, username: String, password: String, basePath: String) {
        encryptedPrefs.edit {
            putString(KEY_SERVER_URL, normalizeServerUrl(serverUrl))
            putString(KEY_BASE_PATH, normalizeBasePath(basePath))
            putString(KEY_USERNAME, username)
            putString(KEY_PASSWORD, password)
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

    fun saveLastSyncTime(timestamp: Long) {
        encryptedPrefs.edit { putLong(KEY_LAST_SYNC_TIME, timestamp) }
    }

    fun getLastSyncTime(): Long = encryptedPrefs.getLong(KEY_LAST_SYNC_TIME, 0L)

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

    fun clearAll() {
        encryptedPrefs.edit { clear() }
    }

    private fun normalizeServerUrl(value: String): String = value.trim().trimEnd('/')

    private fun normalizeBasePath(value: String): String = value.trim().trim('/')
}