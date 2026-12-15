package com.lladlam.melox.ui.player

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import com.lladlam.melox.core.account.NeteaseSessionStore
import com.lladlam.melox.core.autosync.AutoSyncCoordinator
import com.lladlam.melox.core.download.MeloXDownloadStore
import com.lladlam.melox.core.download.MeloXProviderDownloadStore
import com.lladlam.melox.core.network.MeloXNetworkAvailability
import com.lladlam.melox.core.lyrics.LyricSource
import com.lladlam.melox.core.lyrics.LyricTranslationDecision
import com.lladlam.melox.core.lyrics.LyricTranslationPolicy
import com.lladlam.melox.core.lyrics.LyricsDocument
import com.lladlam.melox.core.lyrics.MeloXLyricPreference
import com.lladlam.melox.core.lyrics.withoutPlaceholderLyrics
import com.lladlam.melox.core.lyrics.MeloXLyricScript
import com.lladlam.melox.core.lyrics.MeloXLyricScriptConverter
import com.lladlam.melox.core.lyrics.LyricTimelineProcessor
import com.lladlam.melox.core.lyrics.AmlldbLyricQuery
import com.lladlam.melox.core.lyrics.AmlldbLyricsClient
import com.lladlam.melox.core.lyrics.BoundLyricSource
import com.lladlam.melox.core.lyrics.LyricBinding
import com.lladlam.melox.core.lyrics.LyricBindingStore
import com.lladlam.melox.core.lyrics.LyricRecognitionStore
import com.lladlam.melox.core.lyrics.RecognizedLyricTrack
import com.lladlam.melox.core.model.SearchSong
import com.lladlam.melox.core.music.model.MusicAlbumRef
import com.lladlam.melox.core.music.model.MusicArtistRef
import com.lladlam.melox.core.music.model.MusicResourceId
import com.lladlam.melox.core.music.model.AudioQualityTier
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.core.music.model.PlaybackResolution
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.music.provider.LyricsCapability
import com.lladlam.melox.core.music.provider.MeloXMusicProviders
import com.lladlam.melox.core.music.provider.PlaybackCapability
import com.lladlam.melox.core.music.provider.SearchCapability
import com.lladlam.melox.core.provider.bilibili.BilibiliLyricAlignment
import com.lladlam.melox.core.provider.bilibili.BilibiliLyricSourceResult
import com.lladlam.melox.core.provider.bilibili.BilibiliTitleCandidate
import com.lladlam.melox.core.provider.bilibili.BilibiliPlaybackAssociation
import com.lladlam.melox.core.provider.bilibili.BilibiliPlaybackAssociationStore
import com.lladlam.melox.core.provider.bilibili.BilibiliProvider
import com.lladlam.melox.core.provider.local.LocalMusicRepository
import com.lladlam.melox.core.recognition.SongRecognitionClient
import com.lladlam.melox.playback.LxUserPlaybackResolver
import com.lladlam.melox.core.network.NeteaseSearchClient
import com.lladlam.melox.playback.PlaybackTrackIdentity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.random.Random
import okhttp3.Request
import java.io.File
import com.lladlam.melox.ui.settings.MeloXSettingsRuntime
import com.lladlam.melox.ui.settings.MeloXSettingsPreferences

/**
 * Single Now Playing lyric data entry point for every visual lyric style.
 *
 * Provider/network work is never performed by the rendering frame loop. The
 * loader owns in-flight work as well as the small LRU cache, so metadata updates
 * cannot cancel and restart the same lyric download/decryption while the renderer
 * is already animating. Apple Music / EVA / TextPV / Skyline all receive the same
 * stable [LyricsDocument] instance for one media identity.
 */
private const val AutomaticSelectionCacheVersion = 7

internal object MeloXProviderLyricsLoader {
    private const val MaxCachedDocuments = 24
    private const val TotalLoadTimeoutMs = 45_000L

    /**
     * How long a line-timed current-provider lyric waits for an authored
     * word-timed AMLL lyric before falling back. Short on purpose: AMLL mirror
     * lookups usually answer in well under a second, so this only covers the
     * common case while keeping playback snappy.
     */
    private const val AmllWordTimingWindowMs = 5_000L

    /**
     * How long a slow, already-running source may still deliver word timing
     * after the first line-timed lyric was shown. QQ QRC routinely needs more
     * than the first-paint window, so the result is applied as a live upgrade.
     */
    private const val LateWordTimingWindowMs = 12_000L

    /**
     * Background budget for upgrading a line-timed document to an authored
     * word-timed AMLL one after the fast window already fell back. Longer than
     * [AmllWordTimingWindowMs] because the user already has lyrics on screen;
     * this only chases the upgrade.
     */
    private const val AmllUpgradeTimeoutMs = 15_000L

    /**
     * A late upgrade may only replace what is on screen while the track is
     * still near its start; swapping the lyric style mid-song would be
     * jarring. Panels enforce this against the live playback position when the
     * [load] upgrade callback fires, since the loader does not track position.
     */
    internal const val AmllUpgradeWindowMs = 30_000L

    /**
     * Guards the late upgrade against mismatched songs: the AMLL document must
     * not describe a very different track than the one it would replace.
     */
    private const val AmllUpgradeMinLineRatio = 0.5
    private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val inFlight = mutableMapOf<String, Deferred<LyricsDocument>>()
    private var preloadJob: Job? = null
    private val recognitionInFlight = mutableSetOf<String>()

    /**
     * Negative cache for empty local-lyrics results: retryable after the TTL
     * instead of permanent, without re-broadcasting on every load meanwhile.
     */
    private val negativeCache = mutableMapOf<String, Long>()
    private const val NegativeCacheTtlMs = 30L * 60 * 1_000

    /** Upper bound for the temporary whole-track recognition download. */
    private const val MaxRecognitionAudioBytes = 64L * 1024 * 1024

    private val cache = object : LinkedHashMap<String, LyricsDocument>(MaxCachedDocuments, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LyricsDocument>?): Boolean =
            size > MaxCachedDocuments
    }

    private fun cached(key: String): LyricsDocument? = synchronized(lock) { cache[key] }

    /**
     * Binding/recognition clear generation. Folded into every cache key so
     * the settings "clear lyric bindings" entry (and per-track clear)
     * actually drops already-cached documents, and compared before
     * persisting so an in-flight load cannot resurrect a cleared binding.
     */
    private fun currentClearGeneration(context: Context): String =
        "${LyricBindingStore.generation(context)}:${LyricRecognitionStore.generation(context)}"

    private fun remember(key: String, document: LyricsDocument): LyricsDocument = synchronized(lock) {
        cache[key] = document
        document
    }

    /**
     * @param onUpgrade optional callback invoked later with a higher-quality
     *   document for the same track (today: a line-timed current-provider lyric
     *   upgraded to an authored word-timed AMLL one). Callers that can refresh
     *   their state should pass it; the fast return value is unaffected.
     */
    suspend fun load(
        context: Context,
        state: MeloXPlaybackUiState,
        onUpgrade: ((LyricsDocument) -> Unit)? = null,
    ): LyricsDocument = load(
        context = context,
        mediaId = state.mediaId,
        title = state.title,
        artist = state.artist,
        album = state.album,
        artworkUrl = state.artworkUrl,
        durationMs = state.durationMs,
        onUpgrade = onUpgrade,
    )

    /**
     * Value-based variant used by system lyrics and the floating overlay. It
     * shares the exact provider matching, fallbacks and cache with the in-app
     * lyrics panel so every source gets identical lyrics.
     */
    suspend fun load(
        context: Context,
        mediaId: String?,
        title: String,
        artist: String,
        album: String,
        artworkUrl: String?,
        durationMs: Long,
        onUpgrade: ((LyricsDocument) -> Unit)? = null,
    ): LyricsDocument {
        val appContext = context.applicationContext
        LyricOffsetContext.register(appContext)
        val resolvedMediaId = mediaId?.takeIf(String::isNotBlank)
            ?: return LyricsDocument(emptyList())
        val resourceId = PlaybackTrackIdentity.decode(resolvedMediaId)
            ?: return LyricsDocument(emptyList())
        // Lyrics saved with the download are the offline source of truth:
        // use them immediately with no network, and as a fallback when the
        // online pipeline comes back empty.
        val downloadedLyrics = downloadedLyrics(appContext, resourceId)
        if (downloadedLyrics != null && !MeloXNetworkAvailability.isOnline(appContext)) {
            return scripted(downloadedLyrics)
        }
        // Every source — built-in or plugin — now flows through the same cached
        // pipeline below, so translation policy, script conversion and AutoSync
        // scheduling apply uniformly.
        val localRecord = if (resourceId.sourceId.builtIn == MusicSource.Local) {
            LocalMusicRepository(appContext).track(resourceId.value)
        } else null
        // Local files respect the automatic-lyrics switch like every other
        // source: with it off, the local title/artist are never sent to
        // cross-source search; only cached/recognized-id lyrics are used.
        val auto = MeloXSettingsRuntime.automaticLyricSelectionEnabled
        val bilibiliAlignment = resourceId.sourceId.builtIn == MusicSource.Bilibili &&
            MeloXSettingsPreferences.boolean(appContext, "bilibili_lyric_audio_alignment", false)
        val binding = if (auto && MeloXSettingsRuntime.lyricStrongBindingEnabled) {
            LyricBindingStore.read(appContext, resourceId)
        } else null
        val preference = requestedLyricPreference()
        val clearGeneration = currentClearGeneration(appContext)
        val cacheKey = lyricCacheKey(
            resourceId = resourceId,
            title = title,
            artist = artist,
            durationMs = durationMs,
            automaticSelection = auto,
            bilibiliAlignment = bilibiliAlignment,
            binding = binding,
            preference = preference,
            clearGeneration = clearGeneration,
        )
        cached(cacheKey)?.let { hit ->
            // Queue preloading caches line-timed documents before any caller asks
            // for upgrades. Returning straight here would permanently suppress
            // AutoSync for the track, so a cache hit still gets its pass.
            if (onUpgrade != null) {
                val snapshot = LyricTrackSnapshot(
                    resourceId = resourceId,
                    title = localRecord?.recognizedTitle ?: localRecord?.title ?: title,
                    artist = localRecord?.recognizedArtist ?: localRecord?.artist ?: artist,
                    album = localRecord?.recognizedAlbum ?: localRecord?.album ?: album,
                    artworkUrl = localRecord?.recognizedArtworkUrl ?: localRecord?.artworkUri ?: artworkUrl,
                    durationMs = durationMs,
                    automaticSelection = auto,
                    bilibiliAlignment = bilibiliAlignment,
                    binding = binding,
                    preference = preference,
                    clearGeneration = clearGeneration,
                )
                scheduleCachedUpgrade(appContext, cacheKey, snapshot, hit, onUpgrade)
            }
            return scripted(hit)
        }

        // Snapshot Compose/player state before handing work to the IO scope. This
        // avoids reading rapidly changing snapshot state from the worker thread.
        val snapshot = LyricTrackSnapshot(
            resourceId = resourceId,
            title = localRecord?.recognizedTitle ?: localRecord?.title ?: title,
            artist = localRecord?.recognizedArtist ?: localRecord?.artist ?: artist,
            album = localRecord?.recognizedAlbum ?: localRecord?.album ?: album,
            artworkUrl = localRecord?.recognizedArtworkUrl ?: localRecord?.artworkUri ?: artworkUrl,
            durationMs = durationMs,
            automaticSelection = auto,
            bilibiliAlignment = bilibiliAlignment,
            binding = binding,
            preference = preference,
            clearGeneration = clearGeneration,
        )
        val loaded = loadSnapshot(appContext, cacheKey, snapshot, onUpgrade)
        return if (loaded.lines.isEmpty() && downloadedLyrics != null) {
            scripted(downloadedLyrics)
        } else {
            loaded
        }
    }

    private fun downloadedLyrics(
        context: Context,
        resourceId: MusicResourceId,
    ): LyricsDocument? = runCatching {
        if (resourceId.sourceId.builtIn == MusicSource.Netease) {
            resourceId.value.toLongOrNull()?.let { MeloXDownloadStore.get(context).localLyrics(it) }
        } else {
            MeloXProviderDownloadStore.get(context).localLyrics(resourceId)
        }
    }.getOrNull()?.takeIf { it.lines.isNotEmpty() }

    fun preloadQueue(context: Context, state: MeloXPlaybackUiState, count: Int = 2) {
        val appContext = context.applicationContext
        LyricOffsetContext.register(appContext)
        // Preload only when automatic lyric selection is enabled, only the
        // next two queue entries, and only via the current provider /
        // AMLL-by-id (see loadPreloadDocument). Unplayed tracks are not
        // broadcast to cross-source search.
        if (!MeloXSettingsRuntime.automaticLyricSelectionEnabled) {
            preloadJob?.cancel()
            return
        }
        val snapshots = state.queue
            .drop((state.currentIndex + 1).coerceAtLeast(0))
            .take(count.coerceIn(0, 2))
            .mapNotNull { entry ->
                val resourceId = PlaybackTrackIdentity.decode(entry.mediaId) ?: return@mapNotNull null
                if (resourceId.sourceId.builtIn == null) return@mapNotNull null
                // Bilibili has no own lyric catalog; matching it is cross-source
                // search, which preload must not do.
                if (resourceId.sourceId.builtIn == MusicSource.Bilibili) return@mapNotNull null
                LyricTrackSnapshot(
                    resourceId = resourceId,
                    title = entry.title,
                    artist = entry.artist,
                    album = "",
                    artworkUrl = entry.artworkUrl,
                    durationMs = entry.durationMs,
                    automaticSelection = true,
                    bilibiliAlignment = false,
                    binding = null,
                    currentSourceOnly = true,
                    clearGeneration = currentClearGeneration(appContext),
                )
            }
            .distinctBy { "${it.resourceId.sourceId.value}:${it.resourceId.value}" }
        preloadJob?.cancel()
        if (snapshots.isEmpty()) return
        preloadJob = workerScope.launch {
            for (snapshot in snapshots) {
                val cacheKey = snapshot.cacheKey()
                if (cached(cacheKey) == null) {
                    runCatching { loadSnapshot(appContext, cacheKey, snapshot) }
                }
            }
        }
    }

    private suspend fun loadSnapshot(
        appContext: Context,
        cacheKey: String,
        snapshot: LyricTrackSnapshot,
        onUpgrade: ((LyricsDocument) -> Unit)? = null,
    ): LyricsDocument {
        cached(cacheKey)?.let { hit ->
            if (onUpgrade != null) {
                scheduleCachedUpgrade(appContext, cacheKey, snapshot, hit, onUpgrade)
            }
            return scripted(hit)
        }
        // Empty local results are negatively cached with a TTL for
        // non-interactive callers (preload/system/floating). The in-app panel
        // (onUpgrade != null) always retries, so the result is never permanent.
        if (onUpgrade == null && snapshot.resourceId.sourceId.builtIn == MusicSource.Local) {
            val negativeUntil = synchronized(lock) { negativeCache[cacheKey] }
            if (negativeUntil != null && SystemClock.elapsedRealtime() < negativeUntil) {
                return LyricsDocument(emptyList())
            }
        }
        val deferred = synchronized(lock) {
            cache[cacheKey]?.let { return scripted(it) }
            inFlight[cacheKey] ?: workerScope.async {
                LyricTimelineProcessor.process(loadDocument(appContext, snapshot, onUpgrade).withoutPlaceholderLyrics()).also { document ->
                    if (document.lines.isNotEmpty()) {
                        remember(cacheKey, document)
                        synchronized(lock) { negativeCache.remove(cacheKey) }
                    } else if (snapshot.resourceId.sourceId.builtIn == MusicSource.Local) {
                        synchronized(lock) {
                            negativeCache[cacheKey] =
                                SystemClock.elapsedRealtime() + NegativeCacheTtlMs
                        }
                    }
                }
            }.also { created ->
                inFlight[cacheKey] = created
                created.invokeOnCompletion {
                    synchronized(lock) {
                        if (inFlight[cacheKey] === created) inFlight.remove(cacheKey)
                    }
                }
            }
        }
        val document = withTimeoutOrNull(TotalLoadTimeoutMs) { deferred.await() } ?: run {
            deferred.cancel()
            synchronized(lock) {
                if (inFlight[cacheKey] === deferred) inFlight.remove(cacheKey)
            }
            Log.w("MeloXLyricsAuto", "Lyrics load timed out for $cacheKey")
            throw java.io.IOException("歌词加载超时")
        }
        // Recognition is a cross-source identity lookup (audio fingerprint
        // sent out, NetEase/QQ/AMLL queried): it obeys the automatic
        // selection switch like every other cross-source path, in addition
        // to its own opt-in.
        if (document.lines.isEmpty() && onUpgrade != null &&
            snapshot.automaticSelection &&
            MeloXSettingsPreferences.boolean(appContext, "lyrics_recognition_fallback", false)
        ) {
            scheduleRecognitionFallback(appContext, cacheKey, snapshot, onUpgrade)
        }
        if (onUpgrade != null) {
            val trackKey = "${snapshot.resourceId.sourceId.value}:${snapshot.resourceId.value}"
            // A timeline generated on an earlier visit is reused with no model
            // work at all; generation only starts when nothing is stored.
            val stored = runCatching {
                AutoSyncCoordinator.applyStored(appContext, document, trackKey)
            }.getOrNull()
            val amllJob = scheduleWordTimingUpgrade(appContext, cacheKey, snapshot, stored ?: document, onUpgrade)
            if (stored != null) {
                remember(cacheKey, stored)
            } else {
                scheduleAutoSyncUpgrade(appContext, cacheKey, trackKey, document, amllJob, onUpgrade)
            }
            return scripted(stored ?: document)
        }
        return scripted(document)
    }

    /**
     * Generates a real word-level timeline locally when the provider only gave
     * line timing, then hands it to [onUpgrade] exactly like the AMLL path.
     *
     * Authored AMLL timing always wins: this waits for [amllJob] first and
     * re-checks the cache, so a successful AMLL upgrade always suppresses
     * generation. Every failure (no model, no cached audio, infeasible
     * alignment) simply leaves the line-timed document on screen.
     */
    /**
     * Last-resort lyrics lookup: when every provider/search returned nothing,
     * sample two random 3-second windows while the track is playing, run the
     * NetEase fingerprint recognizer, then use the recognized NetEase id to
     * fetch lyrics. This is intentionally asynchronous: the empty lyric page
     * is shown immediately, and [onUpgrade] supplies the result when ready.
     */
    private suspend fun scheduleRecognitionFallback(
        appContext: Context,
        cacheKey: String,
        snapshot: LyricTrackSnapshot,
        onUpgrade: (LyricsDocument) -> Unit,
    ) {
        val trackKey = "${snapshot.resourceId.sourceId.value}:${snapshot.resourceId.value}"
        synchronized(lock) {
            if (!recognitionInFlight.add(trackKey)) return
        }
        workerScope.launch {
            var tempFile: File? = null
            try {
                val stored = LyricRecognitionStore.read(appContext, snapshot.resourceId)
                val storedDurationMismatch = stored != null &&
                    stored.durationMs > 0L &&
                    snapshot.durationMs > 0L &&
                    abs(stored.durationMs - snapshot.durationMs) >
                        maxOf(30_000L, snapshot.durationMs / 5L)
                if (stored != null && autoSyncIsCurrent(trackKey)) {
                    Log.i(
                        "MeloXLyricsRecognition",
                        "persisted id=${stored.neteaseId} name=${stored.title} artist=${stored.artists} " +
                            "duration=${stored.durationMs} audio=${snapshot.durationMs} mismatch=$storedDurationMismatch",
                    )
                    val storedDocument = if (storedDurationMismatch) null else resolveRecognizedLyrics(
                        appContext,
                        stored.toSearchSong(),
                        snapshot,
                    )
                    if (storedDocument != null) {
                        val processed = LyricTimelineProcessor.process(storedDocument)
                            .withoutPlaceholderLyrics()
                            .copy(recognitionFallback = true)
                        if (processed.lines.size > 2 &&
                            snapshot.clearGeneration == currentClearGeneration(appContext)
                        ) {
                            remember(cacheKey, processed)
                            Log.i(
                                "MeloXLyricsRecognition",
                                "applied persisted lyrics lines=${processed.lines.size}",
                            )
                            withContext(Dispatchers.Main.immediate) { onUpgrade(scripted(processed)) }
                            return@launch
                        }
                    }
                }
                val prepared = prepareRecognitionAudio(appContext, snapshot)
                    ?: return@launch
                val uri = prepared.uri
                tempFile = prepared.file
                val audioDurationMs = prepared.durationMs.coerceAtLeast(snapshot.durationMs)
                Log.i("MeloXLyricsRecognition", "decoded audio duration=${audioDurationMs}ms")
                val client = SongRecognitionClient(appContext)
                val recognized = mutableListOf<SearchSong>()
                try {
                    // Two independent random 3-second windows from the actual
                    // audio file. Nothing is recorded through the microphone.
                    repeat(2) { attempt ->
                        if (autoSyncIsCurrent(trackKey).not()) return@launch
                        val maxStart = (audioDurationMs - 3_000L).coerceAtLeast(0L)
                        val start = if (maxStart > 0L) Random.nextLong(0L, maxStart + 1L) else 0L
                        Log.i(
                            "MeloXLyricsRecognition",
                            "segment ${attempt + 1} start=${start}ms duration=3000ms",
                        )
                        val threeSecond = runCatching {
                            client.recognizeLocalAt(uri, audioDurationMs, start, seconds = 3)
                        }
                            .onFailure { Log.w("MeloXLyricsRecognition", "segment ${attempt + 1} 3s failed: ${it.message}") }
                            .getOrDefault(emptyList())
                        Log.i(
                            "MeloXLyricsRecognition",
                            "segment ${attempt + 1} 3s results=${threeSecond.size} " +
                                threeSecond.joinToString { "${it.song.name}/${it.song.id}" },
                        )
                        if (threeSecond.isNotEmpty()) {
                            threeSecond.mapTo(recognized) { it.song }
                        } else {
                            // Covers/remixes often need more than a 3-second
                            // fingerprint. Retry the same window with 9 seconds.
                            val nineStart = start.coerceAtMost((snapshot.durationMs - 9_000L).coerceAtLeast(0L))
                            val nineSecond = runCatching {
                                client.recognizeLocalAt(uri, snapshot.durationMs, nineStart, seconds = 9)
                            }
                                .onFailure { Log.w("MeloXLyricsRecognition", "segment ${attempt + 1} 9s failed: ${it.message}") }
                                .getOrDefault(emptyList())
                            Log.i(
                                "MeloXLyricsRecognition",
                                "segment ${attempt + 1} 9s fallback results=${nineSecond.size} " +
                                    nineSecond.joinToString { "${it.song.name}/${it.song.id}" },
                            )
                            nineSecond.mapTo(recognized) { it.song }
                        }
                    }
                } finally {
                    client.close()
                }
                val song = recognized
                    .groupingBy { it.id }
                    .eachCount()
                    .maxByOrNull { it.value }
                    ?.key
                    ?.let { id -> recognized.firstOrNull { it.id == id } }
                    ?: return@launch
                Log.i(
                    "MeloXLyricsRecognition",
                    "recognized id=${song.id} name=${song.name} artist=${song.artists}",
                )
                if (snapshot.clearGeneration != currentClearGeneration(appContext)) return@launch
                LyricRecognitionStore.write(
                    appContext,
                    snapshot.resourceId,
                    RecognizedLyricTrack(
                        neteaseId = song.id,
                        title = song.name,
                        artists = song.artists,
                        album = song.album,
                        artworkUrl = song.artworkUrl,
                        durationMs = song.durationMs,
                    ),
                )
                val document = resolveRecognizedLyrics(appContext, song, snapshot)
                    ?: return@launch
                val processed = LyricTimelineProcessor.process(document)
                    .withoutPlaceholderLyrics()
                    .copy(recognitionFallback = true)
                if (processed.lines.isEmpty()) return@launch
                if (autoSyncIsCurrent(trackKey).not()) return@launch
                remember(cacheKey, processed)
                Log.i(
                    "MeloXLyricsRecognition",
                    "applied recognized lyrics lines=${processed.lines.size}",
                )
                withContext(Dispatchers.Main.immediate) { onUpgrade(scripted(processed)) }
            } finally {
                tempFile?.delete()
                synchronized(lock) { recognitionInFlight.remove(trackKey) }
            }
        }
    }

    private suspend fun autoSyncIsCurrent(trackKey: String): Boolean =
        com.lladlam.melox.core.autosync.AutoSyncPlaybackBridge.isCurrentTrack?.invoke(trackKey) != false

    /**
     * Local tracks are already files. Streaming tracks are resolved through the
     * active provider and downloaded once to a temporary cache file so both
     * random segments come from the exact same audio.
     */
    private data class PreparedRecognitionAudio(
        val uri: Uri,
        val file: File?,
        val durationMs: Long,
    )

    private suspend fun prepareRecognitionAudio(
        appContext: Context,
        snapshot: LyricTrackSnapshot,
    ): PreparedRecognitionAudio? {
        if (snapshot.resourceId.sourceId.builtIn == MusicSource.Local) {
            val record = LocalMusicRepository(appContext).track(snapshot.resourceId.value) ?: return null
            val uri = Uri.parse(record.contentUri)
            return PreparedRecognitionAudio(
                uri = uri,
                file = null,
                durationMs = mediaDurationMs(appContext, uri).takeIf { it > 0L } ?: record.durationMs,
            )
        }
        val provider = runCatching {
            MeloXMusicProviders.create(appContext).require(
                snapshot.resourceId.sourceId.builtIn ?: return null,
            )
        }.getOrNull() as? PlaybackCapability ?: return null
        val track = MusicTrack(
            id = snapshot.resourceId,
            title = snapshot.title,
            artists = listOf(MusicArtistRef(name = snapshot.artist.ifBlank { "未知歌手" })),
            album = snapshot.album.takeIf(String::isNotBlank)?.let { MusicAlbumRef(name = it, artworkUrl = snapshot.artworkUrl) },
            artworkUrl = snapshot.artworkUrl,
            durationMs = snapshot.durationMs.takeIf { it > 0L },
        )
        val resolution = runCatching {
            provider.resolvePlayback(track, AudioQualityTier.Standard)
        }.getOrNull() ?: return null
        val url = when (resolution) {
            is PlaybackResolution.Playable -> resolution.url to resolution.requestHeaders
            is PlaybackResolution.Preview -> resolution.url to emptyMap()
            else -> return null
        }
        val file = File.createTempFile("melox-lyric-recognition-", ".audio", appContext.cacheDir)
        val request = Request.Builder().url(url.first).apply {
            url.second.forEach { (name, value) -> header(name, value) }
        }.get().build()
        val downloaded = runCatching {
            com.lladlam.melox.core.network.MeloXHttpClient.shared.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("audio HTTP ${response.code}")
                val body = response.body ?: error("audio response body empty")
                // Hard cap: a streamed track must never fill the cache dir.
                // Standard-quality audio is a few MB; even lossless stays
                // well under this. Reject on the declared length first,
                // then enforce while streaming (chunked / lying servers).
                if (body.contentLength() > MaxRecognitionAudioBytes) {
                    error("audio too large: ${body.contentLength()} bytes")
                }
                body.byteStream().use { input ->
                    file.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            total += read
                            if (total > MaxRecognitionAudioBytes) {
                                error("audio exceeds $MaxRecognitionAudioBytes bytes")
                            }
                            output.write(buffer, 0, read)
                        }
                    }
                }
            }
            file
        }.onFailure {
            file.delete()
            Log.w("MeloXLyricsRecognition", "audio download failed: ${it.message}")
        }.getOrNull() ?: return null
        val uri = Uri.fromFile(downloaded)
        Log.i("MeloXLyricsRecognition", "audio file=${downloaded.length()} bytes")
        return PreparedRecognitionAudio(
            uri = uri,
            file = downloaded,
            durationMs = mediaDurationMs(appContext, uri).takeIf { it > 0L } ?: snapshot.durationMs,
        )
    }

    private fun mediaDurationMs(context: Context, uri: Uri): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
                ?: 0L
        } catch (_: Throwable) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }

    private suspend fun resolveRecognizedLyrics(
        appContext: Context,
        song: SearchSong,
        snapshot: LyricTrackSnapshot,
    ): LyricsDocument? {
        val registry = MeloXMusicProviders.create(appContext)
        val amllDocument = runCatching {
            AmlldbLyricsClient().lyrics(song.id, snapshot.preference)
        }.onFailure {
            Log.w("MeloXLyricsRecognition", "AMLL lookup failed: ${it.message}")
        }.getOrNull()?.takeIf { it.lines.isNotEmpty() }
        val qqDocument = runCatching {
            val qq = registry.require(MusicSource.QQMusic)
            val search = qq as? SearchCapability
            val lyrics = qq as? LyricsCapability
            if (search == null || lyrics == null) return@runCatching null
            val query = listOf(song.name, song.artists)
                .filter(String::isNotBlank)
                .joinToString(" ")
            val requestedTitle = BilibiliLyricAlignment.normalize(song.name)
            val requestedArtist = BilibiliLyricAlignment.normalize(song.artists)
            val matches = search.searchSongs(query, 1, 12).items
            // Strict: title + artist + duration must agree. No title-only
            // fallback — a recognized identity must not bind to a same-title
            // recording by another artist.
            val track = matches.firstOrNull { candidate ->
                val title = BilibiliLyricAlignment.normalize(candidate.title)
                val artist = BilibiliLyricAlignment.normalize(candidate.artistText)
                val candidateDuration = candidate.durationMs
                requestedTitle.isNotBlank() && requestedArtist.isNotBlank() &&
                    (title == requestedTitle || title.contains(requestedTitle)) &&
                    artist.isNotBlank() &&
                    (artist.contains(requestedArtist) || requestedArtist.contains(artist)) &&
                    (song.durationMs <= 0L || candidateDuration == null ||
                        kotlin.math.abs(candidateDuration - song.durationMs) <= 8_000L)
            }
            Log.i(
                "MeloXLyricsRecognition",
                "QQ query=$query matches=${matches.size} selected=${track?.title}",
            )
            track?.let { lyrics.lyrics(it).takeIf { doc -> doc.lines.isNotEmpty() } }
        }.onFailure {
            Log.w("MeloXLyricsRecognition", "QQ lookup failed: ${it.message}")
        }.getOrNull()
        val neteaseDocument = runCatching {
            val provider = registry.require(MusicSource.Netease)
            (provider as? LyricsCapability)?.lyrics(song.asNeteaseTrack())
        }.onFailure {
            Log.w("MeloXLyricsRecognition", "NetEase lookup failed: ${it.message}")
        }.getOrNull()?.takeIf { it.lines.isNotEmpty() }
        val selectedDocument = selectAutomaticLyrics(
            listOfNotNull(
                amllDocument?.let { AutoLyricCandidate(0, it) },
                qqDocument?.let { AutoLyricCandidate(1, it) },
                neteaseDocument?.let { AutoLyricCandidate(2, it) },
            ),
        ) ?: return null
        Log.i(
            "MeloXLyricsRecognition",
            "sources amll=${amllDocument?.lines?.size ?: 0} " +
                "qq=${qqDocument?.lines?.size ?: 0} " +
                "netease=${neteaseDocument?.lines?.size ?: 0} " +
                "selected=${selectedDocument.source.name}",
        )
        return selectedDocument
    }

    private fun SearchSong.asNeteaseTrack(): MusicTrack = MusicTrack(
        id = MusicResourceId(MusicSource.Netease, id.toString()),
        title = name,
        artists = listOf(MusicArtistRef(name = artists)),
        album = album.takeIf(String::isNotBlank)?.let { MusicAlbumRef(name = it, artworkUrl = artworkUrl) },
        artworkUrl = artworkUrl,
        durationMs = durationMs.takeIf { it > 0L },
    )

    private fun scheduleAutoSyncUpgrade(
        appContext: Context,
        cacheKey: String,
        trackKey: String,
        document: LyricsDocument,
        amllJob: Job?,
        onUpgrade: (LyricsDocument) -> Unit,
    ) {
        if (!MeloXSettingsRuntime.autoSyncWordLyricsEnabled) return
        if (document.lines.isEmpty() || hasWordTiming(document)) return
        workerScope.launch {
            amllJob?.join()
            if (!MeloXSettingsRuntime.autoSyncWordLyricsEnabled) return@launch
            // AMLL may have won the race while we waited.
            if (hasWordTiming(cached(cacheKey) ?: document)) return@launch
            val upgraded = runCatching {
                AutoSyncCoordinator.generate(appContext, document, trackKey)
            }.onFailure { Log.w("MeloXLyricsAuto", "autoSync failed for $trackKey", it) }
                .getOrNull() ?: return@launch
            // An authored upgrade or a song change may have arrived during inference.
            if (hasWordTiming(cached(cacheKey) ?: document)) return@launch
            if (com.lladlam.melox.core.autosync.AutoSyncPlaybackBridge.isCurrentTrack?.invoke(trackKey) == false) return@launch
            remember(cacheKey, upgraded)
            Log.d(
                "MeloXLyricsAuto",
                "autoSync applied lines=${upgraded.lines.size} " +
                    "wordLines=${upgraded.lines.count { it.syllables.isNotEmpty() }}",
            )
            withContext(Dispatchers.Main.immediate) { onUpgrade(scripted(upgraded)) }
        }
    }

    /**
     * AutoSync pass for a document that is already in memory.
     *
     * A stored timeline is handed to [onUpgrade] immediately; otherwise
     * generation is started (after the AMLL chase, which always wins). A
     * document that already carries word timing is left untouched.
     */
    /** Preloading only caches the fast document; the first real screen still chases AMLL. */
    private fun scheduleCachedUpgrade(
        appContext: Context,
        cacheKey: String,
        snapshot: LyricTrackSnapshot,
        document: LyricsDocument,
        onUpgrade: (LyricsDocument) -> Unit,
    ) {
        val trackKey = "${snapshot.resourceId.sourceId.value}:${snapshot.resourceId.value}"
        val stored = runCatching { AutoSyncCoordinator.applyStored(appContext, document, trackKey) }.getOrNull()
        if (stored != null) {
            remember(cacheKey, stored)
            workerScope.launch {
                withContext(Dispatchers.Main.immediate) { onUpgrade(scripted(stored)) }
            }
            return
        }
        val amllJob = scheduleWordTimingUpgrade(appContext, cacheKey, snapshot, document, onUpgrade)
        scheduleAutoSyncUpgrade(appContext, cacheKey, trackKey, document, amllJob, onUpgrade)
        // A cached document may be line-timed simply because the first fetch
        // arrived before QQ QRC did. Re-resolve once in the background so the
        // word-by-word timeline can still replace it.
        if (!hasWordTiming(document) && snapshot.automaticSelection) {
            workerScope.launch {
                runCatching { loadAutomatic(appContext, snapshot, onUpgrade) }
                    .onFailure { Log.d("MeloXLyricsAuto", "cached word-timing chase failed: ${it.message}") }
            }
        }
    }

    private fun scheduleAutoSyncIfNeeded(
        appContext: Context,
        cacheKey: String,
        trackKey: String,
        document: LyricsDocument,
        onUpgrade: (LyricsDocument) -> Unit,
    ) {
        if (document.lines.isEmpty() || hasWordTiming(document)) return
        val stored = runCatching {
            AutoSyncCoordinator.applyStored(appContext, document, trackKey)
        }.getOrNull()
        if (stored != null) {
            remember(cacheKey, stored)
            workerScope.launch {
                withContext(Dispatchers.Main.immediate) { onUpgrade(scripted(stored)) }
            }
            return
        }
        scheduleAutoSyncUpgrade(appContext, cacheKey, trackKey, document, null, onUpgrade)
    }

    /**
     * Chases an authored word-timed AMLL document in the background when the
     * fast path settled for a line-timed one. On success the better document is
     * cached for the track and handed to [onUpgrade] on the main thread so UI
     * state can be updated directly. Every guard lives inside the coroutine so
     * a cancelled or mismatched upgrade simply does nothing.
     */
    private fun scheduleWordTimingUpgrade(
        appContext: Context,
        cacheKey: String,
        snapshot: LyricTrackSnapshot,
        current: LyricsDocument,
        onUpgrade: (LyricsDocument) -> Unit,
    ): Job? {
        // Nothing to chase when the on-screen document already has word
        // timing (any source), when the track has no lyrics at all, or when
        // automatic selection is off (an explicit choice is final).
        // Cross-source search is not broadcast for word-timed tracks.
        if (current.lines.isEmpty() ||
            current.source == LyricSource.AmlL ||
            hasWordTiming(current) ||
            !snapshot.automaticSelection
        ) {
            return null
        }
        return workerScope.launch {
            val upgraded = runCatching {
                withTimeoutOrNull(AmllUpgradeTimeoutMs) {
                    loadMatchedSource(appContext, snapshot, LyricAutoSource.AmlL)
                }
            }.getOrNull()?.takeIf { resolved ->
                resolved.document.lines.isNotEmpty() && hasWordTiming(resolved.document)
            } ?: return@launch

            if (!isUpgradeCompatible(current, upgraded.document)) {
                Log.d(
                    "MeloXLyricsAuto",
                    "amllUpgrade discarded lines=${upgraded.document.lines.size} " +
                        "currentLines=${current.lines.size}",
                )
                return@launch
            }

            val processed = LyricTimelineProcessor.process(upgraded.document)
            remember(cacheKey, processed)
            Log.d(
                "MeloXLyricsAuto",
                "amllUpgrade applied lines=${processed.lines.size} " +
                    "wordLines=${processed.lines.count { it.syllables.isNotEmpty() }}",
            )
            withContext(Dispatchers.Main.immediate) { onUpgrade(scripted(processed)) }
        }
    }

    /**
     * Rejects an upgrade that looks like a different song. Line counts are the
     * cheapest stable signal: a ratio beyond [AmllUpgradeMinLineRatio] is
     * treated as a bad match rather than a legitimate timing upgrade.
     */
    private fun isUpgradeCompatible(current: LyricsDocument, upgraded: LyricsDocument): Boolean {
        if (current.lines.isEmpty()) return true
        val ratio = upgraded.lines.size.toDouble() / current.lines.size.toDouble()
        return ratio >= AmllUpgradeMinLineRatio && ratio <= (1.0 / AmllUpgradeMinLineRatio)
    }
    private fun scripted(document: LyricsDocument): LyricsDocument =
        applyLyricTranslationPreference(document, requestedLyricPreference())

    private suspend fun loadDocument(
        appContext: Context,
        snapshot: LyricTrackSnapshot,
        onUpgrade: ((LyricsDocument) -> Unit)? = null,
    ): LyricsDocument {
        if (snapshot.currentSourceOnly) return loadPreloadDocument(appContext, snapshot)
        if (snapshot.resourceId.sourceId.builtIn == MusicSource.Bilibili) {
            val policy = bilibiliLyricLoadPolicy(
                automaticSelection = snapshot.automaticSelection,
                alignmentEnabled = snapshot.bilibiliAlignment,
                durationMs = snapshot.durationMs,
            )
            if (policy.loadMatchedLyrics) return loadBilibiliMatched(appContext, snapshot)
            if (snapshot.automaticSelection) return LyricsDocument(emptyList())
        }
        if (snapshot.automaticSelection) {
            snapshot.binding?.let { binding ->
                val bound = loadBinding(appContext, binding, snapshot.preference).withoutPlaceholderLyrics()
                // Bindings created by the former source-first algorithm may
                // point at line-timed NetEase lyrics. Do not let such a stale
                // binding suppress a newly available QRC/YRC word timeline.
                if (hasWordTiming(bound)) return bound
            }
            return loadAutomatic(appContext, snapshot, onUpgrade)
        }
        return loadCurrentProvider(appContext, snapshot)
    }

    /**
     * Queue preload path: only the track's own provider and, when the track
     * already carries a platform id, the AMLL official/mirror lookup by id.
     * Unplayed queue entries are never broadcast to cross-source title/artist
     * search.
     */
    private suspend fun loadPreloadDocument(
        appContext: Context,
        snapshot: LyricTrackSnapshot,
    ): LyricsDocument {
        val current = runCatching { loadCurrentProvider(appContext, snapshot) }
            .getOrDefault(LyricsDocument(emptyList()))
            .withoutPlaceholderLyrics()
        if (hasWordTiming(current)) return current
        val query = amlldbQuery(appContext, snapshot) ?: return current
        val amll = runCatching { AmlldbLyricsClient().lyrics(query, snapshot.preference) }
            .getOrDefault(LyricsDocument(emptyList()))
            .withoutPlaceholderLyrics()
        return when {
            hasWordTiming(amll) -> amll
            current.lines.isNotEmpty() -> current
            else -> amll
        }
    }

    /**
     * Clears the persisted recognition/binding identity for one track and
     * drops its cached documents, so a wrong match can be corrected
     * immediately instead of waiting for the 30-day TTL. Entry point for
     * settings/song-action UI.
     */
    fun clearRecognitionBinding(context: Context, mediaId: String?) {
        val appContext = context.applicationContext
        val resourceId = mediaId?.let(PlaybackTrackIdentity::decode) ?: return
        LyricRecognitionStore.clear(appContext, resourceId)
        LyricBindingStore.clear(appContext, resourceId)
        synchronized(lock) {
            val prefix = "${resourceId.sourceId.value}:${resourceId.value}"
            cache.keys.filter { it.contains(prefix) }.forEach { cache.remove(it) }
            negativeCache.keys.filter { it.contains(prefix) }.forEach { negativeCache.remove(it) }
        }
    }

    private suspend fun loadBilibiliMatched(
        appContext: Context,
        snapshot: LyricTrackSnapshot,
    ): LyricsDocument = coroutineScope {
        if (snapshot.durationMs <= 0L) return@coroutineScope LyricsDocument(emptyList())
        val titleCandidates = BilibiliLyricAlignment.extractTitleCandidates(snapshot.title, snapshot.artist)
        Log.i(
            "MeloXBilibiliLyrics",
            "start id=${snapshot.resourceId.value} duration=${snapshot.durationMs} " +
                "candidates=${titleCandidates.joinToString(" | ") { candidate ->
                    candidate.title + candidate.artist?.let { " / $it" }.orEmpty()
                }}",
        )
        if (titleCandidates.isEmpty()) return@coroutineScope LyricsDocument(emptyList())
        val focusedCandidates = titleCandidates.take(6)
        val registry = MeloXMusicProviders.create(appContext)
        val neteaseProvider = registry.require(MusicSource.Netease)
        val qqProvider = registry.require(MusicSource.QQMusic)
        val neteaseSearch = neteaseProvider as? SearchCapability ?: return@coroutineScope LyricsDocument(emptyList())
        val neteaseLyrics = neteaseProvider as? LyricsCapability ?: return@coroutineScope LyricsDocument(emptyList())
        val qqSearch = qqProvider as? SearchCapability ?: return@coroutineScope LyricsDocument(emptyList())
        val qqLyrics = qqProvider as? LyricsCapability ?: return@coroutineScope LyricsDocument(emptyList())

        // Initial playback may use AMLL or QQ only. NetEase catalog lookup is
        // needed to address AMLL, but NetEase's own lyric endpoint is reserved
        // for the later three-provider duration verification.
        val qqResult = async {
            val track = findBilibiliLyricCatalogTrack(qqSearch, focusedCandidates, snapshot.durationMs) ?: return@async null
            runCatching { qqLyrics.lyrics(track) }
                .onFailure { Log.w("MeloXBilibiliLyrics", "QQ primary lyric request failed: ${it.message}") }
                .getOrNull()?.takeIf { it.lines.isNotEmpty() }
                ?.let { BilibiliLyricSourceResult("qq", it, track) }
        }
        val neteaseTrackResult = async {
            findBilibiliLyricCatalogTrack(neteaseSearch, focusedCandidates, snapshot.durationMs)
        }
        // QQ/AMLL can both miss a cover/remix (QRC errors, no AMLL record) even
        // when a safe NetEase catalog identity was already found. Keep NetEase
        // line-timed lyrics as a real primary fallback instead of returning
        // "primary=none" and showing an empty lyric page.
        val neteasePrimaryResult = async {
            val track = neteaseTrackResult.await() ?: return@async null
            runCatching { neteaseLyrics.lyrics(track) }
                .onFailure { Log.w("MeloXBilibiliLyrics", "NetEase primary lyric failed: ${it.message}") }
                .getOrNull()?.takeIf { it.lines.isNotEmpty() }
                ?.let { BilibiliLyricSourceResult("netease", it, track) }
        }
        val amllResult = async {
            val track = neteaseTrackResult.await() ?: return@async null
            val id = track.id.value.toLongOrNull() ?: return@async null
            runCatching { AmlldbLyricsClient().lyrics(id, snapshot.preference) }
                .onFailure { Log.w("MeloXBilibiliLyrics", "AMLL primary lyric failed: ${it.message}") }
                .getOrNull()?.takeIf { it.lines.isNotEmpty() }
                ?.let { BilibiliLyricSourceResult("amll", it, track) }
        }
        val qq = qqResult.await()
        val amll = amllResult.await()
        val neteasePrimary = neteasePrimaryResult.await()
        val primaryResults = listOfNotNull(amll, qq, neteasePrimary)
        val primaryDocument = selectAutomaticLyrics(
            primaryResults.mapIndexed { priority, result -> AutoLyricCandidate(priority, result.document) },
        )
        val primary = primaryResults.firstOrNull { it.document === primaryDocument || it.document == primaryDocument }
        Log.i(
            "MeloXBilibiliLyrics",
            "primary=${primary?.source ?: "none"} lines=${primary?.document?.lines?.size ?: 0}",
        )
        if (primary == null || primary.document.lines.size <= 1) {
            return@coroutineScope primary?.document ?: LyricsDocument(emptyList())
        }
        val primaryDuration = BilibiliLyricAlignment.effectiveDuration(primary.document)
        val primaryMismatch = primaryDuration != null &&
            BilibiliLyricAlignment.audioClearlyMismatches(snapshot.durationMs, primaryDuration.durationMs)
        Log.i(
            "MeloXBilibiliLyrics",
            "primaryDuration=${primaryDuration?.durationMs} confidence=${primaryDuration?.confidence} " +
                "audio=${snapshot.durationMs} mismatch=$primaryMismatch",
        )
        if (primaryDuration != null &&
            !primaryMismatch
        ) return@coroutineScope primary.document

        // Once AMLL/QQ proves the audio duration is wrong, use the standardized
        // catalog identity for one NetEase match. Only now is NetEase lyric data
        // enabled, and all three timelines are compared before any association.
        val identityTrack = qq?.catalogTrack ?: primary.catalogTrack
        val canonicalCandidate = BilibiliTitleCandidate(
            title = identityTrack.title,
            artist = identityTrack.artistText.takeUnless { it == "未知歌手" },
        )
        val initiallyMatchedNetease = neteaseTrackResult.await()
        val neteaseTrack = initiallyMatchedNetease
            ?.takeIf {
                BilibiliLyricAlignment.isSafeCatalogMatch(
                    it, canonicalCandidate, expectedDurationMs = identityTrack.durationMs,
                )
            }
            ?: findBilibiliLyricCatalogTrack(
                neteaseSearch, listOf(canonicalCandidate), snapshot.durationMs,
                expectedCatalogDurationMs = identityTrack.durationMs,
            )
        val neteaseResult = async {
            val track = neteaseTrack ?: return@async null
            runCatching { neteaseLyrics.lyrics(track) }
                .onFailure { Log.w("MeloXBilibiliLyrics", "NetEase verification lyric failed: ${it.message}") }
                .getOrNull()?.takeIf { it.lines.isNotEmpty() }
                ?.let { BilibiliLyricSourceResult("netease", it, track) }
        }
        val verificationAmllResult = async {
            val track = neteaseTrack ?: return@async null
            val id = track.id.value.toLongOrNull() ?: return@async null
            runCatching { AmlldbLyricsClient().lyrics(id, snapshot.preference) }
                .onFailure { Log.w("MeloXBilibiliLyrics", "AMLL verification lyric failed: ${it.message}") }
                .getOrNull()?.takeIf { it.lines.isNotEmpty() }
                ?.let { BilibiliLyricSourceResult("amll", it, track) }
        }
        val netease = neteaseResult.await()
        val verificationAmll = amll ?: verificationAmllResult.await()
        val results = listOfNotNull(
            verificationAmll,
            qq,
            netease,
        ).distinctBy(BilibiliLyricSourceResult::source)
        val selectedLyrics = selectAutomaticLyrics(
            results.ifEmpty { listOf(primary) }
                .mapIndexed { priority, result -> AutoLyricCandidate(priority, result.document) },
        ) ?: LyricsDocument(emptyList())
        // High-confidence 3-source consensus first; with only two agreeing
        // sources (or line-timed lyrics) fall back to the low-confidence
        // consensus — selectReplacement's exact-title/duration/version
        // gate still decides whether an association may be saved.
        val consensusDuration = BilibiliLyricAlignment.consensus(results)
            ?: BilibiliLyricAlignment.lowConfidenceConsensus(results)
        Log.i(
            "MeloXBilibiliLyrics",
            "verification=${results.joinToString { result ->
                val duration = BilibiliLyricAlignment.effectiveDuration(result.document)
                "${result.source}:${duration?.durationMs ?: "none"}:${duration?.confidence ?: "none"}"
            }} consensus=$consensusDuration " +
                "audio=${snapshot.durationMs} selectedLines=${selectedLyrics.lines.size}",
        )
        val originalIdentity = BilibiliProvider.parseIdentity(snapshot.resourceId.value)
        // Sticky user opt-out (un-switch): never re-save a replacement for
        // this track, even though lyrics above are still shown.
        val associationOptedOut = originalIdentity != null &&
            BilibiliPlaybackAssociationStore.isOptedOut(
                appContext, originalIdentity.first, originalIdentity.second,
            )
        if (consensusDuration != null &&
            !associationOptedOut &&
            bilibiliLyricLoadPolicy(
                snapshot.automaticSelection,
                snapshot.bilibiliAlignment,
                snapshot.durationMs,
            ).saveReplacementAssociation &&
            BilibiliLyricAlignment.audioClearlyMismatches(snapshot.durationMs, consensusDuration)
        ) {
            val original = originalIdentity
            val canonical = canonicalCandidate
            val bilibili = registry.require(MusicSource.Bilibili) as? BilibiliProvider
            if (original != null && bilibili != null) {
                val query = listOf(canonical.title, canonical.artist).filterNotNull().filter(String::isNotBlank).joinToString(" ")
                val candidates = runCatching { bilibili.searchReplacementCandidates(query, 20) }.getOrDefault(emptyList())
                BilibiliLyricAlignment.selectReplacement(
                    candidates = candidates,
                    originalIdentity = snapshot.resourceId.value,
                    title = canonical.title,
                    artist = canonical.artist,
                    consensusDurationMs = consensusDuration,
                )?.track?.let { replacement ->
                    BilibiliProvider.parseIdentity(replacement.id.value)?.let { physical ->
                        val changed = BilibiliPlaybackAssociationStore.writeIfChanged(
                            appContext,
                            BilibiliPlaybackAssociation(
                                originalBvid = original.first,
                                originalCid = original.second,
                                replacementBvid = physical.first,
                                replacementCid = physical.second,
                                title = canonical.title,
                                consensusDurationMs = consensusDuration,
                                replacementCatalogDurationMs = replacement.durationMs,
                            ),
                        )
                        if (changed) {
                            Log.i(
                                "MeloXBilibiliLyrics",
                                "Saved replacement association for ${snapshot.resourceId.value}; it will apply on the next source open",
                            )
                        }
                    }
                }
            }
        }
        selectedLyrics
    }

    private suspend fun findBilibiliLyricCatalogTrack(
        search: SearchCapability,
        candidates: List<com.lladlam.melox.core.provider.bilibili.BilibiliTitleCandidate>,
        videoDurationMs: Long = 0L,
        // Known catalog-song duration (canonical identity track), when the
        // caller has one. The video duration is NOT the song duration in
        // the intro/outro-mismatch case this loader exists for, so it must
        // not ±2s-gate artist-bearing matches; it only feeds the artistless
        // strict gate (and the relief below) when no catalog duration is known.
        expectedCatalogDurationMs: Long? = null,
    ): MusicTrack? {
        for (candidate in candidates) {
            val query = listOf(candidate.title, candidate.artist).filterNotNull().filter(String::isNotBlank).joinToString(" ")
            val rawMatches = runCatching { search.searchSongs(query, 1, 12).items }
                .onFailure {
                    Log.w("MeloXBilibiliLyrics", "catalog search failed query=$query error=${it.message}")
                }
                .getOrDefault(emptyList())
            val matches = rawMatches
                .filter {
                    BilibiliLyricAlignment.isSafeCatalogMatch(
                        it, candidate,
                        expectedDurationMs = expectedCatalogDurationMs
                            ?: videoDurationMs.takeIf { ms ->
                                ms > 0L && candidate.artist.isNullOrBlank()
                            },
                    )
                }
            Log.i(
                "MeloXBilibiliLyrics",
                "catalog query=$query raw=${rawMatches.size} safe=${matches.size} " +
                    "top=${rawMatches.take(3).joinToString(" | ") { it.title }}",
            )
            val best = matches.maxByOrNull { track ->
                val exact = BilibiliLyricAlignment.normalize(track.title) == BilibiliLyricAlignment.normalize(candidate.title)
                (if (exact) 100 else 50) + if (track.artists.isNotEmpty()) 10 else 0
            }
            if (best != null) return best
            // Empty-artist candidate: isSafeCatalogMatch only passes the
            // strict exact-title + duration±2s gate above, which still
            // misses looser video/song duration gaps and collapsed hit rate for
            // quoted-title videos. Loader-side relief with other evidence:
            // exact base title + same version + catalog duration close to
            // the video duration, and no competing exact-title recording
            // by a different artist in the same result set.
            if (candidate.artist.isNullOrBlank() && videoDurationMs > 0L) {
                val requested = lyricTitleIdentity(candidate.title)
                val toleranceMs = maxOf(5_000L, videoDurationMs / 50L)
                val exact = rawMatches.filter { track ->
                    val other = lyricTitleIdentity(track.title)
                    requested.baseTitle.isNotBlank() &&
                        requested.baseTitle == other.baseTitle &&
                        requested.version == other.version &&
                        BilibiliLyricAlignment.significantPunctuation(candidate.title) ==
                            BilibiliLyricAlignment.significantPunctuation(track.title) &&
                        track.durationMs?.let { kotlin.math.abs(it - videoDurationMs) <= toleranceMs } == true
                }
                val distinctArtists = exact
                    .map { normalizeLyricMatchText(it.artistText) }
                    .filter(String::isNotBlank)
                    .distinct()
                if (exact.isNotEmpty() && distinctArtists.size <= 1) {
                    return exact.minByOrNull {
                        kotlin.math.abs((it.durationMs ?: videoDurationMs) - videoDurationMs)
                    }
                }
            }
        }
        return null
    }

    private suspend fun loadAutomatic(
        appContext: Context,
        snapshot: LyricTrackSnapshot,
        onUpgrade: ((LyricsDocument) -> Unit)? = null,
    ): LyricsDocument {
        val orderedSources = snapshot.resourceId.sourceId.builtIn?.let(::automaticLyricSourcesFor) ?: listOf(LyricAutoSource.Current)
        // Broadcast discipline: the current source is resolved FIRST and
        // alone. If it already has word-timed lyrics, cross-source search is
        // skipped entirely — title/artist are not sent to AMLL/QQ/NetEase/
        // Kugou for a track that needs nothing. Cross-source candidates are
        // only started when the current source is missing or line-timed.
        //
        // The jobs run on the loader's own scope rather than the caller's: the
        // lyric clients use blocking OkHttp calls that ignore coroutine
        // cancellation, so a structured scope would still wait for the losing
        // sources to finish and defeat the early return.
        val currentResolved = resolveAutomaticSource(appContext, snapshot, LyricAutoSource.Current)
        if (hasWordTiming(currentResolved.document)) {
            Log.i(
                "MeloXLyricsAuto",
                "current source word-timed; cross-source search skipped " +
                    "lines=${currentResolved.document.lines.size}",
            )
            return rememberBinding(
                appContext,
                snapshot,
                currentResolved.binding,
                currentResolved.document,
                lowConfidence = currentResolved.lowConfidence,
            )
        }
        val crossSources = orderedSources.filter { it != LyricAutoSource.Current }
        val jobs = crossSources.associateWith { source ->
            workerScope.async { resolveAutomaticSource(appContext, snapshot, source) }
        }
        if (currentResolved.document.lines.isNotEmpty()) {
            // Line-timed current lyric: briefly let cross-source candidates
            // finish so QQ QRC / NetEase YRC / AMLL word timing can beat it.
            val betterTimed = firstWordTimedCandidate(jobs, crossSources)
            val selectedSource = betterTimed?.first ?: LyricAutoSource.Current
            val selected = betterTimed?.second ?: AutoLyricCandidate(
                priority = 0,
                document = currentResolved.document,
                binding = currentResolved.binding,
                lowConfidence = currentResolved.lowConfidence,
            )
            // A line-timed lyric paints immediately, but a slower source may
            // still deliver the real word-by-word timeline. Keep those jobs
            // alive and upgrade in place instead of discarding them.
            val canUpgradeLater = onUpgrade != null && !hasWordTiming(selected.document)
            if (canUpgradeLater) {
                scheduleLateWordTimingUpgrade(appContext, snapshot, jobs, selectedSource, selected.document, onUpgrade!!)
            } else {
                jobs.forEach { (source, job) ->
                    if (source != selectedSource) job.cancel()
                }
            }
            Log.i(
                "MeloXLyricsAuto",
                "selectedAutomatic source=${selected.document.source} " +
                    "lines=${selected.document.lines.size} " +
                    "wordLines=${selected.document.lines.count { it.syllables.isNotEmpty() }} " +
                    "replacedCurrent=${selected.document != currentResolved.document}",
            )
            return rememberBinding(
                appContext,
                snapshot,
                selected.binding,
                combineAvailableTranslations(
                    selected = selected.document,
                    jobs = jobs,
                    skipped = selectedSource,
                    preference = snapshot.preference,
                ),
                lowConfidence = selected.lowConfidence,
            )
        }
        val selected = awaitAutomaticLyricCandidates(
            crossSources.mapIndexed { index, source ->
                workerScope.async {
                    val resolved = jobs.getValue(source).await()
                    AutoLyricCandidate(index + 1, resolved.document, resolved.binding, resolved.lowConfidence)
                }
            },
        )
        Log.i(
            "MeloXLyricsAuto",
            "selectedPriority=${selected?.priority} lines=${selected?.document?.lines?.size ?: 0} " +
                "wordLines=${selected?.document?.lines?.count { it.syllables.isNotEmpty() } ?: 0}",
        )
        return selected?.let {
            rememberBinding(
                appContext,
                snapshot,
                it.binding,
                combineAvailableTranslations(
                    selected = it.document,
                    jobs = jobs,
                    skipped = null,
                    preference = snapshot.preference,
                ),
                lowConfidence = it.lowConfidence,
            )
        } ?: LyricsDocument(emptyList())
    }

    /**
     * Cross-source translation merge: when the selected document is in another
     * language and carries no translation, borrow the translation track from an
     * already-finished candidate whose timeline matches.
     *
     * Word-level timing always wins: candidates that carry per-syllable timing
     * are preferred as the merge source, and the merge itself only copies
     * `translation` strings — it never replaces the selected document's lines,
     * timings or syllables. A line-timed alternative can therefore never
     * downgrade a word-timed main lyric.
     *
     * Only completed jobs are consulted, so this never adds a request or delays
     * the first paint for a translation that may not exist.
     */
    /**
     * Delivers a word-by-word timeline that arrives after the first (line-timed)
     * lyric was already shown. This is what makes QQ QRC usable: its request does
     * a cross-provider search plus several profile attempts and routinely exceeds
     * the 2 s first-paint window.
     */
    private fun scheduleLateWordTimingUpgrade(
        appContext: Context,
        snapshot: LyricTrackSnapshot,
        jobs: Map<LyricAutoSource, Deferred<ResolvedLyrics>>,
        selectedSource: LyricAutoSource,
        selected: LyricsDocument,
        onUpgrade: (LyricsDocument) -> Unit,
    ) {
        val watchers = jobs.filterKeys { it != selectedSource }.values
        if (watchers.isEmpty()) return
        workerScope.launch {
            val resolved = withTimeoutOrNull(LateWordTimingWindowMs) {
                // They already run in parallel; awaiting in order waits for the
                // slowest one, not the sum.
                watchers.map { job -> runCatching { job.await() }.getOrNull() }
            }.orEmpty()
            val best = selectAutomaticLyricCandidate(
                resolved.mapIndexedNotNull { index, value ->
                    val document = value?.document ?: return@mapIndexedNotNull null
                    if (document.lines.isEmpty() || !hasWordTiming(document)) return@mapIndexedNotNull null
                    AutoLyricCandidate(index, document, value.binding, value.lowConfidence)
                },
            ) ?: return@launch
            if (!hasWordTiming(best.document) || best.document == selected) return@launch
            remember(snapshot.cacheKey(), best.document)
            Log.i(
                "MeloXLyricsAuto",
                "lateWordTimingUpgrade source=${best.document.source} " +
                    "wordLines=${best.document.lines.count { it.syllables.isNotEmpty() }}",
            )
            withContext(Dispatchers.Main.immediate) { onUpgrade(scripted(best.document)) }
        }
    }

    private suspend fun combineAvailableTranslations(
        selected: LyricsDocument,
        jobs: Map<LyricAutoSource, Deferred<ResolvedLyrics>>,
        skipped: LyricAutoSource?,
        preference: MeloXLyricPreference,
    ): LyricsDocument {
        if (selected.lines.isEmpty()) return selected
        if (selected.lines.any { !it.translation.isNullOrBlank() }) return selected
        val decision = LyricTranslationPolicy.decide(
            LyricTranslationPolicy.detectLanguage(selected),
            preference,
        )
        if (decision != LyricTranslationDecision.NeedTranslation) return selected

        // Word-timed candidates first, then source priority.
        val ordered = jobs.entries
            .filter { (_, job) -> job.isCompleted }
            .mapNotNull { entry ->
                val document = runCatching { entry.value.await().document }.getOrNull()
                    ?: return@mapNotNull null
                if (document.lines.isEmpty()) return@mapNotNull null
                Triple(entry.key, document, hasWordTiming(document))
            }
            .filterNot { it.first == skipped }
            .sortedWith(compareByDescending<Triple<LyricAutoSource, LyricsDocument, Boolean>> { it.third })

        var merged: LyricsDocument? = null
        ordered.forEach { (_, document, _) ->
            val translations = document.lines.mapNotNull { it.translation?.takeIf(String::isNotBlank) }
            if (translations.isEmpty()) return@forEach
            if (!LyricTranslationPolicy.translationMatches(translations, preference)) return@forEach
            merged = LyricTranslationPolicy.combineTranslations(selected, document) ?: merged
        }
        if (merged != null) {
            Log.i("MeloXLyricsAuto", "combined translation lines=${merged!!.lines.count { !it.translation.isNullOrBlank() }}")
            return merged!!
        }
        if (ordered.isNotEmpty()) {
            Log.i(
                "MeloXLyricsAuto",
                "translation merge skipped selectedLines=${selected.lines.size} alternatives=${ordered.size}",
            )
        }
        return selected
    }

    /**
     * Waits up to the fast word-timing window for the requested already-running
     * provider jobs. The jobs complete in any order; selection is made only
     * after the window or all candidates settle, so AMLL can outrank a faster
     * QQ response. Completed results survive a window timeout.
     */
    private suspend fun firstWordTimedCandidate(
        jobs: Map<LyricAutoSource, Deferred<ResolvedLyrics>>,
        sources: List<LyricAutoSource>,
    ): Pair<LyricAutoSource, AutoLyricCandidate>? {
        val candidates = mutableListOf<Pair<LyricAutoSource, AutoLyricCandidate>>()
        val availableSources = sources.filter { jobs[it] != null }
        val completed = Channel<Pair<LyricAutoSource, ResolvedLyrics>>(Channel.UNLIMITED)
        availableSources.forEach { source ->
            workerScope.launch {
                runCatching { jobs.getValue(source).await() }
                    .getOrNull()
                    ?.let { completed.trySend(source to it) }
            }
        }
        try {
            withTimeoutOrNull(AmllWordTimingWindowMs) {
                repeat(availableSources.size) {
                    val (source, resolved) = completed.receive()
                    if (hasWordTiming(resolved.document)) {
                        candidates += source to AutoLyricCandidate(
                            priority = sources.indexOf(source),
                            document = resolved.document,
                            binding = resolved.binding,
                            lowConfidence = resolved.lowConfidence,
                        )
                    }
                }
            }
        } finally {
            completed.close()
        }
        val selected = selectAutomaticLyricCandidate(candidates.map { it.second })
            ?: return null
        return candidates.first { it.second == selected }
    }

    private suspend fun resolveAutomaticSource(
        appContext: Context,
        snapshot: LyricTrackSnapshot,
        source: LyricAutoSource,
    ): ResolvedLyrics {
        val startedAt = SystemClock.elapsedRealtime()
        val timeoutMs = when (source) {
            LyricAutoSource.AmlL -> 12_000L
            LyricAutoSource.QQMusic -> 30_000L
            LyricAutoSource.Netease,
            LyricAutoSource.Kugou,
            LyricAutoSource.Current -> 15_000L
        }
        val resolved = runCatching {
            withTimeoutOrNull(timeoutMs) { loadMatchedSource(appContext, snapshot, source) }
        }.getOrNull()?.let { it.copy(document = it.document.withoutPlaceholderLyrics()) }
            ?: ResolvedLyrics(LyricsDocument(emptyList()), null)
        Log.i(
            "MeloXLyricsAuto",
            "track=${snapshot.resourceId.sourceId.value}:${snapshot.resourceId.value} " +
                "source=$source elapsed=${SystemClock.elapsedRealtime() - startedAt}ms " +
                "lines=${resolved.document.lines.size} " +
                "wordLines=${resolved.document.lines.count { it.syllables.isNotEmpty() }} " +
                "timeout=${resolved.document.lines.isEmpty() && SystemClock.elapsedRealtime() - startedAt >= timeoutMs}",
        )
        return resolved
    }

    private fun rememberBinding(
        appContext: Context,
        snapshot: LyricTrackSnapshot,
        binding: LyricBinding?,
        document: LyricsDocument,
        lowConfidence: Boolean = false,
    ): LyricsDocument {
        // Low-confidence matches (unknown duration/artist) may be shown once
        // but are never persisted as a strong binding. A clear that landed
        // while this load was in flight also wins over the write.
        if (MeloXSettingsRuntime.lyricStrongBindingEnabled && !lowConfidence &&
            snapshot.clearGeneration == currentClearGeneration(appContext)
        ) {
            binding?.let { LyricBindingStore.write(appContext, snapshot.resourceId, it) }
        }
        return document
    }

    private suspend fun loadMatchedSource(
        appContext: Context,
        snapshot: LyricTrackSnapshot,
        source: LyricAutoSource,
    ): ResolvedLyrics {
        if (source == LyricAutoSource.AmlL) {
            val directQuery = amlldbQuery(appContext, snapshot)
            val matchedTrack = if (directQuery == null) {
                findMatchedNeteaseTrack(appContext, snapshot)
            } else null
            val query = directQuery
                ?: matchedTrack?.id?.value?.toLongOrNull()?.let(AmlldbLyricQuery::Netease)
                ?: return ResolvedLyrics.Empty
            val document = runCatching { AmlldbLyricsClient().lyrics(query, snapshot.preference) }
                .getOrDefault(LyricsDocument(emptyList()))
            return ResolvedLyrics(
                document,
                document.takeIf { it.lines.isNotEmpty() }?.let {
                    LyricBinding(BoundLyricSource.AmlL, resourceValue = query.bindingValue(), title = snapshot.title, artist = snapshot.artist, durationMs = snapshot.durationMs)
                },
                lowConfidence = matchedTrack != null && isLowConfidenceMatch(snapshot, matchedTrack),
            )
        }
        if (source == LyricAutoSource.Current) {
            val document = loadCurrentProvider(appContext, snapshot)
            return ResolvedLyrics(document, document.takeIf { it.lines.isNotEmpty() }?.let {
                LyricBinding(BoundLyricSource.Provider, snapshot.resourceId.sourceId.builtIn, snapshot.resourceId.value, snapshot.title, snapshot.artist, snapshot.durationMs,
                    providerSourceId = snapshot.resourceId.sourceId)
            })
        }
        val musicSource = when (source) {
            LyricAutoSource.QQMusic -> MusicSource.QQMusic
            LyricAutoSource.Netease -> MusicSource.Netease
            LyricAutoSource.Kugou -> MusicSource.Kugou
            LyricAutoSource.Current -> return ResolvedLyrics.Empty // Handled above, including dynamic sources.
        }
        if (musicSource == snapshot.resourceId.sourceId.builtIn) {
            val document = loadCurrentProvider(appContext, snapshot)
            return ResolvedLyrics(document, document.takeIf { it.lines.isNotEmpty() }?.let {
                LyricBinding(BoundLyricSource.Provider, musicSource, snapshot.resourceId.value, snapshot.title, snapshot.artist, snapshot.durationMs)
            })
        }
        val registry = MeloXMusicProviders.create(appContext)
        val provider = registry.require(musicSource)
        val search = provider as? SearchCapability ?: return ResolvedLyrics.Empty
        val lyrics = provider as? LyricsCapability ?: return ResolvedLyrics.Empty
        val queries = buildList {
            val clean = snapshot.title.replace(Regex("[（(].*?[）)]"), "").trim()
            if (clean.isNotBlank()) add(clean)
            add(snapshot.title)
            snapshot.artist.substringBefore(" /").takeIf(String::isNotBlank)?.let { artist ->
                add("$clean $artist".trim())
            }
        }.distinct()
        for (query in queries) {
            val results = runCatching { search.searchSongs(query, 1, 10).items }.getOrDefault(emptyList())
            val match = crossProviderLyricMatches(snapshot, results)
                .maxByOrNull { candidate -> trackMatchScore(snapshot, candidate) }
                ?: continue
            val document = runCatching { lyrics.lyrics(match) }.getOrNull()
            if (document != null && document.lines.isNotEmpty()) {
                return ResolvedLyrics(
                    document,
                    LyricBinding(BoundLyricSource.Provider, musicSource, match.id.value, match.title, match.artistText, match.durationMs ?: snapshot.durationMs),
                    lowConfidence = isLowConfidenceMatch(snapshot, match),
                )
            }
        }
        return ResolvedLyrics.Empty
    }

    private suspend fun loadBinding(appContext: Context, binding: LyricBinding, preference: MeloXLyricPreference): LyricsDocument {
        if (binding.source == BoundLyricSource.AmlL) {
            val query = amlldbQuery(binding.resourceValue) ?: return LyricsDocument(emptyList())
            return runCatching { AmlldbLyricsClient().lyrics(query, preference) }
                .getOrDefault(LyricsDocument(emptyList()))
        }
        val providerSource = binding.providerSourceId ?: return LyricsDocument(emptyList())
        val provider = MeloXMusicProviders.create(appContext)[providerSource] ?: return LyricsDocument(emptyList())
        val lyrics = provider as? LyricsCapability ?: return LyricsDocument(emptyList())
        val track = MusicTrack(
            id = MusicResourceId(providerSource, binding.resourceValue),
            title = binding.title,
            artists = binding.artist.split(Regex("\\s*(?:、|/|&|,|;|；)\\s*")).filter(String::isNotBlank).map { MusicArtistRef(name = it) },
            durationMs = binding.durationMs.takeIf { it > 0L },
        )
        return runCatching { lyrics.lyrics(track) }.getOrDefault(LyricsDocument(emptyList()))
    }

    private fun amlldbQuery(resourceValue: String): AmlldbLyricQuery? {
        resourceValue.toLongOrNull()?.let { return AmlldbLyricQuery.Netease(it) }
        val separator = resourceValue.indexOf(':')
        if (separator <= 0) return null
        val value = resourceValue.substring(separator + 1).takeIf(String::isNotBlank) ?: return null
        return when (resourceValue.substring(0, separator)) {
            "qq" -> AmlldbLyricQuery.QQ(value)
            "spotify" -> AmlldbLyricQuery.Spotify(value)
            "apple" -> AmlldbLyricQuery.AppleMusic(value)
            else -> null
        }
    }

    private fun amlldbQuery(appContext: Context, snapshot: LyricTrackSnapshot): AmlldbLyricQuery? {
        val id = snapshot.resourceId
        return when (id.sourceId.builtIn) {
            MusicSource.Netease -> id.value.toLongOrNull()?.let(AmlldbLyricQuery::Netease)
            MusicSource.QQMusic -> id.value.takeIf(String::isNotBlank)?.let(AmlldbLyricQuery::QQ)
            MusicSource.Spotify -> id.value.takeIf(String::isNotBlank)?.let(AmlldbLyricQuery::Spotify)
            MusicSource.AppleMusic -> id.value.takeIf(String::isNotBlank)?.let(AmlldbLyricQuery::AppleMusic)
            MusicSource.Local -> LocalMusicRepository(appContext).track(id.value)
                ?.recognizedNeteaseId
                ?.let(AmlldbLyricQuery::Netease)
            else -> null
        }
    }

    private suspend fun findMatchedNeteaseTrack(appContext: Context, snapshot: LyricTrackSnapshot): MusicTrack? {
        val provider = MeloXMusicProviders.create(appContext).require(MusicSource.Netease)
        val search = provider as? SearchCapability ?: return null
        val queries = listOf(snapshot.title, "${snapshot.title} ${snapshot.artist.substringBefore(" /")}").distinct()
        for (query in queries) {
            val results = runCatching { search.searchSongs(query, 1, 10).items }.getOrDefault(emptyList())
            val match = crossProviderLyricMatches(snapshot, results)
                .maxByOrNull { trackMatchScore(snapshot, it) }
            if (match != null) return match
        }
        return null
    }

    /**
     * Strict cross-source matching only. The former second pass relaxed the
     * duration check to any-duration, which silently matched same-title
     * live/cover recordings; that relaxation is removed. When duration or
     * artist evidence is unknown the match is flagged low-confidence by the
     * caller and never persisted as a binding.
     */
    private fun crossProviderLyricMatches(
        snapshot: LyricTrackSnapshot,
        candidates: List<MusicTrack>,
    ): List<MusicTrack> = candidates.filter {
        isSafeCrossProviderLyricMatch(snapshot.title, snapshot.artist, snapshot.durationMs, it)
    }

    /** True when a cross-source match lacks duration/artist evidence. */
    private fun isLowConfidenceMatch(snapshot: LyricTrackSnapshot, match: MusicTrack): Boolean =
        snapshot.durationMs <= 0L || match.durationMs == null ||
            normalizeLyricMatchText(snapshot.artist).isBlank() ||
            normalizeLyricMatchText(match.artistText).isBlank()

    private suspend fun loadCurrentProvider(
        appContext: Context,
        snapshot: LyricTrackSnapshot,
    ): LyricsDocument {
        val resourceId = snapshot.resourceId
        if (resourceId.sourceId.builtIn == MusicSource.Netease) {
            val songId = resourceId.value.toLongOrNull()
                ?: return LyricsDocument(emptyList())
            return MeloXDownloadStore.get(appContext).localLyrics(songId)
                ?: NeteaseSearchClient(
                    cookieProvider = { NeteaseSessionStore.readCookie(appContext) },
                ).lyrics(songId)
        }

        if (resourceId.sourceId.builtIn == MusicSource.Local) {
            // Local "current source" is the persisted cache or the recognized
            // NetEase id only — never a title/artist search. A stale empty
            // cached document (persisted by older builds) is ignored so the
            // result stays retryable instead of permanent.
            val record = LocalMusicRepository(appContext).track(resourceId.value)
                ?: return LyricsDocument(emptyList())
            record.cachedLyrics?.takeIf { it.lines.isNotEmpty() }?.let { return it }
            val recognizedId = record.recognizedNeteaseId ?: return LyricsDocument(emptyList())
            val document = runCatching {
                AmlldbLyricsClient().lyrics(recognizedId, snapshot.preference)
            }.getOrDefault(LyricsDocument(emptyList()))
            if (document.lines.isNotEmpty()) {
                runCatching { LocalMusicRepository(appContext).updateLyrics(resourceId.value, document) }
            }
            return document
        }
        val provider = MeloXMusicProviders.create(appContext)[resourceId.sourceId] ?: return LyricsDocument(emptyList())
        val lyricCapability = provider as? LyricsCapability
            ?: return LyricsDocument(emptyList())
        val artistRefs = snapshot.artist
            .split(Regex("\\s*(?:、|/|&|,|;|；)\\s*"))
            .map(String::trim)
            .filter(String::isNotBlank)
            .ifEmpty { listOf("未知歌手") }
            .map { MusicArtistRef(name = it) }
        val album = snapshot.album.takeIf(String::isNotBlank)?.let {
            MusicAlbumRef(
                name = it,
                artworkUrl = snapshot.artworkUrl,
            )
        }
        val track = MusicTrack(
            id = resourceId,
            title = snapshot.title.ifBlank { "未知歌曲" },
            artists = artistRefs,
            album = album,
            artworkUrl = snapshot.artworkUrl,
            durationMs = snapshot.durationMs.takeIf { it > 0L },
        )
        // LX V5 sources may provide lyrics even when the native provider does
        // not. Try the user-source action before native provider fallbacks.
        // Never during queue preload (unplayed titles must not be sent to
        // user scripts) and never when automatic selection is off (the
        // current provider's own lyrics are the whole contract then).
        if (snapshot.automaticSelection && !snapshot.currentSourceOnly) {
            runCatching { LxUserPlaybackResolver(appContext).resolveLyrics(track) }
                .getOrNull()
                ?.takeIf { it.lines.isNotEmpty() }
                ?.let { return it }
        }
        return lyricCapability.lyrics(track)
    }

    private fun trackMatchScore(snapshot: LyricTrackSnapshot, candidate: MusicTrack): Int {
        val artist = normalizeLyricMatchText(snapshot.artist)
        val candidateArtist = normalizeLyricMatchText(candidate.artistText)
        return 100 +
            (if (artist.isNotBlank() && (candidateArtist.contains(artist) || artist.contains(candidateArtist))) 25 else 0) -
            (if (snapshot.durationMs > 0L) {
                (candidate.durationMs?.let { kotlin.math.abs(snapshot.durationMs - it) } ?: 0L) / 1_000L
            } else 0L).toInt()
    }

    private data class LyricTrackSnapshot(
        val resourceId: MusicResourceId,
        val title: String,
        val artist: String,
        val album: String,
        val artworkUrl: String?,
        val durationMs: Long,
        val automaticSelection: Boolean,
        val bilibiliAlignment: Boolean,
        val binding: LyricBinding?,
        val preference: MeloXLyricPreference = requestedLyricPreference(),
        /** Queue preload: current provider + AMLL-by-id only, no cross-source search. */
        val currentSourceOnly: Boolean = false,
        /** Binding/recognition clear generation at snapshot time. */
        val clearGeneration: String = "",
    ) {
        fun cacheKey(): String = lyricCacheKey(
            resourceId = resourceId,
            title = title,
            artist = artist,
            durationMs = durationMs,
            automaticSelection = automaticSelection,
            bilibiliAlignment = bilibiliAlignment,
            binding = binding,
            preference = preference,
            clearGeneration = clearGeneration,
        )
    }

    private data class ResolvedLyrics(val document: LyricsDocument, val binding: LyricBinding?, val lowConfidence: Boolean = false) {
        companion object { val Empty = ResolvedLyrics(LyricsDocument(emptyList()), null) }
    }
}

internal data class AutoLyricCandidate(val priority: Int, val document: LyricsDocument, val binding: LyricBinding? = null, val lowConfidence: Boolean = false)

internal fun requestedLyricPreference(): MeloXLyricPreference =
    MeloXLyricPreference.fromSetting(MeloXSettingsRuntime.lyricLanguage)

internal fun applyLyricTranslationPreference(document: LyricsDocument, preference: MeloXLyricPreference): LyricsDocument {
    if (document.lines.isEmpty()) return MeloXLyricScriptConverter.convert(document, preference.script)

    val mainLanguage = LyricTranslationPolicy.detectLanguage(document)
    val decision = LyricTranslationPolicy.decide(mainLanguage, preference)
    val selected = when (decision) {
        // Same language as the listener: a translation would only repeat the
        // lyric, so neither fetch nor display one.
        LyricTranslationDecision.KeepMainOnly,
        LyricTranslationDecision.ConvertScriptOnly,
        -> LyricTranslationPolicy.withoutTranslations(document)
        // Different language: keep only translations that really are in the
        // requested language. Unknown/unverifiable text is kept (best effort).
        LyricTranslationDecision.NeedTranslation -> {
            val translations = buildList {
                document.lines.forEach { line ->
                    line.translation?.takeIf(String::isNotBlank)?.let(::add)
                    line.accompaniment.forEach { vocal ->
                        vocal.translation?.takeIf(String::isNotBlank)?.let(::add)
                    }
                }
            }
            if (translations.isEmpty() ||
                LyricTranslationPolicy.translationMatches(translations, preference)
            ) {
                document
            } else {
                LyricTranslationPolicy.withoutTranslations(document)
            }
        }
    }
    return MeloXLyricScriptConverter.convert(selected, preference.script)
}

internal enum class LyricAutoSource { AmlL, QQMusic, Netease, Kugou, Current }

internal fun automaticLyricSourcesFor(source: MusicSource): List<LyricAutoSource> = buildList {
    // The current provider's own lyrics are always preferred; the other
    // platforms are only consulted when it has none.
    add(LyricAutoSource.Current)
    add(LyricAutoSource.AmlL)
    if (source == MusicSource.QQMusic) {
        add(LyricAutoSource.Netease)
    } else {
        add(LyricAutoSource.QQMusic)
        if (source != MusicSource.Netease) add(LyricAutoSource.Netease)
    }
    if (source != MusicSource.Kugou && source != MusicSource.KugouLite) add(LyricAutoSource.Kugou)
}.distinct()

internal fun selectAutomaticLyrics(candidates: List<AutoLyricCandidate>): LyricsDocument? =
    selectAutomaticLyricCandidate(candidates)?.document

/**
 * Collects every already-started candidate before deciding.
 *
 * Waiting is deliberately separated from selection so the ordering rules stay a pure
 * function: a fast line-timed LRC must not win against a QQ QRC that simply needs
 * longer, and each source enforces its own timeout inside [resolveAutomaticSource].
 */
internal suspend fun awaitAutomaticLyricCandidates(
    candidates: List<Deferred<AutoLyricCandidate>>,
): AutoLyricCandidate? = selectAutomaticLyricCandidate(candidates.map { it.await() })

internal fun selectAutomaticLyricCandidate(candidates: List<AutoLyricCandidate>): AutoLyricCandidate? {
    // Placeholder documents ("此歌曲为没有填词的纯音乐") must never win over real
    // lyrics, and must not be reported as an instrumental claim either.
    val available = candidates.map { it.copy(document = it.document.withoutPlaceholderLyrics()) }
    // This runs over the cross-platform fallback candidates only: the current
    // provider is resolved first and short-circuits before reaching here.
    // AMLL has absolute priority only for authored word timing; line-timed AMLL
    // must not suppress ordinary provider fallbacks. Within each timing class,
    // preserve the source order selected by automaticLyricSourcesFor().
    available.firstOrNull {
        it.document.source == com.lladlam.melox.core.lyrics.LyricSource.AmlL &&
            it.document.lines.isNotEmpty() &&
            hasWordTiming(it.document)
    }?.let { return it }
    // Authored AMLL is the highest-quality word-timed source. Other genuine
    // word-timed provider lyrics outrank any line-only document; among equal
    // timing classes, preserve the source order selected by the caller.
    available.asSequence()
        .filter { it.document.lines.isNotEmpty() && hasWordTiming(it.document) }
        .minByOrNull(AutoLyricCandidate::priority)
        ?.let { return it }
    val lineTimed = available
        .asSequence()
        .filter { it.document.lines.isNotEmpty() }
        // Plain text has no playback clock: prefer anything with a real timeline
        // before falling back to it, then keep the caller's source order.
        // Line-level AMLL ranks after provider line lyrics but is retained as
        // a last fallback instead of being dropped when it is the only result.
        .minWithOrNull(
            compareBy<AutoLyricCandidate> { it.document.isUnsynchronized }
                .thenBy { it.document.source == com.lladlam.melox.core.lyrics.LyricSource.AmlL }
                .thenBy { it.priority },
        )
    return lineTimed
}

private fun hasWordTiming(document: LyricsDocument): Boolean =
    document.lines.any { line -> line.syllables.isNotEmpty() }

internal fun lyricQualityScore(document: LyricsDocument): Int =
    document.lines.count { it.syllables.isNotEmpty() } * 100 +
        document.lines.count { !it.translation.isNullOrBlank() } * 10 +
        document.lines.count { !it.romanization.isNullOrBlank() } * 5 +
        document.lines.size

internal enum class LyricTrackVersion { Original, Live, Dj, Remix, Instrumental, Acoustic, Demo }

internal data class LyricTitleIdentity(
    val baseTitle: String,
    val version: LyricTrackVersion,
    val versionLabel: String,
)

internal fun lyricTitleIdentity(title: String): LyricTitleIdentity {
    val normalized = title.lowercase()
    // Word-boundary matching: substring checks classified "Alive"/"Oliver"
    // as Live and similar false positives.
    val version = when {
        Regex("(?:^|[^a-z])dj(?:[^a-z]|$)|电音|舞曲").containsMatchIn(normalized) -> LyricTrackVersion.Dj
        Regex("(?<![a-z])remix(?![a-z])|重混|混音版").containsMatchIn(normalized) -> LyricTrackVersion.Remix
        Regex("(?<![a-z])live(?![a-z])|现场|演唱会|音乐节").containsMatchIn(normalized) -> LyricTrackVersion.Live
        Regex("(?<![a-z])acoustic(?![a-z])|不插电").containsMatchIn(normalized) -> LyricTrackVersion.Acoustic
        Regex("(?<![a-z])demo(?![a-z])|试听版|小样").containsMatchIn(normalized) -> LyricTrackVersion.Demo
        Regex("(?<![a-z])(?:instrumental|karaoke)(?![a-z])|伴奏|纯音乐|off vocal").containsMatchIn(normalized) -> LyricTrackVersion.Instrumental
        else -> LyricTrackVersion.Original
    }
    val versionPattern = Regex(
        "(?i)(?:[（(【\\[]?\\s*(?:dj(?:\\s+version|\\s*版)?|[^）)】\\]]*remix\\s*版?|(?<![a-z])live(?![a-z])\\s*版?|现场版?|演唱会版?|音乐节版?|(?<![a-z])acoustic(?![a-z])\\s*版?|不插电版?|(?<![a-z])demo(?![a-z])\\s*版?|试听版|instrumental\\s*版?|伴奏版?|纯音乐|off\\s*vocal|karaoke)\\s*[）)】\\]]?)",
    )
    // Base title: bracketed credits/annotations ("(feat. X)", "(Official
    // Video)", "【动态歌词】", "(2024 Remaster)") and unbracketed feat/prod
    // suffixes are not song identity — keeping them made the same recording
    // miss across sources. Part/disc numbers ARE identity (Part 1 != Part 2)
    // and are folded into the base.
    val partKey = Regex("(?i)(?:part|pt\\.?|disc|cd)\\s*([0-9]+)")
        .find(title)?.groupValues?.get(1)?.let { "part$it" }.orEmpty()
    var stripped = title
    repeat(3) {
        stripped = stripped.replace(Regex("[（(【\\[][^）)】\\]]*[）)】\\]]"), " ")
    }
    stripped = stripped
        .replace(Regex("(?i)\\s+(?:feat\\.?|ft\\.?|featuring|prod\\.?)\\s+.+$"), "")
        .replace(
            Regex("(?i)\\s*[-–—]\\s*[^-–—]*(?:remaster(?:ed)?|single|ep|explicit|clean|mono|stereo|album version)[^-–—]*$"),
            "",
        )
        .replace(versionPattern, "")
    // A title that is entirely bracketed ("【Song】") keeps its bracket text.
    val base = normalizeLyricMatchText(stripped)
        .ifBlank { normalizeLyricMatchText(title.replace(versionPattern, "")) } + partKey
    // Canonical version label: "DJ版" and "DJ Version" are the same version;
    // the raw suffix text is not. Duration tolerance still separates
    // different live/remix recordings.
    val label = if (version == LyricTrackVersion.Original) partKey else version.name + partKey
    return LyricTitleIdentity(base, version, label)
}

/** 跨平台歌词匹配的时长容差：原版 3s，版本曲 2s（各平台时长取整/尾音差异）。 */
private const val ORIGINAL_VERSION_TOLERANCE_MS = 3_000L
private const val VERSION_TOLERANCE_MS = 2_000L

internal fun isSafeCrossProviderLyricMatch(
    targetTitle: String,
    targetArtist: String,
    targetDurationMs: Long,
    candidate: MusicTrack,
    checkDuration: Boolean = true,
): Boolean {
    val target = lyricTitleIdentity(withoutFeaturedArtistSuffix(targetTitle, targetArtist))
    val other = lyricTitleIdentity(withoutFeaturedArtistSuffix(candidate.title, candidate.artistText))
    if (target.baseTitle.isBlank() || target.baseTitle != other.baseTitle) return false
    if (target.version != other.version) return false
    if (target.version != LyricTrackVersion.Original && target.versionLabel != other.versionLabel) return false
    if (checkDuration && targetDurationMs > 0L) {
        val candidateDuration = candidate.durationMs ?: return false
        val toleranceMs = if (target.version == LyricTrackVersion.Original) {
            ORIGINAL_VERSION_TOLERANCE_MS
        } else {
            VERSION_TOLERANCE_MS
        }
        if (kotlin.math.abs(targetDurationMs - candidateDuration) > toleranceMs) return false
    }
    return lyricArtistMatches(targetArtist, candidate.artistText)
}

/**
 * Artist agreement for cross-source matching. Either side may list several
 * artists in different orders/separators, so any shared name counts. An
 * empty artist on either side is not a blanket reject: exact base title +
 * version + duration (checked by the caller) is the remaining evidence,
 * and the caller flags such matches low-confidence so they are shown once
 * but never persisted as a binding.
 */
internal fun lyricArtistMatches(targetArtist: String, candidateArtist: String): Boolean {
    fun parts(value: String): List<String> = value
        .split(Regex("\\s*(?:/|、|&|,|;|；|\\bfeat\\.?\\b|\\bft\\.?\\b)\\s*", RegexOption.IGNORE_CASE))
        .map(::normalizeLyricMatchText)
        .filter(String::isNotBlank)
    val targetParts = parts(targetArtist)
    val candidateParts = parts(candidateArtist)
    if (targetParts.isEmpty() || candidateParts.isEmpty()) return true
    return targetParts.any { target ->
        candidateParts.any { candidate ->
            candidate.contains(target) || target.contains(candidate)
        }
    }
}

private fun withoutFeaturedArtistSuffix(title: String, artist: String): String {
    val suffix = Regex("(?i)\\s+(?:feat\\.?|ft\\.?)\\s*(.+?)\\s*$").find(title) ?: return title
    val featured = normalizeLyricMatchText(suffix.groupValues[1])
    // Strip only an actual artist credit, never an arbitrary version label.
    if (featured.isBlank() || !normalizeLyricMatchText(artist).contains(featured)) return title
    return title.substring(0, suffix.range.first).trim()
}

internal fun normalizeLyricMatchText(value: String): String {
    // Full-width ASCII folds to ASCII, Traditional folds to Simplified:
    // the same title/artist written in either form must match.
    val widthFolded = buildString(value.length) {
        value.forEach { ch ->
            append(
                when (ch) {
                    in 'Ａ'..'Ｚ' -> 'A' + (ch - 'Ａ')
                    in 'ａ'..'ｚ' -> 'a' + (ch - 'ａ')
                    in '０'..'９' -> '0' + (ch - '０')
                    else -> ch
                },
            )
        }
    }
    return MeloXLyricScriptConverter.convertText(widthFolded, MeloXLyricScript.Simplified)
        .lowercase()
        .replace(Regex("[^\\p{L}\\p{N}]"), "")
}

internal fun lyricCacheKey(
    resourceId: MusicResourceId,
    title: String,
    artist: String,
    durationMs: Long,
    automaticSelection: Boolean,
    bilibiliAlignment: Boolean = false,
    binding: LyricBinding? = null,
    preference: MeloXLyricPreference = requestedLyricPreference(),
    clearGeneration: String = "",
): String = buildString {
    append(if (automaticSelection) "auto-v$AutomaticSelectionCacheVersion" else "provider")
    append(':').append(resourceId.sourceId.value).append(':').append(resourceId.value)
    if (automaticSelection) {
        append(":title:").append(normalizeLyricMatchText(title))
        append(":artist:").append(normalizeLyricMatchText(artist))
        append(":duration:").append(
            durationMs.takeIf { it > 0L }?.let { ((it + 500L) / 1_000L) * 1_000L } ?: "unknown",
        )
    }
    if (resourceId.sourceId.builtIn == MusicSource.Bilibili) append(":alignment:").append(bilibiliAlignment)
    binding?.let { append(":bound:").append(it.stableKey()) }
    if (clearGeneration.isNotBlank()) append(":gen:").append(clearGeneration)
    append(":translation-v2:").append(preference.cacheKey())
}

internal data class BilibiliLyricLoadPolicy(
    val loadMatchedLyrics: Boolean,
    val saveReplacementAssociation: Boolean,
)

internal fun bilibiliLyricLoadPolicy(
    automaticSelection: Boolean,
    alignmentEnabled: Boolean,
    durationMs: Long,
): BilibiliLyricLoadPolicy = BilibiliLyricLoadPolicy(
    loadMatchedLyrics = automaticSelection && durationMs > 0L,
    saveReplacementAssociation = automaticSelection && alignmentEnabled && durationMs > 0L,
)
