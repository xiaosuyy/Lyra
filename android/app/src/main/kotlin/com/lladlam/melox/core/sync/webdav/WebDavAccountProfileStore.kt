package com.lladlam.melox.core.sync.webdav

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.runtime.mutableIntStateOf
import androidx.core.content.edit
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * WebDAV 账号资料（昵称 + 头像）。按**账号指纹**（server+basePath+username，
 * 见 [WebDavStorage.accountFingerprint]）各存一份：同名不同服不再互相继承。
 * 旧版按用户名存的条目在首次以指纹访问时迁移（复制后删除旧键）。
 * 头像落盘为本地文件；同步时资料以 [updatedAt] 较新者胜出（与 Lyra 的
 * profile 语义一致），头像以 base64 内嵌进快照（≤512KB）。
 *
 * The username-based APIs remain for existing UI callers: they resolve the
 * fingerprint of the currently configured account when the username matches,
 * and fall back to a legacy username key only when no account is configured.
 */
object WebDavAccountProfileStore {
    private const val PreferencesName = "lyra_webdav_profile"
    private const val KeyDisplayNamePrefix = "display_name_"
    private const val KeyAvatarUriPrefix = "avatar_uri_"
    private const val KeyUpdatedAtPrefix = "updated_at_"
    private const val KeyActiveUsername = "active_username"
    private const val KeyActiveAccount = "active_account_fingerprint"

    /** 同步快照里允许的资料段上限（base64 字符数）。 */
    const val MaxAvatarBase64Chars = 512 * 1024
    const val MaxDisplayNameChars = 64

    private val revisionState = mutableIntStateOf(0)

    /** Observable for Compose screens that render the profile. */
    val revision: Int get() = revisionState.intValue

    data class Profile(
        val username: String,
        val displayName: String,
        val avatarUri: String?,
        val updatedAt: Long,
    )

    fun activeUsername(context: Context): String? =
        prefs(context).getString(KeyActiveUsername, null)

    fun rememberActiveUsername(context: Context, username: String) {
        prefs(context).edit {
            putString(KeyActiveUsername, username)
            accountFingerprintFor(context, username)?.let {
                putString(KeyActiveAccount, it)
            }
        }
        revisionState.intValue++
    }

    fun activeAccountFingerprint(context: Context): String? =
        prefs(context).getString(KeyActiveAccount, null)?.takeIf(String::isNotBlank)
            ?: WebDavStorage(context).currentAccountFingerprint()

    /** Fingerprint of the configured account if [username] is that account. */
    fun accountFingerprintFor(context: Context, username: String): String? {
        val storage = WebDavStorage(context)
        val configured = storage.getUsername()?.takeIf(String::isNotBlank) ?: return null
        if (configured != username) return null
        return storage.currentAccountFingerprint()
    }

    /**
     * Storage key for an account: its fingerprint when known, else a legacy
     * username-scoped key. Migrates a pre-fingerprint username entry into
     * the fingerprint slot on first access.
     */
    private fun accountKey(context: Context, username: String, fingerprint: String?): String {
        val fp = fingerprint?.takeIf(String::isNotBlank)
            ?: accountFingerprintFor(context, username)
            ?: return "user:$username"
        migrateLegacyUsernameEntry(context, username, fp)
        return "fp:$fp"
    }

    private fun migrateLegacyUsernameEntry(context: Context, username: String, fingerprint: String) {
        val store = prefs(context)
        val legacyName = store.getString(KeyDisplayNamePrefix + username, null)
        val legacyAvatar = store.getString(KeyAvatarUriPrefix + username, null)
        val legacyUpdated = store.getLong(KeyUpdatedAtPrefix + username, 0L)
        if (legacyName == null && legacyAvatar == null && legacyUpdated == 0L) return
        val key = "fp:$fingerprint"
        val hasFingerprintEntry = store.contains(KeyUpdatedAtPrefix + key) ||
            store.contains(KeyDisplayNamePrefix + key)
        store.edit {
            if (!hasFingerprintEntry) {
                if (legacyName != null) putString(KeyDisplayNamePrefix + key, legacyName)
                if (legacyAvatar != null) putString(KeyAvatarUriPrefix + key, legacyAvatar)
                if (legacyUpdated != 0L) putLong(KeyUpdatedAtPrefix + key, legacyUpdated)
            }
            remove(KeyDisplayNamePrefix + username)
            remove(KeyAvatarUriPrefix + username)
            remove(KeyUpdatedAtPrefix + username)
        }
        // Move the avatar file to the fingerprint name so same-username
        // accounts on different servers stop sharing one file.
        val legacyFile = legacyAvatarFile(context, username)
        val targetFile = avatarFileForKey(context, key)
        if (legacyFile.exists() && !targetFile.exists()) {
            runCatching {
                targetFile.parentFile?.mkdirs()
                if (!legacyFile.renameTo(targetFile)) {
                    legacyFile.copyTo(targetFile, overwrite = false)
                    legacyFile.delete()
                }
                if (!hasFingerprintEntry) {
                    store.edit { putString(KeyAvatarUriPrefix + key, targetFile.absolutePath) }
                }
            }
        }
    }

    /** Copy one account's profile to another (MERGE account change). */
    fun migrateProfile(context: Context, fromFingerprint: String?, toFingerprint: String?) {
        val from = fromFingerprint?.takeIf(String::isNotBlank) ?: return
        val to = toFingerprint?.takeIf(String::isNotBlank) ?: return
        if (from == to) return
        val store = prefs(context)
        val fromKey = "fp:$from"
        val toKey = "fp:$to"
        if (store.contains(KeyUpdatedAtPrefix + toKey) ||
            store.contains(KeyDisplayNamePrefix + toKey)
        ) {
            return
        }
        val name = store.getString(KeyDisplayNamePrefix + fromKey, null) ?: return
        val avatar = store.getString(KeyAvatarUriPrefix + fromKey, null)
        val updated = store.getLong(KeyUpdatedAtPrefix + fromKey, 0L)
        var newAvatarPath: String? = null
        if (avatar != null) {
            val source = File(avatar)
            val target = avatarFileForKey(context, toKey)
            if (source.exists()) {
                runCatching {
                    target.parentFile?.mkdirs()
                    source.copyTo(target, overwrite = true)
                    newAvatarPath = target.absolutePath
                }
            }
        }
        store.edit {
            putString(KeyDisplayNamePrefix + toKey, name)
            if (newAvatarPath != null) putString(KeyAvatarUriPrefix + toKey, newAvatarPath)
            putLong(KeyUpdatedAtPrefix + toKey, updated)
        }
        revisionState.intValue++
    }

    /**
     * Account change replace/start-fresh: drop the profile of every listed
     * account (old bound + new pending) plus the legacy username entry, so
     * the previous account's name/avatar is never inherited. The remote
     * profile (if any) is re-applied by the following sync.
     */
    fun clearForAccountChange(
        context: Context,
        fingerprints: Collection<String?>,
        username: String? = null,
    ) {
        val store = prefs(context)
        val keys = fingerprints.filterNotNull().filter(String::isNotBlank)
            .map { "fp:$it" }.toMutableList()
        if (!username.isNullOrBlank()) {
            keys += username
            keys += "user:$username"
            runCatching { legacyAvatarFile(context, username).delete() }
        }
        store.edit {
            keys.forEach { key ->
                remove(KeyDisplayNamePrefix + key)
                remove(KeyAvatarUriPrefix + key)
                remove(KeyUpdatedAtPrefix + key)
                runCatching { avatarFileForKey(context, key).delete() }
            }
        }
        revisionState.intValue++
    }

    /** True when any profile (name/avatar/updatedAt) exists locally. */
    fun hasAnyProfile(context: Context): Boolean =
        prefs(context).all.keys.any {
            it.startsWith(KeyDisplayNamePrefix) || it.startsWith(KeyUpdatedAtPrefix)
        }

    fun profile(context: Context, username: String): Profile =
        profileForAccount(context, username, accountFingerprintFor(context, username))

    fun profileForAccount(context: Context, username: String, fingerprint: String?): Profile {
        val key = accountKey(context, username, fingerprint)
        return Profile(
            username = username,
            displayName = prefs(context).getString(KeyDisplayNamePrefix + key, null).orEmpty(),
            avatarUri = prefs(context).getString(KeyAvatarUriPrefix + key, null),
            updatedAt = prefs(context).getLong(KeyUpdatedAtPrefix + key, 0L),
        )
    }

    fun setName(context: Context, username: String, name: String) {
        val trimmed = name.trim().take(MaxDisplayNameChars)
        val key = accountKey(context, username, null)
        prefs(context).edit {
            putString(KeyDisplayNamePrefix + key, trimmed)
            putLong(KeyUpdatedAtPrefix + key, System.currentTimeMillis())
        }
        revisionState.intValue++
        scheduleSync(context)
    }

    private fun scheduleSync(context: Context) {
        runCatching { WebDavSyncManager.get(context).markLocalDataChanged() }
    }

    fun setAvatarUri(context: Context, username: String, avatarPath: String) {
        val key = accountKey(context, username, null)
        prefs(context).edit {
            putString(KeyAvatarUriPrefix + key, avatarPath)
            putLong(KeyUpdatedAtPrefix + key, System.currentTimeMillis())
        }
        revisionState.intValue++
        scheduleSync(context)
    }

    /** 本机资料更新（编辑名字 / 换头像）都会推进 updatedAt。 */
    fun touch(context: Context, username: String) {
        val key = accountKey(context, username, null)
        prefs(context).edit { putLong(KeyUpdatedAtPrefix + key, System.currentTimeMillis()) }
    }

    fun clearAll(context: Context) {
        prefs(context).edit { clear() }
        revisionState.intValue++
    }

    fun avatarFile(context: Context, username: String): File =
        avatarFileForKey(context, accountKey(context, username, null))

    private fun legacyAvatarFile(context: Context, username: String): File {
        val safe = username.map { c -> if (c.isLetterOrDigit() || c == '.' || c == '-' || c == '_') c else '_' }
            .joinToString("")
            .take(64)
        return File(context.applicationContext.filesDir, "webdav_avatars/$safe.jpg")
    }

    private fun avatarFileForKey(context: Context, key: String): File {
        val safe = key.map { c -> if (c.isLetterOrDigit() || c == '.' || c == '-' || c == '_') c else '_' }
            .joinToString("")
            .take(80)
        return File(context.applicationContext.filesDir, "webdav_avatars/$safe.jpg")
    }

    /**
     * 同步落地：远端资料较新时把名字与头像写进本机。头像 base64 解码写文件；
     * 名字为空表示远端没设过，不覆盖本地已有的。
     */
    fun applySyncedProfile(
        context: Context,
        username: String,
        displayName: String,
        avatarBase64: String,
        updatedAt: Long,
        fingerprint: String? = null,
    ) {
        if (updatedAt <= 0L) return
        val key = accountKey(context, username, fingerprint)
        val current = profileForAccount(context, username, fingerprint)
        if (current.updatedAt >= updatedAt) return
        // Newer profile wins as a whole, including explicit clears: a blank
        // name/avatar at a newer updatedAt means the user cleared it on the
        // other device, not "never set". (Legacy snapshots only carry
        // profileUpdatedAt > 0 after a profile was actually saved.)
        val file = avatarFileForKey(context, key)
        var avatarPath: String? = null
        if (avatarBase64.isNotBlank()) {
            if (avatarBase64.length > MaxAvatarBase64Chars) return
            val decoded = runCatching { Base64.decode(avatarBase64, Base64.DEFAULT) }.getOrNull()
                ?: return
            if (decoded.isEmpty() || decoded.size > MaxAvatarBase64Chars) return
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(decoded, 0, decoded.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0 ||
                bounds.outWidth > 4096 || bounds.outHeight > 4096
            ) {
                return
            }
            // Atomic write: temp file + rename, so a kill mid-write never
            // leaves a truncated avatar. updatedAt advances only after the
            // avatar is safely on disk, so a failed write retries next sync.
            val written = runCatching {
                file.parentFile?.mkdirs()
                val temp = File(file.parentFile, file.name + ".tmp")
                temp.writeBytes(decoded)
                if (!temp.renameTo(file)) {
                    temp.copyTo(file, overwrite = true)
                    temp.delete()
                }
                file.absolutePath
            }.getOrNull() ?: return
            avatarPath = written
        } else {
            runCatching { file.delete() }
        }
        prefs(context).edit {
            putString(KeyDisplayNamePrefix + key, displayName.trim().take(MaxDisplayNameChars))
            if (avatarPath != null) {
                putString(KeyAvatarUriPrefix + key, avatarPath)
            } else {
                remove(KeyAvatarUriPrefix + key)
            }
            putLong(KeyUpdatedAtPrefix + key, updatedAt)
        }
        revisionState.intValue++
    }

    /** 头像压成 ≤512KB 的 base64（256px JPEG，质量递减），供快照编码。 */
    fun encodeAvatarBase64(context: Context, username: String): String? =
        encodeAvatarBase64ForAccount(context, username, null)

    fun encodeAvatarBase64ForAccount(
        context: Context,
        username: String,
        fingerprint: String?,
    ): String? {
        val path = profileForAccount(context, username, fingerprint).avatarUri ?: return null
        val file = File(path)
        if (!file.exists()) return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= 256 && bounds.outHeight / (sample * 2) >= 256) {
                sample *= 2
            }
            val source = BitmapFactory.decodeFile(
                file.absolutePath,
                BitmapFactory.Options().apply { inSampleSize = sample },
            ) ?: return null
            val scaled = if (source.width > 256 || source.height > 256) {
                val scale = 256f / maxOf(source.width, source.height)
                Bitmap.createScaledBitmap(
                    source,
                    (source.width * scale).toInt().coerceAtLeast(1),
                    (source.height * scale).toInt().coerceAtLeast(1),
                    true,
                )
            } else {
                source
            }
            var quality = 88
            var bytes: ByteArray
            while (true) {
                val output = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, quality, output)
                bytes = output.toByteArray()
                if (Base64.encodeToString(bytes, Base64.NO_WRAP).length <= MaxAvatarBase64Chars || quality <= 40) break
                quality -= 12
            }
            if (scaled !== source) scaled.recycle()
            Base64.encodeToString(bytes, Base64.NO_WRAP)
        }.getOrNull()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
}
