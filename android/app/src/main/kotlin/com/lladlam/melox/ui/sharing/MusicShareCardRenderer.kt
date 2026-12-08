package com.lladlam.melox.ui.sharing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Renders the share poster on a software Canvas. All layout is authored at
 * 1080x1350 and multiplied by the width scale, so the small in-app preview and
 * the exported image are pixel-consistent.
 *
 * Template: blurred enlarged cover as backdrop, centered square artwork,
 * left-aligned title/artist under it, hairline divider, up to a handful of
 * selected lyric lines, small brand at the bottom-right.
 */
internal enum class MusicShareStyle(val posterWidth: Int, val posterHeight: Int) {
    /** Style 1: 4:5 cover poster with gradient backdrop (default, no lyrics). */
    Poster(1080, 1350),

    /** Style 2: 1:1 pastel lyric card, only offered once lyrics are selected. */
    Square(1080, 1080),
}

internal object MusicShareCardRenderer {
    const val PosterWidth = 1080
    const val PosterHeight = 1350
    const val PreviewWidth = 540
    const val PreviewHeight = 675

    private val titleTypeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    private val bodyTypeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)

    suspend fun render(
        data: MusicShareData,
        lyrics: List<String>,
        palette: MusicSharePalette,
        cover: Bitmap?,
        brand: String,
        brandIcon: Bitmap? = null,
        style: MusicShareStyle = MusicShareStyle.Poster,
        width: Int = style.posterWidth,
        height: Int = style.posterHeight,
    ): Bitmap = withContext(Dispatchers.Default) {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val scale = width / style.posterWidth.toFloat()
        if (style == MusicShareStyle.Square) {
            drawSquare(canvas, data, lyrics, palette, cover, brand, brandIcon, width.toFloat(), height.toFloat(), scale)
        } else {
            drawBackdrop(canvas, width, height, palette)
            drawContent(canvas, data, lyrics, palette, cover, brand, brandIcon, width.toFloat(), height.toFloat(), scale)
        }
        bitmap
    }

    private fun drawBackdrop(
        canvas: Canvas,
        width: Int,
        height: Int,
        palette: MusicSharePalette,
    ) {
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawColor(palette.topColor)
        canvas.drawRect(
            0f, 0f, w, h,
            Paint().apply {
                shader = LinearGradient(
                    0f, 0f, 0f, h,
                    palette.topColor, palette.bottomColor,
                    Shader.TileMode.CLAMP,
                )
            },
        )
    }

    private fun drawContent(
        canvas: Canvas,
        data: MusicShareData,
        lyrics: List<String>,
        palette: MusicSharePalette,
        cover: Bitmap?,
        brand: String,
        brandIcon: Bitmap?,
        width: Float,
        height: Float,
        scale: Float,
    ) {
        val textColor = if (palette.lightText) Color.WHITE else Color.rgb(24, 24, 24)
        val shadow = if (palette.lightText) Color.argb(80, 0, 0, 0) else 0

        val coverSize = (if (lyrics.isEmpty()) 700f else 620f) * scale
        val coverLeft = (width - coverSize) / 2f
        val coverTop = (if (lyrics.isEmpty()) 128f else 92f) * scale
        drawCover(canvas, cover, coverLeft, coverTop, coverSize, scale)

        val brandBaseline = height - 48f * scale
        val titlePaint = textPaint(scale, 66f, textColor, titleTypeface, shadow)
        var cursor = coverTop + coverSize + 54f * scale
        val titleLines = wrapText(data.title.ifBlank { "未知歌曲" }, titlePaint, coverSize, 2)
        cursor = drawBlock(canvas, titleLines, titlePaint, coverLeft, cursor, 80f * scale, coverSize)

        val artist = data.artist.trim()
        if (artist.isNotEmpty()) {
            val artistPaint = textPaint(scale, 34f, withAlpha(textColor, 0.74f), bodyTypeface, shadow)
            val artistTop = cursor + 4f * scale
            canvas.drawText(ellipsize(artistPaint, artist, coverSize), coverLeft, artistTop - artistPaint.fontMetrics.ascent, artistPaint)
            cursor = artistTop + 38f * scale
        }

        val dividerY = cursor + 26f * scale
        canvas.drawLine(
            coverLeft, dividerY, coverLeft + 64f * scale, dividerY,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = withAlpha(textColor, 0.40f)
                strokeWidth = 2.5f * scale
            },
        )

        if (lyrics.isNotEmpty()) {
            drawLyrics(canvas, lyrics, coverLeft, coverSize, dividerY + 38f * scale, brandBaseline - 26f * scale, scale, textColor, shadow)
        }

        val brandPaint = textPaint(scale, 26f, withAlpha(textColor, 0.60f), bodyTypeface, shadow, Paint.Align.RIGHT)
        val brandRight = width - 40f * scale
        canvas.drawText(brand, brandRight, brandBaseline, brandPaint)
        if (brandIcon != null) {
            val iconSize = 34f * scale
            val iconRight = brandRight - brandPaint.measureText(brand) - 12f * scale
            val metrics = brandPaint.fontMetrics
            val centerY = brandBaseline + (metrics.ascent + metrics.descent) / 2f
            canvas.drawBitmap(
                brandIcon,
                Rect(0, 0, brandIcon.width, brandIcon.height),
                RectF(iconRight - iconSize, centerY - iconSize / 2f, iconRight, centerY + iconSize / 2f),
                Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG),
            )
        }
    }

    /**
     * Style 2: square pastel card. Small artwork + title/artist header at the
     * top, oversized bold lyric lines in the middle, brand mark bottom-left.
     */
    private fun drawSquare(
        canvas: Canvas,
        data: MusicShareData,
        lyrics: List<String>,
        palette: MusicSharePalette,
        cover: Bitmap?,
        brand: String,
        brandIcon: Bitmap?,
        width: Float,
        height: Float,
        scale: Float,
    ) {
        val ink = if (palette.cardLightText) Color.WHITE else Color.rgb(26, 26, 27)
        canvas.drawRect(0f, 0f, width, height, Paint().apply { color = palette.frameColor })

        val inset = 116f * scale
        val card = RectF(inset, inset, width - inset, height - inset)
        val cardRadius = 66f * scale
        canvas.drawRoundRect(
            card, cardRadius, cardRadius,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.cardColor
                setShadowLayer(30f * scale, 0f, 12f * scale, Color.argb(46, 0, 0, 0))
            },
        )

        val pad = 64f * scale
        val thumbSize = 132f * scale
        val thumbLeft = card.left + pad
        val thumbTop = card.top + pad
        drawThumb(canvas, cover, thumbLeft, thumbTop, thumbSize, scale)

        val textLeft = thumbLeft + thumbSize + 30f * scale
        val textWidth = card.right - pad - textLeft
        val titlePaint = textPaint(scale, 48f, ink, titleTypeface)
        val titleLines = wrapText(data.title.ifBlank { "未知歌曲" }, titlePaint, textWidth, 2)
        var cursor = drawBlock(canvas, titleLines, titlePaint, textLeft, thumbTop + 4f * scale, 58f * scale, textWidth)

        val artist = data.artist.trim()
        if (artist.isNotEmpty()) {
            val artistPaint = textPaint(scale, 34f, withAlpha(ink, 0.70f), bodyTypeface)
            canvas.drawText(
                ellipsize(artistPaint, artist, textWidth),
                textLeft, cursor + 6f * scale - artistPaint.fontMetrics.ascent, artistPaint,
            )
            cursor += 6f * scale + 40f * scale
        }

        val lyricTop = maxOf(thumbTop + thumbSize + 48f * scale, cursor + 30f * scale, card.top + 300f * scale)
        val brandBaseline = card.bottom - pad
        val lyricBottom = brandBaseline - 60f * scale - 44f * scale
        if (lyrics.isNotEmpty()) {
            drawSquareLyrics(canvas, lyrics, card.left + pad, card.right - card.left - pad * 2f, lyricTop, lyricBottom, scale, ink)
        }

        val brandPaint = textPaint(scale, 46f, ink, titleTypeface)
        val iconSize = 60f * scale
        var brandTextLeft = card.left + pad
        if (brandIcon != null) {
            val metrics = brandPaint.fontMetrics
            val centerY = brandBaseline + (metrics.ascent + metrics.descent) / 2f
            canvas.drawBitmap(
                brandIcon,
                Rect(0, 0, brandIcon.width, brandIcon.height),
                RectF(card.left + pad, centerY - iconSize / 2f, card.left + pad + iconSize, centerY + iconSize / 2f),
                Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG),
            )
            brandTextLeft = card.left + pad + iconSize + 16f * scale
        }
        canvas.drawText(brand, brandTextLeft, brandBaseline, brandPaint)
    }

    private fun drawSquareLyrics(
        canvas: Canvas,
        lyrics: List<String>,
        left: Float,
        maxWidth: Float,
        top: Float,
        bottomLimit: Float,
        scale: Float,
        ink: Int,
    ) {
        var size = 72f
        while (true) {
            val paint = textPaint(scale, size, ink, titleTypeface)
            val lineHeight = size * 1.22f * scale
            val wrapped = lyrics.flatMap { wrapText(it, paint, maxWidth, 2) }
            val maxShown = minOf(wrapped.size, ((bottomLimit - top) / lineHeight).toInt().coerceAtLeast(1))
            if (wrapped.size <= maxShown || size <= 42f) {
                val shown = wrapped.take(maxShown).toMutableList()
                if (wrapped.size > maxShown && shown.isNotEmpty()) {
                    shown[shown.lastIndex] = ellipsize(paint, shown.last() + "…", maxWidth)
                }
                drawBlock(canvas, shown, paint, left, top, lineHeight, maxWidth)
                return
            }
            size -= 4f
        }
    }

    private fun drawThumb(canvas: Canvas, cover: Bitmap?, left: Float, top: Float, size: Float, scale: Float) {
        val rect = RectF(left, top, left + size, top + size)
        val radius = 18f * scale
        val path = Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(path)
        if (cover == null) {
            canvas.drawRect(rect, Paint().apply { color = Color.argb(36, 0, 0, 0) })
        } else {
            val square = minOf(cover.width, cover.height).coerceAtLeast(1)
            val src = Rect(
                (cover.width - square) / 2,
                (cover.height - square) / 2,
                (cover.width + square) / 2,
                (cover.height + square) / 2,
            )
            canvas.drawBitmap(cover, src, rect, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        }
        canvas.restore()
    }

    private fun drawLyrics(
        canvas: Canvas,
        lyrics: List<String>,
        left: Float,
        maxWidth: Float,
        top: Float,
        bottomLimit: Float,
        scale: Float,
        textColor: Int,
        shadow: Int,
    ) {
        var size = 40f
        var gap = 62f
        while (true) {
            val paint = textPaint(scale, size, withAlpha(textColor, 0.94f), bodyTypeface, shadow)
            val wrapped = lyrics.flatMap { wrapText(it, paint, maxWidth, 2) }
            val maxShown = minOf(6, ((bottomLimit - top) / (gap * scale)).toInt().coerceAtLeast(1))
            if (wrapped.size <= maxShown || size <= 27f) {
                val shown = wrapped.take(maxShown).toMutableList()
                if (wrapped.size > maxShown && shown.isNotEmpty()) {
                    shown[shown.lastIndex] = ellipsize(paint, shown.last() + "…", maxWidth)
                }
                drawBlock(canvas, shown, paint, left, top, gap * scale, maxWidth)
                return
            }
            size -= 3f
            gap -= 4f
        }
    }

    private fun drawCover(canvas: Canvas, cover: Bitmap?, left: Float, top: Float, size: Float, scale: Float) {
        val rect = RectF(left, top, left + size, top + size)
        val radius = 20f * scale
        canvas.drawRoundRect(
            rect, radius, radius,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(1, 0, 0, 0)
                setShadowLayer(34f * scale, 0f, 14f * scale, Color.argb(150, 0, 0, 0))
            },
        )
        val path = Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(path)
        if (cover == null) {
            canvas.drawRect(rect, Paint().apply { color = Color.argb(44, 255, 255, 255) })
        } else {
            val side = size.toInt().coerceAtLeast(1)
            val wash = blurredWash(cover, side, side)
            canvas.drawBitmap(wash, null, rect, Paint(Paint.FILTER_BITMAP_FLAG))
            wash.recycle()
            // Preserve the artwork's own aspect ratio inside the square window.
            val square = minOf(cover.width, cover.height).coerceAtLeast(1)
            val src = Rect(
                (cover.width - square) / 2,
                (cover.height - square) / 2,
                (cover.width + square) / 2,
                (cover.height + square) / 2,
            )
            canvas.drawBitmap(cover, src, rect, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        }
        canvas.restore()
        // Hairline rim keeps dark artwork from melting into a dark backdrop.
        canvas.drawRoundRect(
            rect, radius, radius,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 1.5f * scale
                color = Color.argb(44, 255, 255, 255)
            },
        )
    }

    private fun drawBlock(
        canvas: Canvas,
        lines: List<String>,
        paint: Paint,
        left: Float,
        top: Float,
        lineHeight: Float,
        maxWidth: Float,
    ): Float {
        var baseline = top - paint.fontMetrics.ascent
        for ((index, line) in lines.withIndex()) {
            canvas.drawText(ellipsize(paint, line, maxWidth), left, baseline, paint)
            if (index != lines.lastIndex) baseline += lineHeight
        }
        return top + lines.size * lineHeight
    }

    private fun textPaint(
        scale: Float,
        sizePx: Float,
        color: Int,
        typeface: Typeface,
        shadowColor: Int = 0,
        align: Paint.Align = Paint.Align.LEFT,
    ): Paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize = sizePx * scale
        this.color = color
        this.typeface = typeface
        textAlign = align
        if (shadowColor != 0) setShadowLayer(6f * scale, 0f, 2f * scale, shadowColor)
    }

    private fun wrapText(text: String, paint: Paint, maxWidth: Float, maxLines: Int): List<String> {
        val lines = mutableListOf<String>()
        val builder = StringBuilder()
        for (ch in text) {
            if (ch == '\n') {
                builder.toString().trim().takeIf(String::isNotEmpty)?.let(lines::add)
                builder.clear()
                if (lines.size >= maxLines) return lines
                continue
            }
            builder.append(ch)
            if (paint.measureText(builder.toString()) > maxWidth) {
                var breakAt = builder.lastIndexOf(" ")
                if (breakAt <= 0) breakAt = builder.length - 1
                val head = builder.substring(0, breakAt).trimEnd()
                val rest = builder.substring(breakAt).trimStart()
                if (head.isNotEmpty()) lines += head
                builder.clear().append(rest)
                if (lines.size >= maxLines) return lines
            }
        }
        if (builder.isNotBlank() && lines.size < maxLines) lines += builder.toString().trim()
        return lines
    }

    private fun ellipsize(paint: Paint, text: String, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 1 && paint.measureText(text.substring(0, end) + "…") > maxWidth) end--
        return text.substring(0, end).trimEnd() + "…"
    }

    private fun blurredWash(cover: Bitmap, width: Int, height: Int): Bitmap {
        val seedSize = 24
        val seed = Bitmap.createBitmap(seedSize, seedSize, Bitmap.Config.ARGB_8888)
        val square = minOf(cover.width, cover.height).coerceAtLeast(1)
        val src = Rect(
            (cover.width - square) / 2,
            (cover.height - square) / 2,
            (cover.width + square) / 2,
            (cover.height + square) / 2,
        )
        Canvas(seed).drawBitmap(cover, src, Rect(0, 0, seedSize, seedSize), Paint(Paint.FILTER_BITMAP_FLAG))
        val mid = Bitmap.createScaledBitmap(seed, 72, 72, true)
        seed.recycle()
        val wash = Bitmap.createScaledBitmap(mid, width.coerceAtLeast(1), height.coerceAtLeast(1), true)
        mid.recycle()
        return wash
    }

    private fun withAlpha(color: Int, alpha: Float): Int =
        Color.argb((Color.alpha(color) * alpha).toInt().coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
}
