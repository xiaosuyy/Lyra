package com.lladlam.melox.core.plugin

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.*
import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.json.JSONArray
import org.json.JSONObject

/** Fresh isolated JS context per call. Global JS state is deliberately not persistent. */
fun interface PluginInvoker {
    suspend fun invoke(method: String, args: JSONArray): String
}

class PluginRuntime(context: Context, private val plugin: PluginArchiveReader.Package) : Closeable, PluginInvoker {
    private val app = context.applicationContext
    private val closed = AtomicBoolean()
    private val active = AtomicReference<PluginHttpBroker?>()
    private val interruptCall = AtomicReference<(() -> Unit)?>(null)
    private val refreshRequested = AtomicBoolean()
    // Active streams keep their broker alive. Closed/unreferenced brokers do not accumulate
    // for the lifetime of an enabled plugin (including repeated image loads).
    private val media = java.util.Collections.newSetFromMap(java.util.WeakHashMap<PluginHttpBroker, Boolean>())
    private val accounts = if (plugin.manifest.authentication?.type in setOf("apiToken", "oauth2Pkce")) PluginAccountVault(app, plugin.manifest.sourceId) else null
    data class LogEntry(val level: String, val message: String)
    private val logEntries = java.util.concurrent.ConcurrentLinkedDeque<LogEntry>()
    private val diagnostics = PluginDiagnostics(app, plugin.manifest.sourceId)
    fun logs(): List<LogEntry> = logEntries.toList()
    internal fun clearLogs() = logEntries.clear()
    internal fun requestAuthorizationRefresh() {
        if (!closed.get() && plugin.manifest.authentication?.type == "oauth2Pkce") refreshRequested.set(true)
    }
    internal fun downloadResumeScope(): String? {
        if (closed.get() || plugin.archiveSha256.isEmpty()) return null
        return PluginPackageTrust.sha256((plugin.manifest.sourceId.value + "\n" + plugin.archiveSha256 + "\n" +
            accounts?.sessionStamp().orEmpty()).toByteArray(Charsets.UTF_8))
    }
    internal fun mediaBroker(expectedAccountScope: String? = null): PluginHttpBroker {
        check(!closed.get()) { "plugin runtime is closed" }
        val scopeVault = if (expectedAccountScope != null) accounts ?: PluginAccountVault(app, plugin.manifest.sourceId) else accounts
        val selected = scopeVault?.sessionStamp()
        if (expectedAccountScope != null) {
            val scope = PluginPackageTrust.sha256((plugin.manifest.sourceId.value + "\n" + selected?.substringBefore('\n').orEmpty()).toByteArray(Charsets.UTF_8))
            check(scope == expectedAccountScope) { "DOWNLOAD_ACCOUNT_CHANGED" }
        }
        val lease = runCatching { accounts?.lease() }.getOrNull()
        check(scopeVault?.sessionStamp() == selected) { "DOWNLOAD_ACCOUNT_CHANGED" }
        val broker = PluginHttpBroker(plugin.manifest, lease) { !closed.get() && scopeVault?.sessionStamp() == selected }
        synchronized(media) {
            if (closed.get()) { broker.close(); error("CANCELLED") }
            media.add(broker)
        }
        return broker
    }

    suspend fun invoke(method: String): String = invoke(method, JSONArray())

    /**
     * Gate sharding: calls into the *same* plugin serialize on that plugin's
     * own lock (fresh JS context per call, account/storage state must not
     * interleave), but one plugin no longer blocks every other plugin behind
     * a single global lock. The isolated worker itself is still single-busy
     * and answers BUSY while another plugin runs; that is retried with a
     * bounded, interruptible wait instead of holding a global gate, so an
     * abandoned call (race loser, timeout, cancellation) leaves the queue
     * immediately and [invokeBlocking] sends CANCEL to free the worker.
     * True parallel execution needs a multi-invocation worker service.
     */
    override suspend fun invoke(method: String, args: JSONArray): String = runInterruptible(Dispatchers.IO) {
        val pluginGate = gateFor(plugin.manifest.sourceId.value)
        pluginGate.lockInterruptibly()
        val started = android.os.SystemClock.elapsedRealtime()
        var outcome = "OK"
        try {
            check(!closed.get()) { "plugin runtime is closed" }
            val busyDeadline = started + BUSY_WAIT_MS
            while (true) {
                try {
                    return@runInterruptible invokeBlocking(method, args)
                } catch (failure: Throwable) {
                    val busy = failure is IllegalStateException && failure.message == "BUSY"
                    if (!busy || android.os.SystemClock.elapsedRealtime() >= busyDeadline) throw failure
                    // Worker is running another plugin; wait interruptibly
                    // (cancellation abandons the wait, nothing is queued in
                    // the worker) and retry. BUSY means our script never ran.
                    Thread.sleep(BUSY_RETRY_MS)
                    check(!closed.get()) { "plugin runtime is closed" }
                }
            }
            @Suppress("UNREACHABLE_CODE")
            error("unreachable")
        } catch (failure: Throwable) {
            outcome = PluginErrors.code(failure)
            throw failure
        } finally {
            try { runCatching { diagnostics.record(method, outcome, android.os.SystemClock.elapsedRealtime() - started) } }
            finally { pluginGate.unlock() }
        }
    }

    private fun invokeBlocking(method: String, args: JSONArray): String {
        require(PluginIpcPolicy.methodAllowed(plugin.manifest, method)) { "UNSUPPORTED_OPERATION" }
        require(plugin.script.toByteArray(Charsets.UTF_8).size <= PluginIsolatedService.MAX_BYTES) { "script too large" }
        require(args.toString().toByteArray(Charsets.UTF_8).size <= PluginIsolatedService.MAX_BYTES) { "arguments too large" }
        var selectedSession = accounts?.sessionStamp()
        val selectedAccount = selectedSession?.substringBefore('\n')?.takeIf(String::isNotEmpty)
        val storage = PluginStorage(app, plugin.manifest.sourceId, selectedAccount)
        // Public operations stay usable if a saved account's key is unavailable.
        // Explicit credential requests still fail; they never silently become anonymous.
        var lease = runCatching { accounts?.lease() }.getOrNull()
        val currentLease = lease
        val forceRefresh = refreshRequested.getAndSet(false)
        if (method != "__validate" && currentLease != null && currentLease.policy == plugin.manifest.authentication &&
            plugin.manifest.authentication?.type == "oauth2Pkce" &&
            (forceRefresh || currentLease.expiresAt?.let { it <= System.currentTimeMillis() + 30_000 } == true)) {
            PluginHttpBroker(plugin.manifest, currentLease) { !closed.get() && accounts?.sessionStamp() == selectedSession }.use { refreshBroker ->
                active.set(refreshBroker)
                try {
                    val tokens = PluginOAuth.refresh(plugin.manifest, currentLease, refreshBroker)
                    lease = accounts?.replaceTokens(currentLease, tokens)
                    selectedSession = lease?.selectionStamp
                } catch (_: Exception) {
                    // Retain the expired account for reauthorization; credential requests fail explicitly.
                } finally { active.compareAndSet(refreshBroker, null) }
            }
        }
        if (method == "authenticationStatus" && plugin.manifest.authentication != null) {
            check(!closed.get() && accounts?.sessionStamp() == selectedSession) { "CANCELLED" }
            if (selectedAccount == null) return JSONObject().put("type", "signedOut").toString()
            val usable = lease?.let { it.policy == plugin.manifest.authentication &&
                (it.expiresAt == null || it.expiresAt > System.currentTimeMillis()) } == true
            if (!usable) return JSONObject().put("type", "expired").put("accountId", selectedAccount).toString()
        }
        val handlerThread = HandlerThread("melox-plugin-ipc").apply { start() }
        val http = Executors.newSingleThreadExecutor()
        val broker = PluginHttpBroker(plugin.manifest, lease) { !closed.get() && accounts?.sessionStamp() == selectedSession }
        active.set(broker)
        val done = CountDownLatch(1)
        val result = AtomicReference<String?>()
        val failure = AtomicReference<Exception?>()
        val remote = AtomicReference<Messenger?>()
        val invocationId = java.util.UUID.randomUUID().toString()
        val workerUid = java.util.concurrent.atomic.AtomicInteger(-1)
        val hostCalls = java.util.concurrent.atomic.AtomicInteger()
        var hostLogCount = 0
        val seenCalls = mutableSetOf<Int>()
        val accepting = AtomicBoolean(true)
        val reply = Messenger(Handler(handlerThread.looper) { message ->
            try {
            if (!accepting.get() || !PluginIpcPolicy.validToken(invocationId, message.data.getString("invocation")) ||
                message.sendingUid < 0 || message.sendingUid == android.os.Process.myUid()) return@Handler true
            workerUid.compareAndSet(-1, message.sendingUid)
            if (workerUid.get() != message.sendingUid) return@Handler true
            when (message.what) {
                PluginIsolatedService.RESULT -> {
                    accepting.set(false)
                    val json = message.data.getString("json")
                    val error = message.data.getString("error")
                    // BUSY is the worker's own single-busy signal (not a
                    // script error); pass it through verbatim so the gate
                    // can retry instead of failing the call.
                    if (error != null) failure.set(IllegalStateException(
                        if (error == "BUSY") "BUSY" else PluginIpcPolicy.errorCode(error)))
                    else if (json == null || json.toByteArray(Charsets.UTF_8).size > PluginIsolatedService.MAX_BYTES)
                        failure.set(IllegalStateException("INVALID_PLUGIN_RESULT"))
                    else result.set(json)
                    done.countDown()
                }
                PluginIsolatedService.HTTP_REQUEST -> {
                    val id = message.arg1
                    val request = message.data.getString("json").orEmpty()
                    if (!PluginIpcPolicy.validHostCall(id, hostCalls.incrementAndGet(), request.toByteArray(Charsets.UTF_8).size) || !seenCalls.add(id)) {
                        accepting.set(false); failure.set(IllegalStateException("PLUGIN_HOST_CALL_LIMIT")); done.countDown()
                        return@Handler true
                    }
                    if (!http.isShutdown) runCatching { http.execute {
                        val response = try {
                            check(accepting.get() && !closed.get() && accounts?.sessionStamp() == selectedSession) { "plugin session revoked" }
                            PluginJson.check(request, 48 * 1024)
                             val input = JSONObject(request)
                             require(input.opt("operation") is String) { "invalid host operation" }
                             val operation = input.getString("operation")
                             val value = if (operation == "http") JSONObject(broker.request(input.getJSONObject("request").toString()))
                                 else {
                                     require(input.opt("key") is String && (operation != "storage.set" || input.opt("value") is String)) { "invalid storage model" }
                                     storage.execute(operation, input.getString("key"), if (operation == "storage.set") input.getString("value") else null)
                                 }
                            JSONObject().put("ok", true).put("value", value)
                        } catch (error: Exception) {
                             val code = PluginErrors.code(error).takeIf { it in PluginIpcPolicy.remoteErrors } ?: "NETWORK_REQUEST_FAILED"
                            JSONObject().put("ok", false).put("error", code)
                        }
                        runCatching { remote.get()?.send(Message.obtain(null, PluginIsolatedService.HTTP_RESULT).apply {
                            arg1 = id
                            data = Bundle().apply { putString("json", response.toString()) }
                            data.putString("invocation", invocationId)
                        }) }
                    } }
                }
                PluginIsolatedService.LOG -> {
                    val level = message.data.getString("level").orEmpty()
                    if (++hostLogCount <= 32 && level in setOf("info", "warn", "error")) {
                        // Credential-bearing scripts may echo server responses. Keep event metadata only.
                        logEntries.add(LogEntry(level, if (plugin.manifest.authentication != null) "认证插件日志内容已隐藏" else "插件日志事件（内容未保留）"))
                        while (logEntries.size > 100) logEntries.pollFirst()
                    }
                }
            }
            } catch (_: Exception) {
                accepting.set(false)
                failure.set(IllegalStateException("INVALID_PLUGIN_IPC"))
                done.countDown()
            }
            true
        })
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                try {
                    val messenger = Messenger(binder)
                    remote.set(messenger)
                    check(!closed.get()) { "CANCELLED" }
                    messenger.send(Message.obtain(null, PluginIsolatedService.INVOKE).apply {
                        replyTo = reply
                        data = Bundle().apply {
                            putString("script", plugin.script)
                            putString("method", method)
                            putString("args", args.toString())
                            putString("invocation", invocationId)
                            putString("account", lease?.account?.let { JSONObject().put("id", it.id).put("displayName", it.displayName).toString() } ?: "null")
                        }
                    })
                } catch (error: Exception) { failure.set(error); done.countDown() }
            }
            override fun onServiceDisconnected(name: ComponentName) {
                failure.set(IllegalStateException("plugin worker disconnected")); done.countDown()
            }
            override fun onNullBinding(name: ComponentName) {
                failure.set(IllegalStateException("plugin worker refused binding")); done.countDown()
            }
            override fun onBindingDied(name: ComponentName) {
                failure.set(IllegalStateException("plugin worker binding died")); done.countDown()
            }
        }
        var bound = false
        val cancel: () -> Unit = {
            accepting.set(false)
            failure.compareAndSet(null, IllegalStateException("CANCELLED"))
            done.countDown()
            runCatching { remote.get()?.send(Message.obtain(null, PluginIsolatedService.CANCEL).apply {
                data = Bundle().apply { putString("invocation", invocationId) }
            }) }
            Unit
        }
        interruptCall.set(cancel)
        try {
            check(!closed.get()) { "CANCELLED" }
            bound = app.bindService(Intent(app, PluginIsolatedService::class.java), connection, Context.BIND_AUTO_CREATE)
            check(bound) { "cannot bind isolated plugin worker" }
            check(done.await(12, TimeUnit.SECONDS)) { "plugin call timed out" }
            check(!closed.get()) { "plugin runtime is closed" }
            check(accounts?.sessionStamp() == selectedSession) { "plugin account changed" }
            failure.get()?.let { throw it }
            return (result.get() ?: error("plugin returned no result")).also { PluginJson.check(it) }
        } finally {
            // Abandoned (caller cancelled / timed out / runtime closed) while
            // the worker is still running our script: notify it with CANCEL
            // before unbinding so it frees immediately instead of occupying
            // the single-busy worker for the rest of its watchdog window and
            // queueing every later plugin call behind a dead race loser.
            if (done.count > 0L) runCatching { cancel() }
            interruptCall.compareAndSet(cancel, null)
            accepting.set(false)
            if (bound) runCatching { app.unbindService(connection) }
            broker.close()
            active.compareAndSet(broker, null)
            http.shutdownNow()
            handlerThread.quitSafely()
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        interruptCall.getAndSet(null)?.invoke()
        active.getAndSet(null)?.let { runCatching { it.close() } }
        val brokers = synchronized(media) { media.toList().also { media.clear() } }
        brokers.forEach { runCatching { it.close() } }
    }

    companion object {
        private const val BUSY_WAIT_MS = 10_000L
        private const val BUSY_RETRY_MS = 150L

        /**
         * Per-plugin gates, sharded by plugin source id. Entries are tiny and
         * bounded by the number of plugins ever loaded in the process.
         */
        private val pluginGates = java.util.concurrent.ConcurrentHashMap<String, ReentrantLock>()

        private fun gateFor(pluginId: String): ReentrantLock =
            pluginGates.computeIfAbsent(pluginId) { ReentrantLock(true) }

        // Legacy global gate, kept only for raw Binder probes that have no
        // plugin id. Normal invocations use the per-plugin gate above; a
        // probe may still observe BUSY from the single-busy worker.
        private val gate = ReentrantLock(true)

        /** Raw in-process Binder probes must share the runtime lease with playback/restore calls. */
        internal fun <T> withWorkerGate(action: () -> T): T {
            gate.lockInterruptibly()
            try { return action() } finally { gate.unlock() }
        }
    }
}
