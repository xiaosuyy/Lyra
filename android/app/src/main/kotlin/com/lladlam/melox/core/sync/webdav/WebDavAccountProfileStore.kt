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
 * WebDAV 账号资料（昵称 + 头像）。按 WebDAV 用户名各存一份，头像落盘为本地
 * 文件；同步时资料以 [updatedAt] 较新者胜出（与 Lyra 的 profile 语义一致），
 * 头像以 base64 内嵌进快照（≤512KB）。
 */
object WebDavAccountProfileStore {
    private const val PreferencesName = "lyra_webdav_profile"
    private const val KeyDisplayNamePrefix = "display_name_"
    private const val KeyAvatarUriPrefix = "avatar_uri_"
    private const val KeyUpdatedAtPrefix = "updated_at_"
    private const val KeyActiveUsername = "active_username"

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
        prefs(context).edit { putString(KeyActiveUsername, username) }
        revisionState.intValue++
    }

    fun profile(context: Context, username: String): Profile = Profile(
        username = username,
        displayName = prefs(context).getString(KeyDisplayNamePrefix + username, null).orEmpty(),
        avatarUri = prefs(context).getString(KeyAvatarUriPrefix + username, null),
        updatedAt = prefs(context).getLong(KeyUpdatedAtPrefix + username, 0L),
    )

    fun setName(context: Context, username: String, name: String) {
        val trimmed = name.trim().take(MaxDisplayNameChars)
        prefs(context).edit {
            putString(KeyDisplayNamePrefix + username, trimmed)
            putLong(KeyUpdatedAtPrefix + username, System.currentTimeMillis())
        }
        revisionState.intValue++
    }

    fun setAvatarUri(context: Context, username: String, avatarPath: String) {
        prefs(context).edit {
            putString(KeyAvatarUriPrefix + username, avatarPath)
            putLong(KeyUpdatedAtPrefix + username, System.currentTimeMillis())
        }
        revisionState.intValue++
    }

    /** 本机资料更新（编辑名字 / 换头像）都会推进 updatedAt。 */
    fun touch(context: Context, username: String) {
        prefs(context).edit { putLong(KeyUpdatedAtPrefix + username, System.currentTimeMillis()) }
    }

    fun clearAll(context: Context) {
        prefs(context).edit { clear() }
        revisionState.intValue++
    }

    fun avatarFile(context: Context, username: String): File {
        val safe = username.map { c -> if (c.isLetterOrDigit() || c == '.' || c == '-' || c == '_') c else '_' }
            .joinToString("")
            .take(64)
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
    ) {
        if (updatedAt <= 0L) return
        val current = profile(context, username)
        if (current.updatedAt >= updatedAt) return
        prefs(context).edit {
            if (displayName.isNotBlank()) putString(KeyDisplayNamePrefix + username, displayName.take(MaxDisplayNameChars))
            putLong(KeyUpdatedAtPrefix + username, updatedAt)
        }
        val decoded = runCatching { Base64.decode(avatarBase64, Base64.DEFAULT) }.getOrNull()
        if (decoded != null && decoded.isNotEmpty()) {
            runCatching {
                val file = avatarFile(context, username)
                file.parentFile?.mkdirs()
                file.writeBytes(decoded)
                prefs(context).edit { putString(KeyAvatarUriPrefix + username, file.absolutePath) }
            }
        }
        revisionState.intValue++
    }

    /** 头像压成 ≤512KB 的 base64（256px JPEG，质量递减），供快照编码。 */
    fun encodeAvatarBase64(context: Context, username: String): String? {
        val path = profile(context, username).avatarUri ?: return null
        val file = File(path)
        if (!file.exists()) return null
        return runCatching {
            val source = BitmapFactory.decodeFile(file.absolutePath) ?: return null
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
