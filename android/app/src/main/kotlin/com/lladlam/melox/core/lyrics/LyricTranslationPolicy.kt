package com.lladlam.melox.core.lyrics

/**
 * Decides whether a lyric document needs a translation, and combines a
 * translation track from another source when the timelines line up.
 *
 * Rules (2026-11-15):
 *  - Main lyric language == the requested lyric language → no translation.
 *  - Chinese Simplified / Traditional are the *same* language: only the script
 *    conversion runs, a translation would be redundant.
 *  - Any other mismatch → a translation in the requested language is required.
 *  - A translation whose detected language differs from the request is dropped
 *    instead of being shown as if it were the requested language.
 */
internal enum class LyricTranslationDecision {
    /** Main lyric already is in the requested language: keep it, drop translation. */
    KeepMainOnly,

    /** Same language, different Chinese script: convert glyphs, drop translation. */
    ConvertScriptOnly,

    /** Different language: a translation matching the request may be used. */
    NeedTranslation,
}

internal object LyricTranslationPolicy {
    /** Line-start tolerance when merging a translation track from another source. */
    const val COMBINE_TOLERANCE_MS = 120L

    /** At least this share of the main lines must find a partner line. */
    const val COMBINE_MIN_MATCH_RATIO = 0.6

    /**
     * Translation-only merges are allowed to fill a smaller share of the
     * document: a word-timed main lyric and a line-timed translation track
     * routinely split lines differently, so demanding 60% would discard a
     * perfectly aligned first verse (the real AMLL/Netease case). Every line
     * that is filled still has to pass the ±120 ms (after offset) or exact-text
     * guard.
     */
    private const val COMBINE_MIN_TRANSLATION_MATCH_RATIO = 0.3

    /**
     * Maximum constant lead-in offset estimated between the main lyric and a
     * translation track. Different masters routinely differ by 100–300 ms;
     * anything beyond this is treated as a different timeline.
     */
    private const val MAX_TRANSLATION_OFFSET_MS = 1_500L

    private val kana = Regex("[\\u3040-\\u30FF]")
    private val hangul = Regex("[\\uAC00-\\uD7AF\\u1100-\\u11FF]")
    private val han = Regex("[\\u4E00-\\u9FFF\\u3400-\\u4DBF]")
    // Latin incl. accented and full-width forms, not just ASCII.
    private val latin = Regex("[A-Za-z\\u00C0-\\u024F\\uFF21-\\uFF3A\\uFF41-\\uFF5A]")
    private val cyrillic = Regex("[\\u0400-\\u04FF]")
    private val greek = Regex("[\\u0370-\\u03FF]")
    private val arabic = Regex("[\\u0600-\\u06FF]")
    private val hebrew = Regex("[\\u0590-\\u05FF]")
    private val devanagari = Regex("[\\u0900-\\u097F]")
    private val thai = Regex("[\\u0E00-\\u0E7F]")

    /**
     * Very small script-based language detector. Lyrics are short and code-mixed,
     * so this intentionally answers only the languages the app can act on and
     * returns null when the signal is weak.
     *
     * Script decides first: kana → Japanese, hangul → Korean, han (without
     * kana) → Chinese. Latin script alone is NOT English — Spanish/French/
     * German lyrics used to be classified "en", which then deleted their
     * translation for English-target listeners as "same language". Latin text
     * is only called English with real English stopword evidence.
     */
    fun detectLanguage(texts: List<String>): String? {
        val joined = texts.joinToString(" ")
        if (joined.isBlank()) return null
        val kanaCount = kana.findAll(joined).count()
        val hangulCount = hangul.findAll(joined).count()
        val hanCount = han.findAll(joined).count()
        val latinCount = latin.findAll(joined).count()
        // Dominance, not mere presence: an English song with a two-character
        // Chinese hook is not Chinese (its translation used to be dropped
        // for Chinese listeners), and a Chinese song quoting one Japanese
        // phrase is not Japanese. Kana/hangul are decisive scripts when
        // they form a real share of the CJK text.
        if (kanaCount >= 2 && kanaCount * 4 >= hanCount) return "ja"
        if (kanaCount == 1 && hanCount <= 8 && latinCount <= 16) return "ja"
        if (hangulCount >= 2 && hangulCount >= hanCount) return "ko"
        if (hangulCount == 1 && latinCount <= 8 && hanCount == 0) return "ko"
        if (hanCount >= 2 && hanCount * 2 >= latinCount) return "zh"
        if (hanCount == 1 && latinCount <= 4) return "zh"
        // Other decisive scripts map to their usual language so a Russian /
        // Arabic / Thai main lyric is not "unknown" (which kept any
        // translation, matched or not).
        val otherScripts = listOf(
            "ru" to cyrillic.findAll(joined).count(),
            "el" to greek.findAll(joined).count(),
            "ar" to arabic.findAll(joined).count(),
            "he" to hebrew.findAll(joined).count(),
            "hi" to devanagari.findAll(joined).count(),
            "th" to thai.findAll(joined).count(),
        )
        otherScripts.maxByOrNull { it.second }
            ?.takeIf { it.second >= 4 && it.second * 2 >= latinCount }
            ?.let { return it.first }
        if (latinCount >= 3 && hasEnglishEvidence(joined)) return "en"
        return null
    }

    private val englishStopwords = setOf(
        "the", "and", "you", "your", "yours", "i", "me", "my", "we", "our",
        "is", "are", "was", "were", "be", "been", "to", "of", "in", "on",
        "for", "with", "all", "this", "that", "it", "have", "has", "not",
        "but", "what", "when", "so", "do", "can", "will", "just", "like",
        "know", "get", "go", "one", "day", "night", "heart", "baby", "oh",
        "yeah", "love", "never", "ever", "don't", "can't", "i'm", "you're",
    )

    private fun hasEnglishEvidence(text: String): Boolean {
        val words = Regex("[A-Za-z']+").findAll(text.lowercase()).map { it.value }.toList()
        if (words.isEmpty()) return false
        val hits = words.count { it in englishStopwords }
        val distinct = words.filter { it in englishStopwords }.distinct().size
        return distinct >= 2 || hits >= 3
    }

    fun detectLanguage(document: LyricsDocument): String? =
        detectLanguage(document.lines.mapNotNull { it.text.takeIf(String::isNotBlank) })

    /** Language the requested preference points at, as a base tag. */
    fun targetLanguage(preference: MeloXLyricPreference): String =
        preference.languageTag ?: "zh"

    fun decide(mainLanguage: String?, target: MeloXLyricPreference): LyricTranslationDecision {
        val wanted = targetLanguage(target)
        // Unknown source language: do not guess. Keep whatever translation the
        // source supplied and let [translationMatches] validate it.
        if (mainLanguage == null) return LyricTranslationDecision.NeedTranslation
        if (wanted == "zh" && mainLanguage == "zh") {
            return LyricTranslationDecision.ConvertScriptOnly
        }
        return if (mainLanguage == wanted) {
            LyricTranslationDecision.KeepMainOnly
        } else {
            LyricTranslationDecision.NeedTranslation
        }
    }

    /**
     * True when a translation is usable for [target]. Unknown languages are
     * accepted (best effort); a confidently different language is rejected.
     */
    fun translationMatches(translations: List<String>, target: MeloXLyricPreference): Boolean {
        val texts = translations.filter(String::isNotBlank)
        if (texts.isEmpty()) return false
        val wanted = targetLanguage(target)
        val detected = detectLanguage(texts)
        if (detected != null) return detected == wanted
        // Undetected (usually latin-script) text: accept only when its script
        // is compatible with the target, so a Spanish translation is not
        // shown to a Chinese-target listener just because detection was weak.
        val joined = texts.joinToString(" ")
        val hasKana = kana.containsMatchIn(joined)
        val hasHangul = hangul.containsMatchIn(joined)
        val hasHan = han.containsMatchIn(joined)
        val hasLatin = latin.containsMatchIn(joined)
        return when (wanted) {
            // A stray kana/hangul name inside a Chinese translation is fine;
            // a Japanese/Korean text (decisive script present in quantity)
            // is not. detectLanguage above already rejected confident cases.
            "zh" -> hasHan
            // Kanji-only text is Chinese, not Japanese: require kana.
            "ja" -> hasKana
            "ko" -> hasHangul
            "ru" -> cyrillic.containsMatchIn(joined)
            "el" -> greek.containsMatchIn(joined)
            "ar" -> arabic.containsMatchIn(joined)
            "he" -> hebrew.containsMatchIn(joined)
            "hi" -> devanagari.containsMatchIn(joined)
            "th" -> thai.containsMatchIn(joined)
            // English and other latin-script targets: latin text without a
            // dominant CJK script is the best available evidence.
            else -> hasLatin && !hasKana && !hasHangul && !hasHan
        }
    }

    /**
     * Merges the translation track of [alternative] into [main] when both
     * documents describe the same timeline.
     *
     * The main lyric may be word-timed while the translation track is
     * line-timed, so their line counts can differ substantially — for example
     * an AMLL word-timed lyric with 48 lines and a NetEase LRC translation
     * with 62. Line-count equality is therefore not a valid guard here. A
     * constant lead-in offset between the two masters is estimated first (AMLL
     * and NetEase commonly differ by 100–300 ms), then matching uses the
     * normal ±120 ms tolerance and the 60% match ratio.
     *
     * Only lines that currently have no translation are filled, and the whole
     * result is discarded when the timelines disagree — a mis-timed translation
     * is worse than none. Main text, timing and syllables are never replaced.
     */
    fun combineTranslations(
        main: LyricsDocument,
        alternative: LyricsDocument,
        toleranceMs: Long = COMBINE_TOLERANCE_MS,
    ): LyricsDocument? {
        if (main.lines.isEmpty() || alternative.lines.isEmpty()) return null
        val translated = alternative.lines.filter { !it.translation.isNullOrBlank() }
        if (translated.isEmpty()) return null
        val offsetMs = estimateTranslationOffset(main.lines, translated)
        val adjusted = translated.map { it.copy(timeMs = it.timeMs - offsetMs) }
        // Occurrence-based partner queues: a repeated chorus line must map to
        // the translation occurrence at the same position in the song, not
        // last-wins (associateBy/toMap) or the same partner reused for every
        // repetition. Each alternative line is consumed at most once.
        val usedAdjusted = BooleanArray(adjusted.size)
        val textPartnerQueues = mutableMapOf<String, ArrayDeque<Int>>()
        adjusted.forEachIndexed { index, line ->
            val key = normalizeLyricText(line.text)
            if (key.length > 2) textPartnerQueues.getOrPut(key) { ArrayDeque() }.addLast(index)
        }

        var filled = 0
        var matched = 0
        val merged = main.lines.map { line ->
            if (!line.translation.isNullOrBlank()) return@map line
            if (line.text.isBlank()) return@map line
            val timePartnerIndex = adjusted.indices
                .filter { !usedAdjusted[it] }
                .minByOrNull { kotlin.math.abs(adjusted[it].timeMs - line.timeMs) }
                ?.takeIf { kotlin.math.abs(adjusted[it].timeMs - line.timeMs) <= toleranceMs }
            val textPartnerIndex = textPartnerQueues[normalizeLyricText(line.text)]
                ?.firstOrNull { !usedAdjusted[it] }
            val partnerIndex = timePartnerIndex ?: textPartnerIndex
            val partner = partnerIndex?.let { adjusted[it] }
            if (partner == null || partnerIndex == null) {
                return@map line
            }
            usedAdjusted[partnerIndex] = true
            // Keep the text queue in sync so this occurrence is not reused.
            textPartnerQueues[normalizeLyricText(partner.text)]?.remove(partnerIndex)
            matched++
            val text = partner.translation ?: return@map line
            filled++
            line.copy(translation = text)
        }
        if (filled == 0) return null
        // The ratio is measured against the lines that actually needed a
        // translation, not against every line in the document.
        val candidates = main.lines.count { it.text.isNotBlank() && it.translation.isNullOrBlank() }
        if (candidates > 0 && matched.toFloat() / candidates < COMBINE_MIN_TRANSLATION_MATCH_RATIO) {
            return null
        }
        return main.copy(lines = merged)
    }

    private fun normalizeLyricText(text: String): String = text
        .trim()
        .replace(Regex("\\s+"), "")
        .replace(Regex("[，。！？、,.!?…~～]"), "")

    /**
     * Median constant offset between the main line starts and their nearest
     * translated line starts. Returns 0 for short documents or when fewer than
     * a third of the lines agree on a plausible offset, so unrelated timelines
     * keep the strict no-offset comparison.
     */
    private fun estimateTranslationOffset(
        main: List<LyricLine>,
        translated: List<LyricLine>,
    ): Long {
        if (main.size < 4 || translated.size < 4) return 0L
        val deltas = main.mapNotNull { line ->
            val nearest = translated.minByOrNull { kotlin.math.abs(it.timeMs - line.timeMs) }
                ?: return@mapNotNull null
            val delta = nearest.timeMs - line.timeMs
            delta.takeIf { kotlin.math.abs(it) <= MAX_TRANSLATION_OFFSET_MS }
        }.sorted()
        if (deltas.size < minOf(main.size, translated.size) / 3) return 0L
        return deltas[deltas.size / 2]
    }

    /** Strips every translation, used when no usable translation remains. */
    fun withoutTranslations(document: LyricsDocument): LyricsDocument = document.copy(
        lines = document.lines.map { line ->
            line.copy(
                translation = null,
                accompaniment = line.accompaniment.map { it.copy(translation = null) },
            )
        },
    )
}
