package com.lladlam.melox.ui.sonify.library

import com.lladlam.melox.ui.glass.MeloXAsyncImage

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import com.lladlam.melox.core.download.MeloXActiveDownload
import com.lladlam.melox.core.download.MeloXDownloadStore
import com.lladlam.melox.core.download.MeloXProviderDownloadStore
import com.lladlam.melox.ui.MeloXBottomContentClearance
import com.lladlam.melox.ui.glass.MeloXIosGroupedList
import com.lladlam.melox.ui.glass.MeloXPinnedListPage

/**
 * Settings-style download page: in-flight/paused tasks plus completed
 * downloads. This page is also the Downloads tab's forced entry, so
 * completed downloads must be visible/playable here exactly like the
 * classic appearance — showing only tasks made the tab claim nothing
 * was downloaded while the files sat in the local library.
 */
@Composable
internal fun SonifyDownloadProgressPage(
    downloads: MeloXDownloadStore,
    onBack: () -> Unit,
) {
    val active = downloads.activeDownloads.values.toList()
    val paused = downloads.pausedDownloads.values.toList()
    val uiContext = LocalContext.current
    val context = uiContext.applicationContext
    val providerDownloads = androidx.compose.runtime.remember(context) {
        MeloXProviderDownloadStore.get(context)
    }
    val providerAttempts = providerDownloads.attempts.entries.toList()
    val completed = downloads.downloads.toList()
    val providerCompleted = providerDownloads.downloads.toList()
    var pendingDelete by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf<Pair<String, () -> Unit>?>(null)
    }
    pendingDelete?.let { (title, delete) ->
        com.lladlam.melox.ui.glass.MeloXGlassConfirmDialog(
            title = "删除下载",
            body = "确定删除已下载歌曲「$title」吗？本地文件将一并删除，此操作不可撤销。",
            confirmLabel = "删除",
            destructive = true,
            onConfirm = { pendingDelete = null; delete() },
            onDismiss = { pendingDelete = null },
        )
    }
    MeloXPinnedListPage(
        title = "下载",
        onNavigateBack = onBack,
        bottomPadding = MeloXBottomContentClearance,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (active.isEmpty() && paused.isEmpty() && providerAttempts.isEmpty() &&
            completed.isEmpty() && providerCompleted.isEmpty()
        ) {
            item("empty") {
                MeloXIosGroupedList(surfaceColor = MaterialTheme.colorScheme.surface) {
                    Text(
                        "还没有下载的歌曲",
                        modifier = Modifier.fillMaxWidth().padding(18.dp),
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f),
                        fontSize = 15.sp,
                    )
                }
            }
            return@MeloXPinnedListPage
        }
        if (active.isNotEmpty()) {
            item("active-header") {
                SectionLabel("正在下载 · ${active.size} 首")
            }
            item("active-group") {
                MeloXIosGroupedList(surfaceColor = MaterialTheme.colorScheme.surface) {
                    active.forEachIndexed { index, item ->
                        DownloadProgressSection(
                            item = item,
                            paused = false,
                            showSeparator = index > 0,
                            onPause = { downloads.pause(item.song.id) },
                            onResume = null,
                            onCancel = { downloads.cancel(item.song.id) },
                        )
                    }
                }
            }
        }
        if (paused.isNotEmpty()) {
            item("paused-header") { SectionLabel("已暂停 · ${paused.size} 首") }
            item("paused-group") {
                MeloXIosGroupedList(surfaceColor = MaterialTheme.colorScheme.surface) {
                    paused.forEachIndexed { index, item ->
                        DownloadProgressSection(
                            item = item,
                            paused = true,
                            showSeparator = index > 0,
                            onPause = null,
                            onResume = { downloads.resume(item.song.id) },
                            onCancel = { downloads.cancel(item.song.id) },
                        )
                    }
                }
            }
        }
        if (providerAttempts.isNotEmpty()) {
            item("provider-header") {
                SectionLabel("其他服务下载 · ${providerAttempts.size} 首")
            }
            item("provider-group") {
                MeloXIosGroupedList(surfaceColor = MaterialTheme.colorScheme.surface) {
                    providerAttempts.forEachIndexed { index, (key, attempt) ->
                        val failure = providerDownloads.downloadErrors[key]
                        val running = providerDownloads.activeDownloads[key] == true
                        val progress = providerDownloads.downloadProgress[key]
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                MeloXAsyncImage(
                                    model = attempt.track.artworkUrl,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.size(46.dp).clip(RoundedCornerShape(7.dp)),
                                )
                                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                    Text(
                                        attempt.track.title,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        "${attempt.track.artistText} · ${attempt.track.id.sourceId.displayName}",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f),
                                        fontSize = 12.sp,
                                    )
                                }
                                Text(
                                    when {
                                        failure != null -> "失败"
                                        !running -> "完成中"
                                        progress == null || progress < 0f -> "…"
                                        progress <= 0f -> "排队中"
                                        else -> "${(progress.coerceIn(0f, 1f) * 100).toInt()}%"
                                    },
                                    color = if (failure != null) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurface.copy(alpha = .58f)
                                    },
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                            if (failure == null && running) {
                                AppleProgressBar(
                                    // -1f = 大小未知 -> 不确定进度。
                                    fraction = progress?.takeIf { it in 0f..1f },
                                    paused = false,
                                    modifier = Modifier.padding(start = 58.dp, end = 1.dp, top = 9.dp),
                                )
                            }
                            failure?.let { message ->
                                Text(
                                    message,
                                    color = MaterialTheme.colorScheme.error,
                                    fontSize = 12.sp,
                                    modifier = Modifier.padding(start = 58.dp, top = 6.dp),
                                )
                            }
                            Row(
                                Modifier.padding(start = 58.dp, top = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(Modifier.weight(1f))
                                if (running) {
                                    ActionText("取消", MaterialTheme.colorScheme.error) {
                                        providerDownloads.cancel(attempt.track.id)
                                    }
                                } else if (failure != null) {
                                    ActionText("重试", MaterialTheme.colorScheme.primary) {
                                        providerDownloads.retry(attempt.track.id)
                                    }
                                    ActionText("移除", MaterialTheme.colorScheme.error) {
                                        providerDownloads.dismissError(attempt.track.id)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (completed.isNotEmpty() || providerCompleted.isNotEmpty()) {
            item("completed-header") {
                SectionLabel("已下载 · ${completed.size + providerCompleted.size} 首")
            }
            item("completed-group") {
                MeloXIosGroupedList(surfaceColor = MaterialTheme.colorScheme.surface) {
                    completed.forEachIndexed { index, item ->
                        CompletedDownloadRow(
                            title = item.song.name,
                            subtitle = "${item.song.artists} · ${item.quality.title}",
                            artworkUrl = downloads.localArtworkUri(item.song.id)
                                ?: item.song.artworkUrl,
                            showSeparator = index > 0,
                            onPlay = {
                                com.lladlam.melox.playback.PlaybackCommands.playQueue(
                                    uiContext,
                                    downloads.downloadedSongs,
                                    item.song.id,
                                )
                            },
                            onDelete = { pendingDelete = item.song.name to { downloads.remove(item.song.id) } },
                        )
                    }
                    providerCompleted.forEachIndexed { index, item ->
                        CompletedDownloadRow(
                            title = item.track.title,
                            subtitle = "${item.track.artistText} · " +
                                item.track.id.sourceId.displayName,
                            artworkUrl = item.track.artworkUrl,
                            showSeparator = completed.isNotEmpty() || index > 0,
                            onPlay = {
                                com.lladlam.melox.playback.ProviderPlaybackCommands
                                    .playQueue(
                                        uiContext,
                                        providerCompleted.map { it.track },
                                        item.track.id,
                                    )
                            },
                            onDelete = {
                                pendingDelete = item.track.title to
                                    { providerDownloads.remove(item.track.id) }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompletedDownloadRow(
    title: String,
    subtitle: String,
    artworkUrl: Any?,
    showSeparator: Boolean,
    onPlay: () -> Unit,
    onDelete: () -> Unit,
) {
    val separator = MaterialTheme.colorScheme.onSurface.copy(alpha = .10f)
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (showSeparator) Modifier.drawTopSeparator(separator) else Modifier)
            .clickable(onClick = onPlay)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MeloXAsyncImage(
            model = artworkUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(46.dp).clip(RoundedCornerShape(7.dp)),
        )
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(
                title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                subtitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f),
                fontSize = 12.sp,
            )
        }
        ActionText("删除", MaterialTheme.colorScheme.error, onDelete)
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 5.dp),
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f),
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
    )
}

@Composable
private fun DownloadProgressSection(
    item: MeloXActiveDownload,
    paused: Boolean,
    showSeparator: Boolean,
    onPause: (() -> Unit)?,
    onResume: (() -> Unit)?,
    onCancel: () -> Unit,
) {
    val separator = MaterialTheme.colorScheme.onSurface.copy(alpha = .10f)
    Column(
        Modifier
            .fillMaxWidth()
            .then(
                if (showSeparator) Modifier.drawTopSeparator(separator) else Modifier,
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MeloXAsyncImage(
                model = item.song.artworkUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(46.dp).clip(RoundedCornerShape(7.dp)),
            )
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(
                    item.song.name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    item.song.artists,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = .5f),
                    fontSize = 12.sp,
                )
            }
            val fraction = item.fractionCompleted
            Text(
                when {
                    item.queued && !paused -> "排队中"
                    fraction == null -> "…"
                    else -> "${(fraction * 100).toInt()}%"
                },
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .58f),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
        }
        AppleProgressBar(
            fraction = if (item.queued && !paused) 0f else item.fractionCompleted,
            paused = paused,
            modifier = Modifier.padding(start = 58.dp, end = 1.dp, top = 9.dp),
        )
        Row(
            Modifier.padding(start = 58.dp, top = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                buildString {
                    append(formatBytes(item.bytesPerSecond))
                    append("/s")
                    item.expectedByteCount?.let {
                        append(" · ")
                        append(formatBytes(it))
                    }
                },
                modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
                fontSize = 10.sp,
            )
            if (onPause != null) ActionText(if (paused) "继续" else "暂停", MaterialTheme.colorScheme.primary, onPause)
            if (onResume != null) ActionText("继续", MaterialTheme.colorScheme.primary, onResume)
            ActionText("取消", MaterialTheme.colorScheme.error, onCancel)
        }
    }
}

@Composable
private fun ActionText(text: String, color: androidx.compose.ui.graphics.Color, onClick: () -> Unit) {
    Text(
        text,
        modifier = Modifier.clickable(onClick = onClick).padding(start = 14.dp, top = 2.dp, bottom = 2.dp),
        color = color,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
    )
}

/** Thin, capsule-shaped Apple-style progress bar (no Material track/stop indicator). */
@Composable
private fun AppleProgressBar(
    fraction: Float?,
    paused: Boolean,
    modifier: Modifier = Modifier,
) {
    val target = fraction?.coerceIn(0f, 1f) ?: 0f
    val animated by animateFloatAsState(target, tween(260), label = "download-progress")
    val infinite = rememberInfiniteTransition(label = "download-indeterminate")
    val indeterminate by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1200, easing = LinearEasing)),
        label = "download-indeterminate-offset",
    )
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = .13f)
    val fill = MaterialTheme.colorScheme.onSurface.copy(alpha = if (paused) .35f else .78f)
    Box(
        modifier
            .fillMaxWidth()
            .height(3.dp)
            .clip(CircleShape)
            .background(track),
    ) {
        if (fraction != null) {
            if (animated > .001f) {
                Box(
                    Modifier
                        .fillMaxWidth(animated)
                        .height(3.dp)
                        .clip(CircleShape)
                        .background(fill),
                )
            }
        } else {
            Canvas(Modifier.fillMaxWidth().height(3.dp)) {
                val segment = size.width * .28f
                val x = (size.width + segment) * indeterminate - segment
                drawRoundRect(
                    color = fill,
                    topLeft = Offset(x, 0f),
                    size = Size(segment, size.height),
                    cornerRadius = CornerRadius(size.height / 2f),
                )
            }
        }
    }
}

private fun Modifier.drawTopSeparator(color: androidx.compose.ui.graphics.Color): Modifier =
    this.then(
        Modifier.drawBehind {
            drawLine(
                color = color,
                start = Offset(16.dp.toPx(), 0f),
                end = Offset(size.width - 16.dp.toPx(), 0f),
                strokeWidth = 1.dp.toPx(),
            )
        },
    )

private fun formatBytes(value: Long): String = when {
    value >= 1_048_576 -> "%.1f MB".format(value / 1_048_576f)
    value >= 1_024 -> "%.0f KB".format(value / 1_024f)
    else -> "$value B"
}
