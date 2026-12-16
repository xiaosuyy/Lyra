package com.lladlam.melox.ui.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.SubcomposeAsyncImage
import coil3.request.ImageRequest

/**
 * Shared artwork image with a real placeholder/error state.
 *
 * Bare `AsyncImage` leaves a transparent hole while loading and forever on
 * error (76 of 114 call sites had neither), which reads as missing artwork
 * and shifts nothing only because callers fixed the size. This wrapper keeps
 * the caller's modifier/size and paints a neutral surface with a music-note
 * glyph until (or unless) the image arrives.
 */
@Composable
fun MeloXAsyncImage(
    model: Any?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    colorFilter: ColorFilter? = null,
    alpha: Float = 1f,
) {
    SubcomposeAsyncImage(
        model = model,
        contentDescription = contentDescription,
        modifier = modifier,
        contentScale = contentScale,
        colorFilter = colorFilter,
        alpha = alpha,
        loading = { MeloXArtworkPlaceholder() },
        error = { MeloXArtworkPlaceholder() },
        // Host-only failure log (never the full URL: signed artwork URLs
        // carry credentials in the query). Without this a cover failure is
        // a silent placeholder with nothing in exported logs to diagnose.
        onError = { state ->
            android.util.Log.w(
                "MeloXArtwork",
                "load failed host=${artworkModelHost(model)} error=${state.result.throwable}",
            )
        },
    )
}

@Composable
fun MeloXArtworkPlaceholder(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        MeloXSymbolIcon(
            symbol = MeloXSymbol.MusicNote,
            modifier = Modifier.size(20.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.68f),
            contentDescription = null,
        )
    }
}

/** Host (or scheme for local/plugin models) of an artwork model, for logs. */
internal fun artworkModelHost(model: Any?): String {
    val raw = when (model) {
        is ImageRequest -> model.data.toString()
        else -> model?.toString()
    } ?: return "null"
    val uri = runCatching { android.net.Uri.parse(raw) }.getOrNull()
    return uri?.host ?: uri?.scheme ?: "unknown"
}
