package com.lladlam.melox.playback

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

object MeloXPlaybackModeRuntime {
    var heartModeActive by mutableStateOf(false)
        internal set
    var shuffleEnabled by mutableStateOf(false)
        internal set
    var autoplayEnabled by mutableStateOf(false)
        internal set
    var autoMixEnabled by mutableStateOf(false)
        internal set
    var heartModeEnabled by mutableStateOf(false)
        internal set
    var smartQueueEnabled by mutableStateOf(false)
        internal set
    /** How many times the explicit shuffle order has wrapped in this process. */
    var shuffleWrapCount by mutableStateOf(0)
        internal set
    /** Entry id that was current when the last wrap reshuffle was applied. */
    var lastShuffleWrapEntryId: String? = null
        internal set
}

/** Point-in-time copy of every playback mode, for together-takeover restore. */
data class MeloXPlaybackModeSnapshot(
    val shuffle: Boolean,
    val autoplay: Boolean,
    val autoMix: Boolean,
    val heartMode: Boolean,
    val heartModeActive: Boolean,
    val smartQueue: Boolean,
    val repeatMode: Int,
)

object MeloXPlaybackModePreferences {
    private const val NAME = "melox_playback_modes"
    private const val KEY_SHUFFLE = "shuffle"
    private const val KEY_AUTOPLAY = "autoplay"
    private const val KEY_AUTOMIX = "auto_mix"
    private const val KEY_HEART = "heart_mode"
    private const val KEY_SMART_QUEUE = "smart_queue"
    private const val KEY_REPEAT_MODE = "repeat_mode"

    internal fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    // Type-safe reads: a value persisted by an older build under a
    // different type makes getBoolean/getInt throw ClassCastException;
    // initialize() runs in Service.onCreate, so that would crash-loop.
    private fun bool(context: Context, key: String): Boolean =
        runCatching { preferences(context).getBoolean(key, false) }.getOrDefault(false)

    /** Loads the process snapshot once so playback hot paths never poll SharedPreferences. */
    fun initialize(context: Context) {
        val preferences = preferences(context)
        MeloXPlaybackModeRuntime.shuffleEnabled = runCatching { preferences.getBoolean(KEY_SHUFFLE, false) }.getOrDefault(false)
        MeloXPlaybackModeRuntime.autoplayEnabled = runCatching { preferences.getBoolean(KEY_AUTOPLAY, false) }.getOrDefault(false)
        MeloXPlaybackModeRuntime.autoMixEnabled = runCatching { preferences.getBoolean(KEY_AUTOMIX, false) }.getOrDefault(false)
        MeloXPlaybackModeRuntime.heartModeEnabled = runCatching { preferences.getBoolean(KEY_HEART, false) }.getOrDefault(false)
        MeloXPlaybackModeRuntime.smartQueueEnabled = runCatching { preferences.getBoolean(KEY_SMART_QUEUE, false) }.getOrDefault(false)
    }

    fun shuffle(context: Context): Boolean =
        bool(context, KEY_SHUFFLE)

    fun autoplay(context: Context): Boolean =
        bool(context, KEY_AUTOPLAY)

    fun autoMix(context: Context): Boolean =
        bool(context, KEY_AUTOMIX)

    fun setShuffle(context: Context, enabled: Boolean) {
        MeloXPlaybackModeRuntime.shuffleEnabled = enabled
        preferences(context)
            .edit().putBoolean(KEY_SHUFFLE, enabled).apply()
    }

    fun setAutoplay(context: Context, enabled: Boolean) {
        MeloXPlaybackModeRuntime.autoplayEnabled = enabled
        preferences(context)
            .edit().putBoolean(KEY_AUTOPLAY, enabled).apply()
    }

    fun heartMode(context: Context): Boolean =
        bool(context, KEY_HEART)

    fun setHeartMode(context: Context, enabled: Boolean) {
        MeloXPlaybackModeRuntime.heartModeEnabled = enabled
        preferences(context)
            .edit().putBoolean(KEY_HEART, enabled).apply()
    }

    /**
     * 退出心动档位（心动 + 无尽一起关）。
     *
     * 心动模式绑定的是**心动队列本身**，不是一道全局开关：用户去别的歌单 / 搜索结果里
     * 点了首歌，时间线就被整体替换成普通队列，再亮着 ♥ 就是撒谎（按钮亮、队里却全是
     * 普通歌）。网易云原版也是这个口径——心动模式一被别的播放动作打断就退回列表循环。
     *
     * 一并关掉「无尽播放」而不是退回 ∞ 档：队列页那颗按钮是三态（关 → ∞ → ♥），
     * 只清 heart 会留下一个半亮的 ∞，用户看到的就是「取消了但还亮着」。
     */
    fun exitHeartMode(context: Context) {
        // 「档位」才是队列页按钮的状态（♥ 高亮 + 无尽播放绑定）；heartModeActive 只是
        // 当前时间线是不是心动队列。首页自动启动 / 资料库入口的 `playAll(heartMode = true)`
        // 只翻 active 不写档位，这种情形只清 active，别顺手把用户的「无尽播放」关掉。
        val heartTier = MeloXPlaybackModeRuntime.heartModeEnabled || heartMode(context)
        if (!heartTier && !MeloXPlaybackModeRuntime.heartModeActive) return
        setHeartMode(context, false)
        if (heartTier) setAutoplay(context, false)
        MeloXPlaybackModeRuntime.heartModeActive = false
    }

    fun setAutoMix(context: Context, enabled: Boolean) {
        MeloXPlaybackModeRuntime.autoMixEnabled = enabled
        preferences(context)
            .edit().putBoolean(KEY_AUTOMIX, enabled).apply()
    }

    fun smartQueue(context: Context): Boolean =
        bool(context, KEY_SMART_QUEUE)

    fun setSmartQueue(context: Context, enabled: Boolean) {
        MeloXPlaybackModeRuntime.smartQueueEnabled = enabled
        preferences(context)
            .edit().putBoolean(KEY_SMART_QUEUE, enabled).apply()
    }

    fun repeatMode(context: Context): Int =
        preferences(context)
            .getInt(KEY_REPEAT_MODE, androidx.media3.common.Player.REPEAT_MODE_OFF)

    fun setRepeatMode(context: Context, repeatMode: Int) {
        preferences(context)
            .edit().putInt(KEY_REPEAT_MODE, repeatMode).apply()
    }

    fun setAutoMixString(context: Context, key: String, value: String) {
        preferences(context).edit().putString(key, value).apply()
    }

    fun setAutoMixInt(context: Context, key: String, value: Int) {
        preferences(context).edit().putInt(key, value).apply()
    }

    fun setAutoMixLong(context: Context, key: String, value: Long) {
        preferences(context).edit().putLong(key, value).apply()
    }

    fun setAutoMixBoolean(context: Context, key: String, value: Boolean) {
        preferences(context).edit().putBoolean(key, value).apply()
    }

    fun setAutoMixFloat(context: Context, key: String, value: Float) {
        preferences(context).edit().putFloat(key, value).apply()
    }

    fun captureSnapshot(context: Context): MeloXPlaybackModeSnapshot = MeloXPlaybackModeSnapshot(
        shuffle = shuffle(context),
        autoplay = autoplay(context),
        autoMix = autoMix(context),
        heartMode = heartMode(context),
        heartModeActive = MeloXPlaybackModeRuntime.heartModeActive,
        smartQueue = smartQueue(context),
        repeatMode = repeatMode(context),
    )

    /**
     * Restores a [captureSnapshot]. Repeat mode is only persisted here; the
     * caller must also assign `player.repeatMode = snapshot.repeatMode`
     * (and re-apply explicit shuffle ordering if it wants the timeline
     * re-shuffled — the persisted timeline order itself is restored from
     * the queue snapshot, so normally it must NOT be re-shuffled).
     */
    fun restoreSnapshot(context: Context, snapshot: MeloXPlaybackModeSnapshot) {
        setShuffle(context, snapshot.shuffle)
        setAutoplay(context, snapshot.autoplay)
        setAutoMix(context, snapshot.autoMix)
        setHeartMode(context, snapshot.heartMode)
        setSmartQueue(context, snapshot.smartQueue)
        setRepeatMode(context, snapshot.repeatMode)
        MeloXPlaybackModeRuntime.heartModeActive = snapshot.heartModeActive
    }

    /**
     * Records that playback wrapped from the last queue item back to the
     * first while explicit shuffle is on. Returns true when the caller
     * should reshuffle the future timeline (see
     * `PlaybackCommands.reshuffleOnWrap`). The same wrap (same entry id)
     * is only counted once, so a monitor tick re-observing the wrap does
     * not reshuffle repeatedly.
     */
    fun onShuffleWrap(context: Context, wrappedToEntryId: String?): Boolean {
        if (!shuffle(context)) return false
        if (wrappedToEntryId != null &&
            wrappedToEntryId == MeloXPlaybackModeRuntime.lastShuffleWrapEntryId
        ) return false
        MeloXPlaybackModeRuntime.lastShuffleWrapEntryId = wrappedToEntryId
        MeloXPlaybackModeRuntime.shuffleWrapCount += 1
        return true
    }

    fun clearShuffleWrapState() {
        MeloXPlaybackModeRuntime.shuffleWrapCount = 0
        MeloXPlaybackModeRuntime.lastShuffleWrapEntryId = null
    }

    /**
     * Insertion index for a "play next" / "add to queue" manual item:
     * appended after the existing manual block that follows the current
     * item, so consecutive play-next requests play FIFO (first requested,
     * first played) instead of LIFO. [queueOrigins] is the origin extra
     * of every queue item in timeline order.
     */
    fun manualBlockInsertionIndex(
        queueOrigins: List<String?>,
        currentIndex: Int,
        manualOrigin: String,
    ): Int {
        if (queueOrigins.isEmpty()) return 0
        val current = currentIndex.coerceIn(-1, queueOrigins.lastIndex)
        var insertion = current + 1
        while (insertion < queueOrigins.size && queueOrigins[insertion] == manualOrigin) {
            insertion += 1
        }
        return insertion.coerceIn(0, queueOrigins.size)
    }

    /** Endless/autoplay additions allowed before the queue must be trimmed. */
    fun endlessAdditionAllowance(queueSize: Int, requested: Int): Int =
        requested.coerceAtLeast(0).coerceAtMost(
            (MAX_ENDLESS_QUEUE_ITEMS - queueSize).coerceAtLeast(0),
        )

    const val MAX_ENDLESS_QUEUE_ITEMS = 500
    /** History items kept behind the current item when trimming endless growth. */
    const val ENDLESS_KEEP_BEHIND = 50


    fun reset(context: Context) {
        MeloXPlaybackModeRuntime.shuffleEnabled = false
        MeloXPlaybackModeRuntime.autoplayEnabled = false
        MeloXPlaybackModeRuntime.autoMixEnabled = false
        MeloXPlaybackModeRuntime.heartModeEnabled = false
        MeloXPlaybackModeRuntime.smartQueueEnabled = false
        MeloXPlaybackModeRuntime.heartModeActive = false
        clearShuffleWrapState()
        preferences(context).edit().clear().apply()
    }
}
