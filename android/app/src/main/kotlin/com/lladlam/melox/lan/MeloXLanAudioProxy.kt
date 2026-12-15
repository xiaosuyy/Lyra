package com.lladlam.melox.lan

import android.content.Context
import android.net.Uri
import android.util.Log
import com.lladlam.melox.core.audio.MusicQualityRuntime
import com.lladlam.melox.core.audio.NeteaseQualityClient
import com.lladlam.melox.core.download.MeloXDownloadStore
import com.lladlam.melox.core.music.provider.PlaybackAccountStore
import com.lladlam.melox.core.network.BoundedLineResult
import com.lladlam.melox.core.network.MeloXHttpClient
import com.lladlam.melox.core.network.readBoundedLineResult
import java.io.BufferedReader
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.Request

private const val TAG = "MeloXLanAudioProxy"

/** Cap concurrent proxy connections so a LAN peer cannot exhaust file descriptors. */
private const val MAX_PROXY_CLIENTS = 8

/** Hard limit for the HTTP request line and each header line. */
private const val MAX_PROXY_REQUEST_BYTES = 8 * 1024

/** Token must be used within this window after issue (prepare-ahead friendly). */
private const val RELAY_FIRST_USE_MS = 15 * 60_000L

/** Sliding inactivity expiry, always bounded by the absolute expiry. */
private const val RELAY_SLIDING_MS = 30 * 60_000L

/** Absolute token lifetime from issue; activity never extends past this. */
private const val RELAY_ABSOLUTE_MS = 4 * 60 * 60_000L

/** Maximum bytes served per HTTP response; guests continue with a new Range. */
private const val RELAY_MAX_RANGE_BYTES = 16L * 1024 * 1024

/** Maximum requests per token. */
private const val RELAY_MAX_REQUESTS = 1_000

/** Maximum total bytes served per token. */
private const val RELAY_MAX_TOTAL_BYTES = 512L * 1024 * 1024

/** Sustained byte rate per token after an initial burst (anti-harvest). */
private const val RELAY_RATE_BYTES_PER_SEC = 1_500_000L
private const val RELAY_BURST_BYTES = 16L * 1024 * 1024

/**
 * Host-side, credential-free audio proxy for Together guests.
 *
 * The guest receives only an opaque token. The host resolves the track with
 * its own account (or serves a local download) and never exposes the
 * NetEase cookie. A token is bound to the guest IP and to the NetEase
 * tracks of the shared queue (source-aware: a QQ track is never served as
 * the NetEase track with the same numeric id), has an absolute expiry that
 * activity cannot extend, and is rate/range/request/total-byte capped so
 * it cannot be used as a whole-queue download channel. It is revoked when
 * the session ends.
 */
internal class MeloXLanAudioProxy(
    context: Context,
    private val scope: CoroutineScope,
) {
    private val app = context.applicationContext
    private val downloads = MeloXDownloadStore.get(app)
    // Same resolution path as main playback: playback-account slot (not
    // silently the main account), the user's selected quality (not a
    // hard-coded standard tier), and free-trial/preview sources rejected
    // instead of being relayed to the guest as full audio.
    private val qualityClient = NeteaseQualityClient(
        cookieProvider = { PlaybackAccountStore.neteaseCookie(app) },
        httpClient = MeloXHttpClient.shared,
    )
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val tokens = ConcurrentHashMap<String, RelayToken>()
    private val clients = CopyOnWriteArraySet<Socket>()
    private val clientCount = AtomicInteger(0)

    private class RelayToken(
        val guestAddress: String,
        /** NetEase song ids in the shared queue; other sources are excluded. */
        val songIds: Set<Long>,
        val issuedAtMs: Long = System.currentTimeMillis(),
    ) {
        val absoluteExpiresAtMs: Long = issuedAtMs + RELAY_ABSOLUTE_MS
        val firstUseDeadlineMs: Long = issuedAtMs + RELAY_FIRST_USE_MS
        @Volatile var used: Boolean = false
        @Volatile var expiresAtMs: Long = firstUseDeadlineMs
        val revoked = AtomicBoolean(false)
        val requests = AtomicInteger(0)
        val bytesServed = AtomicLong(0L)
        @Volatile var firstServeAtMs: Long = 0L

        fun isExpired(nowMs: Long): Boolean =
            nowMs > absoluteExpiresAtMs || nowMs > expiresAtMs ||
                (!used && nowMs > firstUseDeadlineMs)

        /** Blocks briefly when the sustained rate budget is exhausted. */
        fun throttle(nextChunkBytes: Int) {
            val now = System.currentTimeMillis()
            if (firstServeAtMs == 0L) firstServeAtMs = now
            val elapsedSec = (now - firstServeAtMs).coerceAtLeast(0L) / 1_000.0
            val allowed = RELAY_BURST_BYTES + (RELAY_RATE_BYTES_PER_SEC * elapsedSec).toLong()
            val projected = bytesServed.get() + nextChunkBytes
            if (projected > allowed) {
                val waitMs = ((projected - allowed) * 1_000L / RELAY_RATE_BYTES_PER_SEC)
                    .coerceIn(1L, 1_000L)
                runCatching { Thread.sleep(waitMs) }
            }
        }
    }

    @Synchronized fun issue(guestAddress: String, queue: List<MeloXLanTrack>): MeloXLanRelay? {
        // IP binding is mandatory: an unbound token is a bearer download link.
        if (guestAddress.isBlank()) return null
        val ip = localIpv4Address() ?: return null
        val socket = ensureServer() ?: return null
        // Source-aware: only NetEase tracks can be relayed by this proxy.
        // A QQ/other-source track must never resolve to the NetEase song
        // that happens to share its numeric id.
        val songIds = queue
            .filter { it.source.equals("netease", ignoreCase = true) }
            .mapNotNull { it.id.toLongOrNull()?.takeIf { id -> id > 0L } }
            .toSet()
        if (songIds.isEmpty()) return null
        val token = ByteArray(32).also(SecureRandom()::nextBytes)
            .joinToString("") { "%02x".format(it) }
        tokens[token] = RelayToken(guestAddress, songIds)
        val base = "http://$ip:${socket.localPort}"
        scope.launch {
            delay(RELAY_FIRST_USE_MS)
            val current = tokens[token] ?: return@launch
            if (!current.used) tokens.remove(token)
        }
        return MeloXLanRelay(base, token)
    }

    fun revoke(token: String?) {
        token ?: return
        tokens.remove(token)?.revoked?.set(true)
    }

    /** Revokes every outstanding relay token (PIN rotation / LAN off). */
    fun revokeAll() {
        tokens.values.forEach { it.revoked.set(true) }
        tokens.clear()
    }

    fun stop() {
        tokens.values.forEach { it.revoked.set(true) }
        tokens.clear()
        runCatching { serverSocket?.close() }
        serverSocket = null
        clients.forEach { runCatching { it.close() } }
        clients.clear()
        acceptThread?.join(500)
        acceptThread = null
    }

    private fun ensureServer(): ServerSocket? {
        serverSocket?.takeIf { !it.isClosed }?.let { return it }
        val socket = runCatching { ServerSocket(0) }.getOrElse {
            Log.w(TAG, "Unable to open audio proxy", it)
            return null
        }
        serverSocket = socket
        acceptThread = thread(name = "MeloXLanAudioProxy") {
            while (serverSocket === socket && !socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                if (clientCount.incrementAndGet() > MAX_PROXY_CLIENTS) {
                    clientCount.decrementAndGet()
                    runCatching { client.close() }
                    continue
                }
                clients += client
                scope.launch(Dispatchers.IO) {
                    try {
                        handle(client)
                    } finally {
                        clients -= client
                        clientCount.decrementAndGet()
                    }
                }
            }
        }
        return socket
    }

    private fun handle(client: Socket) {
        client.use { socket ->
            socket.soTimeout = 10_000
            try {
                val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                val requestLine = when (val line = reader.readBoundedLineResult(MAX_PROXY_REQUEST_BYTES)) {
                    is BoundedLineResult.Line -> line.value
                    is BoundedLineResult.TooLong -> {
                        runCatching { writeError(socket, 431, "Request line too long") }
                        return
                    }
                    BoundedLineResult.Eof -> return
                }
                val parts = requestLine.split(' ')
                if (parts.size < 2 || parts[0] != "GET") {
                    writeError(socket, 405, "Method Not Allowed")
                    return
                }
                val uri = Uri.parse("http://localhost${parts[1]}")
                if (uri.path != "/audio") {
                    writeError(socket, 404, "Not Found")
                    return
                }
                val tokenValue = uri.getQueryParameter("token").orEmpty()
                val token = tokens[tokenValue]
                if (token == null || token.revoked.get()) {
                    writeError(socket, 403, "Invalid token")
                    return
                }
                val remote = runCatching { socket.inetAddress.hostAddress.orEmpty() }.getOrDefault("")
                if (remote != token.guestAddress) {
                    writeError(socket, 403, "Token is bound to another device")
                    return
                }
                val now = System.currentTimeMillis()
                if (token.isExpired(now)) {
                    tokens.remove(tokenValue)
                    writeError(socket, 410, "Token expired")
                    return
                }
                if (token.requests.incrementAndGet() > RELAY_MAX_REQUESTS) {
                    writeError(socket, 429, "Too many relay requests")
                    return
                }
                if (token.bytesServed.get() >= RELAY_MAX_TOTAL_BYTES) {
                    writeError(socket, 429, "Relay byte budget exhausted")
                    return
                }
                // Source-aware: an explicit non-NetEase source is refused,
                // never mapped onto a same-id NetEase song.
                val source = uri.getQueryParameter("source")
                if (!source.isNullOrBlank() && !source.equals("netease", ignoreCase = true)) {
                    writeError(socket, 403, "Source is not relayable")
                    return
                }
                val songId = uri.getQueryParameter("songId")?.toLongOrNull() ?: 0L
                if (songId <= 0L || songId !in token.songIds) {
                    writeError(socket, 403, "Song is not part of this session")
                    return
                }
                token.used = true
                // Sliding renewal, hard-bounded by the absolute expiry.
                token.expiresAtMs = minOf(now + RELAY_SLIDING_MS, token.absoluteExpiresAtMs)
                val headers = mutableMapOf<String, String>()
                while (true) {
                    val line = when (val header = reader.readBoundedLineResult(MAX_PROXY_REQUEST_BYTES)) {
                        is BoundedLineResult.Line -> header.value
                        is BoundedLineResult.TooLong -> {
                            runCatching { writeError(socket, 431, "Header line too long") }
                            return
                        }
                        BoundedLineResult.Eof -> break
                    }
                    if (line.isBlank()) break
                    val separator = line.indexOf(':')
                    if (separator > 0) {
                        headers[line.substring(0, separator).trim().lowercase()] =
                            line.substring(separator + 1).trim()
                    }
                }
                val range = parseRangeHeader(headers["range"])
                val local = downloads.localAudioFile(songId)
                if (local != null) {
                    serveFile(socket, token, local, range)
                } else {
                    serveRemote(socket, token, songId, range)
                }
            } catch (error: Exception) {
                Log.w(TAG, "Audio proxy request failed", error)
                runCatching { writeError(socket, 502, "Proxy error") }
            }
        }
    }

    /** Requested byte range; [end] null means open-ended. */
    private data class RangeRequest(val start: Long, val end: Long?)

    private fun parseRangeHeader(value: String?): RangeRequest? {
        value ?: return null
        if (!value.startsWith("bytes=")) return null
        val spec = value.removePrefix("bytes=").substringBefore(',')
        val startText = spec.substringBefore('-')
        val endText = spec.substringAfter('-', "")
        if (startText.isBlank()) return null // suffix ranges unsupported
        val start = startText.toLongOrNull()?.takeIf { it >= 0L } ?: return null
        val end = endText.toLongOrNull()?.takeIf { it >= start }
        return RangeRequest(start, end)
    }

    /** Caps [range] to one response window within [total] (total<0 = unknown). */
    private fun cappedWindow(range: RangeRequest?, total: Long): Pair<Long, Long> {
        val start = range?.start ?: 0L
        var end = range?.end ?: Long.MAX_VALUE
        end = minOf(end, start + RELAY_MAX_RANGE_BYTES - 1L)
        if (total > 0L) end = minOf(end, total - 1L)
        return start to end
    }

    private fun serveFile(socket: Socket, token: RelayToken, file: File, range: RangeRequest?) {
        val contentType = when (file.extension.lowercase()) {
            "flac" -> "audio/flac"
            "m4a", "aac" -> "audio/mp4"
            "ogg", "opus" -> "audio/ogg"
            "wav" -> "audio/wav"
            else -> "audio/mpeg"
        }
        val total = file.length()
        val (start, end) = cappedWindow(range, total)
        if (total <= 0L || start >= total || end < start) {
            writeError(socket, 416, "Range not satisfiable")
            return
        }
        val length = end - start + 1L
        val partial = range != null || length < total
        val output = DataOutputStream(socket.getOutputStream())
        output.write("HTTP/1.1 ${if (partial) "206 Partial Content" else "200 OK"}\r\n".toByteArray())
        output.write("Content-Type: $contentType\r\n".toByteArray())
        output.write("Accept-Ranges: bytes\r\n".toByteArray())
        output.write("Content-Length: $length\r\n".toByteArray())
        if (partial) output.write("Content-Range: bytes $start-$end/$total\r\n".toByteArray())
        output.write("Connection: close\r\n\r\n".toByteArray())
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(start)
            // Channels.newInputStream reads from the channel's current
            // position (== start after seek) and advances it as it reads.
            java.nio.channels.Channels.newInputStream(raf.channel).use { input ->
                streamCapped(token, input, output, length)
            }
        }
        output.flush()
    }

    private fun serveRemote(socket: Socket, token: RelayToken, songId: Long, range: RangeRequest?) {
        val source = try {
            qualityClient.playbackSourceBlocking(songId, MusicQualityRuntime.selected)
        } catch (error: Exception) {
            Log.w(TAG, "LAN relay source unavailable", error)
            writeError(socket, 502, "Source unavailable")
            return
        }
        val url = source.url
        val (start, cappedEnd) = cappedWindow(range, total = -1L)
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36")
            .header("Referer", "https://music.163.com/")
            .header("Range", "bytes=$start-$cappedEnd")
            .build()
        MeloXHttpClient.shared.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                writeError(socket, response.code, "Upstream error")
                return
            }
            val upstreamLength = response.header("Content-Length")?.toLongOrNull()
            val upstreamRange = response.header("Content-Range")
            val requestedWindow = cappedEnd - start + 1L
            val total = upstreamRange?.substringAfterLast('/')?.toLongOrNull()
                ?: when {
                    response.code == 200 -> upstreamLength
                    // 206 without a Content-Range total: the length only
                    // proves EOF when upstream returned less than the
                    // window we asked for. A full window must NOT be
                    // reported as the whole track (16MB truncation).
                    response.code == 206 && upstreamLength != null &&
                        upstreamLength < requestedWindow -> start + upstreamLength
                    else -> null
                }
            val input = response.body.byteStream()
            var skip = 0L
            if (response.code == 200 && start > 0L) {
                // Upstream ignored Range: skip to the window start ourselves.
                skip = start
                var skipped = 0L
                val buffer = ByteArray(64 * 1024)
                while (skipped < skip) {
                    val read = input.read(buffer, 0, minOf(buffer.size.toLong(), skip - skipped).toInt())
                    if (read <= 0) break
                    skipped += read
                }
                if (skipped < skip) {
                    writeError(socket, 416, "Range not satisfiable")
                    return
                }
            }
            val available = when {
                total != null && total > start -> total - start
                upstreamLength != null -> (upstreamLength - skip).coerceAtLeast(0L)
                else -> RELAY_MAX_RANGE_BYTES
            }
            val length = minOf(available, RELAY_MAX_RANGE_BYTES, cappedEnd - start + 1L)
                .coerceAtLeast(0L)
            val end = start + length - 1L
            val partial = range != null || (total != null && length < total)
            val output = DataOutputStream(socket.getOutputStream())
            output.write("HTTP/1.1 ${if (partial) "206 Partial Content" else "200 OK"}\r\n".toByteArray())
            response.header("Content-Type")?.let { output.write("Content-Type: $it\r\n".toByteArray()) }
            output.write("Content-Length: $length\r\n".toByteArray())
            if (partial) {
                // Unknown total is advertised as "*" so the guest keeps
                // requesting follow-up windows instead of ending early.
                val totalText = if (total != null && total > 0L) total.toString() else "*"
                output.write("Content-Range: bytes $start-$end/$totalText\r\n".toByteArray())
            }
            output.write("Accept-Ranges: bytes\r\n".toByteArray())
            output.write("Connection: close\r\n\r\n".toByteArray())
            streamCapped(token, input, output, length)
            output.flush()
        }
    }

    /**
     * Streams at most [length] bytes, enforcing rate/total budgets and
     * aborting in-flight when the token is revoked or absolutely expires.
     */
    private fun streamCapped(
        token: RelayToken,
        input: InputStream,
        output: DataOutputStream,
        length: Long,
    ) {
        val buffer = ByteArray(64 * 1024)
        var remaining = length
        while (remaining > 0L) {
            if (token.revoked.get() || System.currentTimeMillis() > token.absoluteExpiresAtMs) return
            if (token.bytesServed.get() >= RELAY_MAX_TOTAL_BYTES) return
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read <= 0) break
            token.throttle(read)
            output.write(buffer, 0, read)
            token.bytesServed.addAndGet(read.toLong())
            remaining -= read
        }
    }

    private fun writeError(socket: Socket, code: Int, message: String) {
        val body = message.toByteArray(Charsets.UTF_8)
        val output = DataOutputStream(socket.getOutputStream())
        output.write("HTTP/1.1 $code $message\r\n".toByteArray())
        output.write("Content-Type: text/plain; charset=utf-8\r\n".toByteArray())
        output.write("Content-Length: ${body.size}\r\n".toByteArray())
        output.write("Connection: close\r\n\r\n".toByteArray())
        output.write(body)
        output.flush()
    }
}
