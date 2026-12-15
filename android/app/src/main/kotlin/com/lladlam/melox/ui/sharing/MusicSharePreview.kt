package com.lladlam.melox.ui.sharing

import com.lladlam.melox.ui.meloXUserMessage

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import com.lladlam.melox.R
import com.lladlam.melox.ui.glass.MeloXGlassButton
import com.lladlam.melox.ui.glass.MeloXGlassButtonStyle
import com.lladlam.melox.ui.glass.MeloXGlassSegmentedControl
import com.lladlam.melox.ui.glass.MeloXGlassSheet
import com.lladlam.melox.ui.glass.MeloXSymbol
import com.lladlam.melox.ui.glass.MeloXSymbolIcon
import com.lladlam.melox.ui.player.MeloXProviderLyricsLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class MusicShareScene(
    val cover: Bitmap?,
    val palette: MusicSharePalette,
)

private const val MaxSelectedLyrics = 4

/**
 * Single share surface used by every song entry point: live poster preview,
 * optional 0–4 lyric lines, then a PNG handed to the system share sheet.
 */
@Composable
internal fun MusicSharePreviewDialog(
    data: MusicShareData,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val brand = stringResource(R.string.app_name)
    val brandIcon = remember(context) {
        runCatching {
            context.packageManager.getApplicationIcon(context.packageName).toBitmap(96, 96)
        }.getOrNull()
    }
    val sheetScroll = rememberScrollState()
    val lyricsScroll = rememberScrollState()

    var scene by remember(data) { mutableStateOf<MusicShareScene?>(null) }
    var lyricTexts by remember(data) { mutableStateOf<List<String>>(emptyList()) }
    var lyricsLoaded by remember(data) { mutableStateOf(false) }
    var selected by remember(data) { mutableStateOf<Set<Int>>(emptySet()) }
    var styleChoice by remember(data) { mutableStateOf(MusicShareStyle.Poster) }
    var preview by remember(data) { mutableStateOf<Bitmap?>(null) }
    var busy by remember(data) { mutableStateOf(false) }
    var error by remember(data) { mutableStateOf<String?>(null) }

    LaunchedEffect(data) {
        scene = withContext(Dispatchers.IO) {
            MusicShareScene(
                cover = ShareCoverLoader.load(context, data.artworkUrl),
                palette = AlbumColorExtractor.extract(context, data.artworkUrl),
            )
        }
    }
    LaunchedEffect(data) {
        val document = runCatching {
            MeloXProviderLyricsLoader.load(
                context = context,
                mediaId = data.mediaId,
                title = data.title,
                artist = data.artist,
                album = data.album,
                artworkUrl = data.artworkUrl,
                durationMs = data.durationMs,
            )
        }.getOrNull()
        lyricTexts = document?.lines
            ?.mapNotNull { line -> line.text.trim().takeIf(String::isNotBlank) }
            .orEmpty()
        lyricsLoaded = true
    }

    val chosenLyrics = remember(lyricTexts, selected) {
        selected.sorted().mapNotNull(lyricTexts::getOrNull)
    }
    // No lyrics → always style 1. Style 2 only becomes reachable after the
    // user picks at least one line, and the choice sticks while they do.
    val effectiveStyle = if (chosenLyrics.isEmpty()) MusicShareStyle.Poster else styleChoice
    LaunchedEffect(scene, chosenLyrics, effectiveStyle, brand) {
        val ready = scene ?: return@LaunchedEffect
        preview = MusicShareCardRenderer.render(
            data = data,
            lyrics = chosenLyrics,
            palette = ready.palette,
            cover = ready.cover,
            brand = brand,
            brandIcon = brandIcon,
            style = effectiveStyle,
            width = effectiveStyle.posterWidth / 2,
            height = effectiveStyle.posterHeight / 2,
        )
    }

    MeloXGlassSheet(
        visible = true,
        onDismiss = onDismiss,
        modifier = Modifier.heightIn(
            max = with(LocalConfiguration.current) { screenHeightDp.dp * 0.86f },
        ),
    ) {
        // 返回只收起海报预览，回到打开它的操作面板（调用方恢复状态）。
        BackHandler(onBack = onDismiss)
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(sheetScroll)
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "取消",
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 15.sp,
                    modifier = Modifier
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 6.dp, vertical = 8.dp),
                )
                Text(
                    "分享海报",
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.width(44.dp))
            }

            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Box(
                    Modifier
                        .width(268.dp)
                        .aspectRatio(if (effectiveStyle == MusicShareStyle.Square) 1f else 0.8f)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color.Black.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    val bitmap = preview
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = "分享海报预览",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit,
                        )
                    } else {
                        CircularProgressIndicator(
                            Modifier.size(26.dp),
                            color = MaterialTheme.colorScheme.primary,
                            strokeWidth = 2.5.dp,
                        )
                    }
                }
            }

            if (chosenLyrics.isNotEmpty()) {
                MeloXGlassSegmentedControl(
                    items = listOf("样式1", "样式2"),
                    selectedIndex = if (effectiveStyle == MusicShareStyle.Square) 1 else 0,
                    onSelected = { styleChoice = if (it == 1) MusicShareStyle.Square else MusicShareStyle.Poster },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 16.dp),
                )
            }

            if (lyricTexts.isNotEmpty()) {
                Text(
                    "歌词 · 已选 ${selected.size}/$MaxSelectedLyrics",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f),
                    modifier = Modifier.padding(top = 16.dp, bottom = 4.dp, start = 2.dp),
                )
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 148.dp)
                        .verticalScroll(lyricsScroll),
                ) {
                    lyricTexts.forEachIndexed { index, text ->
                        val isSelected = index in selected
                        Text(
                            text = text,
                            fontSize = 14.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (isSelected) 1f else 0.55f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 1.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (isSelected) {
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.13f)
                                    } else {
                                        Color.Transparent
                                    },
                                )
                                .clickable {
                                    selected = when {
                                        index in selected -> selected - index
                                        selected.size >= MaxSelectedLyrics -> selected
                                        else -> selected + index
                                    }
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                        )
                    }
                }
            } else if (!lyricsLoaded) {
                Text(
                    "正在获取歌词…",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f),
                    modifier = Modifier.padding(top = 14.dp, start = 2.dp),
                )
            }

            error?.let {
                Text(
                    it,
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }

            MeloXGlassButton(
                onClick = {
                    val ready = scene ?: return@MeloXGlassButton
                    error = null
                    busy = true
                    scope.launch {
                        val full = MusicShareCardRenderer.render(
                            data = data,
                            lyrics = chosenLyrics,
                            palette = ready.palette,
                            cover = ready.cover,
                            brand = brand,
                            brandIcon = brandIcon,
                            style = effectiveStyle,
                        )
                        runCatching { MusicShareExporter.share(context, full, data) }
                            .onSuccess { onDismiss() }
                            .onFailure { error = it.meloXUserMessage("分享失败，请重试") }
                        full.recycle()
                        busy = false
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 18.dp),
                enabled = scene != null && !busy,
                style = MeloXGlassButtonStyle.BorderedProminent,
                shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(vertical = 13.dp),
            ) {
                Text(if (busy) "正在生成…" else "分享", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(8.dp))
                MeloXSymbolIcon(MeloXSymbol.Share, Modifier.size(18.dp), Color.White, iconSize = 18.sp)
            }
        }
    }
}
