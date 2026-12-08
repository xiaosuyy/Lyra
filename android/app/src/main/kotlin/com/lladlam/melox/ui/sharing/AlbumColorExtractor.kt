package com.lladlam.melox.ui.sharing

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import com.lladlam.melox.ui.player.ArtworkDynamicPaletteProvider
import kotlin.math.abs

/** Colors resolved once per poster; the renderer stays pure and testable. */
internal data class MusicSharePalette(
    val topColor: Int,
    val bottomColor: Int,
    val lightText: Boolean,
    // Style 2 (square lyric card): muted mid-tone canvas with a lighter same-hue
    // card floating on it, mirroring the reference template.
    val frameColor: Int = topColor,
    val cardColor: Int = topColor,
    val cardLightText: Boolean = lightText,
)

/**
 * The backdrop is a same-hue gradient built from the cover's dominant color:
 * a lifted tone at the top fading into a deep tone at the bottom, which keeps
 * the white typography readable without a blurred cover wash.
 */
internal object AlbumColorExtractor {
    suspend fun extract(context: Context, artworkUrl: String?): MusicSharePalette {
        val palette = ArtworkDynamicPaletteProvider.paletteFor(context, artworkUrl)
        val cells = palette.cells.ifEmpty { listOf(palette.average) }
        val main = dominantColor(cells, palette.average)
        val top = tune(main, targetLightness = 0.42f).toArgb()
        val bottom = tune(main, targetLightness = 0.14f).toArgb()
        val midLuma = ColorUtils.calculateLuminance(top) * 0.4f + ColorUtils.calculateLuminance(bottom) * 0.6f
        // Style 2 keeps the artwork's hue but dials saturation down: the frame
        // sits at mid lightness and the card one notch above it, like the
        // pastel lyric-card reference.
        val frame = tune(main, targetLightness = 0.56f, minSaturation = 0.06f, maxSaturation = 0.34f, spread = 0.05f)
        val card = tune(main, targetLightness = 0.68f, minSaturation = 0.08f, maxSaturation = 0.40f, spread = 0.05f)
        return MusicSharePalette(
            topColor = top,
            bottomColor = bottom,
            lightText = midLuma < 0.55f,
            frameColor = frame.toArgb(),
            cardColor = card.toArgb(),
            // Card lightness is floored near 0.63, so ink text is normally the
            // right call; only a genuinely dark card flips to white.
            cardLightText = card.luminance() < 0.35f,
        )
    }

    /** Most vivid cell, biased toward mid luminance so near-black/white cells lose. */
    private fun dominantColor(cells: List<Color>, fallback: Color): Color {
        var best = fallback
        var bestScore = -1f
        for (cell in cells) {
            val hsl = FloatArray(3)
            ColorUtils.colorToHSL(cell.toArgb(), hsl)
            val score = hsl[1] * (1f - abs(cell.luminance() - 0.55f) / 0.55f)
            if (score > bestScore) {
                bestScore = score
                best = cell
            }
        }
        return best
    }

    private fun tune(
        color: Color,
        targetLightness: Float,
        minSaturation: Float = 0.16f,
        maxSaturation: Float = 0.92f,
        spread: Float = 0.08f,
    ): Color {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(color.toArgb(), hsl)
        hsl[1] = hsl[1].coerceIn(minSaturation, maxSaturation)
        hsl[2] = hsl[2].coerceIn(targetLightness - spread, targetLightness + spread)
        return Color(ColorUtils.HSLToColor(hsl))
    }
}
