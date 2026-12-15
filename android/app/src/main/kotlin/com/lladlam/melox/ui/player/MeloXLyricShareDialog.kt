package com.lladlam.melox.ui.player

import com.lladlam.melox.ui.meloXUserMessage

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import com.lladlam.melox.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lladlam.melox.core.lyrics.LyricLine
import com.lladlam.melox.ui.glass.MeloXAsyncImage
import com.lladlam.melox.ui.glass.MeloXGlassButton
import com.lladlam.melox.ui.glass.MeloXGlassButtonStyle
import com.lladlam.melox.ui.glass.MeloXGlassSheet
import kotlinx.coroutines.launch

@Composable
internal fun MeloXLyricShareDialog(
    state: MeloXPlaybackUiState,
    lines: List<LyricLine>,
    initialIndex: Int,
    onDismiss: () -> Unit,
    visible: Boolean = true,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val foreground = MaterialTheme.colorScheme.onSurface
    val surfaceForeground = MaterialTheme.colorScheme.onSurface
    val scope = rememberCoroutineScope()
    var selected by remember(lines, initialIndex) {
        mutableStateOf(if (lines.isEmpty()) emptySet() else setOf(initialIndex.coerceIn(lines.indices)))
    }
    var generating by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    // 与海报分享同一形态：玻璃 sheet（取消/标题/操作同排），不再是
    // 全屏 Dialog 自成一套。列表 weight 限高滚动，底部按钮始终可达。
    MeloXGlassSheet(
        visible = visible,
        onDismiss = onDismiss,
        modifier = Modifier.heightIn(
            max = with(LocalConfiguration.current) { screenHeightDp.dp * 0.86f },
        ),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(
                    max = with(LocalConfiguration.current) { screenHeightDp.dp * 0.82f },
                )
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.action_cancel), color = MaterialTheme.colorScheme.primary, fontSize = 15.sp, modifier = Modifier.clickable(onClick = onDismiss).padding(horizontal = 6.dp, vertical = 8.dp))
                Text(stringResource(R.string.lyric_share_title), Modifier.weight(1f), color = foreground, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                Text(stringResource(R.string.library_select_all), color = MaterialTheme.colorScheme.primary, fontSize = 15.sp, modifier = Modifier.clickable { selected = lines.indices.toSet() }.padding(horizontal = 6.dp, vertical = 8.dp))
            }

            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                MeloXAsyncImage(state.artworkUrl, null, contentScale = ContentScale.Crop, modifier = Modifier.size(72.dp).clip(RoundedCornerShape(12.dp)))
                Column(Modifier.weight(1f).padding(start = 14.dp)) {
                    Text(state.title, color = foreground, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text(state.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = foreground.copy(alpha = .58f))
                    Text(stringResource(R.string.lyric_share_selected, selected.size), fontSize = 12.sp, color = foreground.copy(alpha = 0.62f), modifier = Modifier.padding(top = 4.dp))
                }
            }

            LazyColumn(
                Modifier.weight(1f, fill = false).fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                itemsIndexed(lines, key = { index, line -> "share-$index-${line.timeMs}" }) { index, line ->
                    val chosen = index in selected
                    val shape = RoundedCornerShape(when {
                        !chosen -> 14.dp
                        index - 1 !in selected && index + 1 in selected -> 14.dp
                        index - 1 in selected && index + 1 !in selected -> 14.dp
                        else -> 5.dp
                    })
                    Box(
                        Modifier.fillMaxWidth().clip(shape)
                            .background(if (chosen) MaterialTheme.colorScheme.primary.copy(alpha = .18f) else MaterialTheme.colorScheme.onSurface.copy(alpha = .06f))
                            .clickable {
                                selected = if (chosen) selected - index else selected + index
                            }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        Text(line.text, color = surfaceForeground, fontSize = 17.sp, lineHeight = 23.sp, fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
            }

            error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp, modifier = Modifier.padding(vertical = 4.dp)) }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ShareButton(stringResource(R.string.lyric_share_text), Modifier.weight(1f), selected.isNotEmpty() && !generating, prominent = false) {
                    val chosen = selected.sorted().mapNotNull(lines::getOrNull)
                    val text = buildString {
                        append(chosen.joinToString("\n") { it.text })
                        append("\n——《${state.title}》 · ${state.artist}")
                    }
                    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), resources.getString(R.string.lyric_share_title)))
                }
                ShareButton(if (generating) stringResource(R.string.lyric_share_generating) else stringResource(R.string.lyric_share_image), Modifier.weight(1f), selected.isNotEmpty() && !generating, prominent = true) {
                    generating = true; error = null
                    scope.launch {
                        runCatching { shareLyricImage(context, state, selected.sorted().mapNotNull(lines::getOrNull)) }
                            .onFailure { error = it.meloXUserMessage(resources.getString(R.string.lyric_share_image_failed)) }
                        generating = false
                    }
                }
            }
        }
    }
}

@Composable
private fun ShareButton(
    text: String,
    modifier: Modifier,
    enabled: Boolean,
    prominent: Boolean,
    onClick: () -> Unit,
) {
    MeloXGlassButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        style = if (prominent) {
            MeloXGlassButtonStyle.BorderedProminent
        } else {
            MeloXGlassButtonStyle.Bordered
        },
        shape = RoundedCornerShape(14.dp),
        contentPadding = PaddingValues(vertical = 13.dp),
    ) {
        Text(text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}
