package com.lladlam.melox.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class MeloXAudioAnalysisProgress(
    val running: Boolean = false,
    val completed: Int = 0,
    val total: Int = 0,
    val failed: Int = 0,
)

object MeloXAudioAnalysisRuntime {
    private val lock = Any()
    private val _progress = MutableStateFlow(MeloXAudioAnalysisProgress())
    val progress: StateFlow<MeloXAudioAnalysisProgress> = _progress.asStateFlow()

    fun start(total: Int, completed: Int = 0) {
        synchronized(lock) {
            val safeTotal = total.coerceAtLeast(0)
            _progress.value = MeloXAudioAnalysisProgress(
                running = completed < safeTotal,
                completed = completed.coerceIn(0, safeTotal),
                total = safeTotal,
            )
        }
    }

    fun advance(failed: Boolean) {
        synchronized(lock) {
            val current = _progress.value
            if (current.total <= 0) return
            val completed = (current.completed + 1).coerceAtMost(current.total)
            _progress.value = current.copy(
                completed = completed,
                failed = (current.failed + if (failed) 1 else 0).coerceAtMost(completed),
                running = completed < current.total,
            )
        }
    }

    /** Marks the run stopped without discarding counts (job cancelled,
     *  service destroyed). Without this a cancelled playlist analysis left
     *  `running = true` forever and the UI/notification never settled. */
    fun cancel() {
        synchronized(lock) {
            _progress.value = _progress.value.copy(running = false)
        }
    }

    /** Back to the idle/empty state. */
    fun reset() {
        synchronized(lock) {
            _progress.value = MeloXAudioAnalysisProgress()
        }
    }
}

/** Lets expensive visual backdrops yield memory/CPU while full-track analysis runs. */
object MeloXAudioAnalysisLoad {
    private val active = java.util.concurrent.atomic.AtomicInteger()
    val isBusy: Boolean get() = active.get() > 0

    fun begin() { active.incrementAndGet() }
    fun end() { active.updateAndGet { value -> (value - 1).coerceAtLeast(0) } }

    /** Service teardown: a begin() whose end() was lost to cancellation must
     *  not keep visual backdrops throttled for the rest of the process. */
    fun reset() { active.set(0) }
}
