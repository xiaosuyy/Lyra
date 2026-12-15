package com.lladlam.melox.core.download

import com.lladlam.melox.core.lyrics.LyricAccompaniment
import com.lladlam.melox.core.lyrics.LyricAgent
import com.lladlam.melox.core.lyrics.LyricAgentAlignment
import com.lladlam.melox.core.lyrics.LyricLine
import com.lladlam.melox.core.lyrics.LyricSyllable
import com.lladlam.melox.core.lyrics.LyricsDocument
import org.json.JSONArray
import org.json.JSONObject

/** Shared JSON codec for lyrics saved alongside downloads (NetEase + provider). */
internal object DownloadLyricsCodec {
    fun encode(document: LyricsDocument): JSONObject = JSONObject()
        .put("isUnsynchronized", document.isUnsynchronized)
        .put("pseudoTimingAllowed", document.pseudoTimingAllowed).put(
        "lines",
        JSONArray().apply {
            document.lines.forEach { line ->
                put(
                    JSONObject()
                        .put("timeMs", line.timeMs)
                        .put("durationMs", line.durationMs ?: JSONObject.NULL)
                        .put("text", line.text)
                        .put("translation", line.translation ?: "")
                        .put("romanization", line.romanization ?: "")
                        .put("agentId", line.agent?.id ?: "")
                        .put("agentName", line.agent?.name ?: "")
                        .put("agentAlignment", line.agent?.alignment?.name ?: "")
                        .put(
                            "syllables",
                            JSONArray().apply {
                                line.syllables.forEach { syllable ->
                                    put(
                                        JSONObject()
                                            .put("text", syllable.text)
                                            .put("startTimeMs", syllable.startTimeMs)
                                            .put("endTimeMs", syllable.endTimeMs),
                                    )
                                }
                            },
                        )
                        .put(
                            "romanizationSyllables",
                            JSONArray().apply {
                                line.romanizationSyllables.forEach { syllable ->
                                    put(
                                        JSONObject()
                                            .put("text", syllable.text)
                                            .put("startTimeMs", syllable.startTimeMs)
                                            .put("endTimeMs", syllable.endTimeMs),
                                    )
                                }
                            },
                        )
                        .put(
                            "accompaniment",
                            JSONArray().apply {
                                line.accompaniment.forEach { vocal ->
                                    put(
                                        JSONObject()
                                            .put("timeMs", vocal.timeMs)
                                            .put("durationMs", vocal.durationMs ?: JSONObject.NULL)
                                            .put("text", vocal.text)
                                            .put("agentId", vocal.agent?.id ?: "")
                                            .put("agentName", vocal.agent?.name ?: "")
                                            .put("agentAlignment", vocal.agent?.alignment?.name ?: "")
                                            .put("syllables", JSONArray().apply {
                                                vocal.syllables.forEach { syllable ->
                                                    put(JSONObject().put("text", syllable.text).put("startTimeMs", syllable.startTimeMs).put("endTimeMs", syllable.endTimeMs))
                                                }
                                            }),
                                    )
                                }
                            },
                        ),
                )
            }
        },
    )

    fun decode(value: JSONObject): LyricsDocument {
        val array = value.optJSONArray("lines") ?: JSONArray()
        val lines = buildList {
            for (index in 0 until array.length()) {
                val line = array.optJSONObject(index) ?: continue
                val syllablesArray = line.optJSONArray("syllables") ?: JSONArray()
                val syllables = buildList {
                    for (s in 0 until syllablesArray.length()) {
                        val item = syllablesArray.optJSONObject(s) ?: continue
                        add(
                            LyricSyllable(
                                text = item.optString("text"),
                                startTimeMs = item.optLong("startTimeMs"),
                                endTimeMs = item.optLong("endTimeMs"),
                            ),
                        )
                    }
                }
                val romanizationSyllablesArray = line.optJSONArray("romanizationSyllables") ?: JSONArray()
                val romanizationSyllables = buildList {
                    for (s in 0 until romanizationSyllablesArray.length()) {
                        val item = romanizationSyllablesArray.optJSONObject(s) ?: continue
                        add(
                            LyricSyllable(
                                text = item.optString("text"),
                                startTimeMs = item.optLong("startTimeMs"),
                                endTimeMs = item.optLong("endTimeMs"),
                            ),
                        )
                    }
                }
                fun decodeAgent(objectValue: JSONObject): LyricAgent? {
                    val id = objectValue.optString("agentId")
                    if (id.isBlank()) return null
                    val alignment = runCatching { LyricAgentAlignment.valueOf(objectValue.optString("agentAlignment")) }
                        .getOrDefault(LyricAgentAlignment.Normal)
                    return LyricAgent(id, objectValue.optString("agentName").ifBlank { id }, alignment)
                }
                val accompanimentArray = line.optJSONArray("accompaniment") ?: JSONArray()
                val accompaniment = buildList {
                    for (a in 0 until accompanimentArray.length()) {
                        val vocal = accompanimentArray.optJSONObject(a) ?: continue
                        val vocalSyllablesArray = vocal.optJSONArray("syllables") ?: JSONArray()
                        val vocalSyllables = buildList {
                            for (s in 0 until vocalSyllablesArray.length()) {
                                val item = vocalSyllablesArray.optJSONObject(s) ?: continue
                                add(LyricSyllable(item.optString("text"), item.optLong("startTimeMs"), item.optLong("endTimeMs")))
                            }
                        }
                        add(LyricAccompaniment(vocal.optLong("timeMs"), vocal.optLong("durationMs", -1L).takeIf { it >= 0L }, vocal.optString("text"), vocalSyllables, agent = decodeAgent(vocal)))
                    }
                }
                add(
                    LyricLine(
                        timeMs = line.optLong("timeMs"),
                        durationMs = line.optLong("durationMs", -1L).takeIf { it >= 0L },
                        text = line.optString("text"),
                        syllables = syllables,
                        translation = line.optString("translation").takeIf(String::isNotBlank),
                        romanization = line.optString("romanization").takeIf(String::isNotBlank),
                        romanizationSyllables = romanizationSyllables,
                        agent = decodeAgent(line),
                        accompaniment = accompaniment,
                    ),
                )
            }
        }
        return LyricsDocument(lines, isUnsynchronized = value.optBoolean("isUnsynchronized", false),
            pseudoTimingAllowed = value.optBoolean("pseudoTimingAllowed", false))
    }
}
