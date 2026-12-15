package com.lladlam.melox.core.recognition

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri as AndroidUri
import android.provider.Settings
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import com.lladlam.melox.core.model.SearchSong
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

data class SongRecognitionResult(
    val song: SearchSong,
    val startTimeMs: Long,
)

/** Android port of MeloX's NetEase audio-fingerprint recognition pipeline. */
class SongRecognitionClient(
    private val context: Context,
    private val httpClient: OkHttpClient = com.lladlam.melox.core.network.MeloXHttpClient.shared,
) : AutoCloseable {
    private val fingerprintRuntime = FingerprintRuntime(context.applicationContext)

    suspend fun recognize(durationSeconds: Int): List<SongRecognitionResult> {
        require(durationSeconds in 3..15)
        val samples = capture(durationSeconds)
        val fingerprint = fingerprintRuntime.generate(samples)
        return match(fingerprint, durationSeconds)
    }

    /**
     * Continuous recognition: repeats [recognize] until the calling coroutine
     * is cancelled, invoking [onResults] after each round. This replaces the
     * old dead `duration == 0` UI branch; the panel only needs to launch it in
     * a job and cancel that job to stop (cancellation stops recording promptly).
     */
    suspend fun recognizeContinuous(
        durationSeconds: Int = 6,
        pauseBetweenRoundsMs: Long = 1_000L,
        onResults: (List<SongRecognitionResult>) -> Unit,
        onError: (Throwable) -> Unit = {},
    ) {
        while (true) {
            currentCoroutineContext().ensureActive()
            try {
                onResults(recognize(durationSeconds))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                onError(error)
            }
            delay(pauseBetweenRoundsMs)
        }
    }

    companion object {
        /** Intent for the system app-settings page (mic permission recovery). */
        fun appSettingsIntent(context: Context): Intent =
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(AndroidUri.fromParts("package", context.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        const val SampleRate = 8_000

        /** Plain-text share payload for a recognition result. */
        fun shareText(result: SongRecognitionResult): String =
            "${result.song.name} - ${result.song.artists}\nhttps://music.163.com/song?id=${result.song.id}"
    }

    suspend fun recognizeLocal(uri: Uri, durationMs: Long, segmentStartMs: Long? = null): List<SongRecognitionResult> =
        recognizeLocalAt(uri, durationMs, segmentStartMs, seconds = 9)

    /**
     * Extract an arbitrary random segment from the actual audio file and send
     * that fragment's fingerprint to the recognizer. Used by the two-segment
     * lyric fallback so it never records through the microphone.
     */
    suspend fun recognizeLocalAt(
        uri: Uri,
        durationMs: Long,
        segmentStartMs: Long?,
        seconds: Int = 3,
    ): List<SongRecognitionResult> {
        require(seconds in 3..15)
        val samples = LocalAudioSegmentExtractor.extract(
            context,
            uri,
            durationMs,
            seconds * 1_000L,
            segmentStartMs,
        )
        val fingerprint = fingerprintRuntime.generate(samples)
        return match(fingerprint, seconds)
    }

    suspend fun recognizePcm(samples: FloatArray, durationSeconds: Int): List<SongRecognitionResult> {
        require(durationSeconds in 3..15)
        val fingerprint = fingerprintRuntime.generate(samples)
        return match(fingerprint, durationSeconds)
    }

    suspend fun recognizePlayback(
        resultCode: Int,
        data: android.content.Intent,
        durationSeconds: Int,
    ): List<SongRecognitionResult> {
        val samples = PlaybackAudioCapture.capture(context, resultCode, data, durationSeconds)
        return recognizePcm(samples, durationSeconds)
    }

    override fun close() {
        fingerprintRuntime.close()
    }

    @SuppressLint("MissingPermission")
    private suspend fun capture(durationSeconds: Int): FloatArray = withContext(Dispatchers.IO) {
        val channel = AudioFormat.CHANNEL_IN_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minimum = AudioRecord.getMinBufferSize(SampleRate, channel, encoding)
        if (minimum <= 0) throw IOException("当前设备不支持听歌识曲所需的 8 kHz 录音")
        val recorder = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SampleRate)
                    .setChannelMask(channel)
                    .setEncoding(encoding)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(minimum * 2, 4_096))
            .build()
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            throw IOException("麦克风初始化失败")
        }

        val target = durationSeconds * SampleRate
        val pcm = ShortArray(target)
        var offset = 0
        try {
            recorder.startRecording()
            while (offset < target) {
                // Non-blocking reads + cancellation checks so "stop" stops the
                // microphone immediately instead of after the full duration.
                currentCoroutineContext().ensureActive()
                val count = recorder.read(pcm, offset, minOf(2_048, target - offset), AudioRecord.READ_NON_BLOCKING)
                if (count < 0) throw IOException("录音读取失败：$count")
                if (count == 0) {
                    delay(20)
                    continue
                }
                offset += count
            }
        } finally {
            runCatching { recorder.stop() }
            recorder.release()
        }
        if (offset < SampleRate) throw IOException("没有收到足够的麦克风音频")
        FloatArray(offset) { pcm[it] / 32768f }
    }

    private suspend fun match(fingerprint: String, durationSeconds: Int): List<SongRecognitionResult> =
        withContext(Dispatchers.IO) {
            if (fingerprint.isBlank()) throw IOException("音频指纹为空")
            // The fingerprint is derived from microphone/ambient audio, so it
            // must not travel in a GET query string (URLs land in server and
            // proxy logs). Send it as a POST form body; only if the endpoint
            // rejects the method outright (404/405 = POST not supported) fall
            // back to the legacy GET form so recognition keeps working.
            // NOTE: POST acceptance is unverified on-device; the fallback
            // is the safety net. It also fires when POST returns HTTP 200
            // with an error code in the body (the endpoint rejecting the
            // form), not only on 404/405.
            val params = listOf(
                "sessionId" to java.util.UUID.randomUUID().toString().replace("-", ""),
                "algorithmCode" to "shazam_v2",
                "duration" to durationSeconds.toString(),
                "rawdata" to fingerprint,
                "times" to "1",
                "decrypt" to "1",
            )
            val endpoint = "https://interface.music.163.com/api/music/audio/match"
            val postRequest = Request.Builder()
                .url(endpoint)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android) MeloX/1.0")
                .post(
                    okhttp3.FormBody.Builder()
                        .apply { params.forEach { (name, value) -> add(name, value) } }
                        .build(),
                )
                .build()
            var (httpCode, bodyText) = executeMatch(postRequest)
            val postRejected = httpCode == 404 || httpCode == 405 ||
                (httpCode in 200..299 && matchErrorCode(bodyText) != null)
            if (postRejected) {
                val getUrl = endpoint.toHttpUrl().newBuilder()
                    .apply { params.forEach { (name, value) -> addQueryParameter(name, value) } }
                    .build()
                val getRequest = Request.Builder()
                    .url(getUrl)
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android) MeloX/1.0")
                    .get()
                    .build()
                val fallback = executeMatch(getRequest)
                httpCode = fallback.first
                bodyText = fallback.second
            }
            if (httpCode !in 200..299) throw IOException("听歌识曲请求失败：HTTP $httpCode")
            val root = JSONObject(bodyText)
            if (root.optInt("code", 200) != 200) {
                throw IOException(root.optString("message").ifBlank { "网易云听歌识曲服务返回错误" })
            }
            val candidates = root.optJSONObject("data")?.optJSONArray("result") ?: JSONArray()
            buildList {
                val seen = mutableSetOf<Long>()
                for (index in 0 until candidates.length()) {
                    val candidate = candidates.optJSONObject(index) ?: continue
                    val song = parseSong(candidate.optJSONObject("song")) ?: continue
                    if (!seen.add(song.id)) continue
                    add(SongRecognitionResult(song, candidate.optLong("startTime", 0L).coerceAtLeast(0L)))
                }
            }
        }

    /**
     * Non-200 `code` in a match response body, or null when the body is a
     * success payload. Unparseable bodies count as rejection (the POST
     * form was not understood), so the GET fallback still gets a chance.
     */
    private fun matchErrorCode(bodyText: String): Int? {
        val root = runCatching { JSONObject(bodyText) }.getOrNull() ?: return -1
        val code = root.optInt("code", 200)
        return if (code == 200) null else code
    }

    private fun executeMatch(request: Request): Pair<Int, String> =
        httpClient.newCall(request).execute().use { response ->
            response.code to response.body.string()
        }

    private fun parseSong(value: JSONObject?): SearchSong? {
        value ?: return null
        val id = value.optLong("id", -1L)
        if (id <= 0L) return null
        val album = value.optJSONObject("al") ?: value.optJSONObject("album")
        val artwork = album?.optString("picUrl")
            ?.takeIf(String::isNotBlank)
            ?: album?.optString("blurPicUrl")?.takeIf(String::isNotBlank)
            ?: value.optString("picUrl").takeIf(String::isNotBlank)
        val artistArray = value.optJSONArray("ar") ?: value.optJSONArray("artists") ?: JSONArray()
        val artists = buildList {
            for (index in 0 until artistArray.length()) {
                artistArray.optJSONObject(index)?.optString("name")?.takeIf(String::isNotBlank)?.let(::add)
            }
        }.joinToString(" / ").ifBlank { "未知歌手" }
        val artistId = if (artistArray.length() > 0) artistArray.optJSONObject(0)?.optLong("id")?.takeIf { it > 0 } else null
        val albumId = album?.optLong("id")?.takeIf { it > 0 }
        return SearchSong(
            id = id,
            name = value.optString("name").ifBlank { "未知歌曲" },
            artists = artists,
            album = album?.optString("name").orEmpty(),
            albumId = albumId,
            artistId = artistId,
            artworkUrl = artwork?.replace("http://", "https://"),
            durationMs = value.optLong("dt", value.optLong("duration", 0L)).coerceAtLeast(0L),
        )
    }
}

private class FingerprintRuntime(private val context: Context) {
    private val generationMutex = Mutex()
    private var webView: WebView? = null

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    suspend fun generate(samples: FloatArray): String = generationMutex.withLock {
        // Hard timeout: a JS runtime that never calls back must not hold the
        // mutex (and block every later recognition) forever. On timeout the
        // WebView is destroyed and rebuilt on the next attempt.
        val result = withTimeoutOrNull(FINGERPRINT_TIMEOUT_MS) {
            generateOnce(samples)
        }
        if (result == null) {
            destroyWebView()
            throw IOException("音频指纹生成超时，请重试")
        }
        result
    }

    private fun destroyWebView() {
        val view = webView ?: return
        webView = null
        view.post {
            view.stopLoading()
            view.removeJavascriptInterface("MeloXNative")
            view.destroy()
        }
    }

    private suspend fun generateOnce(samples: FloatArray): String =
        withContext(Dispatchers.Main) {
            val bytes = ByteBuffer.allocate(samples.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            samples.forEach(bytes::putFloat)
            val pcm = Base64.encodeToString(bytes.array(), Base64.NO_WRAP)
            suspendCancellableCoroutine { continuation ->
                val completed = AtomicBoolean(false)
                val runtimeView = webView ?: WebView(context).also {
                    it.settings.javaScriptEnabled = true
                    it.settings.allowFileAccess = true
                    webView = it
                }
                fun finish(result: Result<String>) {
                    if (!completed.compareAndSet(false, true)) return
                    runtimeView.post {
                        runtimeView.stopLoading()
                        runtimeView.removeJavascriptInterface("MeloXNative")
                    }
                    result.onSuccess(continuation::resume).onFailure(continuation::resumeWithException)
                }
                continuation.invokeOnCancellation {
                    if (completed.compareAndSet(false, true)) runtimeView.post {
                        runtimeView.stopLoading()
                        runtimeView.removeJavascriptInterface("MeloXNative")
                    }
                }
                runtimeView.addJavascriptInterface(object {
                    @JavascriptInterface fun onFingerprint(value: String) = finish(
                        if (value.isBlank()) Result.failure(IOException("音频指纹生成失败")) else Result.success(value),
                    )
                    @JavascriptInterface fun onError(message: String) = finish(
                        Result.failure(IOException("音频指纹生成失败：$message")),
                    )
                }, "MeloXNative")
                runtimeView.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) {
                        val script = """
                        (async function() {
                          try {
                            const bytes = Uint8Array.from(atob('$pcm'), c => c.charCodeAt(0));
                            const input = new Float32Array(bytes.buffer, bytes.byteOffset, Math.floor(bytes.byteLength / 4));
                            const result = await GenerateFP(input);
                            MeloXNative.onFingerprint(String(result || ''));
                          } catch (error) {
                            MeloXNative.onError(String(error && (error.stack || error.message) || error));
                          }
                        })();
                        """.trimIndent()
                        view.evaluateJavascript(script, null)
                    }
                }
                runtimeView.loadUrl("file:///android_asset/AudioFingerprint/runtime.html")
            }
        }

    fun close() = destroyWebView()

    private companion object {
        const val FINGERPRINT_TIMEOUT_MS = 20_000L
    }
}
