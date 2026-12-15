package com.lladlam.melox.core.plugin

import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.spec.X509EncodedKeySpec
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import org.json.JSONObject

/** Package envelope v1, independent of the music API protocol. No platform/global publisher CA implied. */
object PluginPackageTrust {
    const val UNSIGNED = "unsigned"
    data class Publisher(val fingerprint: String, val publicKey: String)
    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    internal fun verify(files: Map<String, ByteArray>): Publisher? {
        val integrity = files["integrity.json"]
        if (integrity == null && "publisher.json" in files) throw PluginException("INTEGRITY_MISSING")
        if (integrity == null) return null // Legacy community packages remain explicitly unverified.
        val raw = integrity.toString(Charsets.UTF_8)
        try {
            PluginJson.check(raw, 32 * 1024)
        } catch (failure: IllegalArgumentException) {
            throw PluginException("INTEGRITY_INVALID", failure)
        }
        val descriptor = try {
            JSONObject(raw)
        } catch (failure: Exception) {
            throw PluginException("INTEGRITY_INVALID", failure)
        }
        if (descriptor.opt("version") != 1 ||
            descriptor.keys().asSequence().toSet() != setOf("version", "files")
        ) throw PluginException("INTEGRITY_INVALID")
        val hashes = try {
            descriptor.getJSONObject("files")
        } catch (failure: Exception) {
            throw PluginException("INTEGRITY_INVALID", failure)
        }
        val payload = files.keys - setOf("integrity.json", "publisher.json")
        if (hashes.keys().asSequence().toSet() != payload) throw PluginException("INTEGRITY_MISMATCH")
        payload.forEach { name ->
            if (hashes.opt(name) !is String || hashes.getString(name) != sha256(files.getValue(name))) {
                throw PluginException("INTEGRITY_MISMATCH")
            }
        }
        val signatureBytes = files["publisher.json"] ?: return null
        val publisherRaw = signatureBytes.toString(Charsets.UTF_8)
        try {
            PluginJson.check(publisherRaw, 8192)
        } catch (failure: IllegalArgumentException) {
            throw PluginException("SIGNATURE_INVALID", failure)
        }
        val value = try {
            JSONObject(publisherRaw)
        } catch (failure: Exception) {
            throw PluginException("SIGNATURE_INVALID", failure)
        }
        if (value.keys().asSequence().toSet() != setOf("algorithm", "publicKey", "signature") ||
            value.opt("algorithm") != "RSA-SHA256"
        ) throw PluginException("SIGNATURE_INVALID")
        val encoded = value.optString("publicKey").decodeBase64()?.toByteArray()
            ?: throw PluginException("SIGNATURE_INVALID")
        val key = try {
            KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(encoded)) as? RSAPublicKey
        } catch (failure: Exception) {
            throw PluginException("SIGNATURE_INVALID", failure)
        } ?: throw PluginException("SIGNATURE_INVALID")
        if (key.modulus.bitLength() !in 2048..4096 || key.publicExponent.bitLength() > 32) {
            throw PluginException("PUBLISHER_KEY_UNSUPPORTED")
        }
        val signature = value.optString("signature").decodeBase64()?.toByteArray()
            ?: throw PluginException("SIGNATURE_INVALID")
        val verifier = Signature.getInstance("SHA256withRSA")
        verifier.initVerify(key)
        verifier.update("MeloX-package-v1\n".toByteArray(Charsets.US_ASCII))
        verifier.update(integrity)
        val verified = try {
            verifier.verify(signature)
        } catch (failure: Exception) {
            throw PluginException("SIGNATURE_INVALID", failure)
        }
        if (!verified) throw PluginException("SIGNATURE_INVALID")
        return Publisher(sha256(key.encoded), key.encoded.toByteString().base64())
    }

    fun requireUpdate(previous: PluginArchiveReader.Package, next: PluginArchiveReader.Package, approvedArchive: String?) {
        val before = previous.publisher?.fingerprint ?: UNSIGNED
        val after = next.publisher?.fingerprint ?: UNSIGNED
        if (before != after && approvedArchive != next.archiveSha256) {
            throw PluginException("PUBLISHER_CHANGE_APPROVAL_REQUIRED")
        }
    }
}
