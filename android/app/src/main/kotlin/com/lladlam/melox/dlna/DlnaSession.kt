package com.lladlam.melox.dlna

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lladlam.melox.lan.MeloXLanRuntime
import com.lladlam.melox.playback.MeloXPlaybackHistoryReporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.URI

internal object DlnaSession {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val commands = Mutex()
    var device by mutableStateOf<DlnaDevice?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var playing by mutableStateOf(false)
        private set
    var positionMs by mutableStateOf(0L)
        private set
    var durationMs by mutableStateOf(0L)
        private set
    var volume by mutableStateOf<Float?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    val active: Boolean get() = device != null

    /**
     * Explicit opt-in: hand the renderer the original (signed, replayable)
     * source URL instead of the UUID+IP-bound local proxy. Default off;
     * the proxy is always used unless the user enables this.
     */
    fun allowDirectUrl(context: Context): Boolean =
        context.applicationContext
            .getSharedPreferences("melox_dlna", Context.MODE_PRIVATE)
            .getBoolean("allow_direct_signed_url", false)

    fun setAllowDirectUrl(context: Context, allowed: Boolean) {
        context.applicationContext
            .getSharedPreferences("melox_dlna", Context.MODE_PRIVATE)
            .edit().putBoolean("allow_direct_signed_url", allowed).apply()
    }
    private var source: DlnaMediaSource? = null
    private var requestedMediaId: String? = null
    /** Track change that arrived while a cast was busy; replayed after. */
    private var pendingTrackId: String? = null
    private var proxy: DlnaHttpServer? = null
    private var polling: Job? = null
    private var switching: Job? = null
    private var app: Context? = null
    private var sampledAt = 0L
    private var desiredVolume: Float? = null
    private var settingVolume: Job? = null
    /** Media id with an open reporter session, if any. */
    private var reportedMediaId: String? = null

    private fun reporter(): MeloXPlaybackHistoryReporter? =
        app?.let { MeloXPlaybackHistoryReporter.get(it) }

    /** Renderer confirmed playing [media]: open its report/stats session. */
    private fun reportStart(media: DlnaMediaSource, startPositionMs: Long? = null) {
        if (reportedMediaId == media.mediaId) return
        reportEnd()
        reportedMediaId = media.mediaId
        reporter()?.recordDlnaStart(
            mediaId = media.mediaId,
            title = media.title,
            artist = media.artist,
            album = media.album,
            artworkUrl = media.artwork.orEmpty(),
            durationMs = media.durationMs.takeIf { it > 0L },
            // Actual renderer position (post-seek when casting mid-track),
            // not 0: resume/recent must point where the cast really began.
            startPositionMs = (startPositionMs ?: positionMs).coerceAtLeast(0L),
        )
    }

    private fun reportProgress(positionMs: Long, isPlaying: Boolean) {
        val id = reportedMediaId ?: return
        reporter()?.onDlnaProgress(
            id, positionMs, durationMs.takeIf { it > 0L }, isPlaying,
        )
    }

    private fun reportEnd() {
        val id = reportedMediaId ?: return
        reportedMediaId = null
        reporter()?.recordDlnaEnd(id, durationMs = durationMs.takeIf { it > 0L })
    }

    fun displayedPosition(): Long = (positionMs + if (playing) (SystemClock.elapsedRealtime() - sampledAt).coerceIn(0, 3_000) else 0)
        .coerceAtMost(durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)

    suspend fun cast(context: Context, target: DlnaDevice): Boolean {
        val result = withContext(Dispatchers.Main) {
        commands.withLock {
            busy = true
            error = null
            try {
                val media = MeloXLanRuntime.playbackHost()?.dlnaSource() ?: error("当前歌曲没有可投放的音频源")
                requestedMediaId = media.mediaId
                app = context.applicationContext
                // Outputs are mutually exclusive; authenticated MeloX control sockets stay open.
                com.lladlam.melox.usb.MeloXUsbAudioSession.stop()
                com.lladlam.melox.miplay.MiPlaySession.disconnect()
                MeloXLanRuntime.stopCastSender()
                MeloXLanRuntime.stopHostTogether()
                if (MeloXLanRuntime.isGuestTogether()) MeloXLanRuntime.stopGuestTogether()
                // Switching renderer mid-track keeps the report session
                // open; install() re-starts it only for a different track.
                if (device?.id != target.id) closeCurrent(stop = true, endReport = false)
                install(target, media)
                true
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (device == null) reportEnd()
                error = failure.message ?: "DLNA 投放失败"
                Log.w("MeloXDlna", "Renderer cast failed", failure)
                false
            } finally { busy = false }
        }
        }
        // A local track change during install used to be swallowed by the
        // busy guard: renderer kept the old song, UI showed the new one,
        // until the renderer finished. Replay the latest pending change.
        val pending = pendingTrackId
        pendingTrackId = null
        if (pending != null && pending != source?.mediaId) localTrackChanged(pending)
        return result
    }

    private suspend fun install(target: DlnaDevice, media: DlnaMediaSource) {
        var nextProxy: DlnaHttpServer? = null
        // Default: UUID-path + renderer-IP-bound proxy. The original signed
        // URL is only handed out with explicit user opt-in, and a proxy
        // failure never silently falls back to direct.
        val directAllowed = app?.let { allowDirectUrl(it) } == true
        val direct = directAllowed && media.uri.startsWith("http") && media.headers.isEmpty()
        try {
            suspend fun start(useProxy: Boolean) {
                // The proxy server always runs: even in direct-URL opt-in
                // mode, albumArtURI is proxied, never the raw artwork URL.
                nextProxy?.close()
                val proxyUrl = runCatching {
                    withContext(Dispatchers.IO) {
                        nextProxy = DlnaHttpServer(checkNotNull(app), scope, media, InetAddress.getByName(URI(target.transport.controlUrl).host))
                        checkNotNull(nextProxy).start()
                    }
                }.getOrElse { failure ->
                    // Direct mode only needs the proxy for album art; its
                    // failure must not kill an otherwise working cast.
                    if (useProxy) throw failure
                    nextProxy?.close(); nextProxy = null
                    null
                }
                val url = if (useProxy) checkNotNull(proxyUrl) else media.uri
                val artworkUrl = nextProxy?.artworkUrl()
                withContext(Dispatchers.IO) {
                    runCatching { DlnaController.call(target.transport, "Stop") }
                    DlnaController.call(target.transport, "SetAVTransportURI", mapOf(
                        "CurrentURI" to url,
                        "CurrentURIMetaData" to DlnaController.metadata(media, url, artworkUrl),
                    ))
                }
                delay(350)
                withContext(Dispatchers.IO) { DlnaController.call(target.transport, "Play", mapOf("Speed" to "1")) }
                var confirmed = false
                repeat(6) {
                    if (!confirmed) {
                        delay(300)
                        val state = withContext(Dispatchers.IO) { DlnaController.call(target.transport, "GetTransportInfo") }
                        confirmed = state["CurrentTransportState"] == "PLAYING"
                    }
                }
                check(confirmed) { "设备未开始播放，可能不支持此音频格式或音频地址" }
            }
            try { start(useProxy = !direct) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { if (direct) start(useProxy = true) else throw failure }
            proxy?.close(); proxy = nextProxy; nextProxy = null
            source = media; device = target
            durationMs = media.durationMs; positionMs = 0; sampledAt = SystemClock.elapsedRealtime(); playing = true
            MeloXLanRuntime.hostControl("pause")
            if (media.positionMs > 1_000) runCatching {
                withContext(Dispatchers.IO) { DlnaController.call(target.transport, "Seek", mapOf("Unit" to "REL_TIME", "Target" to DlnaController.time(media.positionMs))) }
                positionMs = media.positionMs
            }
            polling?.cancel()
            polling = scope.launch { poll(target) }
            // Renderer confirmed PLAYING above: DLNA playback now reports
            // and counts local stats like local playback (threshold-gated).
            reportStart(media, startPositionMs = positionMs)
            reportProgress(positionMs, isPlaying = true)
            Log.i("MeloXDlna", "DLNA playback confirmed")
        } finally { nextProxy?.close() }
    }

    private suspend fun poll(target: DlnaDevice) {
        var failures = 0
        while (device?.id == target.id) {
            delay(2_000)
            try {
                commands.withLock {
                    proxy?.failure?.let { error(it) }
                    val wasPlaying = playing
                    val values = withContext(Dispatchers.IO) {
                        DlnaController.call(target.transport, "GetTransportInfo") to DlnaController.call(target.transport, "GetPositionInfo")
                    }
                    playing = values.first["CurrentTransportState"] == "PLAYING"
                    positionMs = DlnaController.millis(values.second["RelTime"])
                    DlnaController.millis(values.second["TrackDuration"]).takeIf { it > 0 }?.let { durationMs = it }
                    sampledAt = SystemClock.elapsedRealtime()
                    target.rendering?.let { service ->
                        runCatching {
                            val response = withContext(Dispatchers.IO) { DlnaController.call(service, "GetVolume", mapOf("Channel" to "Master")) }
                            volume = response["CurrentVolume"]?.toFloatOrNull()?.div(100f)?.coerceIn(0f, 1f)
                        }
                    }
                    failures = 0
                    reportProgress(positionMs, playing)
                    if (wasPlaying && !playing && values.first["CurrentTransportState"] == "STOPPED" &&
                        durationMs > 0 && positionMs >= durationMs - 3_000) {
                        // Track finished on the renderer: finalize its
                        // report before advancing (install ends it anyway
                        // when the next track casts, but at queue end no
                        // next cast ever comes).
                        reportEnd()
                        next()
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (++failures >= 3) {
                    error = "设备连接已断开：${failure.message.orEmpty()}"
                    scope.launch { disconnect(resumeLocal = true) }
                    return
                }
            }
        }
    }

    fun localTrackChanged(id: String?) {
        if (!active || id == null || id == source?.mediaId) return
        if (busy) {
            // Don't drop it: cast() replays the latest pending id.
            if (id != requestedMediaId) pendingTrackId = id
            return
        }
        if (id == requestedMediaId) return
        requestedMediaId = id
        MeloXLanRuntime.hostControl("pause")
        switching?.cancel()
        switching = scope.launch { app?.let { context -> device?.let { cast(context, it) } } }
    }
    fun toggle() = command { target ->
        DlnaController.call(target.transport, if (playing) "Pause" else "Play", if (playing) emptyMap() else mapOf("Speed" to "1"))
        positionMs = displayedPosition(); sampledAt = SystemClock.elapsedRealtime()
        playing = !playing
        // Anchor sample: pause/resume must not credit the paused span.
        reportProgress(positionMs, isPlaying = false)
    }
    fun seek(position: Long) = command { target ->
        DlnaController.call(target.transport, "Seek", mapOf("Unit" to "REL_TIME", "Target" to DlnaController.time(position)))
        positionMs = position; sampledAt = SystemClock.elapsedRealtime()
        // Anchor sample: a seek jump is not listening time.
        reportProgress(positionMs, isPlaying = false)
    }
    fun next() { if (active) MeloXLanRuntime.hostControl("next") }
    fun previous() {
        if (!active) return
        if (displayedPosition() >= 5_000) seek(0) else MeloXLanRuntime.hostControl("dlna.previous")
    }
    fun changeVolume(value: Float) {
        val target = device ?: return
        if (target.rendering == null) return
        volume = value.coerceIn(0f, 1f); desiredVolume = volume
        if (settingVolume?.isActive == true) return
        settingVolume = scope.launch {
            while (desiredVolume != null) {
                val next = desiredVolume ?: break
                desiredVolume = null
                commands.withLock {
                    runCatching { withContext(Dispatchers.IO) {
                        DlnaController.call(target.rendering, "SetVolume", mapOf("Channel" to "Master", "DesiredVolume" to (next * 100).toInt().toString()))
                    } }.onFailure { error = it.message }
                }
                delay(100)
            }
        }
    }
    private fun command(block: suspend (DlnaDevice) -> Unit) {
        scope.launch {
            commands.withLock {
                val target = device ?: return@withLock
                try { withContext(Dispatchers.IO) { block(target) } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { error = failure.message }
            }
        }
    }
    suspend fun disconnect(resumeLocal: Boolean = true) = withContext(Dispatchers.Main) {
        commands.withLock {
            val resume = playing; val position = displayedPosition()
            closeCurrent(stop = true)
            if (resumeLocal) {
                MeloXLanRuntime.hostControl("seek", position)
                if (resume) MeloXLanRuntime.hostControl("play")
            }
        }
    }
    private suspend fun closeCurrent(stop: Boolean, endReport: Boolean = true) {
        if (endReport) reportEnd()
        polling?.cancel(); polling = null
        val old = device
        device = null; source = null; playing = false; volume = null
        if (stop && old != null) runCatching { withContext(Dispatchers.IO) { DlnaController.call(old.transport, "Stop") } }
        proxy?.close(); proxy = null
    }
}
