// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.container

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginTrustOrigin
import com.bilab.plugin.api.model.PluginManifest
import com.bilab.plugin.api.model.PluginQuarantineReason
import org.json.JSONObject
import java.security.PrivateKey
import java.util.Base64
import java.util.Locale

/**
 * Dual-signed publisher key rotation statement (`META-INF/BILP_ROTATION.json`).
 *
 * Both the outgoing (previous) key and the incoming (new) key must sign the exact canonical
 * rotation statement binding `pluginId`, key fingerprints, and monotonic [minSafeVersionCode].
 */
internal data class BilpKeyRotationProof(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val pluginId: String,
    val previousKeyId: String,
    val previousPublicKeySha256: String,
    val newKeyId: String,
    val newAlgorithm: String,
    val newPublicKeyBase64: String,
    val newPublicKeySha256: String,
    val minSafeVersionCode: Int,
    val issuedAtEpochSec: Long,
    val previousKeySignatureBase64: String,
    val newKeySignatureBase64: String,
    val previousAlgorithm: String? = null,
    val previousPublicKeyBase64: String? = null
) {
    fun toNewTrustedSigner(): TrustedSigner = TrustedSigner(
        keyId = newKeyId,
        algorithm = newAlgorithm,
        publicKeyBase64 = newPublicKeyBase64,
        publicKeySha256 = newPublicKeySha256.lowercase(Locale.ROOT)
    )

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

internal data class VerifiedKeyRotation(
    val proof: BilpKeyRotationProof,
    val trustOrigin: PluginTrustOrigin
)

/**
 * Verifier and canonical codec for `META-INF/BILP_ROTATION.json` key-rotation chains.
 */
internal object BilpKeyRotationVerifier {
    const val ENTRY_KEY_ROTATION = "META-INF/BILP_ROTATION.json"

    private val SHA256_HEX_REGEX = Regex("[0-9a-f]{64}")

    fun canonicalPayloadBytes(
        schemaVersion: Int,
        pluginId: String,
        previousKeyId: String,
        previousPublicKeySha256: String,
        newKeyId: String,
        newAlgorithm: String,
        newPublicKeySha256: String,
        minSafeVersionCode: Int,
        issuedAtEpochSec: Long
    ): ByteArray = buildString {
        append("bilp.key_rotation.v").append(schemaVersion).append('\n')
        append("pluginId=").append(pluginId.trim()).append('\n')
        append("previousKeyId=").append(previousKeyId.trim()).append('\n')
        append("previousPublicKeySha256=").append(previousPublicKeySha256.trim().lowercase(Locale.ROOT)).append('\n')
        append("newKeyId=").append(newKeyId.trim()).append('\n')
        append("newAlgorithm=").append(newAlgorithm.trim()).append('\n')
        append("newPublicKeySha256=").append(newPublicKeySha256.trim().lowercase(Locale.ROOT)).append('\n')
        append("minSafeVersionCode=").append(minSafeVersionCode).append('\n')
        append("issuedAtEpochSec=").append(issuedAtEpochSec).append('\n')
    }.toByteArray(Charsets.UTF_8)

    fun canonicalPayloadBytes(proof: BilpKeyRotationProof): ByteArray = canonicalPayloadBytes(
        schemaVersion = proof.schemaVersion,
        pluginId = proof.pluginId,
        previousKeyId = proof.previousKeyId,
        previousPublicKeySha256 = proof.previousPublicKeySha256,
        newKeyId = proof.newKeyId,
        newAlgorithm = proof.newAlgorithm,
        newPublicKeySha256 = proof.newPublicKeySha256,
        minSafeVersionCode = proof.minSafeVersionCode,
        issuedAtEpochSec = proof.issuedAtEpochSec
    )

    fun createSignedProof(
        pluginId: String,
        previousSigner: TrustedSigner,
        previousPrivateKey: PrivateKey,
        newSigner: TrustedSigner,
        newPrivateKey: PrivateKey,
        minSafeVersionCode: Int,
        issuedAtEpochSec: Long,
        includePreviousPublicKey: Boolean = false
    ): BilpKeyRotationProof {
        require(PluginManifest.ID_REGEX.matches(pluginId)) { "Invalid pluginId '$pluginId'" }
        require(minSafeVersionCode >= 1) { "minSafeVersionCode must be >= 1" }
        val payload = canonicalPayloadBytes(
            schemaVersion = BilpKeyRotationProof.CURRENT_SCHEMA_VERSION,
            pluginId = pluginId,
            previousKeyId = previousSigner.keyId,
            previousPublicKeySha256 = previousSigner.publicKeySha256,
            newKeyId = newSigner.keyId,
            newAlgorithm = newSigner.algorithm,
            newPublicKeySha256 = newSigner.publicKeySha256,
            minSafeVersionCode = minSafeVersionCode,
            issuedAtEpochSec = issuedAtEpochSec
        )
        val prevSig = Base64.getEncoder().encodeToString(
            PluginSignatureVerifier.signRawBytes(previousSigner.algorithm, previousPrivateKey, payload)
        )
        val newSig = Base64.getEncoder().encodeToString(
            PluginSignatureVerifier.signRawBytes(newSigner.algorithm, newPrivateKey, payload)
        )
        return BilpKeyRotationProof(
            schemaVersion = BilpKeyRotationProof.CURRENT_SCHEMA_VERSION,
            pluginId = pluginId,
            previousKeyId = previousSigner.keyId,
            previousPublicKeySha256 = previousSigner.publicKeySha256.lowercase(Locale.ROOT),
            newKeyId = newSigner.keyId,
            newAlgorithm = newSigner.algorithm,
            newPublicKeyBase64 = newSigner.publicKeyBase64,
            newPublicKeySha256 = newSigner.publicKeySha256.lowercase(Locale.ROOT),
            minSafeVersionCode = minSafeVersionCode,
            issuedAtEpochSec = issuedAtEpochSec,
            previousKeySignatureBase64 = prevSig,
            newKeySignatureBase64 = newSig,
            previousAlgorithm = if (includePreviousPublicKey) previousSigner.algorithm else null,
            previousPublicKeyBase64 = if (includePreviousPublicKey) previousSigner.publicKeyBase64 else null
        )
    }

    fun encodeJson(proof: BilpKeyRotationProof): String {
        val obj = JSONObject()
            .put("schemaVersion", proof.schemaVersion)
            .put("pluginId", proof.pluginId)
            .put("previousKeyId", proof.previousKeyId)
            .put("previousPublicKeySha256", proof.previousPublicKeySha256.lowercase(Locale.ROOT))
            .put("newKeyId", proof.newKeyId)
            .put("newAlgorithm", proof.newAlgorithm)
            .put("newPublicKeyBase64", proof.newPublicKeyBase64)
            .put("newPublicKeySha256", proof.newPublicKeySha256.lowercase(Locale.ROOT))
            .put("minSafeVersionCode", proof.minSafeVersionCode)
            .put("issuedAtEpochSec", proof.issuedAtEpochSec)
            .put("previousKeySignature", proof.previousKeySignatureBase64)
            .put("newKeySignature", proof.newKeySignatureBase64)
        proof.previousAlgorithm?.let { obj.put("previousAlgorithm", it) }
        proof.previousPublicKeyBase64?.let { obj.put("previousPublicKeyBase64", it) }
        return obj.toString()
    }

    fun decodeJson(rawJson: String): BilpKeyRotationProof {
        val obj = JSONObject(rawJson)
        val schemaVersion = obj.optInt("schemaVersion", -1)
        require(schemaVersion == BilpKeyRotationProof.CURRENT_SCHEMA_VERSION) {
            "Unsupported rotation schemaVersion=$schemaVersion"
        }
        val pluginId = reqNonBlank(obj, "pluginId")
        val previousKeyId = reqNonBlank(obj, "previousKeyId")
        val previousPublicKeySha256 = reqHex64(obj, "previousPublicKeySha256")
        val newKeyId = reqNonBlank(obj, "newKeyId")
        val newAlgorithm = reqNonBlank(obj, "newAlgorithm")
        val newPublicKeyBase64 = reqNonBlank(obj, "newPublicKeyBase64")
        val newPublicKeySha256 = reqHex64(obj, "newPublicKeySha256")
        val minSafeVersionCode = obj.optInt("minSafeVersionCode", -1)
        require(minSafeVersionCode >= 1) { "Invalid minSafeVersionCode=$minSafeVersionCode" }
        val issuedAtEpochSec = obj.optLong("issuedAtEpochSec", -1L)
        require(issuedAtEpochSec > 0L) { "Invalid issuedAtEpochSec=$issuedAtEpochSec" }
        val previousSig = reqNonBlank(obj, "previousKeySignature")
        val newSig = reqNonBlank(obj, "newKeySignature")
        val prevAlg = obj.optString("previousAlgorithm", "").trim().ifEmpty { null }
        val prevPub = obj.optString("previousPublicKeyBase64", "").trim().ifEmpty { null }
        return BilpKeyRotationProof(
            schemaVersion = schemaVersion,
            pluginId = pluginId,
            previousKeyId = previousKeyId,
            previousPublicKeySha256 = previousPublicKeySha256,
            newKeyId = newKeyId,
            newAlgorithm = newAlgorithm,
            newPublicKeyBase64 = newPublicKeyBase64,
            newPublicKeySha256 = newPublicKeySha256,
            minSafeVersionCode = minSafeVersionCode,
            issuedAtEpochSec = issuedAtEpochSec,
            previousKeySignatureBase64 = previousSig,
            newKeySignatureBase64 = newSig,
            previousAlgorithm = prevAlg,
            previousPublicKeyBase64 = prevPub
        )
    }

    fun verifyRotation(
        rawJson: String,
        expectedPluginId: String,
        currentVersionCode: Int,
        signerRegistry: TrustedSignerRegistry,
        revokedSignerSha256: Set<String> = emptySet(),
        allowExternalSelfSigned: Boolean = false
    ): VerifiedKeyRotation {
        val proof = try {
            decodeJson(rawJson)
        } catch (err: Throwable) {
            throw BilpVerifyException(
                PluginQuarantineReason.SIGNATURE_MISMATCH,
                "Malformed $ENTRY_KEY_ROTATION for '$expectedPluginId': ${err.message}",
                err
            )
        }
        if (proof.pluginId != expectedPluginId) {
            throw BilpVerifyException(
                PluginQuarantineReason.SIGNATURE_MISMATCH,
                "Rotation proof pluginId '${proof.pluginId}' does not match '$expectedPluginId'"
            )
        }
        if (currentVersionCode < proof.minSafeVersionCode) {
            throw BilpVerifyException(
                PluginQuarantineReason.SIGNATURE_MISMATCH,
                "Package versionCode=$currentVersionCode below rotation minSafeVersionCode=${proof.minSafeVersionCode}"
            )
        }
        if (proof.previousPublicKeySha256 == proof.newPublicKeySha256) {
            throw BilpVerifyException(
                PluginQuarantineReason.SIGNATURE_MISMATCH,
                "Rotation proof previous and new keys are identical"
            )
        }
        val normalizedRevoked = revokedSignerSha256.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        if (proof.previousPublicKeySha256 in normalizedRevoked ||
            proof.newPublicKeySha256 in normalizedRevoked
        ) {
            throw BilpVerifyException(
                PluginQuarantineReason.PERMISSION_DENIED,
                "Revoked signer cannot participate in key rotation for '$expectedPluginId'"
            )
        }

        val officialPrev = signerRegistry.findSigner(proof.previousKeyId)?.takeIf {
            it.publicKeySha256.lowercase(Locale.ROOT) == proof.previousPublicKeySha256
        }
        val (prevSigner, trustOrigin) = if (officialPrev != null) {
            officialPrev to PluginTrustOrigin.OFFICIAL_SIGNED
        } else {
            val prevAlg = proof.previousAlgorithm
            val prevPub = proof.previousPublicKeyBase64
            if (!allowExternalSelfSigned || prevAlg == null || prevPub == null) {
                throw BilpVerifyException(
                    PluginQuarantineReason.SIGNATURE_MISMATCH,
                    "Previous signer '${proof.previousKeyId}' is not trusted for key rotation"
                )
            }
            val lowerId = expectedPluginId.lowercase(Locale.ROOT)
            if (lowerId.startsWith("com.bilab.") ||
                lowerId == "com.bilab" ||
                lowerId.startsWith("com.bilibili_innocent_lab.") ||
                lowerId == "com.bilibili_innocent_lab"
            ) {
                throw BilpVerifyException(
                    PluginQuarantineReason.SIGNATURE_MISMATCH,
                    "External publisher rotation cannot claim reserved official plugin id '$expectedPluginId'"
                )
            }
            val decodedPrev = runCatching { Base64.getDecoder().decode(prevPub) }.getOrNull()
                ?.takeIf { it.isNotEmpty() }
                ?: throw BilpVerifyException(
                    PluginQuarantineReason.SIGNATURE_MISMATCH,
                    "Invalid previous external publicKeyBase64"
                )
            if (PluginSignatureVerifier.computePublicKeySha256(decodedPrev) != proof.previousPublicKeySha256) {
                throw BilpVerifyException(
                    PluginQuarantineReason.SIGNATURE_MISMATCH,
                    "External rotation previousPublicKeySha256 mismatch"
                )
            }
            TrustedSigner(
                keyId = proof.previousKeyId,
                algorithm = prevAlg,
                publicKeyBase64 = prevPub,
                publicKeySha256 = proof.previousPublicKeySha256
            ) to PluginTrustOrigin.EXTERNAL_SIGNED
        }

        val payload = canonicalPayloadBytes(proof)
        val prevOk = PluginSignatureVerifier.verifyRawSignature(
            algorithm = prevSigner.algorithm,
            publicKeyBase64 = prevSigner.publicKeyBase64,
            expectedPublicKeySha256 = proof.previousPublicKeySha256,
            message = payload,
            signatureBase64 = proof.previousKeySignatureBase64
        )
        if (!prevOk) {
            throw BilpVerifyException(
                PluginQuarantineReason.SIGNATURE_MISMATCH,
                "Rotation proof failed previous-key countersignature check for '$expectedPluginId'"
            )
        }
        val newOk = PluginSignatureVerifier.verifyRawSignature(
            algorithm = proof.newAlgorithm,
            publicKeyBase64 = proof.newPublicKeyBase64,
            expectedPublicKeySha256 = proof.newPublicKeySha256,
            message = payload,
            signatureBase64 = proof.newKeySignatureBase64
        )
        if (!newOk) {
            throw BilpVerifyException(
                PluginQuarantineReason.SIGNATURE_MISMATCH,
                "Rotation proof failed new-key signature check for '$expectedPluginId'"
            )
        }
        return VerifiedKeyRotation(proof = proof, trustOrigin = trustOrigin)
    }

    private fun reqNonBlank(obj: JSONObject, key: String): String {
        val v = (obj.opt(key) as? String)?.trim().orEmpty()
        require(v.isNotEmpty()) { "Missing required string '$key'" }
        return v
    }

    private fun reqHex64(obj: JSONObject, key: String): String {
        val v = reqNonBlank(obj, key).lowercase(Locale.ROOT)
        require(SHA256_HEX_REGEX.matches(v)) { "Invalid sha256 field '$key'" }
        return v
    }
}
