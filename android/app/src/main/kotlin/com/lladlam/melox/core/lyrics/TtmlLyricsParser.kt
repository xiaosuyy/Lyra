package com.lladlam.melox.core.lyrics

import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource

/** Parses Apple Music/AMLL TTML including timed spans and iTunes extensions. */
object TtmlLyricsParser {
    fun parse(
        content: String,
        preference: MeloXLyricPreference = MeloXLyricPreference(null, MeloXLyricScript.Original),
    ): LyricsDocument {
        return parseInternal(content, preference)
    }

    /** 兼容旧调用：只指定中文字形，不指定其它语言偏好。 */
    fun parse(content: String, script: MeloXLyricScript): LyricsDocument =
        parseInternal(content, MeloXLyricPreference(null, script))

    private fun parseInternal(content: String, preference: MeloXLyricPreference): LyricsDocument {
        if (!content.contains("http://www.w3.org/ns/ttml")) return LyricsDocument(emptyList())
        // TTML never needs a DOCTYPE. Rejecting it outright (plus the factory
        // hardening below) closes XXE / entity-expansion from a hostile or
        // compromised mirror response.
        if (content.contains("<!DOCTYPE", ignoreCase = true)) return LyricsDocument(emptyList())
        val document = runCatching {
            DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                isXIncludeAware = false
                isExpandEntityReferences = false
                // Each feature is best-effort: some Android parsers do not
                // recognize every JAXP property, and the DOCTYPE rejection
                // above is the hard guarantee.
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
                runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            }.newDocumentBuilder()
                .parse(InputSource(StringReader(preformat(content))))
        }.getOrNull() ?: return LyricsDocument(emptyList())
        val root = document.documentElement ?: return LyricsDocument(emptyList())
        val agents = parseAgents(root)
        val translations = parseTranslations(root, preference)
        val transliterations = parseTransliterations(root)
        val paragraphs = root.getElementsByTagNameNS("*", "p")
        val lines = buildList {
            for (index in 0 until paragraphs.length) {
                (paragraphs.item(index) as? Element)
                    ?.let { parseParagraph(it, agents, translations, transliterations, preference) }
                    ?.let(::add)
            }
        }.sortedBy(LyricLine::timeMs)
        val quality = if (lines.any { it.syllables.isNotEmpty() }) LyricQuality.Authored else LyricQuality.LineSynchronized
        return LyricsDocument(lines, LyricSource.AmlL, quality, pseudoTimingAllowed = quality == LyricQuality.LineSynchronized)
    }

    private fun parseParagraph(
        paragraph: Element,
        agents: Map<String, LyricAgent>,
        translations: Map<String, SelectedTranslation>,
        transliterations: Map<String, List<Pair<String, Long?>>>,
        preference: MeloXLyricPreference,
    ): LyricLine? {
        val start = paragraph.attr("begin")?.parseTime() ?: return null
        val end = paragraph.attr("end")?.parseTime()
        val key = paragraph.attr("itunes:key", "key")
        val agent = agents[paragraph.attr("ttm:agent", "agent")]
        val directSpans = paragraph.directElements("span")
        var syllables = parseSyllables(paragraph)
        val phonetics = transliterations[key]
        // Zip only when counts match AND each phonetic span's own timing (when
        // present) agrees with the syllable it would annotate; a same-count
        // but shifted transliteration track must not annotate wrong words.
        val romanizationSyllables = if (phonetics != null && phonetics.size == syllables.size &&
            syllables.zip(phonetics).all { (syllable, phonetic) ->
                phonetic.second == null ||
                    kotlin.math.abs(phonetic.second!! - syllable.startTimeMs) <= PHONETIC_TOLERANCE_MS
            }
        ) {
            syllables.zip(phonetics) { syllable, phonetic ->
                LyricSyllable(phonetic.first, syllable.startTimeMs, syllable.endTimeMs)
            }
        } else emptyList()
        val inlineRoman = directSpans.firstOrNull { it.hasRole("x-roman") }?.allText()?.trim()
        val romanization = inlineRoman ?: romanizationSyllables.joinToString(" ") { it.text }.takeIf(String::isNotBlank)
        val inlineTranslation = selectTranslation(
            directSpans.filter { it.hasRole("x-translation") && !it.hasRole("x-bg") },
            preference,
        )
        val translation = inlineTranslation?.text ?: translations[key]?.text?.splitTranslation()?.first
        val storedTranslation = translations[key]
        val adaptTranslation = when {
            inlineTranslation != null -> !inlineTranslation.exact
            storedTranslation != null -> !storedTranslation.exact
            else -> false
        }
        val accompaniment = directSpans.filter { it.hasRole("x-bg") }.mapNotNull { background ->
            parseBackground(background, key, agent, translations, preference)
        }
        val plainText = paragraph.primaryText().trim()
        if (syllables.isEmpty() && plainText.isNotBlank()) {
            return LyricLine(
                timeMs = start,
                durationMs = end?.minus(start)?.coerceAtLeast(1L),
                text = plainText,
                translation = translation,
                adaptTranslation = adaptTranslation,
                romanization = romanization,
                agent = agent,
                timingKind = LyricTimingKind.LineSynchronized,
                accompaniment = accompaniment,
            )
        }
        val text = syllables.joinToString("") { it.text }.trim()
        if (text.isBlank() && accompaniment.isEmpty()) return null
        return LyricLine(
            timeMs = start,
            durationMs = end?.minus(start)?.coerceAtLeast(1L),
            text = text,
            syllables = syllables,
            translation = translation,
            adaptTranslation = adaptTranslation,
            romanization = romanization,
            romanizationSyllables = romanizationSyllables,
            agent = agent,
            timingKind = if (syllables.isEmpty()) LyricTimingKind.LineSynchronized else LyricTimingKind.Precise,
            accompaniment = accompaniment,
        )
    }

    private fun parseBackground(
        element: Element,
        parentKey: String?,
        parentAgent: LyricAgent?,
        translations: Map<String, SelectedTranslation>,
        preference: MeloXLyricPreference,
    ): LyricAccompaniment? {
        val syllables = parseSyllables(element)
        val key = element.attr("itunes:key", "key") ?: parentKey
        val selected = selectTranslation(
            element.directElements("span").filter { it.hasRole("x-translation") },
            preference,
        )
        val translation = selected?.text ?: translations[key]?.text?.splitTranslation()?.let { it.second ?: it.first }
        // Line-level background vocals carry no word timing; retain their
        // text with the span's own line timing instead of dropping them.
        val plainText = if (syllables.isEmpty()) element.primaryText().trim() else ""
        if (syllables.isEmpty() && plainText.isBlank()) return null
        val start = element.attr("begin")?.parseTime() ?: syllables.firstOrNull()?.startTimeMs ?: return null
        val end = element.attr("end")?.parseTime() ?: syllables.lastOrNull()?.endTimeMs ?: (start + 1L)
        val strippedSyllables = syllables.withoutOuterBrackets()
        return LyricAccompaniment(
            timeMs = start,
            durationMs = (end - start).coerceAtLeast(1L),
            text = strippedSyllables.joinToString("") { it.text }.trim().ifBlank { plainText },
            syllables = strippedSyllables,
            translation = translation,
            agent = parentAgent,
        )
    }

    private fun parseSyllables(parent: Element): List<LyricSyllable> {
        val timed = mutableListOf<LyricSyllable>()
        // Words in line-level TTML (or untimed spans mixed into a word-timed
        // line) have no begin/end of their own. Their text must be retained:
        // merge it into the neighbouring timed syllable instead of dropping
        // the word from the line entirely. A purely line-level paragraph
        // yields no syllables here and keeps its words via primaryText().
        var pendingUntimed = ""
        val children = parent.childNodes
        for (index in 0 until children.length) {
            val element = children.item(index) as? Element ?: continue
            if (element.localTag != "span" || element.hasRole("x-translation") || element.hasRole("x-bg") || element.hasRole("x-roman")) continue
            var text = element.allText()
            val next = children.item(index + 1)
            if (next?.nodeType == Node.TEXT_NODE) text += next.nodeValue.orEmpty()
            if (text.isEmpty()) continue
            val start = element.attr("begin")?.parseTime()
            val end = element.attr("end")?.parseTime()
            if (start == null || end == null) {
                if (timed.isEmpty()) {
                    pendingUntimed += text
                } else {
                    val last = timed.last()
                    timed[timed.lastIndex] = last.copy(text = last.text + text)
                }
                continue
            }
            timed += LyricSyllable(pendingUntimed + text, start, end.coerceAtLeast(start + 1L))
            pendingUntimed = ""
        }
        if (timed.isNotEmpty()) {
            timed[timed.lastIndex] = timed.last().copy(text = timed.last().text.trimEnd())
        }
        return timed
    }

    private fun parseAgents(root: Element): Map<String, LyricAgent> {
        val nodes = root.getElementsByTagNameNS("*", "agent")
        return buildMap {
            for (index in 0 until nodes.length) {
                val element = nodes.item(index) as? Element ?: continue
                val id = element.attr("xml:id", "id").orEmpty()
                if (id.isNotBlank()) put(id, LyricAgent(id, id, if (index == 0) LyricAgentAlignment.Normal else LyricAgentAlignment.Flipped))
            }
        }
    }

    private data class SelectedTranslation(val text: String, val exact: Boolean)

    private fun parseTranslations(
        root: Element,
        preference: MeloXLyricPreference,
    ): Map<String, SelectedTranslation> {
        val grouped = linkedMapOf<String, MutableList<Element>>()
        val nodes = root.getElementsByTagNameNS("*", "translation")
        for (index in 0 until nodes.length) {
            val texts = (nodes.item(index) as? Element)?.getElementsByTagNameNS("*", "text") ?: continue
            for (textIndex in 0 until texts.length) {
                val text = texts.item(textIndex) as? Element ?: continue
                val key = text.attr("for") ?: continue
                // 不再只收中文：英文/土耳其语等语言轨也要能参与选择。
                grouped.getOrPut(key, ::mutableListOf).add(text)
            }
        }
        return grouped.mapNotNull { (key, candidates) ->
            selectTranslation(candidates, preference)?.let { key to it }
        }.toMap()
    }

    private fun parseTransliterations(root: Element): Map<String, List<Pair<String, Long?>>> = buildMap {
        val nodes = root.getElementsByTagNameNS("*", "transliteration")
        for (index in 0 until nodes.length) {
            val texts = (nodes.item(index) as? Element)?.getElementsByTagNameNS("*", "text") ?: continue
            for (textIndex in 0 until texts.length) {
                val text = texts.item(textIndex) as? Element ?: continue
                val key = text.attr("for") ?: continue
                val spans = text.getElementsByTagNameNS("*", "span")
                val values = buildList {
                    for (spanIndex in 0 until spans.length) {
                        val span = spans.item(spanIndex) as? Element ?: continue
                        val text = span.textContent.trim().takeIf(String::isNotBlank) ?: continue
                        add(text to span.attr("begin")?.parseTime())
                    }
                }
                if (values.isNotEmpty() && key !in this) put(key, values)
            }
        }
    }

    private fun Element.primaryText(): String = buildString {
        val nodes = childNodes
        for (index in 0 until nodes.length) {
            val child = nodes.item(index)
            when {
                child.nodeType == Node.TEXT_NODE -> append(child.nodeValue)
                child is Element && !child.hasRole("x-translation") && !child.hasRole("x-bg") && !child.hasRole("x-roman") -> append(child.allText())
            }
        }
    }.decodeEntities()

    private fun Element.directElements(name: String): List<Element> = buildList {
        val nodes = childNodes
        for (index in 0 until nodes.length) (nodes.item(index) as? Element)?.takeIf { it.localTag == name }?.let(::add)
    }

    private val Element.localTag: String get() = localName ?: tagName.substringAfter(':')
    private fun Element.hasRole(value: String): Boolean = attr("ttm:role", "role") == value
    private fun Element.allText(): String = textContent.orEmpty().decodeEntities()
    private fun Element.attr(vararg names: String): String? {
        for (index in 0 until attributes.length) {
            val attribute = attributes.item(index)
            if (names.any { it == attribute.nodeName || it == attribute.localName }) return attribute.nodeValue
        }
        return null
    }

    private fun String.parseTime(): Long? {
        val parts = split(':')
        val seconds = parts.lastOrNull()?.replace(',', '.')?.toDoubleOrNull() ?: return null
        val minutes = parts.dropLast(1).lastOrNull()?.toLongOrNull() ?: 0L
        val hours = parts.dropLast(2).lastOrNull()?.toLongOrNull() ?: 0L
        return ((hours * 3_600L + minutes * 60L) * 1_000L + seconds * 1_000.0).toLong()
    }

    private fun String.splitTranslation(): Pair<String, String?> {
        if (!endsWith('）')) return trim() to null
        val start = lastIndexOf('（')
        if (start < 0) return trim() to null
        return substring(0, start).trim() to substring(start + 1, lastIndex).trim().takeIf(String::isNotBlank)
    }

    private fun selectTranslation(
        candidates: List<Element>,
        preference: MeloXLyricPreference,
    ): SelectedTranslation? {
        if (candidates.isEmpty()) return null
        val language = preference.languageTag
        if (language != null) {
            // Only a translation in the requested language is usable.
            candidates.firstOrNull { it.matchesLanguage(language) }?.let {
                return SelectedTranslation(it.allText().trim(), exact = true)
            }
            return null
        }
        if (preference.script == MeloXLyricScript.Original) {
            return SelectedTranslation(candidates.first().allText().trim(), exact = false)
        }
        val wanted = if (preference.script == MeloXLyricScript.Traditional) "hant" else "hans"
        val opposite = if (wanted == "hant") "hans" else "hant"
        val chinese = candidates.filter { it.isChineseTranslation() || it.languageTag().isBlank() }
        chinese.firstOrNull { it.languageTag().contains(wanted) }?.let {
            return SelectedTranslation(it.allText().trim(), exact = true)
        }
        val fallback = chinese.firstOrNull { !it.languageTag().contains(opposite) } ?: chinese.firstOrNull() ?: return null
        return SelectedTranslation(fallback.allText().trim(), exact = false)
    }

    /** AMLL publishes alternate translations together with an explicit TTML language tag. */
    private fun Element.isChineseTranslation(): Boolean {
        val language = attr("xml:lang", "lang")?.trim()?.lowercase() ?: return false
        return language == "zh" ||
            language == "cmn" ||
            language.startsWith("zh-") ||
            language == "cmn-hans" ||
            language == "cmn-hant"
    }

    private fun Element.languageTag(): String = attr("xml:lang", "lang").orEmpty().trim().lowercase()

    /** `en` 同时匹配 `en`、`en-US`、`en-GB`。 */
    private fun Element.matchesLanguage(language: String): Boolean {
        val tag = languageTag()
        return tag == language || tag.startsWith("$language-")
    }

    private const val PHONETIC_TOLERANCE_MS = 500L

    private fun String.decodeEntities(): String = replace("&amp;", "&").replace("&lt;", "<")
        .replace("&gt;", ">").replace("&apos;", "'").replace("&quot;", "\"")

    private fun preformat(value: String): String = value.replace("  ", "")
        .replace(" </span><span", "</span> <span").replace(",</span><span", ",</span> <span")
}
