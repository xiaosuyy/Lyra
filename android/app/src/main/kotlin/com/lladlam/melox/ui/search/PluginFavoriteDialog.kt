package com.lladlam.melox.ui.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lladlam.melox.core.music.model.MusicTrack
import com.lladlam.melox.core.plugin.PluginMusicProvider
import com.lladlam.melox.ui.glass.MeloXGlassButton
import com.lladlam.melox.ui.glass.MeloXGlassButtonStyle
import com.lladlam.melox.ui.glass.MeloXGlassDialog
import com.lladlam.melox.ui.glass.MeloXTypography
import com.lladlam.melox.ui.glass.inheritAmbientFamily
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun PluginFavoriteDialog(provider: PluginMusicProvider, track: MusicTrack, dismiss: () -> Unit, visible: Boolean = true) {
    key(provider, track.id) { PluginFavoriteContent(provider, track, dismiss, visible) }
}

@Composable
private fun PluginFavoriteContent(provider: PluginMusicProvider, track: MusicTrack, dismiss: () -> Unit, visible: Boolean) {
    val scope = rememberCoroutineScope()
    var favorite by remember(track.id) { mutableStateOf<Boolean?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(provider, track.id, visible) {
        if (!visible) return@LaunchedEffect
        try { favorite = provider.isFavorite(track) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { error = com.lladlam.melox.core.plugin.PluginErrors.describe(failure) }
    }
    MeloXGlassDialog(visible = visible, onDismiss = dismiss, busy = busy) {
        Text(track.title, style = MeloXTypography.title2.inheritAmbientFamily(), fontWeight = FontWeight.Bold)
        Text(
            error ?: favorite?.let { if (it) "已收藏到 ${provider.displayName}" else "尚未收藏到 ${provider.displayName}" } ?: "正在读取收藏状态…",
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = .6f),
            modifier = Modifier.padding(top = 6.dp),
        )
        Row(
            Modifier.fillMaxWidth().padding(top = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MeloXGlassButton(
                onClick = dismiss,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(vertical = 11.dp),
            ) { Text("关闭") }
            MeloXGlassButton(
                onClick = {
                    if (busy || favorite == null) return@MeloXGlassButton
                    busy = true
                    scope.launch {
                        try {
                            provider.setFavorite(track, !favorite!!)
                            favorite = !favorite!!
                            error = null
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            error = com.lladlam.melox.core.plugin.PluginErrors.describe(failure)
                        } finally {
                            busy = false
                        }
                    }
                },
                modifier = Modifier.weight(1f),
                enabled = favorite != null && !busy,
                style = MeloXGlassButtonStyle.BorderedProminent,
                contentPadding = PaddingValues(vertical = 11.dp),
            ) { Text(if (favorite == true) "取消音源收藏" else "收藏到音源") }
        }
    }
}
