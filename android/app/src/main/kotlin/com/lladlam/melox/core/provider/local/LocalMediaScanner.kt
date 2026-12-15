package com.lladlam.melox.core.provider.local

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.lladlam.melox.core.lyrics.LyricFileParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.io.File

class LocalMediaScanner(
    private val context: Context,
    private val repository: LocalMusicRepository = LocalMusicRepository(context),
) {
    private val artworkScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * 扫描设备（MediaStore + 已授权的 SAF 目录）得到候选歌曲，但不写入本地曲库。
     * 供「导入本地歌曲」先展示候选让用户勾选，确认后再选择性导入。
     */
    /**
     * A scope that could not be scanned. Previous records inside it are
     * preserved instead of being wiped by the partial result.
     * [rootUri] null = MediaStore scope; [documentId] null = whole root.
     */
    private data class FailedScope(
        val rootUri: String?,
        val documentId: String? = null,
        val label: String,
    )

    private data class ScanOutcome(
        val records: List<LocalTrackRecord>,
        /** A source errored (permission revoked, provider died, …). */
        val failed: Boolean,
        /** User-visible partial-scan notices (dead root, depth cap, metadata). */
        val warnings: List<String> = emptyList(),
        val failedScopes: List<FailedScope> = emptyList(),
    )

    /** Human-readable name for a SAF tree/document id, for guidance text. */
    private fun documentLabel(documentId: String): String =
        documentId.substringAfterLast('/').substringAfterLast(':')
            .ifBlank { documentId }

    private fun rootLabel(treeUri: Uri): String = runCatching {
        documentLabel(DocumentsContract.getTreeDocumentId(treeUri))
    }.getOrDefault(treeUri.toString())

    private fun guidanceMessage(outcomes: List<ScanOutcome>): String {
        val warnings = outcomes.flatMap { it.warnings }.distinct()
        if (warnings.isEmpty()) return LocalMusicRepository.DEFAULT_SCAN_GUIDANCE
        val shown = warnings.take(4).joinToString("；")
        val more = if (warnings.size > 4) "；另有 ${warnings.size - 4} 项" else ""
        return "本地扫描未完全完成：$shown$more。已保留原有记录，其余目录已正常刷新；" +
            "请检查对应文件夹权限后重新扫描。"
    }

    /** Previous records that live inside a failed scope and must survive. */
    private fun preservedFromFailedScopes(
        previous: List<LocalTrackRecord>,
        outcomes: List<ScanOutcome>,
    ): List<LocalTrackRecord> {
        val scopes = outcomes.flatMap { it.failedScopes }
        if (scopes.isEmpty()) return emptyList()
        return previous.filter { record ->
            scopes.any { scope ->
                when {
                    scope.rootUri == null ->
                        // MediaStore records carry no SAF root.
                        record.sourceRootUri == null &&
                            !record.contentUri.contains(".fileprovider/")
                    scope.documentId == null -> record.sourceRootUri == scope.rootUri
                    else -> record.sourceRootUri == scope.rootUri &&
                        (record.contentUri.contains(Uri.encode(scope.documentId)) ||
                            record.contentUri.contains(scope.documentId))
                }
            }
        }
    }

    suspend fun scanCandidates(): List<LocalTrackRecord> = withContext(Dispatchers.IO) {
        coroutineScope {
            val previousByUri = repository.tracks().associateBy { it.contentUri }
            val mediaStore = async(Dispatchers.IO) { scanMediaStore() }
            val trees = repository.scanRoots().map { root ->
                async(Dispatchers.IO) {
                    val tree = Uri.parse(root.uri)
                    scanTree(tree, tree, previousByUri = previousByUri)
                }
            }
            val outcomes = listOf(mediaStore.await()) + trees.awaitAll()
            if (outcomes.any { it.failed || it.warnings.isNotEmpty() }) {
                repository.recordScanFailure(guidanceMessage(outcomes))
            } else {
                repository.clearScanFailure()
            }
            dedupeSameFile(outcomes.flatMap { it.records })
        }
    }

    /**
     * Same file via MediaStore + SAF + download export produces different
     * fileKeys; collapse those channels, keeping the record that already
     * carries user data (favorite/recognition).
     *
     * Identity must not swallow genuinely different files: same display
     * name + size + duration in *different folders*, with different
     * title/artist/album, or different CUE windows are different tracks
     * and all survive. Folder is only known for SAF records; a channel
     * without folder info (MediaStore/export) may merge with a known one.
     */
    private fun dedupeSameFile(records: List<LocalTrackRecord>): List<LocalTrackRecord> {
        val existing = repository.tracks().associateBy { it.fileKey }
        fun score(candidate: LocalTrackRecord): Int {
            val old = existing[candidate.fileKey]
            return (if (candidate.cueStartMs != null) 8 else 0) +
                (if (old?.isFavorite == true || candidate.isFavorite) 4 else 0) +
                (if (old?.recognizedNeteaseId != null || candidate.recognizedNeteaseId != null) 2 else 0) +
                (if (!candidate.artworkUri.isNullOrBlank()) 1 else 0)
        }
        fun folderOf(record: LocalTrackRecord): String? {
            if (record.sourceRootUri == null) return null
            val decoded = runCatching { Uri.decode(record.contentUri) }.getOrDefault(record.contentUri)
            // SAF document id looks like primary:Music/Album/song.mp3
            val path = decoded.substringAfterLast("/document/", "")
                .substringAfter(':', "")
            val folder = path.substringBeforeLast('/', "")
            return folder.takeIf(String::isNotBlank)?.lowercase()
        }
        fun sameFile(a: LocalTrackRecord, b: LocalTrackRecord): Boolean {
            if (a.fileKey == b.fileKey) return true
            if (a.cueStartMs != null || b.cueStartMs != null) {
                return a.contentUri == b.contentUri && a.cueStartMs == b.cueStartMs
            }
            if (a.sizeBytes <= 0L || b.sizeBytes <= 0L) return false
            if (a.displayName.trim().lowercase() != b.displayName.trim().lowercase()) return false
            if (a.sizeBytes != b.sizeBytes) return false
            if (a.durationMs / 1000L != b.durationMs / 1000L) return false
            if (a.title.trim().lowercase() != b.title.trim().lowercase()) return false
            if (a.artist.trim().lowercase() != b.artist.trim().lowercase()) return false
            if (a.album.trim().lowercase() != b.album.trim().lowercase()) return false
            val folderA = folderOf(a)
            val folderB = folderOf(b)
            return folderA == null || folderB == null || folderA == folderB
        }
        val kept = mutableListOf<LocalTrackRecord>()
        records.forEach { record ->
            val index = kept.indexOfFirst { sameFile(it, record) }
            if (index < 0) {
                kept += record
            } else if (score(record) > score(kept[index])) {
                kept[index] = record
            }
        }
        return kept
    }

    suspend fun scanAll(): List<LocalTrackRecord> = withContext(Dispatchers.IO) {
        // 扫描开始前已知的记录集合：扫描期间新导入的记录不在结果里时
        // 不能被整表替换删掉；已知且文件已消失的照常移除。
        val previous = repository.tracks()
        val knownKeysAtScanStart = previous.mapTo(HashSet()) { it.fileKey }
        val previousByUri = previous.associateBy { it.contentUri }
        val outcomes = coroutineScope {
            val mediaStore = async(Dispatchers.IO) { scanMediaStore() }
            val trees = repository.scanRoots().map { root ->
                async(Dispatchers.IO) {
                    val tree = Uri.parse(root.uri)
                    scanTree(tree, tree, previousByUri = previousByUri)
                }
            }
            listOf(mediaStore.await()) + trees.awaitAll()
        }
        // Partial failure (one dead SAF root, MediaStore denied, a subtree
        // unreadable) must neither wipe the failed scope's records nor
        // block the healthy scopes from refreshing: preserve previous
        // records inside failed scopes, merge the fresh rest, and surface
        // guidance naming what failed.
        if (outcomes.any { it.failed || it.warnings.isNotEmpty() }) {
            repository.recordScanFailure(guidanceMessage(outcomes))
        } else {
            repository.clearScanFailure()
        }
        val preserved = preservedFromFailedScopes(previous, outcomes)
        val records = dedupeSameFile(preserved + outcomes.flatMap { it.records })
        // 下载同步进本地曲库的记录（应用内文件，不在 MediaStore 里）不能因为一次
        // 扫描被清掉；只要文件还在就继续保留。
        val downloaded = repository.tracks().filter { record ->
            record.contentUri.contains(".fileprovider/") &&
                runCatching {
                    com.lladlam.melox.core.download.MeloXDownloadLibraryExport
                        .keepsLocalRecord(context, record.contentUri)
                }.getOrDefault(false)
        }
        val merged = dedupeSameFile(downloaded + records)
        repository.replaceTracks(
            merged,
            mergeWithExisting = true,
            knownKeysAtScanStart = knownKeysAtScanStart,
        )
        extractMissingArtwork(merged)
        cleanupOrphanArtwork()
        merged
    }

    /** Delete extracted cover files no longer referenced by any record. */
    private fun cleanupOrphanArtwork() {
        runCatching {
            val referenced = repository.tracks()
                .mapNotNull { it.artworkUri }
                .mapNotNull { uri ->
                    runCatching { Uri.parse(uri).path }.getOrNull()
                        ?.substringAfterLast('/')
                }
                .toSet()
            context.filesDir.listFiles()
                ?.filter { it.name.startsWith("local-artwork-") && it.name !in referenced }
                ?.forEach { runCatching { it.delete() } }
        }
    }

    /**
     * 同步提取缺封面的记录的内嵌图（供「导入本地歌曲」在刷新列表前等待完成）。
     * 「导入本地歌曲」走 scanCandidates 时不会自动提取（scanAll 才有），
     * 导入完成后必须显式调用，否则导入的歌曲在曲库里没有封面。
     */
    suspend fun extractArtworkNow(records: List<LocalTrackRecord>) =
        extractMissingArtwork(records.filter { it.artworkUri.isNullOrBlank() })

    private fun scanMediaStore(): ScanOutcome {
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_MODIFIED,
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                MediaStore.Audio.Media.RELATIVE_PATH
            } else {
                @Suppress("DEPRECATION") MediaStore.Audio.Media.DATA
            },
        )
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
        val uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        return runCatching {
            val cursor = context.contentResolver.query(uri, projection, selection, null, null)
                ?: return ScanOutcome(
                    emptyList(),
                    failed = true,
                    warnings = listOf("系统媒体库无法读取（音频权限可能已失效）"),
                    failedScopes = listOf(FailedScope(null, label = "系统媒体库")),
                )
            val (records, dirByKey) = cursor.use { readRecords(it, projection, null) }
            ScanOutcome(applyMediaStoreSidecars(records, dirByKey), failed = false)
        }.getOrElse {
            ScanOutcome(
                emptyList(),
                failed = true,
                warnings = listOf("系统媒体库无法读取（音频权限可能已失效）"),
                failedScopes = listOf(FailedScope(null, label = "系统媒体库")),
            )
        }
    }

    /**
     * MediaStore parity with SAF scans: .cue sheets split single-file rips
     * and folder.jpg/cover.jpg provide artwork, grouped by the audio
     * file's directory (RELATIVE_PATH, or DATA dirname pre-API-29).
     * Sidecars come from the Files collection; failure there only loses
     * the sidecars, never the audio records.
     */
    private fun applyMediaStoreSidecars(
        records: List<LocalTrackRecord>,
        dirByKey: Map<String, String>,
    ): List<LocalTrackRecord> {
        if (records.isEmpty()) return records
        val dirs = dirByKey.values.toSet()
        if (dirs.isEmpty()) return records
        val cueByDir = HashMap<String, MutableList<Pair<Uri, String>>>()
        val artworkByDir = HashMap<String, Uri>()
        runCatching {
            val filesUri = MediaStore.Files.getContentUri("external")
            val pathColumn = if (android.os.Build.VERSION.SDK_INT >= 29) {
                MediaStore.Files.FileColumns.RELATIVE_PATH
            } else {
                @Suppress("DEPRECATION") MediaStore.Files.FileColumns.DATA
            }
            val projection = arrayOf(
                MediaStore.Files.FileColumns._ID,
                MediaStore.Files.FileColumns.DISPLAY_NAME,
                pathColumn,
            )
            context.contentResolver.query(filesUri, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val name = cursor.string(projection, MediaStore.Files.FileColumns.DISPLAY_NAME)
                        .orEmpty()
                    val isCue = name.substringAfterLast('.', "").lowercase() == "cue"
                    val isArtwork = name.lowercase() in FolderArtworkNames
                    if (!isCue && !isArtwork) continue
                    val rawPath = cursor.string(projection, pathColumn).orEmpty()
                    val dir = if (android.os.Build.VERSION.SDK_INT >= 29) {
                        rawPath.trim('/')
                    } else {
                        rawPath.substringBeforeLast('/', "")
                    }
                    if (dir !in dirs && dirs.none { it.trim('/') == dir }) continue
                    val id = cursor.string(projection, MediaStore.Files.FileColumns._ID)
                        ?: continue
                    val sidecarUri = filesUri.buildUpon().appendPath(id).build()
                    if (isCue) {
                        cueByDir.getOrPut(dir) { mutableListOf() } += sidecarUri to name
                    } else if (dir !in artworkByDir) {
                        artworkByDir[dir] = sidecarUri
                    }
                }
            }
        }
        if (cueByDir.isEmpty() && artworkByDir.isEmpty()) return records
        return records.groupBy { dirByKey[it.fileKey].orEmpty().trim('/') }
            .flatMap { (dir, group) ->
                val withArtwork = group.map { record ->
                    artworkByDir[dir]?.let {
                        record.copy(folderArtworkUri = it.toString())
                    } ?: record
                }
                applyCueSheets(withArtwork, cueByDir[dir].orEmpty())
            }
    }

    private suspend fun scanTree(
        treeUri: Uri,
        documentUri: Uri,
        depth: Int = 0,
        previousByUri: Map<String, LocalTrackRecord> = emptyMap(),
    ): ScanOutcome = coroutineScope {
        if (depth > 8) {
            // Depth cap must be surfaced, not a silent truncation; previous
            // records under the skipped subtree are preserved via the scope.
            val skippedId = runCatching { DocumentsContract.getDocumentId(documentUri) }
                .getOrDefault(documentUri.toString())
            return@coroutineScope ScanOutcome(
                emptyList(),
                failed = false,
                warnings = listOf(
                    "目录「${documentLabel(skippedId)}」层级超过 8 层，更深层文件未扫描",
                ),
                failedScopes = listOf(
                    FailedScope(treeUri.toString(), skippedId, documentLabel(skippedId)),
                ),
            )
        }
        val documentId = if (depth == 0) {
            DocumentsContract.getTreeDocumentId(treeUri)
        } else {
            DocumentsContract.getDocumentId(documentUri)
        }
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val directories = mutableListOf<Uri>()
        class AudioFile(val uri: Uri, val name: String, val mime: String, val size: Long, val modified: Long)
        val files = mutableListOf<AudioFile>()
        val lyricFiles = mutableListOf<Pair<Uri, String>>()
        val cueFiles = mutableListOf<Pair<Uri, String>>()
        var folderArtwork: Uri? = null
        var failed = false
        runCatching {
            val cursor = context.contentResolver.query(childrenUri, projection, null, null, null)
            if (cursor == null) {
                failed = true
            } else {
                cursor.use {
                    while (it.moveToNext()) {
                        val childId = it.string(projection, DocumentsContract.Document.COLUMN_DOCUMENT_ID) ?: continue
                        val name = it.string(projection, DocumentsContract.Document.COLUMN_DISPLAY_NAME).orEmpty()
                        val mime = it.string(projection, DocumentsContract.Document.COLUMN_MIME_TYPE).orEmpty()
                        val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            directories += childUri
                        } else if (isAudio(name, mime)) {
                            files += AudioFile(
                                childUri,
                                name,
                                mime,
                                it.long(projection, DocumentsContract.Document.COLUMN_SIZE),
                                it.long(projection, DocumentsContract.Document.COLUMN_LAST_MODIFIED),
                            )
                        } else if (name.substringAfterLast('.', "").lowercase() in setOf("lrc", "krc", "qrc", "ttml", "lys", "lyl", "txt")) {
                            lyricFiles += childUri to name
                        } else if (name.substringAfterLast('.', "").lowercase() == "cue") {
                            cueFiles += childUri to name
                        } else if (name.lowercase() in FolderArtworkNames) {
                            folderArtwork = childUri
                        }
                    }
                }
            }
        }.onFailure { failed = true }
        val fileSlots = Semaphore(4)
        val nested = directories.map { child ->
            async(Dispatchers.IO) { scanTree(treeUri, child, depth + 1, previousByUri) }
        }
        val metadataWarnings = java.util.Collections.synchronizedList(mutableListOf<String>())
        val current = files.map { file ->
            async(Dispatchers.IO) {
                fileSlots.withPermit {
                    val uri = file.uri
                    val name = file.name
                    // Single-file metadata failure must not silently drop
                    // the record: keep the previous one, or synthesize a
                    // basic record from the file entry, and surface it.
                    val record = readMetadata(uri, name, file.mime, treeUri.toString(), file.size, file.modified)
                        ?: run {
                            metadataWarnings += "「$name」元数据读取失败，已保留原有记录"
                            previousByUri[uri.toString()] ?: LocalTrackRecord(
                                fileKey = stableKey(uri.toString()),
                                contentUri = uri.toString(),
                                displayName = name,
                                title = name.substringBeforeLast('.'),
                                artist = "未知歌手",
                                album = "",
                                durationMs = 0L,
                                mimeType = file.mime,
                                sizeBytes = file.size,
                                lastModifiedMs = file.modified,
                                sourceRootUri = treeUri.toString(),
                                codec = LocalAudioFormats.codecOf(name, file.mime),
                            )
                        }
                    val documents = lyricFiles.filter { (_, lyricName) ->
                        lyricName.substringBeforeLast('.').equals(name.substringBeforeLast('.'), ignoreCase = true)
                    }.mapNotNull { (lyricUri, _) ->
                        runCatching {
                            context.contentResolver.openInputStream(lyricUri)?.use {
                                LyricFileParser.parse(it.readBytes())
                            }
                        }.getOrNull()?.takeIf { it.lines.isNotEmpty() }
                    }
                    val sidecarLyrics = documents.maxByOrNull { document ->
                        document.lines.count { it.syllables.isNotEmpty() } * 100 + document.lines.size
                    }
                    // Embedded lyrics (ID3 USLT / Vorbis LYRICS) when no
                    // sidecar file exists for this track.
                    val lyrics = sidecarLyrics ?: runCatching {
                        context.contentResolver.openInputStream(uri)?.use {
                            LocalEmbeddedLyrics.read(it)
                        }
                    }.getOrNull()
                    record.copy(
                        cachedLyrics = lyrics,
                        folderArtworkUri = folderArtwork?.toString(),
                    )
                }
            }
        }
        val nestedOutcomes = nested.awaitAll()
        val currentRecords = current.awaitAll().filterNotNull()
        val ownWarnings = buildList {
            if (failed) {
                add(
                    if (depth == 0) {
                        "文件夹「${rootLabel(treeUri)}」无法读取（授权可能已失效），已保留其原有记录"
                    } else {
                        "文件夹「${documentLabel(documentId)}」无法读取，已保留其原有记录"
                    },
                )
            }
            // Cap per-folder metadata notices; the count still shows.
            val distinct = metadataWarnings.distinct()
            addAll(distinct.take(3))
            if (distinct.size > 3) add("另有 ${distinct.size - 3} 个文件元数据读取失败")
        }
        ScanOutcome(
            records = applyCueSheets(currentRecords, cueFiles) +
                nestedOutcomes.flatMap { it.records },
            failed = failed || nestedOutcomes.any { it.failed },
            warnings = ownWarnings + nestedOutcomes.flatMap { it.warnings },
            failedScopes = buildList {
                if (failed) {
                    add(
                        FailedScope(
                            rootUri = treeUri.toString(),
                            documentId = if (depth == 0) null else documentId,
                            label = if (depth == 0) rootLabel(treeUri) else documentLabel(documentId),
                        ),
                    )
                }
                addAll(nestedOutcomes.flatMap { it.failedScopes })
            },
        )
    }

    /**
     * Split single-file album rips by their .cue sheet. A cue matches by its
     * FILE entry or by sharing the audio file's basename in the same folder.
     */
    private fun applyCueSheets(
        records: List<LocalTrackRecord>,
        cueFiles: List<Pair<Uri, String>>,
    ): List<LocalTrackRecord> {
        if (cueFiles.isEmpty() || records.isEmpty()) return records
        val sheets = cueFiles.mapNotNull { (uri, name) ->
            val text = runCatching {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    val bytes = input.readBytes()
                    // CUE sheets are often GBK/Shift-JIS; UTF-8 first, then GBK.
                    runCatching {
                        java.nio.charset.Charset.forName("UTF-8").newDecoder()
                            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                            .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
                    }.getOrElse {
                        runCatching { String(bytes, java.nio.charset.Charset.forName("GBK")) }
                            .getOrDefault(String(bytes, Charsets.UTF_8))
                    }
                }
            }.getOrNull() ?: return@mapNotNull null
            val sheet = LocalCueSheet.parse(text) ?: return@mapNotNull null
            name.substringBeforeLast('.').lowercase() to sheet
        }
        if (sheets.isEmpty()) return records
        return records.flatMap { record ->
            val base = record.displayName.substringBeforeLast('.').lowercase()
            val sheet = sheets.firstOrNull { (cueBase, sheet) ->
                cueBase == base ||
                    sheet.fileName?.equals(record.displayName, ignoreCase = true) == true
            }?.second ?: return@flatMap listOf(record)
            if (record.durationMs > 0L &&
                sheet.tracks.any { it.startMs >= record.durationMs }
            ) {
                return@flatMap listOf(record)
            }
            sheet.tracks.mapIndexed { index, track ->
                val endMs = sheet.tracks.getOrNull(index + 1)?.startMs
                    ?: record.durationMs.takeIf { it > track.startMs }
                record.copy(
                    fileKey = stableKey("${record.contentUri}#cue${track.number}"),
                    title = track.title?.takeIf(String::isNotBlank)
                        ?: "${record.title} (${track.number})",
                    artist = track.performer?.takeIf(String::isNotBlank)
                        ?: sheet.albumPerformer?.takeIf(String::isNotBlank)
                        ?: record.artist,
                    album = sheet.albumTitle?.takeIf(String::isNotBlank) ?: record.album,
                    durationMs = endMs?.let { it - track.startMs }?.takeIf { it > 0L }
                        ?: record.durationMs,
                    cachedLyrics = null,
                    cueStartMs = track.startMs,
                    cueEndMs = endMs,
                )
            }
        }
    }

    private fun readRecords(
        cursor: Cursor,
        projection: Array<String>,
        rootUri: String?,
    ): Pair<List<LocalTrackRecord>, Map<String, String>> {
        val result = mutableListOf<LocalTrackRecord>()
        val dirByKey = HashMap<String, String>()
        while (cursor.moveToNext()) {
            val id = cursor.string(projection, MediaStore.Audio.Media._ID) ?: continue
            val contentUri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI.buildUpon().appendPath(id).build()
            val name = cursor.string(projection, MediaStore.Audio.Media.DISPLAY_NAME).orEmpty()
            val mime = cursor.string(projection, MediaStore.Audio.Media.MIME_TYPE)
            // APE/WMA/DSF etc. have no decoder: never enter the library.
            if (!LocalAudioFormats.isSupported(name, mime)) continue
            val durationMs = cursor.long(projection, MediaStore.Audio.Media.DURATION)
            val sizeBytes = cursor.long(projection, MediaStore.Audio.Media.SIZE)
            val dir = if (android.os.Build.VERSION.SDK_INT >= 29) {
                cursor.string(projection, MediaStore.Audio.Media.RELATIVE_PATH)
                    .orEmpty().trim('/')
            } else {
                @Suppress("DEPRECATION")
                cursor.string(projection, MediaStore.Audio.Media.DATA)
                    .orEmpty().substringBeforeLast('/', "")
            }
            dirByKey[stableKey(contentUri.toString())] = dir
            result += LocalTrackRecord(
                fileKey = stableKey(contentUri.toString()),
                contentUri = contentUri.toString(),
                displayName = name,
                title = cursor.string(projection, MediaStore.Audio.Media.TITLE).orEmpty().ifBlank { name.substringBeforeLast('.') },
                artist = cursor.string(projection, MediaStore.Audio.Media.ARTIST).orEmpty().ifBlank { "未知歌手" },
                album = cursor.string(projection, MediaStore.Audio.Media.ALBUM).orEmpty(),
                durationMs = durationMs,
                mimeType = mime,
                sizeBytes = sizeBytes,
                codec = LocalAudioFormats.codecOf(name, mime),
                // No size/duration estimate: embedded art/tags/container
                // overhead made it a fabricated bitrate. Unknown = null;
                // resolve-time probing fills the real value.
                bitrateBps = null,
                lastModifiedMs = cursor.long(projection, MediaStore.Audio.Media.DATE_MODIFIED) * 1_000L,
                sourceRootUri = rootUri,
                artworkUri = null,
            )
        }
        return result to dirByKey
    }

    private fun readMetadata(
        uri: Uri,
        displayName: String,
        mimeType: String,
        rootUri: String,
        sizeBytes: Long = 0L,
        lastModifiedMs: Long = 0L,
    ): LocalTrackRecord? {
        val retriever = MediaMetadataRetriever()
        return runCatching {
            retriever.setDataSource(context, uri)
            LocalTrackRecord(
                fileKey = stableKey(uri.toString()),
                contentUri = uri.toString(),
                displayName = displayName,
                title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                    ?.takeIf(String::isNotBlank) ?: displayName.substringBeforeLast('.'),
                artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                    ?.takeIf(String::isNotBlank) ?: "未知歌手",
                album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty(),
                durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L,
                mimeType = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
                    ?.takeIf(String::isNotBlank) ?: mimeType,
                bitrateBps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)
                    ?.toIntOrNull()?.takeIf { it > 0 },
                sampleRateHz = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)
                    ?.toIntOrNull()?.takeIf { it > 0 },
                codec = LocalAudioFormats.codecOf(
                    displayName,
                    extractorAudioMime(uri)
                        ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
                        ?: mimeType,
                ),
                sizeBytes = sizeBytes,
                lastModifiedMs = lastModifiedMs,
                sourceRootUri = rootUri,
                artworkUri = null,
            )
        }.getOrNull().also { runCatching { retriever.release() } }
    }

    /** Real track codec mime (audio/alac vs audio/mp4a-latm) via MediaExtractor. */
    private fun extractorAudioMime(uri: Uri): String? {
        val extractor = android.media.MediaExtractor()
        return runCatching {
            extractor.setDataSource(context, uri, null)
            (0 until extractor.trackCount).firstNotNullOfOrNull { index ->
                extractor.getTrackFormat(index)
                    .getString(android.media.MediaFormat.KEY_MIME)
                    ?.takeIf { it.startsWith("audio/") }
            }
        }.getOrNull().also { runCatching { extractor.release() } }
    }

    private fun isAudio(name: String, mimeType: String): Boolean =
        LocalAudioFormats.isSupported(name, mimeType)

    private suspend fun extractMissingArtwork(records: List<LocalTrackRecord>) {
        val missing = records.filter { it.artworkUri.isNullOrBlank() }
        if (missing.isEmpty()) return
        val slots = Semaphore(3)
        val extracted = coroutineScope {
            missing.map { record ->
                async(Dispatchers.IO) {
                    slots.withPermit {
                        val uri = runCatching { Uri.parse(record.contentUri) }.getOrNull() ?: return@withPermit null
                        readEmbeddedArtwork(uri, record.fileKey)?.let { record.fileKey to it }
                    }
                }
            }.awaitAll().filterNotNull()
        }
        if (extracted.isNotEmpty()) repository.updateArtwork(extracted.toMap())
    }

    private fun readEmbeddedArtwork(uri: Uri, key: String): String? {
        val retriever = MediaMetadataRetriever()
        return runCatching {
            retriever.setDataSource(context, uri)
            val bytes = retriever.embeddedPicture ?: return@runCatching null
            val file = File(context.filesDir, "local-artwork-${stableKey(key)}.jpg")
            // Atomic: temp + rename so a kill mid-write cannot truncate the
            // previously extracted cover.
            val temp = File(context.filesDir, file.name + ".tmp")
            temp.outputStream().use { it.write(bytes) }
            if (!temp.renameTo(file)) {
                temp.copyTo(file, overwrite = true)
                temp.delete()
            }
            Uri.fromFile(file).toString()
        }.getOrNull().also { runCatching { retriever.release() } }
    }

    private fun stableKey(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    private companion object {
        val FolderArtworkNames = setOf(
            "folder.jpg", "folder.jpeg", "folder.png", "folder.webp",
            "cover.jpg", "cover.jpeg", "cover.png", "cover.webp",
            "front.jpg", "front.jpeg", "front.png",
            "album.jpg", "album.jpeg", "album.png",
            "artwork.jpg", "artwork.png",
        )
    }

    private fun Cursor.string(projection: Array<String>, column: String): String? =
        getColumnIndex(column).takeIf { it >= 0 }?.let(::getString)

    private fun Cursor.long(projection: Array<String>, column: String): Long =
        getColumnIndex(column).takeIf { it >= 0 }?.let(::getLong) ?: 0L
}
