package com.lladlam.melox.core.network

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject

enum class MeloXListenTogetherCommandType(val wireValue: String) {
    Play("PLAY"),
    Pause("PAUSE"),
    Next("NEXT"),
    Previous("PREV"),
    GoTo("GOTO"),
    Progress("PROGRESS"),
}

data class MeloXListenTogetherSnapshot(
    val displaySongIds: List<Long>,
    val randomSongIds: List<Long>,
    val playMode: String?,
    val targetSongId: Long?,
    val formerSongId: Long?,
    val progressMs: Long,
    val isPlaying: Boolean,
    val commandUserId: String?,
    val clientSequence: Long,
    val serverSequence: Long,
    /** Server wall-clock when the snapshot/command was issued, if reported. */
    val serverTimeMs: Long = 0L,
    /** Local wall-clock when this snapshot was received. */
    val receivedAtMs: Long = 0L,
    /** Round-trip time of the poll that produced this snapshot. */
    val requestRttMs: Long = 0L,
    val commandType: String? = null,
) {
    val randomMode: Boolean
        get() = playMode?.uppercase()?.let { it.contains("RANDOM") || it.contains("SHUFFLE") } == true

    val playbackSongIds: List<Long>
        get() = if (randomMode && randomSongIds.isNotEmpty()) randomSongIds else displaySongIds
}

/**
 * Estimates the offset between the NetEase server clock and the local
 * clock from poll samples. Keeps the lowest-RTT sample (least queuing
 * error) and decays back to fresh samples after a minute.
 */
class TogetherClockEstimator {
    private var bestOffsetMs: Long = 0L
    private var bestRttMs: Long = Long.MAX_VALUE
    private var sampledAtMs: Long = 0L

    val offsetMs: Long get() = bestOffsetMs
    val hasSample: Boolean get() = sampledAtMs > 0L

    fun sample(serverTimeMs: Long, requestStartedMs: Long, responseReceivedMs: Long) {
        if (serverTimeMs <= 0L) return
        val rtt = (responseReceivedMs - requestStartedMs).coerceAtLeast(0L)
        val offset = serverTimeMs - (requestStartedMs + responseReceivedMs) / 2L
        val stale = responseReceivedMs - sampledAtMs > 60_000L
        if (stale || rtt <= bestRttMs) {
            bestOffsetMs = offset
            bestRttMs = rtt
            sampledAtMs = responseReceivedMs
        }
    }

    fun reset() {
        bestOffsetMs = 0L
        bestRttMs = Long.MAX_VALUE
        sampledAtMs = 0L
    }
}

/**
 * Best estimate of the room's current progress: the reported progress
 * aged by (server-now - command-issued-at) when the server timestamps
 * are known, otherwise by half the poll RTT plus time since receipt.
 */
fun estimateTogetherPositionMs(
    snapshot: MeloXListenTogetherSnapshot,
    localNowMs: Long,
    clockOffsetMs: Long,
): Long {
    if (!snapshot.isPlaying) return snapshot.progressMs.coerceAtLeast(0L)
    val ageMs = if (snapshot.serverTimeMs > 0L) {
        (localNowMs + clockOffsetMs - snapshot.serverTimeMs)
    } else {
        val sinceReceipt = if (snapshot.receivedAtMs > 0L) localNowMs - snapshot.receivedAtMs else 0L
        snapshot.requestRttMs / 2L + sinceReceipt
    }
    // Cap ageing so a stale snapshot cannot seek wildly ahead.
    return snapshot.progressMs + ageMs.coerceIn(0L, 10_000L)
}

/** Complete Together transport mirroring MeloX's command and playlist protocol. */
class NeteaseListenTogetherTransport(
    cookieProvider: () -> String,
    httpClient: OkHttpClient = com.lladlam.melox.core.network.MeloXHttpClient.shared,
) {
    private val eapi = NeteaseAuthenticatedEapi(cookieProvider, httpClient)

    suspend fun playback(roomId: String): MeloXListenTogetherSnapshot = withContext(Dispatchers.IO) {
        val requestStartedMs = System.currentTimeMillis()
        val data = eapi.post(
            "/api/listen/together/sync/playlist/get",
            JSONObject().put("roomId", roomId),
        ).optJSONObject("data") ?: throw IOException("房间暂时没有播放数据")
        val receivedAtMs = System.currentTimeMillis()

        val playlist = data.optJSONObject("playlist") ?: JSONObject()
        val command = data.optJSONObject("playCommand") ?: JSONObject()
        val displayIds = parseSongList(playlist.opt("displayList"))
        val randomIds = parseSongList(playlist.opt("randomList"))
        val target = readIdentifier(command, "targetSongId", "songId")
        val former = readIdentifier(command, "formerSongId")
        val status = command.optString("playStatus").uppercase()

        MeloXListenTogetherSnapshot(
            displaySongIds = displayIds,
            randomSongIds = randomIds,
            playMode = playlist.optString("playMode").takeIf(String::isNotBlank),
            targetSongId = target,
            formerSongId = former,
            progressMs = readLong(command, "progress").coerceAtLeast(0L),
            // Missing/unknown playStatus defaults to paused, never playing.
            isPlaying = status == "PLAY" || status == "PLAYING",
            commandUserId = command.optString("userId").takeIf(String::isNotBlank),
            clientSequence = readLong(command, "clientSeq"),
            serverSequence = readLong(command, "serverSeq"),
            serverTimeMs = readFirstLong(
                listOf(command, data),
                "serverTime", "serverTimestamp", "timestamp", "updateTime", "commandTime",
            ),
            receivedAtMs = receivedAtMs,
            requestRttMs = (receivedAtMs - requestStartedMs).coerceAtLeast(0L),
            commandType = command.optString("commandType").takeIf(String::isNotBlank),
        )
    }

    suspend fun reportPlaylist(
        roomId: String,
        userId: Long,
        version: Int,
        displaySongIds: List<Long>,
        randomSongIds: List<Long>,
    ) = withContext(Dispatchers.IO) {
        // Duplicates are meaningful queue occurrences; preserve them.
        val display = displaySongIds.filter { it > 0L }
        if (display.isEmpty()) return@withContext
        val random = randomSongIds.filter { it > 0L }.ifEmpty { display }
        val versionJson = JSONArray().put(JSONObject().put("userId", userId).put("version", version.coerceAtLeast(1)))
        val playlist = JSONObject()
            .put("commandType", "REPLACE")
            .put("version", versionJson)
            .put("anchorSongId", "")
            .put("anchorPosition", -1)
            .put("randomList", JSONArray(random.map(Long::toString)))
            .put("displayList", JSONArray(display.map(Long::toString)))

        val response = eapi.post(
            "/api/listen/together/sync/list/command/report",
            JSONObject().put("roomId", roomId).put("playlistParam", playlist.toString()),
        )
        validateAction(response, "同步一起听队列失败")
    }

    suspend fun reportCommand(
        roomId: String,
        commandType: MeloXListenTogetherCommandType,
        progressMs: Long,
        isPlaying: Boolean,
        formerSongId: Long?,
        targetSongId: Long,
        clientSequence: Int,
    ) = withContext(Dispatchers.IO) {
        if (targetSongId <= 0L) return@withContext
        val command = JSONObject()
            .put("commandType", commandType.wireValue)
            .put("progress", progressMs.coerceAtLeast(0L))
            .put("playStatus", if (isPlaying) "PLAY" else "PAUSE")
            .put("formerSongId", (formerSongId ?: -1L).toString())
            .put("targetSongId", targetSongId.toString())
            .put("clientSeq", clientSequence.coerceAtLeast(1))

        val response = eapi.post(
            "/api/listen/together/play/command/report",
            JSONObject().put("roomId", roomId).put("commandInfo", command.toString()),
        )
        validateAction(response, "同步一起听播放操作失败")
    }

    suspend fun heartbeat(
        roomId: String,
        songId: Long,
        isPlaying: Boolean,
        progressMs: Long,
    ) = withContext(Dispatchers.IO) {
        if (songId <= 0L) return@withContext
        val response = eapi.post(
            "/api/listen/together/heartbeat",
            JSONObject()
                .put("roomId", roomId)
                .put("songId", songId)
                .put("playStatus", if (isPlaying) "PLAY" else "PAUSE")
                .put("progress", progressMs.coerceAtLeast(0L)),
        )
        validateAction(response, "一起听心跳失败")
    }

    private fun validateAction(response: JSONObject, fallback: String) {
        val data = response.optJSONObject("data")
        if (data?.has("result") == true && !data.optBoolean("result", true)) {
            throw IOException(response.optString("message").ifBlank { fallback })
        }
        if (data?.has("success") == true && !data.optBoolean("success", true)) {
            throw IOException(response.optString("message").ifBlank { fallback })
        }
    }

    private fun parseSongList(value: Any?): List<Long> {
        val array = when (value) {
            is JSONArray -> value
            is JSONObject -> value.optJSONArray("result") ?: JSONArray()
            else -> JSONArray()
        }
        // Preserve duplicate occurrences (same song queued twice).
        val ids = mutableListOf<Long>()
        for (index in 0 until minOf(array.length(), MAX_TOGETHER_QUEUE)) {
            val id = when (val item = array.opt(index)) {
                is Number -> item.toLong()
                is String -> item.toLongOrNull()
                is JSONObject -> readIdentifier(item, "id", "songId")
                else -> null
            }
            if (id != null && id > 0L) ids += id
        }
        return ids
    }

    private fun readIdentifier(value: JSONObject, vararg keys: String): Long? {
        keys.forEach { key ->
            val raw = value.opt(key)
            val parsed = when (raw) {
                is Number -> raw.toLong()
                is String -> raw.toLongOrNull()
                else -> null
            }
            if (parsed != null && parsed > 0L) return parsed
        }
        return null
    }

    private fun readLong(value: JSONObject, key: String): Long = when (val raw = value.opt(key)) {
        is Number -> raw.toLong()
        is String -> raw.toLongOrNull() ?: 0L
        else -> 0L
    }

    private fun readFirstLong(values: List<JSONObject>, vararg keys: String): Long {
        for (value in values) {
            for (key in keys) {
                val parsed = readLong(value, key)
                // Accept epoch millis (and seconds, scaled up).
                if (parsed > 1_000_000_000_000L) return parsed
                if (parsed > 1_000_000_000L) return parsed * 1_000L
            }
        }
        return 0L
    }

    private companion object {
        const val MAX_TOGETHER_QUEUE = 1_000
    }
}
