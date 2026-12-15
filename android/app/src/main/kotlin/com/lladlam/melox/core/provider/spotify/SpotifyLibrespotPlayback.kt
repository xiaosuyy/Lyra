package com.lladlam.melox.core.provider.spotify

import android.content.Context
import com.lladlam.melox.core.music.model.AudioQualityTier
import com.google.protobuf.ByteString
import com.spotify.Authentication
import com.spotify.connectstate.Connect
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import xyz.gianlu.librespot.audio.format.AudioQualityPicker
import xyz.gianlu.librespot.core.Session
import xyz.gianlu.librespot.metadata.TrackId

/** A decrypted Spotify audio file plus the format actually selected for it. */
data class SpotifyResolvedAudio(
    val file: File,
    /** Container extension of the selected file: ogg / mp3 / aac. */
    val format: String,
    /** Nominal bitrate of the selected file, when the format name carries one. */
    val bitrateKbps: Int?,
    val fromCache: Boolean,
    /** Sidecar creation + TTL; outer caches must not extend past this. */
    val expiresAtEpochMs: Long,
)

/**
 * Wraps librespot-java for MeloX: Spotify playback over the Access Point.
 *
 * librespot-java is deprecated upstream but still fully functional for the
 * playback path MeloX needs. The session is created lazily on first connect
 * and reused for the lifetime of the process. Credentials are persisted so
 * a reconnect after process death does not require re-OAuth.
 *
 * Decrypted-audio cache policy (playback only, never exported):
 * - account-scoped: the cache key contains a hash of the account id, files
 *   from other accounts are deleted on connect and never served;
 * - quality-scoped: Standard and High requests cache separately and the file
 *   is picked by requested quality instead of `files.firstOrNull()`;
 * - bounded: entries expire after [CACHE_TTL_MS] and the whole cache is
 *   LRU-evicted down to [CACHE_MAX_BYTES];
 * - self-healing: a sidecar metadata file records the expected byte count,
 *   format and creation time. A cache hit must match the sidecar exactly
 *   (and, for Ogg, still end with an EOS page); anything truncated, expired
 *   or unscoped is deleted and re-fetched instead of being played broken.
 */
class SpotifyLibrespotPlayback(
    private val context: Context,
    private val clientId: String,
) {
    private val credentialsDir: File = File(context.filesDir, "librespot").apply { mkdirs() }
    private val credentialsFile = File(credentialsDir, "credentials.json")
    private val playbackCacheDir = File(credentialsDir, "tracks").apply { mkdirs() }

    /** Which account the stored librespot credentials belong to. */
    private val accountMarkerFile = File(credentialsDir, "account.id")

    /** Stable per-install device id; deliberately not account-scoped. */
    private val deviceIdFile = File(credentialsDir, "device.id")

    @Volatile private var session: Session? = null
    @Volatile private var sessionAccountId: String? = null

    /** Last credentials handed to [connect], kept in memory for reconnects. */
    @Volatile private var lastAccessToken: String = ""

    private val connectionLock = Any()
    private val cacheLock = Any()

    /**
     * Striped per-track locks. The previous ConcurrentHashMap of locks was
     * removed in a finally block: a waiter holding the old lock object and
     * a newcomer creating a fresh one could then resolve/publish the same
     * cache entry concurrently. Stripes are never removed, so that race
     * cannot recur, and memory stays bounded.
     */
    private val trackLockStripes = Array(64) { Any() }

    private fun trackLockFor(baseName: String): Any =
        trackLockStripes[(baseName.hashCode() and Int.MAX_VALUE) % trackLockStripes.size]

    /**
     * Files handed to the player most recently (playing / paused / seekable
     * queue entries). Pruning must never delete these from under the
     * player, even when expired or over the size cap. Bounded to the most
     * recent [IN_USE_KEEP] resolutions; older entries become prunable.
     * HOOK(playback slice): an explicit release on queue clear would let
     * this shrink sooner, but is not required for correctness.
     */
    private val inUseFiles = ArrayDeque<String>()

    private fun markInUse(file: File) {
        synchronized(cacheLock) {
            val path = file.absolutePath
            inUseFiles.remove(path)
            inUseFiles.addLast(path)
            while (inUseFiles.size > IN_USE_KEEP) inUseFiles.removeFirst()
        }
    }

    private fun isInUse(file: File): Boolean =
        synchronized(cacheLock) { file.absolutePath in inUseFiles }

    val isConnected: Boolean get() = session != null

    /**
     * Connect to Spotify's Access Point. Uses stored credentials first, falling
     * back to the OAuth access token for first login. Returns the session.
     *
     * Note this cannot prove an existing session is still alive (the Access
     * Point connection can die silently); [resolveToFile] detects that on the
     * first failed load, reconnects once and retries.
     */
    suspend fun connect(accessToken: String, accountId: String = ""): Session = withContext(Dispatchers.IO) {
        synchronized(connectionLock) {
            val existing = session
            if (existing != null) {
                val current = sessionAccountId.orEmpty()
                if (accountId.isNotBlank() && current == accountId) {
                    if (accessToken.isNotBlank()) lastAccessToken = accessToken
                    return@withContext existing
                }
                // The account changed (or was logged out): the old session must not
                // be reused, otherwise the previous account keeps playing.
                invalidateLocked()
            }
            createSessionLocked(accessToken, accountId)
        }
    }

    /** Caller must hold [connectionLock]. */
    private fun createSessionLocked(accessToken: String, accountId: String): Session {
        // Stored credentials belong to an account and may only be reused for it.
        val storedAccount = runCatching { accountMarkerFile.readText() }.getOrNull().orEmpty()
        val useStored = credentialsFile.exists() && storedAccount.isNotBlank() && storedAccount == accountId
        if (!useStored) {
            runCatching { credentialsFile.delete() }
        }
        val config = Session.Configuration.Builder()
            .setCacheEnabled(true)
            .setCacheDir(credentialsDir)
            .setStoreCredentials(true)
            .setStoredCredentialsFile(credentialsFile)
            .build()
        val builder = Session.Builder(config)
            .setDeviceType(Connect.DeviceType.SMARTPHONE)
            .setDeviceName("Lyra")
            .setDeviceId(deviceId())
        if (useStored) {
            builder.stored(credentialsFile)
        } else if (accessToken.isNotBlank()) {
            builder.credentials(
                Authentication.LoginCredentials.newBuilder()
                    .setTyp(Authentication.AuthenticationType.AUTHENTICATION_SPOTIFY_TOKEN)
                    .setAuthData(ByteString.copyFromUtf8(accessToken))
                    .build(),
            )
        } else {
            throw IOException("Spotify session 未登录")
        }
        val created = builder.create()
        session = created
        sessionAccountId = accountId
        if (accessToken.isNotBlank()) lastAccessToken = accessToken
        if (accountId.isNotBlank()) runCatching { accountMarkerFile.writeText(accountId) }
        // Rights hygiene: decrypted audio of any other account is deleted,
        // expired entries are dropped, and the size cap is enforced.
        pruneCacheLocked(keepAccountHash = accountHash(accountId), protect = null)
        return created
    }

    /** Disconnect and clear the in-memory session. */
    fun disconnect() {
        synchronized(connectionLock) {
            val existing = session ?: return
            session = null
            sessionAccountId = null
            lastAccessToken = ""
            runCatching { existing.close() }
        }
    }

    /**
     * Fully invalidate the playback identity: close the session and delete the
     * stored credentials plus the account scoped audio cache. Used on logout
     * and when the Spotify account changes.
     */
    fun invalidate() {
        synchronized(connectionLock) { invalidateLocked() }
    }

    /** Caller must hold [connectionLock]. */
    private fun invalidateLocked() {
        val existing = session
        session = null
        sessionAccountId = null
        lastAccessToken = ""
        runCatching { existing?.close() }
        runCatching { credentialsFile.delete() }
        runCatching { accountMarkerFile.delete() }
        synchronized(cacheLock) {
            inUseFiles.clear()
            runCatching { playbackCacheDir.listFiles()?.forEach { it.delete() } }
        }
    }

    /**
     * Resolves a Spotify track to a decrypted audio file at (as close as the
     * catalogue allows) the requested [quality]. A validated cache entry for
     * the current account is reused; a dead Access Point session is detected
     * on load failure, reconnected once, and the load retried once.
     */
    suspend fun resolveToFile(
        trackId: String,
        quality: AudioQualityTier,
        expectedDurationMs: Long? = null,
    ): Result<SpotifyResolvedAudio> = withContext(Dispatchers.IO) {
        try {
            Result.success(resolveInternal(trackId, quality, expectedDurationMs))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (!isReconnectable(failure)) {
                Result.failure(failure)
            } else {
                // The session may be a corpse: connect() returned it happily
                // but the Access Point socket is gone. Reconnect and retry once.
                try {
                    reconnect()
                    Result.success(resolveInternal(trackId, quality, expectedDurationMs))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (retryFailure: Exception) {
                    Result.failure(retryFailure)
                }
            }
        }
    }

    private fun resolveInternal(
        trackId: String,
        quality: AudioQualityTier,
        expectedDurationMs: Long?,
    ): SpotifyResolvedAudio {
        val accountId = sessionAccountId.orEmpty()
        if (accountId.isBlank()) {
            // Without a confirmed account the cache cannot be scoped, and an
            // unscoped decrypted file must never be written or served.
            throw IOException("Spotify 账号未确认，无法解析播放")
        }
        val targetKbps = targetBitrateKbps(quality)
        val baseName = "${accountHash(accountId)}_${safeTrackKey(trackId)}_$targetKbps"
        val destination = File(playbackCacheDir, "$baseName.audio")
        val sidecar = File(playbackCacheDir, "$baseName.meta")
        readValidCache(destination, sidecar, accountId)?.let {
            markInUse(it.file)
            return it
        }

        synchronized(trackLockFor(baseName)) {
                // Another resolver may have completed this exact entry meanwhile.
                readValidCache(destination, sidecar, accountId)?.let {
                    markInUse(it.file)
                    return it
                }
                val activeSession = session ?: synchronized(connectionLock) {
                    session ?: createSessionLocked(lastAccessToken, accountId)
                }
                val playableId = TrackId.fromUri("spotify:track:$trackId")
                val chosenFormat = AtomicReference<String?>(null)
                val loaded = activeSession.contentFeeder().load(
                    playableId,
                    AudioQualityPicker { files ->
                        val picked = pickFile(files.map { it.format.name }, targetKbps)
                            ?.let { index -> files[index] }
                        chosenFormat.set(picked?.format?.name)
                        picked
                    },
                    false,
                    null,
                )
                val formatName = chosenFormat.get()
                    ?: throw IOException("Spotify 该曲目没有可用的音频文件")
                val format = containerOf(formatName)
                val bitrateKbps = bitrateOf(formatName)
                val temporary = File.createTempFile("$baseName.", ".part", playbackCacheDir)
                try {
                    temporary.outputStream().use { output ->
                        loaded.`in`.stream().use { input -> input.copyTo(output) }
                    }
                    validateDownloaded(temporary, format, bitrateKbps, expectedDurationMs)
                    synchronized(cacheLock) {
                        if (destination.exists()) destination.delete()
                        if (!temporary.renameTo(destination)) {
                            throw IOException("cannot publish Spotify audio cache")
                        }
                        writeSidecar(
                            sidecar = sidecar,
                            accountId = accountId,
                            trackId = trackId,
                            format = format,
                            bitrateKbps = bitrateKbps,
                            bytes = destination.length(),
                            durationMs = expectedDurationMs,
                        )
                        pruneCacheLocked(keepAccountHash = accountHash(accountId), protect = destination)
                    }
                } finally {
                    temporary.delete()
                }
                markInUse(destination)
                return SpotifyResolvedAudio(destination, format, bitrateKbps, fromCache = false,
                        expiresAtEpochMs = System.currentTimeMillis() + CACHE_TTL_MS)
        }
    }

    /** Drops the current session object and creates a fresh one for the same account. */
    private fun reconnect() {
        synchronized(connectionLock) {
            val accountId = sessionAccountId.orEmpty()
            val token = lastAccessToken
            val existing = session
            session = null
            runCatching { existing?.close() }
            if (accountId.isBlank()) throw IOException("Spotify session 未连接")
            createSessionLocked(token, accountId)
        }
    }

    private fun isReconnectable(failure: Exception): Boolean {
        val message = failure.message.orEmpty().lowercase()
        // Permanent catalogue/account answers will not change on a new socket.
        val permanent = listOf(
            "premium", "not available", "unavailable", "region", "copyright",
            "未登录", "账号未确认", "没有可用的音频文件",
        )
        return permanent.none { it in message }
    }

    // ---- cache validation / maintenance -------------------------------------

    private data class CacheMeta(
        val accountHash: String,
        val format: String,
        val bitrateKbps: Int?,
        val bytes: Long,
        val createdAtEpochMs: Long,
        val durationMs: Long?,
    )

    /**
     * Returns the cache entry only if the sidecar proves it belongs to
     * [accountId], is inside its TTL, has exactly the recorded size, is not
     * grossly shorter than its duration/bitrate imply, and (Ogg) still ends
     * with an EOS page. Anything else is deleted so the caller re-fetches.
     */
    private fun readValidCache(destination: File, sidecar: File, accountId: String): SpotifyResolvedAudio? {
        if (!destination.isFile) {
            // Deleted/evicted audio must not leave an orphan sidecar that
            // later resurrects as a phantom cache hit.
            if (sidecar.isFile) synchronized(cacheLock) { sidecar.delete() }
            return null
        }
        val meta = readSidecar(sidecar)
        val now = System.currentTimeMillis()
        val valid = meta != null &&
            meta.accountHash == accountHash(accountId) &&
            now - meta.createdAtEpochMs in 0..CACHE_TTL_MS &&
            destination.length() == meta.bytes &&
            meta.bytes > 0L &&
            !isGrosslyTruncated(meta.bytes, meta.bitrateKbps, meta.durationMs) &&
            (meta.format != "ogg" || hasOggEosPage(destination))
        if (!valid) {
            synchronized(cacheLock) {
                if (!isInUse(destination)) {
                    destination.delete()
                    sidecar.delete()
                }
            }
            return null
        }
        // LRU touch: expiry is judged from the sidecar, mtime only orders eviction.
        runCatching { destination.setLastModified(now) }
        return SpotifyResolvedAudio(destination, meta.format, meta.bitrateKbps, fromCache = true,
            expiresAtEpochMs = meta.createdAtEpochMs + CACHE_TTL_MS)
    }

    private fun validateDownloaded(
        file: File,
        format: String,
        bitrateKbps: Int?,
        expectedDurationMs: Long?,
    ) {
        val bytes = file.length()
        if (bytes <= 0L) throw IOException("Spotify 音频下载为空，已丢弃")
        if (isGrosslyTruncated(bytes, bitrateKbps, expectedDurationMs)) {
            throw IOException("Spotify 音频下载不完整（疑似截断），已丢弃并可重试")
        }
        if (format == "ogg" && !hasOggEosPage(file)) {
            throw IOException("Spotify 音频下载不完整（缺少 Ogg 结束页），已丢弃并可重试")
        }
    }

    /**
     * Vorbis is VBR, so only a gross shortfall counts as truncation: a whole
     * file should be at least ~55% of nominal-bitrate × duration.
     */
    private fun isGrosslyTruncated(bytes: Long, bitrateKbps: Int?, durationMs: Long?): Boolean {
        if (bitrateKbps == null || bitrateKbps <= 0 || durationMs == null || durationMs <= 0L) return false
        val expectedBytes = bitrateKbps * 1_000L / 8L * durationMs / 1_000L
        return expectedBytes > 0L && bytes < expectedBytes * 55L / 100L
    }

    /** True when the last Ogg page in the tail carries the EOS flag (0x04). */
    private fun hasOggEosPage(file: File): Boolean = runCatching {
        val length = file.length()
        if (length < 27L) return@runCatching false
        val tailSize = minOf(length, 65_536L).toInt()
        val tail = ByteArray(tailSize)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(length - tailSize)
            raf.readFully(tail)
        }
        var index = tailSize - 27
        while (index >= 0) {
            if (tail[index] == 'O'.code.toByte() && tail[index + 1] == 'g'.code.toByte() &&
                tail[index + 2] == 'g'.code.toByte() && tail[index + 3] == 'S'.code.toByte()
            ) {
                return@runCatching tail[index + 5].toInt() and 0x04 != 0
            }
            index--
        }
        false
    }.getOrDefault(false)

    private fun writeSidecar(
        sidecar: File,
        accountId: String,
        trackId: String,
        format: String,
        bitrateKbps: Int?,
        bytes: Long,
        durationMs: Long?,
    ) {
        val text = buildString {
            appendLine("v=1")
            appendLine("account=${accountHash(accountId)}")
            appendLine("track=$trackId")
            appendLine("format=$format")
            appendLine("bitrate=${bitrateKbps ?: ""}")
            appendLine("bytes=$bytes")
            appendLine("createdAt=${System.currentTimeMillis()}")
            appendLine("durationMs=${durationMs ?: ""}")
        }
        runCatching { sidecar.writeText(text) }
    }

    private fun readSidecar(sidecar: File): CacheMeta? = runCatching {
        if (!sidecar.isFile) return@runCatching null
        val values = sidecar.readLines().mapNotNull { line ->
            val split = line.indexOf('=')
            if (split <= 0) null else line.substring(0, split) to line.substring(split + 1)
        }.toMap()
        CacheMeta(
            accountHash = values["account"].orEmpty(),
            format = values["format"].orEmpty().ifBlank { "ogg" },
            bitrateKbps = values["bitrate"]?.toIntOrNull(),
            bytes = values["bytes"]?.toLongOrNull() ?: return@runCatching null,
            createdAtEpochMs = values["createdAt"]?.toLongOrNull() ?: return@runCatching null,
            durationMs = values["durationMs"]?.toLongOrNull(),
        )
    }.getOrNull()

    /**
     * Deletes expired entries, entries of other accounts, legacy unscoped
     * files, orphan sidecars, then LRU-evicts (oldest mtime first) until the
     * cache fits [CACHE_MAX_BYTES]. [protect] is never evicted.
     * Caller must hold [cacheLock] or [connectionLock] (which excludes publish).
     */
    private fun pruneCacheLocked(keepAccountHash: String, protect: File?) {
        synchronized(cacheLock) {
            val now = System.currentTimeMillis()
            val files = playbackCacheDir.listFiles()?.toList().orEmpty()
            val audioFiles = files.filter { it.name.endsWith(".audio") }
            for (audio in audioFiles) {
                // Never delete a file the player may be playing/paused on/
                // seeking in, even if expired or from a previous account
                // scope; it becomes prunable once it leaves the in-use set.
                if (audio == protect || isInUse(audio)) continue
                val sidecar = File(playbackCacheDir, audio.name.removeSuffix(".audio") + ".meta")
                val meta = readSidecar(sidecar)
                val keep = meta != null &&
                    meta.accountHash == keepAccountHash &&
                    now - meta.createdAtEpochMs in 0..CACHE_TTL_MS
                if (!keep) {
                    // A just-published file whose sidecar write is still in
                    // flight on another thread is not legacy garbage yet.
                    val justPublished = meta == null && now - audio.lastModified() < 60_000L &&
                        audio.name.startsWith("${keepAccountHash}_")
                    if (!justPublished) {
                        audio.delete()
                        sidecar.delete()
                    }
                }
            }
            // Orphan sidecars and stale partial downloads.
            playbackCacheDir.listFiles()?.forEach { file ->
                when {
                    file.name.endsWith(".meta") &&
                        !File(playbackCacheDir, file.name.removeSuffix(".meta") + ".audio").exists() ->
                        file.delete()
                    file.name.endsWith(".part") && now - file.lastModified() > 3_600_000L ->
                        file.delete()
                }
            }
            var total = playbackCacheDir.listFiles()
                ?.filter { it.name.endsWith(".audio") }
                ?.sumOf { it.length() } ?: 0L
            if (total <= CACHE_MAX_BYTES) return
            val byAge = playbackCacheDir.listFiles()
                ?.filter { it.name.endsWith(".audio") && it != protect && !isInUse(it) }
                ?.sortedBy { it.lastModified() }
                .orEmpty()
            for (audio in byAge) {
                if (total <= CACHE_MAX_BYTES) break
                total -= audio.length()
                audio.delete()
                File(playbackCacheDir, audio.name.removeSuffix(".audio") + ".meta").delete()
            }
        }
    }

    // ---- file selection ------------------------------------------------------

    private fun targetBitrateKbps(quality: AudioQualityTier): Int = when (quality) {
        AudioQualityTier.Standard -> 128
        // Spotify's catalogue tops out at 320 kbps Ogg Vorbis; Lossless and
        // above honestly resolve to that ceiling instead of pretending.
        else -> 320
    }

    /**
     * Index of the file closest to [targetKbps], preferring Ogg Vorbis over
     * MP3 over AAC at equal bitrate. Encrypted variants (`*_ENC`) are never
     * playable through this path and are excluded.
     */
    private fun pickFile(formatNames: List<String>, targetKbps: Int): Int? =
        formatNames.indices
            .filter { "ENC" !in formatNames[it].uppercase() }
            .minWithOrNull(
                compareBy(
                    { index: Int -> kotlin.math.abs((bitrateOf(formatNames[index]) ?: 0) - targetKbps) },
                    { index: Int -> containerRank(formatNames[index]) },
                    { index: Int -> -(bitrateOf(formatNames[index]) ?: 0) },
                ),
            )

    private fun containerOf(formatName: String): String {
        val name = formatName.uppercase()
        return when {
            name.startsWith("OGG") -> "ogg"
            name.startsWith("MP3") -> "mp3"
            name.startsWith("AAC") -> "aac"
            else -> "ogg"
        }
    }

    private fun containerRank(formatName: String): Int = when (containerOf(formatName)) {
        "ogg" -> 0
        "mp3" -> 1
        else -> 2
    }

    /** Nominal kbps carried by names like OGG_VORBIS_320 / MP3_256 / AAC_48. */
    private fun bitrateOf(formatName: String): Int? =
        Regex("""(\d{2,3})(?:_ENC)?$""").find(formatName.uppercase())
            ?.groupValues?.getOrNull(1)?.toIntOrNull()

    private fun safeTrackKey(trackId: String): String =
        trackId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
            .ifBlank { sha256Hex(trackId).take(16) }

    private fun accountHash(accountId: String): String = sha256Hex(accountId).take(16)

    private fun sha256Hex(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /**
     * One stable device id per install, persisted on first use. The previous
     * derivation hashed only the client id, so every install presented the
     * same device to Spotify and sessions kicked each other off.
     */
    private fun deviceId(): String {
        val stored = runCatching { deviceIdFile.readText().trim() }.getOrNull().orEmpty()
        if (stored.length >= 16 && stored.all { it.isDigit() || it in 'a'..'f' }) return stored
        val generated = UUID.randomUUID().toString().replace("-", "")
        runCatching { deviceIdFile.writeText(generated) }
        return generated
    }

    companion object {
        /** Decrypted cache entries live at most this long. */
        const val CACHE_TTL_MS: Long = 7L * 24L * 60L * 60L * 1_000L

        /** Hard cap for the decrypted cache; LRU eviction enforces it. */
        const val CACHE_MAX_BYTES: Long = 512L * 1024L * 1024L

        /** Most-recent resolved files protected from pruning (in use). */
        const val IN_USE_KEEP: Int = 16

        @Volatile
        private var sharedInstance: SpotifyLibrespotPlayback? = null

        /**
         * The single process-wide librespot instance. Provider registries are
         * rebuilt (catalogue vs playback), and each rebuild used to spawn a
         * competing session/device; they now all share this one.
         */
        fun shared(context: Context, clientId: String): SpotifyLibrespotPlayback {
            val existing = sharedInstance
            if (existing != null && existing.clientId == clientId) return existing
            return synchronized(this) {
                val current = sharedInstance
                if (current != null && current.clientId == clientId) {
                    current
                } else {
                    current?.invalidate()
                    SpotifyLibrespotPlayback(context.applicationContext, clientId)
                        .also { sharedInstance = it }
                }
            }
        }
    }
}
