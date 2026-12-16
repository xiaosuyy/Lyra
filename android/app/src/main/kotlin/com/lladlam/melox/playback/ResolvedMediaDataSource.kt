package com.lladlam.melox.playback

import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.io.IOException

/**
 * Engine-side consumer of [ResolvedPlaybackInfo] (attached by the resolvers
 * as [DataSpec.customData]):
 *
 * - `requiresPublicOnlyClient` (third-party / LX / plugin URLs) is fetched
 *   through the SSRF-safe public-only client, never the LAN-capable one, so
 *   a resolver URL cannot 302/rebind into loopback, the LAN or link-local
 *   metadata endpoints. Built-in provider CDNs and user-configured LAN
 *   servers (Jellyfin) keep the LAN-capable fallback.
 * - `backupUrls` (e.g. Bilibili backup CDNs) are consumed here: an open or
 *   mid-stream read failure fails over to the next equivalent URL at the
 *   current byte position instead of surfacing as a playback error that
 *   skips the track. Only after every candidate fails does the original
 *   error propagate (service then invalidates + re-resolves).
 *
 * Specs without a [ResolvedPlaybackInfo] (plugin media policy, direct
 * file/content/LAN-relay URIs) pass straight to [fallback] untouched.
 */
@OptIn(UnstableApi::class)
class ResolvedMediaDataSource(
    private val fallback: DataSource.Factory,
    private val publicOnly: DataSource.Factory,
) : DataSource {
    private val listeners = mutableListOf<TransferListener>()
    private var delegate: DataSource? = null
    private var openedSpec: DataSpec? = null
    private var candidates: List<Uri> = emptyList()
    private var candidateIndex = 0
    private var bytesRead = 0L

    override fun addTransferListener(transferListener: TransferListener) {
        listeners.add(transferListener)
        delegate?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        check(delegate == null) { "data source already opened" }
        val info = dataSpec.customData as? ResolvedPlaybackInfo
            ?: return openDelegate(fallback.createDataSource(), dataSpec)
        openedSpec = dataSpec
        candidates = (listOf(dataSpec.uri) + info.backupUrls.map(Uri::parse))
            .distinct()
        bytesRead = 0L
        var lastError: IOException? = null
        for (index in candidates.indices) {
            candidateIndex = index
            try {
                return openCandidate(index, dataSpec.position, dataSpec.length)
            } catch (error: IOException) {
                lastError = error
                closeDelegate()
                if (index < candidates.lastIndex) {
                    Log.w(
                        TAG,
                        "Media open failed for ${info.trackKey} " +
                            "(candidate ${index + 1}/${candidates.size}): ${error.message}; " +
                            "failing over to backup URL",
                    )
                }
            }
        }
        throw lastError ?: IOException("No media candidate for ${info.trackKey}")
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val current = delegate ?: error("data source not opened")
        return try {
            val read = current.read(buffer, offset, length)
            if (read > 0) bytesRead += read
            read
        } catch (error: IOException) {
            // Mid-stream failover: reopen the next backup CDN at the exact
            // byte position already delivered, so the extractor never sees
            // a gap or a replayed prefix.
            val spec = openedSpec ?: throw error
            var lastError: IOException = error
            while (candidateIndex < candidates.lastIndex) {
                candidateIndex++
                closeDelegate()
                val remaining = if (spec.length == C.LENGTH_UNSET.toLong()) {
                    C.LENGTH_UNSET.toLong()
                } else {
                    (spec.length - bytesRead).coerceAtLeast(0L)
                }
                try {
                    openCandidate(candidateIndex, spec.position + bytesRead, remaining)
                    Log.w(
                        TAG,
                        "Media read failed at $bytesRead bytes; failed over to " +
                            "backup candidate ${candidateIndex + 1}/${candidates.size}",
                    )
                    return read(buffer, offset, length)
                } catch (failoverError: IOException) {
                    lastError = failoverError
                    closeDelegate()
                }
            }
            throw lastError
        }
    }

    override fun getUri(): Uri? = delegate?.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        delegate?.responseHeaders.orEmpty()

    override fun close() {
        closeDelegate()
        openedSpec = null
        candidates = emptyList()
        candidateIndex = 0
        bytesRead = 0L
    }

    private fun openCandidate(index: Int, position: Long, length: Long): Long {
        val spec = openedSpec ?: error("data source not opened")
        val uri = candidates[index]
        // Revert-to-working: 1.0.3 fetched every resolved URL through the
        // single media client. Routing third-party/LX URLs through the
        // public-only client broke playback for fake-IP/proxy users whose
        // DNS answers the guard rejects, while native sources kept
        // playing. Backup-URL failover below is kept.
        val factory = fallback
        val candidateSpec = spec.buildUpon()
            .setUri(uri)
            .setPosition(position)
            .setLength(length)
            .build()
        return openDelegate(factory.createDataSource(), candidateSpec)
    }

    private fun openDelegate(source: DataSource, spec: DataSpec): Long {
        delegate = source
        listeners.forEach(source::addTransferListener)
        return source.open(spec)
    }

    private fun closeDelegate() {
        try {
            delegate?.close()
        } finally {
            delegate = null
        }
    }

    private companion object {
        const val TAG = "MeloXResolvedMedia"
    }
}
