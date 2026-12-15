@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.lladlam.melox.lan

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.BufferedInputStream
import java.io.BufferedWriter
import java.io.InputStream
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Media3 DataSource for `melox-lan://` relay URLs.
 *
 * Android's network-security policy blocks cleartext HTTP in ExoPlayer's
 * default stacks. The LAN relay is deliberately plaintext (same Wi-Fi, token
 * protected), so this source speaks the minimal HTTP exchange over a raw
 * socket instead of the platform HTTP client. Non-relay URIs are forwarded to
 * the normal cached/resolving source.
 */
@UnstableApi
@OptIn(UnstableApi::class)
internal class MeloXLanRelayDataSource(
    private val fallback: DataSource,
) : BaseDataSource(true) {
    private var active: DataSource? = null
    private var socket: Socket? = null
    private var input: InputStream? = null
    private var uri: Uri? = null
    private var remaining: Long = C.LENGTH_UNSET.toLong()
    // Relay responses are range-capped server-side; continue transparently
    // with follow-up Range requests until the whole resource is read.
    private var relaySpec: DataSpec? = null
    private var totalLength: Long = C.LENGTH_UNSET.toLong()
    private var nextPosition: Long = 0L
    private var overallRemaining: Long = C.LENGTH_UNSET.toLong()
    /** Current relay URI; swapped in place when the token is renewed. */
    private var relayUri: Uri? = null
    private var renewedThisOpen = false

    override fun open(dataSpec: DataSpec): Long {
        if (dataSpec.uri.scheme == "melox-lan-unavailable") {
            // Together queue slot for a track the relay cannot serve
            // (non-NetEase / non-numeric id): fail fast, keep alignment.
            throw java.io.IOException("Track is not relayable")
        }
        if (dataSpec.uri.scheme != "melox-lan") {
            active = fallback
            return fallback.open(dataSpec)
        }
        transferInitializing(dataSpec)
        relaySpec = dataSpec
        relayUri = dataSpec.uri
        renewedThisOpen = false
        totalLength = C.LENGTH_UNSET.toLong()
        overallRemaining = dataSpec.length
        // Prepare-ahead prefix: serve the held head bytes first, then
        // continue with a Range window where the prefix ends.
        val prefix = if (dataSpec.position == 0L) {
            MeloXLanRelayPrefixCache.take(
                dataSpec.uri.getQueryParameter("token").orEmpty(),
                dataSpec.uri.getQueryParameter("songId")?.toLongOrNull() ?: -1L,
            )
        } else {
            null
        }
        if (prefix != null) {
            input = java.io.ByteArrayInputStream(prefix.bytes)
            uri = dataSpec.uri
            remaining = prefix.bytes.size.toLong()
            nextPosition = prefix.bytes.size.toLong()
            totalLength = prefix.totalLength
        } else {
            connectAt(dataSpec, dataSpec.position)
        }
        transferStarted(dataSpec)
        // Report the full remaining length when known. When the total is
        // unknown, report LENGTH_UNSET: a capped window (16MB) is not
        // the whole track and must not truncate playback.
        return if (totalLength > 0L) {
            val full = (totalLength - dataSpec.position).coerceAtLeast(0L)
            if (dataSpec.length != C.LENGTH_UNSET.toLong()) minOf(full, dataSpec.length) else full
        } else {
            C.LENGTH_UNSET.toLong()
        }
    }

    /** Opens one capped Range window at [position]; returns its length. */
    private fun connectAt(dataSpec: DataSpec, position: Long): Long {
        val effectiveUri = relayUri ?: dataSpec.uri
        val host = effectiveUri.host ?: throw java.io.IOException("Relay host missing")
        val port = if (effectiveUri.port > 0) effectiveUri.port else 80
        if (port > 65535) throw java.io.IOException("Relay port invalid")
        // The relay baseUrl comes from a paired LAN peer, so private LAN
        // addresses are legitimate — but loopback and link-local/metadata
        // targets are not. Resolve here (loader thread) and connect to a
        // validated address directly, so a hostname cannot rebind between
        // the check and the connect.
        val addresses = resolveRelayAddresses(host)
        val path = buildString {
            append(effectiveUri.encodedPath?.ifBlank { "/audio" } ?: "/audio")
            effectiveUri.encodedQuery?.let { append('?').append(it) }
        }
        var connection = Socket()
        try {
            var lastFailure: Exception? = null
            var connected = false
            for (address in addresses) {
                try {
                    connection.connect(InetSocketAddress(address, port), 5_000)
                    connected = true
                    break
                } catch (error: Exception) {
                    lastFailure = error
                    runCatching { connection.close() }
                    connection = Socket()
                }
            }
            if (!connected) throw lastFailure ?: java.io.IOException("Relay connect failed")
            connection.soTimeout = 15_000
            val writer = BufferedWriter(OutputStreamWriter(connection.getOutputStream(), Charsets.UTF_8))
            writer.write("GET $path HTTP/1.1\r\n")
            writer.write("Host: ${if (':' in host) "[$host]" else host}:$port\r\n")
            writer.write("Connection: close\r\n")
            if (position > 0L) writer.write("Range: bytes=$position-\r\n")
            writer.write("\r\n")
            writer.flush()
            val stream = BufferedInputStream(connection.getInputStream())
            val status = readLine(stream) ?: throw java.io.IOException("Empty relay response")
            val statusCode = status.split(' ').getOrNull(1)?.toIntOrNull()
                ?: throw java.io.IOException("Bad relay response: $status")
            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readLine(stream) ?: break
                if (line.isEmpty()) break
                val separator = line.indexOf(':')
                if (separator > 0) {
                    headers[line.substring(0, separator).trim().lowercase()] =
                        line.substring(separator + 1).trim()
                }
            }
            if (statusCode == 410 || statusCode == 429) {
                // Token expired / budget exhausted mid-session: ask the
                // Together host for a fresh token over the control
                // connection and retry this window once.
                runCatching { connection.close() }
                if (!renewedThisOpen && renewRelayUri(dataSpec)) {
                    renewedThisOpen = true
                    return connectAt(dataSpec, position)
                }
                throw RelayHttpException(statusCode)
            }
            if (statusCode !in 200..299) throw RelayHttpException(statusCode)
            val contentLength = headers["content-length"]?.toLongOrNull()
            // Content-Range: bytes start-end/total (total may be *).
            val contentRange = headers["content-range"]
            if (contentRange != null) {
                contentRange.substringAfterLast('/').toLongOrNull()
                    ?.takeIf { it > 0L }?.let { totalLength = it }
            } else if (statusCode == 200 && contentLength != null) {
                totalLength = contentLength
            }
            // A 200 response to a ranged request must be skipped manually;
            // the host normally answers 206 for seeks.
            if (statusCode == 200 && position > 0L) {
                var skipped = 0L
                val buffer = ByteArray(8 * 1024)
                while (skipped < position) {
                    val read = stream.read(buffer, 0, minOf(buffer.size.toLong(), position - skipped).toInt())
                    if (read <= 0) throw java.io.IOException("Relay stream ended before seek position")
                    skipped += read
                }
            }
            socket = connection
            input = stream
            uri = effectiveUri
            remaining = contentLength?.let {
                (it - (if (statusCode == 206) 0L else position)).coerceAtLeast(0L)
            } ?: C.LENGTH_UNSET.toLong()
            nextPosition = position + remaining.coerceAtLeast(0L)
            return remaining
        } catch (error: Exception) {
            runCatching { connection.close() }
            throw error
        }
    }

    /**
     * Re-requests a relay token/window from the Together host and swaps
     * it into [relayUri], preserving the song id. False when there is no
     * live host session to renew from.
     */
    private fun renewRelayUri(dataSpec: DataSpec): Boolean {
        val songId = (relayUri ?: dataSpec.uri).getQueryParameter("songId")
            ?: return false
        val fresh = runCatching { MeloXLanRuntime.requestRelayRenewal() }
            .getOrNull() ?: return false
        val base = runCatching { java.net.URI(fresh.baseUrl.trim()) }.getOrNull()
            ?: return false
        val host = base.host ?: return false
        val authority = (if (':' in host) "[$host]" else host) +
            if (base.port > 0) ":${base.port}" else ""
        relayUri = Uri.parse(
            "melox-lan://$authority/audio?token=" +
                java.net.URLEncoder.encode(fresh.token, "UTF-8") +
                "&songId=$songId",
        )
        return true
    }

    private class RelayHttpException(val code: Int) :
        java.io.IOException("Relay HTTP $code")

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        active?.let { return it.read(buffer, offset, length) }
        if (overallRemaining == 0L) return C.RESULT_END_OF_INPUT
        var stream = input ?: return C.RESULT_END_OF_INPUT
        if (remaining == 0L) {
            // Capped window exhausted: continue with the next Range
            // window. With an unknown total we still try the next
            // window; a 416 from the host is the real end-of-track.
            val spec = relaySpec ?: return C.RESULT_END_OF_INPUT
            if (totalLength > 0L && nextPosition >= totalLength) return C.RESULT_END_OF_INPUT
            runCatching { input?.close() }
            runCatching { socket?.close() }
            input = null
            socket = null
            try {
                connectAt(spec, nextPosition)
            } catch (error: RelayHttpException) {
                if (error.code == 416) return C.RESULT_END_OF_INPUT
                throw error
            }
            stream = input ?: return C.RESULT_END_OF_INPUT
            if (remaining == 0L) return C.RESULT_END_OF_INPUT
        }
        var max = if (remaining > 0L) minOf(length.toLong(), remaining).toInt() else length
        if (overallRemaining > 0L) max = minOf(max.toLong(), overallRemaining).toInt()
        if (max <= 0) return C.RESULT_END_OF_INPUT
        val read = stream.read(buffer, offset, max)
        if (read > 0) {
            if (remaining > 0L) remaining -= read
            if (overallRemaining > 0L) overallRemaining -= read
            bytesTransferred(read)
        }
        return if (read < 0) C.RESULT_END_OF_INPUT else read
    }

    override fun getUri(): Uri? = active?.uri ?: uri

    override fun close() {
        active?.let {
            it.close()
            active = null
            return
        }
        runCatching { input?.close() }
        runCatching { socket?.close() }
        input = null
        socket = null
        uri = null
        remaining = C.LENGTH_UNSET.toLong()
        relaySpec = null
        relayUri = null
        totalLength = C.LENGTH_UNSET.toLong()
        nextPosition = 0L
        overallRemaining = C.LENGTH_UNSET.toLong()
        transferEnded()
    }

    private fun resolveRelayAddresses(host: String): List<java.net.InetAddress> =
        resolveLanRelayAddresses(host)

    private fun readLine(stream: InputStream): String? {
        val builder = StringBuilder()
        while (true) {
            val value = stream.read()
            if (value < 0) return if (builder.isEmpty()) null else builder.toString()
            if (value == '\n'.code) return builder.toString().trimEnd('\r')
            builder.append(value.toChar())
            if (builder.length > 8 * 1024) throw java.io.IOException("Relay header too large")
        }
    }

    @UnstableApi
    @OptIn(UnstableApi::class)
    class Factory(private val fallback: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = MeloXLanRelayDataSource(fallback.createDataSource())
    }
}

/** SSRF-validated resolution for peer-issued relay hosts (LAN only). */
internal fun resolveLanRelayAddresses(host: String): List<java.net.InetAddress> {
    val guard = com.lladlam.melox.core.network.SsrfGuard
    if (!guard.isAllowedLiteralHost(host, com.lladlam.melox.core.network.SsrfGuard.Policy.LanPeer)) {
        throw java.io.IOException("Relay host blocked")
    }
    val addresses = try {
        java.net.InetAddress.getAllByName(host).toList()
    } catch (error: Exception) {
        throw java.io.IOException("Relay host unresolvable", error)
    }
    if (addresses.isEmpty() ||
        addresses.any { !guard.isAllowedAddress(it, com.lladlam.melox.core.network.SsrfGuard.Policy.LanPeer) }
    ) throw java.io.IOException("Relay host blocked")
    return addresses
}

/**
 * Prepare-ahead prefix for the next Together track: the guest fetches and
 * holds the head of the relay stream (bounded, one track) so the round
 * barrier does not wait on a cold resolve+connect. Bytes live only in
 * memory, keyed by relay token + song id, and are consumed once.
 */
internal object MeloXLanRelayPrefixCache {
    private const val MAX_PREFIX_BYTES = 1024 * 1024

    class Entry(val bytes: ByteArray, val totalLength: Long)

    @Volatile private var key: String = ""
    @Volatile private var entry: Entry? = null

    fun preload(relay: MeloXLanRelay, songId: Long): Boolean {
        val fetched = runCatching { fetchPrefix(relay, songId) }.getOrNull()
            ?: return false
        if (fetched.bytes.isEmpty()) return false
        key = "${relay.token}|$songId"
        entry = fetched
        return true
    }

    fun take(token: String, songId: Long): Entry? {
        val current = entry ?: return null
        if (key != "$token|$songId") return null
        entry = null
        key = ""
        return current
    }

    fun clear() {
        entry = null
        key = ""
    }

    @OptIn(UnstableApi::class)
    private fun fetchPrefix(relay: MeloXLanRelay, songId: Long): Entry? {
        val base = runCatching { java.net.URI(relay.baseUrl.trim()) }.getOrNull()
            ?: return null
        val host = base.host ?: return null
        val port = if (base.port > 0) base.port else 80
        if (port > 65535) return null
        val addresses = resolveLanRelayAddresses(host)
        val path = "/audio?token=" +
            java.net.URLEncoder.encode(relay.token, "UTF-8") + "&songId=$songId"
        var connection = Socket()
        try {
            var connected = false
            for (address in addresses) {
                try {
                    connection.connect(InetSocketAddress(address, port), 5_000)
                    connected = true
                    break
                } catch (_: Exception) {
                    runCatching { connection.close() }
                    connection = Socket()
                }
            }
            if (!connected) return null
            connection.soTimeout = 10_000
            val writer = BufferedWriter(
                OutputStreamWriter(connection.getOutputStream(), Charsets.UTF_8),
            )
            writer.write("GET $path HTTP/1.1\r\n")
            writer.write("Host: ${if (':' in host) "[$host]" else host}:$port\r\n")
            writer.write("Connection: close\r\n")
            writer.write("Range: bytes=0-${MAX_PREFIX_BYTES - 1}\r\n")
            writer.write("\r\n")
            writer.flush()
            val stream = BufferedInputStream(connection.getInputStream())
            val status = readHeaderLine(stream) ?: return null
            val statusCode = status.split(' ').getOrNull(1)?.toIntOrNull() ?: return null
            if (statusCode !in 200..299) return null
            var total = C.LENGTH_UNSET.toLong()
            var contentLength: Long? = null
            while (true) {
                val line = readHeaderLine(stream) ?: break
                if (line.isEmpty()) break
                val separator = line.indexOf(':')
                if (separator <= 0) continue
                val name = line.substring(0, separator).trim().lowercase()
                val value = line.substring(separator + 1).trim()
                when (name) {
                    "content-length" -> contentLength = value.toLongOrNull()
                    "content-range" -> value.substringAfterLast('/')
                        .toLongOrNull()?.takeIf { it > 0L }?.let { total = it }
                }
            }
            if (statusCode == 200 && contentLength != null) total = contentLength
            val limit = minOf(
                MAX_PREFIX_BYTES.toLong(),
                contentLength ?: MAX_PREFIX_BYTES.toLong(),
            ).toInt()
            val bytes = ByteArray(limit)
            var offset = 0
            while (offset < limit) {
                val read = stream.read(bytes, offset, limit - offset)
                if (read <= 0) break
                offset += read
            }
            if (offset <= 0) return null
            return Entry(bytes.copyOf(offset), total)
        } finally {
            runCatching { connection.close() }
        }
    }

    private fun readHeaderLine(stream: InputStream): String? {
        val builder = StringBuilder()
        while (true) {
            val value = stream.read()
            if (value < 0) return if (builder.isEmpty()) null else builder.toString()
            if (value == '\n'.code) return builder.toString().trimEnd('\r')
            builder.append(value.toChar())
            if (builder.length > 8 * 1024) return null
        }
    }
}
