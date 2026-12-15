package com.lladlam.melox.core.plugin

import android.content.Context
import android.util.AtomicFile
import com.lladlam.melox.core.music.model.SourceId
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest

interface PluginRepository {
    fun install(archive: ByteArray): PluginManifest
    fun read(sourceId: SourceId): PluginArchiveReader.Package?
    fun update(sourceId: SourceId, archive: ByteArray, prepare: (PluginArchiveReader.Package) -> Unit): PluginManifest
    fun installed(): List<PluginPackageStore.Installed>
    fun enabledSources(): Set<SourceId>
    fun setEnabledSources(sources: Set<SourceId>)
    fun uninstall(sourceId: SourceId)
    fun publisherFingerprint(sourceId: SourceId): String? = null
    fun recordPublisher(plugin: PluginArchiveReader.Package) {}
    /** Returns true when a quarantined copy actually existed and was removed. */
    fun dismissDamaged(storageKey: String): Boolean { throw PluginException("NOT_FOUND") }
    /** Returns true when an unfinished-update recovery record actually existed and was removed. */
    fun dismissTransaction(storageKey: String): Boolean { throw PluginException("NOT_FOUND") }
    fun trustRecordCorrupt(sourceId: SourceId): Boolean = false
    /** Deletes the local TOFU record; returns true when a record existed. */
    fun resetPublisherTrust(sourceId: SourceId): Boolean = false
    /** Consecutive enable/restore failures, for the auto-disable circuit breaker. */
    fun failureCount(sourceId: SourceId): Int = 0
    fun setFailureCount(sourceId: SourceId, count: Int) {}
    fun clearFailureCounts() {}
}

/** Stores validated archives privately. Installation does not execute or enable code. */
class PluginPackageStore(context: Context, private val checkpoint: (String) -> Unit = {}) : PluginRepository {
    private val directory = File(context.applicationContext.filesDir, "melox-plugin-packages-v1")

    /** New installations remain disabled until PluginManager successfully prepares a provider. */
    override fun install(archive: ByteArray): PluginManifest = synchronized(lock) {
        val parsed = PluginArchiveReader.read(archive)
        if (!directory.isDirectory && !directory.mkdirs()) throw PluginException("STORAGE_FAILED")
        recoverTransaction(parsed.manifest.sourceId)
        val file = fileFor(parsed.manifest.sourceId)
        if (file.exists() || File(file.path + ".bak").exists()) throw PluginException("ALREADY_INSTALLED")
        commitArchive(parsed, archive, null)
        parsed.manifest
    }

    /** Validate and prepare the candidate before committing it; AtomicFile retains the old bytes on failure. */
    override fun update(sourceId: SourceId, archive: ByteArray, prepare: (PluginArchiveReader.Package) -> Unit): PluginManifest = synchronized(lock) {
        val old = read(sourceId) ?: throw PluginException("NOT_INSTALLED")
        val candidate = PluginArchiveReader.read(archive)
        if (candidate.manifest.sourceId != sourceId) throw PluginException("IDENTITY_CHANGED")
        if (PluginVersion.compare(candidate.manifest.version, old.manifest.version) <= 0) {
            throw PluginException("VERSION_NOT_NEWER")
        }
        prepare(candidate)
        val previous = AtomicFile(fileFor(sourceId)).openRead()
            .use { it.readBytesBounded(MAX_ARCHIVE_BYTES, "STORED_PACKAGE_TOO_LARGE") }
        commitArchive(candidate, archive, previous)
        candidate.manifest
    }

    data class Installed(val sourceId: SourceId?, val manifest: PluginManifest?, val error: String?, val storageKey: String? = null)

    /** Corrupt packages are reported individually and never prevent restoring other plugins. */
    override fun installed(): List<Installed> = synchronized(lock) {
        // A first-install crash can leave a decision without an archive. Recover these too,
        // rather than waiting for a subsequent import to discover the unfinished decision.
        val interrupted = directory.listFiles().orEmpty().map { it.name.removeSuffix(".bak") }
            .filter { it.matches(Regex("[a-f0-9]{64}\\.plugin\\.transaction")) }.distinct().mapNotNull { name ->
                try {
                    val raw = AtomicFile(File(directory, name)).openRead()
                        .use { it.readBytesBounded(16 * 1024, "TRANSACTION_RECOVERY_FAILED") }
                        .toString(Charsets.UTF_8)
                    PluginJson.check(raw, 16 * 1024)
                    val source = requireNotNull(SourceId.parse(org.json.JSONObject(raw).getString("source")))
                    require(source.builtIn == null && transaction(source).baseFile.name == name)
                    recoverTransaction(source)
                    null
                } catch (error: Exception) { Installed(null, null, "TRANSACTION_RECOVERY_FAILED", name) }
            }
        val names = directory.listFiles().orEmpty().map { it.name.removeSuffix(".bak") }
            .filter { it.matches(Regex("[a-f0-9]{64}\\.plugin")) }.distinct().sorted()
        val result = names.map { name ->
            try {
                val bytes = AtomicFile(File(directory, name)).openRead().use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (out.size() + count > MAX_ARCHIVE_BYTES) {
                            throw PluginException("STORED_PACKAGE_TOO_LARGE")
                        }
                        out.write(buffer, 0, count)
                    }
                    out.toByteArray()
                }
                val manifest = PluginArchiveReader.read(bytes).manifest
                if (fileFor(manifest.sourceId).name != name) throw PluginException("IDENTITY_MISMATCH")
                recoverTransaction(manifest.sourceId)
                Installed(manifest.sourceId, manifest, null)
            } catch (error: Exception) {
                val quarantine = File(directory, "quarantine").apply { mkdirs() }
                val original = File(directory, name)
                // Keep exact bytes for diagnosis/recovery, never execute a damaged package.
                // A failed quarantine move must not stop other plugins from restoring;
                // the entry is still reported and the move is retried on the next scan.
                if (original.exists()) runCatching { original.renameTo(File(quarantine, name)) }
                Installed(null, null, PluginErrors.code(error), name)
            }
        }
        val quarantined = File(directory, "quarantine").listFiles().orEmpty()
            .filter { it.name.matches(Regex("[a-f0-9]{64}\\.plugin")) }
            .map { Installed(null, null, "QUARANTINED", it.name) }
        (result + quarantined + interrupted).distinctBy { it.storageKey ?: it.sourceId?.value }
    }

    override fun dismissDamaged(storageKey: String): Boolean = synchronized(lock) {
        if (!storageKey.matches(Regex("[a-f0-9]{64}\\.plugin"))) throw PluginException("DATA_INVALID")
        val file = File(File(directory, "quarantine"), storageKey)
        val backup = File(file.path + ".bak")
        val existed = file.exists() || backup.exists()
        if (file.exists() && !file.delete()) throw PluginException("QUARANTINE_DELETE_FAILED")
        if (backup.exists() && !backup.delete()) throw PluginException("QUARANTINE_DELETE_FAILED")
        existed
    }

    override fun dismissTransaction(storageKey: String): Boolean = synchronized(lock) {
        if (!storageKey.matches(Regex("[a-f0-9]{64}\\.plugin\\.transaction"))) {
            throw PluginException("DATA_INVALID")
        }
        val journal = AtomicFile(File(directory, storageKey))
        val existed = journal.baseFile.exists() || File(journal.baseFile.path + ".bak").exists()
        journal.delete()
        existed
    }

    private fun trustFile(sourceId: SourceId) =
        AtomicFile(File(directory, "trust/${fileFor(sourceId).name}.json"))

    /** Local TOFU public-key record, retained across uninstall; never a global publisher endorsement. */
    override fun publisherFingerprint(sourceId: SourceId): String? = synchronized(lock) {
        recoverTransaction(sourceId)
        val raw = try { trustFile(sourceId).openRead().use { it.readBytesBounded(8192, "TRUST_RECORD_CORRUPT") } }
            catch (_: FileNotFoundException) { return@synchronized null }
        try {
            PluginJson.check(raw.toString(Charsets.UTF_8), 8192)
            val value = org.json.JSONObject(raw.toString(Charsets.UTF_8))
            require(value.getString("source") == sourceId.value)
            value.getString("fingerprint")
        } catch (failure: PluginException) {
            throw failure
        } catch (failure: Exception) {
            throw PluginException("TRUST_RECORD_CORRUPT", failure)
        }
    }

    override fun trustRecordCorrupt(sourceId: SourceId): Boolean = synchronized(lock) {
        val raw = try { trustFile(sourceId).openRead().use { it.readBytesBounded(8192, "TRUST_RECORD_CORRUPT") } }
            catch (_: FileNotFoundException) { return@synchronized false }
            catch (_: Exception) { return@synchronized true }
        try {
            PluginJson.check(raw.toString(Charsets.UTF_8), 8192)
            val value = org.json.JSONObject(raw.toString(Charsets.UTF_8))
            !(value.getString("source") == sourceId.value && value.getString("fingerprint").isNotEmpty())
        } catch (_: Exception) {
            true
        }
    }

    override fun resetPublisherTrust(sourceId: SourceId): Boolean = synchronized(lock) {
        val file = trustFile(sourceId)
        val existed = file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()
        file.delete()
        existed
    }

    override fun recordPublisher(plugin: PluginArchiveReader.Package): Unit = synchronized(lock) {
        val parent = File(directory, "trust")
        if (!parent.isDirectory && !parent.mkdirs()) throw PluginException("STORAGE_FAILED")
        val file = AtomicFile(File(parent, "${fileFor(plugin.manifest.sourceId).name}.json"))
        val value = org.json.JSONObject().put("source", plugin.manifest.sourceId.value)
            .put("fingerprint", plugin.publisher?.fingerprint ?: PluginPackageTrust.UNSIGNED)
            .put("publicKey", plugin.publisher?.publicKey)
        val output = file.startWrite()
        try { output.write(value.toString().toByteArray(Charsets.UTF_8)); file.finishWrite(output) }
        catch (error: Throwable) { file.failWrite(output); throw error }
    }

    private fun java.io.InputStream.readBytesBounded(limit: Int, code: String = "DATA_INVALID"): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val count = read(buffer); if (count < 0) break
            if (output.size() + count > limit) throw PluginException(code)
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    override fun enabledSources(): Set<SourceId> = synchronized(lock) {
        val bytes = try {
            AtomicFile(File(directory, "enabled.json")).openRead()
                .use { it.readBytesBounded(64 * 1024, "ENABLED_STATE_CORRUPT") }
        } catch (_: FileNotFoundException) { return@synchronized emptySet() }
        try {
            PluginJson.check(bytes.toString(Charsets.UTF_8), 64 * 1024)
            val values = org.json.JSONArray(bytes.toString(Charsets.UTF_8))
            buildSet {
                for (index in 0 until values.length()) {
                    val source = SourceId.parse(values.getString(index))
                        ?: throw PluginException("ENABLED_STATE_CORRUPT")
                    if (!source.value.startsWith("plugin:")) throw PluginException("ENABLED_STATE_CORRUPT")
                    add(source)
                }
            }
        } catch (failure: PluginException) {
            throw failure
        } catch (failure: Exception) {
            throw PluginException("ENABLED_STATE_CORRUPT", failure)
        }
    }

    override fun setEnabledSources(sources: Set<SourceId>): Unit = synchronized(lock) {
        if (!sources.all { it.value.startsWith("plugin:") }) throw PluginException("DATA_INVALID")
        if (!directory.isDirectory && !directory.mkdirs()) throw PluginException("STORAGE_FAILED")
        val bytes = org.json.JSONArray(sources.map { it.value }.sorted()).toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > 64 * 1024) throw PluginException("STORAGE_FAILED")
        val atomic = AtomicFile(File(directory, "enabled.json"))
        val output = atomic.startWrite()
        try {
            output.write(bytes)
            atomic.finishWrite(output)
        } catch (error: Throwable) {
            atomic.failWrite(output)
            throw error
        }
    }

    private fun failureFile() = AtomicFile(File(directory, "failures.json"))

    private fun readFailureCounts(): org.json.JSONObject = try {
        val raw = failureFile().openRead().use { it.readBytesBounded(64 * 1024) }.toString(Charsets.UTF_8)
        PluginJson.check(raw, 64 * 1024)
        org.json.JSONObject(raw)
    } catch (_: Exception) {
        // A corrupt counter must never block enabling; it is rewritten on the next change.
        org.json.JSONObject()
    }

    override fun failureCount(sourceId: SourceId): Int = synchronized(lock) {
        readFailureCounts().optInt(sourceId.value, 0).coerceIn(0, 1000)
    }

    override fun setFailureCount(sourceId: SourceId, count: Int): Unit = synchronized(lock) {
        if (!directory.isDirectory && !directory.mkdirs()) throw PluginException("STORAGE_FAILED")
        val values = readFailureCounts()
        if (count <= 0) values.remove(sourceId.value) else values.put(sourceId.value, count.coerceAtMost(1000))
        val bytes = values.toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > 64 * 1024) throw PluginException("STORAGE_FAILED")
        atomicWrite(failureFile(), bytes)
    }

    override fun clearFailureCounts(): Unit = synchronized(lock) { failureFile().delete() }

    /** Revalidates stored content before exposing it, including after process restart. */
    override fun read(sourceId: SourceId): PluginArchiveReader.Package? = synchronized(lock) {
        if (!sourceId.value.startsWith("plugin:")) throw PluginException("DATA_INVALID")
        recoverTransaction(sourceId)
        val atomic = AtomicFile(fileFor(sourceId))
        val bytes = try {
            atomic.openRead().use { input ->
                // Keep even locally corrupted packages within the archive size limit.
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > MAX_ARCHIVE_BYTES) {
                        throw PluginException("STORED_PACKAGE_TOO_LARGE")
                    }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        } catch (_: FileNotFoundException) {
            return@synchronized null
        }
        PluginArchiveReader.read(bytes).also {
            if (it.manifest.sourceId != sourceId) throw PluginException("IDENTITY_MISMATCH")
        }
    }

    /** Removes only the installed package, not the user's songs or listening history. */
    override fun uninstall(sourceId: SourceId): Unit = synchronized(lock) {
        if (!sourceId.value.startsWith("plugin:")) throw PluginException("DATA_INVALID")
        recoverTransaction(sourceId)
        AtomicFile(fileFor(sourceId)).delete()
    }

    /** Write-ahead decision couples an approved archive to its TOFU record after process death.
     * The journal contains no executable code or key material; the validated archive is authoritative.
     */
    private fun transaction(source: SourceId) = AtomicFile(File(directory, "${fileFor(source).name}.transaction"))
    private fun recoverTransaction(source: SourceId) {
        val journal = transaction(source)
        val raw = try {
            journal.openRead().use { it.readBytesBounded(16 * 1024, "TRANSACTION_RECOVERY_FAILED") }
                .toString(Charsets.UTF_8)
        } catch (_: FileNotFoundException) { return }
        try {
            PluginJson.check(raw, 16 * 1024)
        } catch (failure: IllegalArgumentException) {
            throw PluginException("TRANSACTION_RECOVERY_FAILED", failure)
        }
        val decision = try {
            org.json.JSONObject(raw)
        } catch (failure: Exception) {
            throw PluginException("TRANSACTION_RECOVERY_FAILED", failure)
        }
        if (decision.optString("source") != source.value) throw PluginException("TRANSACTION_RECOVERY_FAILED")
        val bytes = try {
            AtomicFile(fileFor(source)).openRead()
                .use { it.readBytesBounded(MAX_ARCHIVE_BYTES, "STORED_PACKAGE_TOO_LARGE") }
        } catch (_: FileNotFoundException) { null }
        val hash = bytes?.let(PluginPackageTrust::sha256)
        if (hash == decision.optString("next")) {
            val installed = PluginArchiveReader.read(
                bytes ?: throw PluginException("TRANSACTION_RECOVERY_FAILED"),
            )
            if (installed.manifest.sourceId != source) throw PluginException("TRANSACTION_RECOVERY_FAILED")
            recordPublisher(installed)
        } else {
            if (hash != decision.optString("previous").takeIf(String::isNotEmpty)) {
                throw PluginException("TRANSACTION_RECOVERY_FAILED")
            }
            // Rollback may itself have been interrupted after restoring the old archive, but
            // before restoring its publisher. The journal retains that exact old TOFU record.
            if (decision.has("previousTrust")) {
                val trust = trustFile(source)
                if (decision.isNull("previousTrust")) trust.delete()
                else atomicWrite(trust, decision.getString("previousTrust").toByteArray(Charsets.UTF_8))
            }
        }
        journal.delete()
    }

    private fun commitArchive(candidate: PluginArchiveReader.Package, bytes: ByteArray, previous: ByteArray?) {
        val source = candidate.manifest.sourceId
        val journal = transaction(source)
        val oldTrust = trustFile(source)
        val trustBytes = try {
            oldTrust.openRead().use { it.readBytesBounded(8192, "TRUST_RECORD_CORRUPT") }
        } catch (_: FileNotFoundException) { null }
        val decision = org.json.JSONObject().put("source", source.value).put("next", candidate.archiveSha256)
            .put("previous", previous?.let(PluginPackageTrust::sha256).orEmpty())
            .put("previousTrust", trustBytes?.toString(Charsets.UTF_8) ?: org.json.JSONObject.NULL).toString().toByteArray(Charsets.UTF_8)
        if (decision.size > 16 * 1024) throw PluginException("STORAGE_FAILED")
        atomicWrite(journal, decision)
        checkpoint("decision-durable")
        val archive = AtomicFile(fileFor(source))
        try {
            atomicWrite(archive, bytes)
            checkpoint("archive-durable")
            recordPublisher(candidate)
            checkpoint("publisher-durable")
            journal.delete()
        } catch (error: Throwable) {
            // A recoverable write failure leaves the old package AND publisher intact. If rollback
            // itself fails, retain the journal so restart can finish the authorized new decision.
            try {
                if (previous == null) archive.delete() else atomicWrite(archive, previous)
                checkpoint("rollback-archive-durable")
                if (trustBytes == null) oldTrust.delete() else atomicWrite(oldTrust, trustBytes)
                checkpoint("rollback-publisher-durable")
                journal.delete()
            } catch (rollback: Throwable) { error.addSuppressed(rollback) }
            throw error
        }
    }

    private fun atomicWrite(file: AtomicFile, bytes: ByteArray) {
        val output = file.startWrite()
        try { output.write(bytes); file.finishWrite(output) }
        catch (error: Throwable) { file.failWrite(output); throw error }
    }

    private fun fileFor(sourceId: SourceId): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(sourceId.value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return File(directory, "$digest.plugin")
    }

    private companion object {
        const val MAX_ARCHIVE_BYTES = 4 * 1024 * 1024
        val lock = Any()
    }
}
