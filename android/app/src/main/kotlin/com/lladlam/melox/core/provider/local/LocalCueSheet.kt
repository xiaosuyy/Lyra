package com.lladlam.melox.core.provider.local

/**
 * Minimal CUE sheet parser: FILE / TRACK / TITLE / PERFORMER / INDEX 01.
 * Enough to split a single-file album rip into per-track library entries
 * with clip windows; pregap (INDEX 00) and REM lines are ignored.
 */
internal object LocalCueSheet {
    data class CueTrack(
        val number: Int,
        val title: String?,
        val performer: String?,
        val startMs: Long,
    )

    data class CueSheet(
        val fileName: String?,
        val albumTitle: String?,
        val albumPerformer: String?,
        val tracks: List<CueTrack>,
    )

    fun parse(text: String): CueSheet? {
        var fileName: String? = null
        var albumTitle: String? = null
        var albumPerformer: String? = null
        val tracks = mutableListOf<CueTrack>()
        var currentNumber: Int? = null
        var currentTitle: String? = null
        var currentPerformer: String? = null
        var currentStartMs: Long? = null

        fun flush() {
            val number = currentNumber ?: return
            val start = currentStartMs ?: return
            tracks += CueTrack(number, currentTitle, currentPerformer, start)
        }

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim().trim('\uFEFF')
            if (line.isEmpty()) continue
            val keyword = line.substringBefore(' ').uppercase()
            val rest = line.substringAfter(' ', "").trim()
            when (keyword) {
                "FILE" -> if (fileName == null) fileName = unquote(rest.substringBeforeLast(' '))
                    .ifBlank { unquote(rest) }
                "TRACK" -> {
                    flush()
                    currentNumber = rest.substringBefore(' ').toIntOrNull()
                    currentTitle = null
                    currentPerformer = null
                    currentStartMs = null
                }
                "TITLE" -> if (currentNumber == null) albumTitle = unquote(rest)
                    else currentTitle = unquote(rest)
                "PERFORMER" -> if (currentNumber == null) albumPerformer = unquote(rest)
                    else currentPerformer = unquote(rest)
                "INDEX" -> {
                    val parts = rest.split(Regex("\\s+"))
                    if (parts.size >= 2 && parts[0] == "01") {
                        currentStartMs = parseCueTime(parts[1])
                    }
                }
            }
        }
        flush()
        val sorted = tracks.sortedBy { it.startMs }
        if (sorted.size < 2) return null
        return CueSheet(fileName, albumTitle, albumPerformer, sorted)
    }

    /** mm:ss:ff (75 frames per second) -> milliseconds. */
    fun parseCueTime(value: String): Long? {
        val parts = value.split(':')
        if (parts.size != 3) return null
        val minutes = parts[0].toLongOrNull() ?: return null
        val seconds = parts[1].toLongOrNull() ?: return null
        val frames = parts[2].toLongOrNull() ?: return null
        if (minutes < 0 || seconds !in 0..59 || frames !in 0..74) return null
        return minutes * 60_000L + seconds * 1_000L + frames * 1_000L / 75L
    }

    private fun unquote(value: String): String =
        value.trim().removeSurrounding("\"").trim()
}
