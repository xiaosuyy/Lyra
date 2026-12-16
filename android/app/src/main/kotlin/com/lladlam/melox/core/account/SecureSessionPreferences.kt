package com.lladlam.melox.core.account

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Opens the app's encrypted session stores with a recovery path.
 *
 * Android Keystore entries are not durable: a platform or keystore reset, or a
 * corrupt ciphertext file, makes [EncryptedSharedPreferences.create] throw. That
 * used to crash the process at startup because the stores are opened while the
 * first Compose screen is built. Each store now degrades instead of crashing:
 *
 * 1. retry (transient keystore failures are common and must not lose data);
 * 2. only when the failure proves this file's ciphertext is corrupt, drop
 *    that single file and rebuild against the existing key — the shared
 *    master key is never deleted, so other stores stay readable;
 * 3. as a last resort keep values in memory, preserving the file; the
 *    returned store is a recovering wrapper that retries the encrypted
 *    store on access (throttled) and replays fallback writes into it once
 *    the keystore recovers, instead of pinning the process to memory.
 *
 * Recovery loses the affected sessions, so the user signs in again.
 */
internal object SecureSessionPreferences {
    private const val Tag = "MeloXSecurePrefs"
    private val instances = mutableMapOf<String, SharedPreferences>()
    private val migratedStores = mutableSetOf<String>()

    @Synchronized
    fun open(context: Context, legacyName: String): SharedPreferences {
        val app = context.applicationContext
        val fileName = "${legacyName}_encrypted_v1"
        val encrypted = openEncrypted(app, fileName)
        if (fileName in migratedStores) return encrypted
        val migrated = runCatching {
            migrateSessionPreferences(
                legacy = app.getSharedPreferences(legacyName, Context.MODE_PRIVATE),
                encrypted = encrypted,
                durableDestination = (encrypted as? RecoveringSharedPreferences)?.isDurable()
                    ?: (encrypted !is InMemorySharedPreferences),
            )
        }.onFailure { Log.w(Tag, "Session migration for '$legacyName' deferred; preserving existing data", it) }
            .getOrDefault(false)
        if (migrated) migratedStores += fileName
        return encrypted
    }

    /**
     * Opens an encrypted store by its exact file name, with the same recovery
     * path. Always returns the same [RecoveringSharedPreferences] wrapper for
     * a file: holders keep one reference while its delegate can upgrade from
     * the in-memory fallback to the real encrypted store on later access.
     */
    @Synchronized
    fun openEncrypted(context: Context, fileName: String): SharedPreferences {
        val app = context.applicationContext
        instances[fileName]?.let { return it }
        val wrapper = RecoveringSharedPreferences(fileName) { openWithRecovery(app, fileName) }
        instances[fileName] = wrapper
        return wrapper
    }

    /** True when [preferences] currently writes to durable encrypted storage. */
    fun isDurable(preferences: SharedPreferences): Boolean =
        (preferences as? RecoveringSharedPreferences)?.isDurable()
            ?: (preferences !is InMemorySharedPreferences)

    private fun openWithRecovery(app: Context, fileName: String): SharedPreferences {
        // Transient keystore failures (locked keystore, disk pressure, provider
        // hiccup) must never destroy data: retry first, and only ever drop the
        // single unreadable file when the failure proves its ciphertext is
        // corrupt. The shared master key is NEVER deleted here — other stores
        // encrypted under it may be perfectly readable, and deleting it would
        // log the user out of every service at once.
        var lastError: Throwable? = null
        repeat(3) { attempt ->
            runCatching { return createVerified(app, fileName) }
                .onFailure { error ->
                    lastError = error
                    Log.w(Tag, "Encrypted store '$fileName' open attempt ${attempt + 1} failed", error)
                }
        }
        if (lastError != null && isCiphertextCorruption(lastError)) {
            Log.w(Tag, "Encrypted store '$fileName' ciphertext is corrupt; dropping only this file")
            runCatching { app.deleteSharedPreferences(fileName) }
            runCatching { return createVerified(app, fileName) }
                .onFailure { Log.w(Tag, "Encrypted store '$fileName' rebuild failed; falling back to memory", it) }
        } else {
            // Unknown/transient failure: keep the file and the master key so a
            // later process can read the sessions again; serve memory for now.
            Log.w(Tag, "Encrypted store '$fileName' unavailable (transient?); preserving file and master key")
        }
        return InMemorySharedPreferences()
    }

    /** True only when the exception chain proves this file's ciphertext is bad. */
    private fun isCiphertextCorruption(error: Throwable): Boolean {
        var current: Throwable? = error
        while (current != null) {
            val name = current.javaClass.name
            if (name.contains("AEADBadTag") || name.contains("BadPadding") ||
                name.contains("IllegalBlockSize")
            ) {
                return true
            }
            current = current.cause
        }
        return false
    }

    private fun createVerified(app: Context, fileName: String): SharedPreferences {
        val preferences = EncryptedSharedPreferences.create(
            app,
            fileName,
            MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
        // Force every entry through the cipher so a corrupt value is detected now
        // rather than on the first read from the UI.
        preferences.all
        return preferences
    }

}

/**
 * Delegating store whose delegate starts as whatever [open] returns (real
 * encrypted store or in-memory fallback). While on the fallback, every
 * access retries opening the encrypted store (throttled to once per
 * [RetryIntervalMs] so a broken keystore is not hammered); on recovery the
 * writes made during the fallback are replayed into the encrypted store
 * (they are the newest values) and the delegate swaps permanently.
 */
internal class RecoveringSharedPreferences(
    private val fileName: String,
    private val open: () -> SharedPreferences,
) : SharedPreferences {
    private val lock = Any()
    @Volatile private var delegate: SharedPreferences = open()
    @Volatile private var lastRetryAtMs: Long = System.currentTimeMillis()
    // Ops applied while on the fallback, replayed verbatim on recovery.
    private val pendingOps = mutableListOf<(SharedPreferences.Editor) -> Unit>()
    private val listeners =
        mutableSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()

    fun isDurable(): Boolean {
        maybeRecover()
        return delegate !is InMemorySharedPreferences
    }

    private fun current(): SharedPreferences {
        maybeRecover()
        return delegate
    }

    private fun maybeRecover() {
        if (delegate !is InMemorySharedPreferences) return
        val now = System.currentTimeMillis()
        if (now - lastRetryAtMs < RetryIntervalMs) return
        synchronized(lock) {
            if (delegate !is InMemorySharedPreferences) return
            if (System.currentTimeMillis() - lastRetryAtMs < RetryIntervalMs) return
            lastRetryAtMs = System.currentTimeMillis()
            val recovered = runCatching { open() }.getOrNull() ?: return
            if (recovered is InMemorySharedPreferences) return
            // Replay fallback writes (newest) over whatever the encrypted
            // store still holds, then swap. If replay fails, stay on memory
            // and retry later rather than losing the fallback values.
            val replayed = runCatching {
                val editor = recovered.edit()
                pendingOps.forEach { op -> op(editor) }
                editor.commit()
            }.getOrDefault(false)
            if (!replayed) return
            pendingOps.clear()
            delegate = recovered
            synchronized(listeners) {
                listeners.forEach { recovered.registerOnSharedPreferenceChangeListener(it) }
            }
            Log.i("MeloXSecurePrefs", "Encrypted store '$fileName' recovered; fallback writes replayed")
        }
    }

    override fun getAll(): MutableMap<String, *> = current().all
    override fun getString(key: String, defValue: String?): String? =
        current().getString(key, defValue)
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
        current().getStringSet(key, defValues)
    override fun getInt(key: String, defValue: Int): Int = current().getInt(key, defValue)
    override fun getLong(key: String, defValue: Long): Long = current().getLong(key, defValue)
    override fun getFloat(key: String, defValue: Float): Float = current().getFloat(key, defValue)
    override fun getBoolean(key: String, defValue: Boolean): Boolean =
        current().getBoolean(key, defValue)
    override fun contains(key: String): Boolean = current().contains(key)

    override fun edit(): SharedPreferences.Editor = RecordingEditor()

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) {
        if (listener == null) return
        synchronized(listeners) { listeners += listener }
        delegate.registerOnSharedPreferenceChangeListener(listener)
    }

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) {
        if (listener == null) return
        synchronized(listeners) { listeners -= listener }
        delegate.unregisterOnSharedPreferenceChangeListener(listener)
    }

    private inner class RecordingEditor : SharedPreferences.Editor {
        private val ops = mutableListOf<(SharedPreferences.Editor) -> Unit>()
        override fun putString(key: String, value: String?): SharedPreferences.Editor =
            apply { ops += { it.putString(key, value) } }
        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor =
            apply { ops += { it.putStringSet(key, values) } }
        override fun putInt(key: String, value: Int): SharedPreferences.Editor =
            apply { ops += { it.putInt(key, value) } }
        override fun putLong(key: String, value: Long): SharedPreferences.Editor =
            apply { ops += { it.putLong(key, value) } }
        override fun putFloat(key: String, value: Float): SharedPreferences.Editor =
            apply { ops += { it.putFloat(key, value) } }
        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor =
            apply { ops += { it.putBoolean(key, value) } }
        override fun remove(key: String): SharedPreferences.Editor =
            apply { ops += { it.remove(key) } }
        override fun clear(): SharedPreferences.Editor =
            // Preserve the migration marker across a sign-out clear():
            // wiping it lets a not-yet-cleaned legacy plaintext file (or
            // one preserved during an in-memory-fallback period) re-migrate
            // on the next open() and resurrect the signed-out account.
            apply {
                ops += {
                    it.clear()
                    it.putBoolean(SessionMigrationMarker, true)
                }
            }

        override fun commit(): Boolean = synchronized(lock) {
            maybeRecover()
            val target = delegate
            val editor = target.edit()
            ops.forEach { op -> op(editor) }
            val ok = editor.commit()
            if (ok && target is InMemorySharedPreferences) pendingOps += ops
            ok
        }

        override fun apply() {
            synchronized(lock) {
                maybeRecover()
                val target = delegate
                val editor = target.edit()
                ops.forEach { op -> op(editor) }
                editor.apply()
                if (target is InMemorySharedPreferences) pendingOps += ops
            }
        }
    }

    private companion object {
        const val RetryIntervalMs = 15_000L
    }
}

/**
 * Process-local [SharedPreferences] used only when the encrypted store cannot be
 * created at all. Sessions live until the process ends instead of crashing.
 */
internal class InMemorySharedPreferences : SharedPreferences {
    private val values = mutableMapOf<String, Any?>()

    override fun getAll(): MutableMap<String, *> = synchronized(values) { LinkedHashMap(values) }

    override fun getString(key: String, defValue: String?): String? =
        synchronized(values) { values[key] as? String ?: defValue }

    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
        synchronized(values) {
            @Suppress("UNCHECKED_CAST")
            (values[key] as? Set<String>)?.toMutableSet() ?: defValues
        }

    override fun getInt(key: String, defValue: Int): Int =
        synchronized(values) { values[key] as? Int ?: defValue }

    override fun getLong(key: String, defValue: Long): Long =
        synchronized(values) { values[key] as? Long ?: defValue }

    override fun getFloat(key: String, defValue: Float): Float =
        synchronized(values) { values[key] as? Float ?: defValue }

    override fun getBoolean(key: String, defValue: Boolean): Boolean =
        synchronized(values) { values[key] as? Boolean ?: defValue }

    override fun contains(key: String): Boolean = synchronized(values) { values.containsKey(key) }

    override fun edit(): SharedPreferences.Editor = Editor()

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    private inner class Editor : SharedPreferences.Editor {
        private val pending = mutableMapOf<String, Any?>()
        private val removals = mutableSetOf<String>()
        private var clearRequested = false

        override fun putString(key: String, value: String?): SharedPreferences.Editor =
            apply { pending[key] = value }

        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor =
            apply { pending[key] = values }

        override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply { pending[key] = value }

        override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply { pending[key] = value }

        override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply { pending[key] = value }

        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor =
            apply { pending[key] = value }

        override fun remove(key: String): SharedPreferences.Editor = apply { removals += key }

        override fun clear(): SharedPreferences.Editor = apply { clearRequested = true }

        override fun commit(): Boolean {
            applyChanges()
            return true
        }

        override fun apply() = applyChanges()

        private fun applyChanges() {
            synchronized(values) {
                if (clearRequested) values.clear()
                removals.forEach(values::remove)
                pending.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
            }
        }
    }
}
