package com.lladlam.melox.ui.backup

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import com.lladlam.melox.BuildConfig
import com.lladlam.melox.core.music.provider.MeloXUnifiedFavorites
import com.lladlam.melox.core.sync.webdav.WebDavSyncInProgressException
import com.lladlam.melox.core.sync.webdav.WebDavSyncManager
import com.lladlam.melox.ui.settings.MeloXSettingsRuntime
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local backup/restore for user data that WebDAV does not cover (or when
 * WebDAV is off): settings, local playlists/library index, unified
 * favorites, followed artists, recent plays, playback stats, search
 * history, provider selection, lyric bindings/offsets, playback modes and
 * the WebDAV cloud-playlist mirror. NOT included: downloaded audio files,
 * login/session credentials, WebDAV server configuration, plugin/LX
 * scripts, or caches.
 *
 * Format is versioned JSON over an allowlist of preference stores. Session
 * credentials are never exported: session stores are not in the allowlist
 * and credential-looking keys are dropped defensively on both export and
 * import. The legal-consent version is likewise never exported or imported
 * (consent must be given on this install, not inherited from a file).
 *
 * Import safety:
 *  - the file is size-capped while reading (never an unbounded readBytes);
 *  - every store/entry is fully type-validated before anything is cleared;
 *  - the commit is staged and all-or-nothing: current values are snapshotted
 *    first and restored if any store fails to commit;
 *  - a pre-import backup of the current state is written first (pruned to
 *    the newest [MaxPreImportBackups]) and can be restored from settings;
 *  - a store missing from the backup keeps its current contents (it is NOT
 *    cleared) — the confirmation UI states this and lists missing stores;
 *  - the export carries the WebDAV account fingerprint (a hash, no
 *    credentials); importing a backup bound to a different account requires
 *    an explicit extra confirmation, so another account's data is never
 *    silently merged into the signed-in account;
 *  - summary counts are the entries actually imported (sensitive/consent
 *    keys skipped on import are reported separately, not counted).
 */
object MeloXLocalBackup {
    const val FormatId = "lyra-local-backup"
    const val FormatVersion = 1

    /** Hard cap on import size; checked while streaming, before parsing. */
    const val MaxImportBytes: Long = 64L * 1024 * 1024
    private const val MaxEntries = 100_000
    private const val MaxPreImportBackups = 5
    private const val LegalConsentKey = "legal_consent_version"

    private val Stores = listOf(
        "melox_app_settings",
        "melox_local_music",
        "melox_unified_favorites",
        "melox_followed_artists",
        "melox_recent_plays",
        "melox_playback_stats",
        "melox_search_history",
        "melox_music_providers",
        "melox_lyric_bindings",
        "melox_cloud_playlists",
        "melox_playback_modes",
        "melox_lyric_offsets",
        "melox_bilibili_lyric_offsets",
    )

    /**
     * Credential-looking keys never leave or enter via a backup. `pin` and
     * `auth` are boundary-matched so innocent keys (e.g. containing
     * "shipping"/"author") are not dropped, while `pin`, `user_pin`,
     * `auth`, `auth_token`, `api_key`, `apikey`, `api-key` all match.
     */
    private val SensitiveKeyPattern = Regex(
        "(?i)(token|password|passwd|cookie|secret|credential|session|authorization|" +
            "api[_-]?key|(^|[_\\-.])pin([_\\-.]|$)|(^|[_\\-.])auth([_\\-.]|$))",
    )

    private val importLock = Any()

    data class Summary(
        /** Allowlisted stores present in the backup (actually replaced). */
        val stores: Int,
        /** Entries actually imported (sensitive/consent keys excluded). */
        val entries: Int,
        /** Credential/consent keys present in the file but skipped. */
        val skippedSensitiveEntries: Int = 0,
        /** Allowlisted stores absent from the backup; current data is kept. */
        val missingStores: List<String> = emptyList(),
        /** Backup was bound to a different WebDAV account than this install. */
        val accountFingerprintMismatch: Boolean = false,
        /** Pre-import backup file name written by an import, if any. */
        val preImportBackupName: String? = null,
    )

    data class PreImportBackup(
        val name: String,
        val modifiedAtMs: Long,
        val sizeBytes: Long,
    )

    /** Import refused: backup belongs to a different WebDAV account. */
    class AccountMismatchException : IOException(
        "该备份属于另一个 WebDAV 账号，导入会把其数据合并进当前账号；请确认后再导入",
    )

    private fun isExcludedKey(key: String): Boolean =
        key == LegalConsentKey || SensitiveKeyPattern.containsMatchIn(key)

    /**
     * Credential-looking keys are dropped, but credentials also hide inside
     * string *values*: legacy Jellyfin artwork URLs embedded the session
     * token as `?api_key=…` (or `token=`/`access_token=` on `/Images/`
     * paths) and those URLs persist in favorites/recent/stats/local-track
     * JSON. A backup file must not carry them. Mirrors
     * MeloXTrackJson.sanitizeArtworkUrl's policy (api_key anywhere;
     * token/access_token only on Jellyfin image paths, so signed CDN
     * covers keep working after restore), applied to embedded URLs.
     */
    private val ApiKeyParam = Regex("(?i)([?&])api_key=[^&\"'\\s\\\\]*(&?)")
    private val JellyfinImageTokenParam =
        Regex("(?i)(/Images/[^\"'\\s\\\\]*?)([?&])(?:access_token|token)=[^&\"'\\s\\\\]*(&?)")

    private fun stripCredentialParams(value: String): String =
        value.replace(ApiKeyParam) { match ->
            // Drop the parameter entirely; when more parameters follow,
            // keep the leading separator ('?' stays '?', '&' stays '&').
            if (match.groupValues[2] == "&") match.groupValues[1] else ""
        }.replace(JellyfinImageTokenParam) { match ->
            match.groupValues[1] +
                if (match.groupValues[3] == "&") match.groupValues[2] else ""
        }

    fun exportJson(context: Context): String {
        val app = context.applicationContext
        val stores = JSONObject()
        Stores.forEach { name ->
            val prefs = app.getSharedPreferences(name, Context.MODE_PRIVATE)
            val entries = JSONObject()
            prefs.all.forEach { (key, value) ->
                if (isExcludedKey(key)) return@forEach
                val encoded = encodeValue(value) ?: return@forEach
                entries.put(key, encoded)
            }
            stores.put(name, entries)
        }
        val root = JSONObject()
            .put("format", FormatId)
            .put("version", FormatVersion)
            .put("exportedAt", System.currentTimeMillis())
            .put("appVersion", BuildConfig.VERSION_NAME)
            .put("stores", stores)
        // Hash only (server+path+username), never credentials: lets import
        // detect a backup that belongs to a different WebDAV account.
        accountFingerprint(app)?.let { root.put("webdavAccountFingerprint", it) }
        return root.toString(2)
    }

    fun exportTo(context: Context, uri: Uri): Summary {
        val json = exportJson(context)
        context.contentResolver.openOutputStream(uri, "wt")?.use { output ->
            output.write(json.toByteArray(Charsets.UTF_8))
        } ?: throw IOException("无法打开导出文件")
        return summarize(context.applicationContext, parseValidated(json))
    }

    /** Parses and fully validates a backup without applying it. */
    fun inspect(context: Context, uri: Uri): Summary {
        val app = context.applicationContext
        val text = app.contentResolver.openInputStream(uri)?.use { input ->
            readCapped(input)
        } ?: throw IOException("无法打开备份文件")
        return summarize(app, parseValidated(text))
    }

    /**
     * Applies a backup, replacing the allowlisted stores present in it
     * (missing stores keep their current contents). All-or-nothing: a
     * pre-import backup is written first, and any commit failure rolls
     * every store back to its pre-import values.
     *
     * [allowAccountMismatch] must be true only after the user explicitly
     * confirmed importing another account's backup.
     */
    fun importFrom(
        context: Context,
        uri: Uri,
        allowAccountMismatch: Boolean = false,
    ): Summary {
        val app = context.applicationContext
        val text = app.contentResolver.openInputStream(uri)?.use { input ->
            readCapped(input)
        } ?: throw IOException("无法打开备份文件")
        return importJson(app, text, allowAccountMismatch)
    }

    /** Pre-import backups available for restore, newest first. */
    fun preImportBackups(context: Context): List<PreImportBackup> {
        val dir = File(context.applicationContext.filesDir, "backups")
        return dir.listFiles { file ->
            file.isFile && file.name.startsWith("pre-import-") && file.name.endsWith(".json")
        }.orEmpty()
            .sortedByDescending { it.lastModified() }
            .map { PreImportBackup(it.name, it.lastModified(), it.length()) }
    }

    /** Restores one pre-import backup (itself preceded by a fresh one). */
    fun restorePreImportBackup(
        context: Context,
        name: String,
        allowAccountMismatch: Boolean = false,
    ): Summary {
        val app = context.applicationContext
        require(name.startsWith("pre-import-") && name.endsWith(".json") &&
            !name.contains('/') && !name.contains('\\')) { "备份文件名无效" }
        val file = File(File(app.filesDir, "backups"), name)
        if (!file.isFile) throw IOException("导入前备份不存在（可能已被清理）")
        if (file.length() > MaxImportBytes) throw IOException("备份文件过大，已拒绝导入")
        return importJson(app, file.readText(Charsets.UTF_8), allowAccountMismatch)
    }

    private fun importJson(
        app: Context,
        text: String,
        allowAccountMismatch: Boolean,
    ): Summary = synchronized(importLock) {
        // Full validation of every store/entry happens before any clear.
        val validated = parseValidated(text)
        val summary = summarize(app, validated)
        if (summary.accountFingerprintMismatch && !allowAccountMismatch) {
            throw AccountMismatchException()
        }
        quiesceSync(app)
        // Pre-import backup first; if it cannot be written, nothing changes.
        val backupDir = File(app.filesDir, "backups").apply { mkdirs() }
        val preImport = File(backupDir, "pre-import-${System.currentTimeMillis()}.json")
        preImport.writeText(exportJson(app), Charsets.UTF_8)
        prunePreImportBackups(backupDir)
        applyStaged(app, validated)
        refreshInMemoryStores(app)
        // Imported data is local data like any other: mark it dirty so the
        // next sync merges it instead of a stale snapshot overwriting it.
        runCatching { WebDavSyncManager.get(app).markLocalDataChanged() }
        summary.copy(preImportBackupName = preImport.name)
    }

    /**
     * Best-effort quiesce against a concurrent WebDAV sync overwriting the
     * import: if a sync is running right now, refuse and let the user
     * retry. (The sync mutex itself is core-owned and not exposed; a sync
     * that starts after this check merges two-way, and the post-import
     * dirty mark forces a re-merge of the imported state.)
     */
    private fun quiesceSync(app: Context) {
        val manager = runCatching { WebDavSyncManager.get(app) }.getOrNull() ?: return
        val storage = manager.storage()
        if (!storage.isConfigured() || manager.isAccountChangePending()) return
        val result = runBlocking { manager.performSync() }
        if (result.exceptionOrNull() is WebDavSyncInProgressException) {
            throw IOException("WebDAV 同步正在进行中，请稍后重试导入")
        }
        // Other sync failures (offline/auth) do not block a local import.
    }

    /**
     * Stage-then-commit: snapshot every store that will be replaced, apply
     * them one by one, and roll all of them back if any commit fails.
     * Current credential/consent keys inside a replaced store are preserved
     * across the clear (they are never imported, so they must not be lost).
     */
    private fun applyStaged(app: Context, validated: ValidatedBackup) {
        val snapshots = validated.stores.keys.associateWith { name ->
            HashMap(app.getSharedPreferences(name, Context.MODE_PRIVATE).all)
        }
        try {
            validated.stores.forEach { (name, entries) ->
                val prefs = app.getSharedPreferences(name, Context.MODE_PRIVATE)
                val editor = prefs.edit().clear()
                entries.forEach { (key, value) -> putValue(editor, key, value) }
                snapshots[name].orEmpty().forEach { (key, value) ->
                    if (isExcludedKey(key)) putValue(editor, key, value)
                }
                check(editor.commit()) { "写入 $name 失败" }
            }
        } catch (failure: Exception) {
            var rollbackFailed = false
            snapshots.forEach { (name, values) ->
                val editor = app.getSharedPreferences(name, Context.MODE_PRIVATE)
                    .edit().clear()
                values.forEach { (key, value) -> putValue(editor, key, value) }
                if (!editor.commit()) rollbackFailed = true
            }
            if (rollbackFailed) {
                throw IOException(
                    "导入失败且回滚未完全成功，请从「导入前备份」恢复：${failure.message}",
                    failure,
                )
            }
            throw IOException("导入失败，已恢复导入前数据：${failure.message}", failure)
        }
    }

    private fun refreshInMemoryStores(app: Context) {
        MeloXUnifiedFavorites.notifyExternalChange(app)
        runCatching { MeloXSettingsRuntime.initialize(app, force = true) }
        // Revision-observing screens (stats / recent / search / followed)
        // would otherwise keep showing pre-import data until restart.
        com.lladlam.melox.playback.MeloXPlaybackStatsStore.notifyExternalChange()
        com.lladlam.melox.playback.MeloXRecentPlayStore.notifyExternalChange()
        com.lladlam.melox.core.search.MeloXSearchHistoryStore.notifyExternalChange()
        com.lladlam.melox.core.music.provider.MeloXFollowedArtistsStore.notifyExternalChange()
        // Local library / lyric bindings / provider selection read
        // SharedPreferences fresh on every access.
    }

    private fun prunePreImportBackups(dir: File) {
        dir.listFiles { file ->
            file.isFile && file.name.startsWith("pre-import-") && file.name.endsWith(".json")
        }.orEmpty()
            .sortedByDescending { it.lastModified() }
            .drop(MaxPreImportBackups)
            .forEach { runCatching { it.delete() } }
    }

    private fun accountFingerprint(app: Context): String? = runCatching {
        val storage = WebDavSyncManager.get(app).storage()
        storage.boundAccountFingerprint() ?: storage.currentAccountFingerprint()
    }.getOrNull()?.takeIf(String::isNotBlank)

    private fun readCapped(input: InputStream): String {
        val buffer = ByteArray(64 * 1024)
        val bytes = java.io.ByteArrayOutputStream()
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > MaxImportBytes) {
                throw IOException("备份文件过大（上限 ${MaxImportBytes / 1024 / 1024}MB），已拒绝导入")
            }
            bytes.write(buffer, 0, read)
        }
        return bytes.toString(Charsets.UTF_8.name())
    }

    private class ValidatedBackup(
        /** Store name -> decoded entries (excluded keys already dropped). */
        val stores: Map<String, Map<String, Any>>,
        val skippedSensitiveEntries: Int,
        val accountFingerprint: String?,
    )

    /**
     * Validates the whole file and decodes every entry up front, so a
     * malformed value anywhere rejects the import before any store is
     * touched (previously a wrong-typed value was silently coerced by
     * opt* and could crash-loop the app on next read).
     */
    private fun parseValidated(text: String): ValidatedBackup {
        val root = try {
            JSONObject(text)
        } catch (failure: Exception) {
            throw IOException("备份文件不是有效的 JSON")
        }
        if (root.optString("format") != FormatId) {
            throw IOException("不是 Lyra 本地备份文件")
        }
        val version = root.optInt("version", -1)
        if (version < 1 || version > FormatVersion) {
            throw IOException("备份版本 $version 不受支持（当前支持 $FormatVersion）")
        }
        val storesJson = root.optJSONObject("stores")
            ?: throw IOException("备份缺少数据段")
        var totalEntries = 0
        var skipped = 0
        val stores = LinkedHashMap<String, Map<String, Any>>()
        Stores.forEach { name ->
            val entriesJson = storesJson.opt(name) ?: return@forEach
            if (entriesJson !is JSONObject) {
                throw IOException("备份数据组 $name 格式无效")
            }
            val entries = LinkedHashMap<String, Any>()
            entriesJson.keys().forEach { key ->
                if (key.isBlank()) throw IOException("备份数据组 $name 含空键名")
                if (isExcludedKey(key)) {
                    skipped++
                    return@forEach
                }
                val encoded = entriesJson.opt(key) as? JSONObject
                    ?: throw IOException("备份条目 $name/$key 格式无效")
                entries[key] = decodeValue(name, key, encoded)
                totalEntries++
                if (totalEntries > MaxEntries) {
                    throw IOException("备份条目过多，已拒绝导入")
                }
            }
            stores[name] = entries
        }
        // Unknown stores are ignored (forward compatibility) and are not
        // counted in the summary.
        return ValidatedBackup(
            stores = stores,
            skippedSensitiveEntries = skipped,
            accountFingerprint = root.optString("webdavAccountFingerprint")
                .takeIf(String::isNotBlank),
        )
    }

    private fun decodeValue(store: String, key: String, encoded: JSONObject): Any {
        fun invalid(): Nothing =
            throw IOException("备份条目 $store/$key 类型无效，已拒绝导入")
        if (!encoded.has("v")) invalid()
        val value = encoded.opt("v")
        return when (encoded.optString("t")) {
            "s" -> stripCredentialParams(value as? String ?: invalid())
            "b" -> value as? Boolean ?: invalid()
            "i" -> {
                val number = value as? Number ?: invalid()
                val long = number.toLong()
                if (number.toDouble() != long.toDouble() ||
                    long < Int.MIN_VALUE || long > Int.MAX_VALUE
                ) {
                    invalid()
                }
                long.toInt()
            }
            "l" -> {
                val number = value as? Number ?: invalid()
                if (number.toDouble() != number.toLong().toDouble() &&
                    number !is Long
                ) {
                    // JSON numbers beyond Double precision arrive as Long
                    // from org.json; a fractional value is never valid here.
                    if (number.toDouble() % 1.0 != 0.0) invalid()
                }
                number.toLong()
            }
            "f" -> {
                val number = value as? Number ?: invalid()
                val double = number.toDouble()
                if (double.isNaN() || double.isInfinite()) invalid()
                double.toFloat()
            }
            "ss" -> {
                val array = value as? JSONArray ?: invalid()
                buildSet {
                    for (index in 0 until array.length()) {
                        add(stripCredentialParams(array.opt(index) as? String ?: invalid()))
                    }
                }
            }
            else -> invalid()
        }
    }

    private fun encodeValue(value: Any?): JSONObject? = when (value) {
        is String -> JSONObject().put("t", "s").put("v", stripCredentialParams(value))
        is Boolean -> JSONObject().put("t", "b").put("v", value)
        is Int -> JSONObject().put("t", "i").put("v", value)
        is Long -> JSONObject().put("t", "l").put("v", value)
        is Float -> JSONObject().put("t", "f").put("v", value.toDouble())
        is Set<*> -> JSONObject().put("t", "ss").put(
            "v", JSONArray(value.filterIsInstance<String>().map(::stripCredentialParams)),
        )
        else -> null
    }

    private fun putValue(editor: SharedPreferences.Editor, key: String, value: Any?) {
        when (value) {
            is String -> editor.putString(key, value)
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
            is Long -> editor.putLong(key, value)
            is Float -> editor.putFloat(key, value)
            is Set<*> -> editor.putStringSet(
                key,
                value.filterIsInstance<String>().toSet(),
            )
        }
    }

    private fun summarize(app: Context, validated: ValidatedBackup): Summary {
        val currentFingerprint = accountFingerprint(app)
        val mismatch = validated.accountFingerprint != null &&
            currentFingerprint != null &&
            validated.accountFingerprint != currentFingerprint
        return Summary(
            stores = validated.stores.size,
            entries = validated.stores.values.sumOf { it.size },
            skippedSensitiveEntries = validated.skippedSensitiveEntries,
            missingStores = Stores.filter { it !in validated.stores },
            accountFingerprintMismatch = mismatch,
        )
    }
}
