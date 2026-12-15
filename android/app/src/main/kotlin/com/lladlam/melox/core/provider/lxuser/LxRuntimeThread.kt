package com.lladlam.melox.core.provider.lxuser

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ExecutionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Serializes a native QuickJS context's entire lifetime onto its creating thread.
 *
 * Every cross-thread [call] is watchdog-bounded: a script stuck in a native
 * loop (`while (true) {}`) cannot be interrupted inside QuickJS, but the
 * caller must not hang forever \u2014 playback resolution, `supportsSource`
 * probes and session setup all wait on this lane. On timeout the lane is
 * marked [isBroken] so later calls fail fast instead of queueing behind the
 * hung task, and the owner thread is interrupted (which at least unwinds
 * host-side waits such as sleeps and latch waits). The native loop itself
 * may keep spinning on its daemon thread until the process dies; that
 * residual is why callers must discard the whole runtime on timeout, which
 * `LxUserRuntime.session` does via [isBroken].
 */
internal class LxRuntimeThread(
    private val defaultTimeoutMs: Long = DefaultTimeoutMs,
) {
    private val closing = AtomicBoolean(false)
    private val broken = AtomicBoolean(false)
    /** True while this lane is counted in [leakedThreads]; cleared when the owner thread actually dies. */
    @Volatile private var countedAsLeaked = false
    @Volatile private var owner: Thread? = null
    private val executor = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS,
        // Bounded: stale queued actions must not pile up behind a slow or
        // hung script and then execute long after their caller gave up.
        ArrayBlockingQueue(MaxQueuedCalls),
    ) { task ->
        Thread({
            owner = Thread.currentThread()
            try {
                task.run()
            } finally {
                // A native spin loop never reaches here, so the count stays
                // up and bounds how many such threads the process collects;
                // a merely slow task that eventually finishes releases it.
                if (countedAsLeaked) leakedThreads.decrementAndGet()
            }
        }, "melox-lx-js").apply { isDaemon = true }
    }

    fun isBroken(): Boolean = broken.get()

    fun <T> call(timeoutMs: Long = defaultTimeoutMs, block: () -> T): T {
        check(!closing.get()) { "LX runtime is closed" }
        check(!broken.get()) { "LX runtime timed out" }
        if (Thread.currentThread() === owner) return block()
        val future = try {
            executor.submit<T> {
                check(!closing.get()) { "LX runtime is closed" }
                block()
            }
        } catch (error: RejectedExecutionException) {
            throw IllegalStateException("LX runtime is busy or closed", error)
        }
        return try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (error: TimeoutException) {
            if (broken.compareAndSet(false, true)) {
                countedAsLeaked = true
                leakedThreads.incrementAndGet()
            }
            future.cancel(true)
            throw error
        } catch (error: ExecutionException) {
            throw error.cause ?: error
        } catch (error: InterruptedException) {
            future.cancel(true)
            Thread.currentThread().interrupt()
            throw error
        }
    }

    /** Queue cleanup on the owner; do not block UI callers waiting for a script. */
    fun close(cleanup: () -> Unit) {
        if (!closing.compareAndSet(false, true)) return
        if (Thread.currentThread() === owner) {
            try { cleanup() } finally { executor.shutdown() }
        } else {
            try {
                executor.execute(cleanup)
            } catch (_: RejectedExecutionException) {
                // Queue full or lane hung: cleanup cannot run on the owner.
                // The context is abandoned with its daemon thread rather
                // than touched from the wrong thread.
            } finally {
                executor.shutdown()
            }
        }
    }

    companion object {
        /**
         * Owner threads abandoned after a watchdog timeout and not yet dead.
         * A script stuck in a native loop spins one of these forever, so
         * session creation refuses to spawn more once the cap is reached
         * instead of accumulating spinning threads without bound.
         */
        private val leakedThreads = java.util.concurrent.atomic.AtomicInteger(0)

        internal fun leakedThreadCount(): Int = leakedThreads.get()
        /**
         * Generous on purpose: a legitimate action already self-limits via
         * the runtime's drain deadline (~15s) and script HTTP timeouts, and
         * callers racing playback give up far sooner. This bound exists to
         * stop a hung script from wedging the lane forever, not to police
         * slow-but-working scripts.
         */
        const val DefaultTimeoutMs = 30_000L
        const val MaxQueuedCalls = 16
    }
}
