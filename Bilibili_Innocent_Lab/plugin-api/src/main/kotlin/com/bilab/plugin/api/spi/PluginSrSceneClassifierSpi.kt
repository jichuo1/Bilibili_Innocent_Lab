// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.api.spi

import java.io.Closeable
import java.io.File

/**
 * Single-frame scene classification result returned by a signed super-resolution scene classifier
 * plugin.
 *
 * Kept as a plain Kotlin class with explicit constructor parameters and numeric status/error
 * codes so API level 2 plugins preserve stable binary descriptors across incremental revisions.
 */
class PluginSrScenePrediction(
    val statusCode: Int,
    val animeProb: Float,
    val liveProb: Float,
    val uiProb: Float,
    val isTransition: Boolean,
    val errorCode: Int
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PluginSrScenePrediction) return false
        return statusCode == other.statusCode &&
            java.lang.Float.compare(animeProb, other.animeProb) == 0 &&
            java.lang.Float.compare(liveProb, other.liveProb) == 0 &&
            java.lang.Float.compare(uiProb, other.uiProb) == 0 &&
            isTransition == other.isTransition &&
            errorCode == other.errorCode
    }

    override fun hashCode(): Int {
        var result = statusCode
        result = 31 * result + java.lang.Float.floatToIntBits(animeProb)
        result = 31 * result + java.lang.Float.floatToIntBits(liveProb)
        result = 31 * result + java.lang.Float.floatToIntBits(uiProb)
        result = 31 * result + (if (isTransition) 1231 else 1237)
        result = 31 * result + errorCode
        return result
    }

    override fun toString(): String =
        "PluginSrScenePrediction(statusCode=$statusCode, animeProb=$animeProb, " +
            "liveProb=$liveProb, uiProb=$uiProb, isTransition=$isTransition, errorCode=$errorCode)"

    companion object {
        const val STATUS_OK: Int = 0
        const val STATUS_TRANSITION: Int = 1
        const val STATUS_INVALID_INPUT: Int = 2
        const val STATUS_CLOSED: Int = 3
        const val STATUS_INFERENCE_ERROR: Int = 4

        const val ERROR_NONE: Int = 0
        const val ERROR_INVALID_DIMENSIONS: Int = 1
        const val ERROR_BUFFER_TOO_SMALL: Int = 2
        const val ERROR_SESSION_CLOSED: Int = 3
        const val ERROR_NATIVE_FAILURE: Int = 4
        const val ERROR_RUNTIME_FAILURE: Int = 5
    }
}

/**
 * Pure-JVM per-session super-resolution scene classifier contract implemented by signed plugins
 * providing capability `host.media.visual_sr_cls`.
 *
 * Implementations must keep mutable scratch buffers instance-private, serialize or isolate
 * inference per session, and make [close] idempotent.
 */
interface PluginSrSceneClassifier : Closeable {
    val inputSize: Int
    val enterAnimeThreshold: Float
    val exitAnimeThreshold: Float
    val isAvailable: Boolean
    val isNativeLoaded: Boolean
    val backendCode: Int

    fun classifyRgba(
        rgba: ByteArray,
        width: Int,
        height: Int,
        flipVertical: Boolean
    ): PluginSrScenePrediction

    override fun close()

    companion object {
        const val BACKEND_UNKNOWN: Int = 0
        const val BACKEND_KOTLIN: Int = 1
        const val BACKEND_NEON: Int = 2
    }
}

/**
 * Result of opening a scene classifier session through [PluginSrSceneClassifierFactory.open].
 *
 * Kept as a plain Kotlin class with explicit constructor parameters so binary descriptors
 * remain stable without synthetic default-constructor markers.
 */
class PluginSrSceneClassifierOpenResult(
    val statusCode: Int,
    val classifier: PluginSrSceneClassifier?,
    val backendCode: Int,
    val errorCode: Int
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PluginSrSceneClassifierOpenResult) return false
        return statusCode == other.statusCode &&
            classifier == other.classifier &&
            backendCode == other.backendCode &&
            errorCode == other.errorCode
    }

    override fun hashCode(): Int {
        var result = statusCode
        result = 31 * result + (classifier?.hashCode() ?: 0)
        result = 31 * result + backendCode
        result = 31 * result + errorCode
        return result
    }

    override fun toString(): String =
        "PluginSrSceneClassifierOpenResult(statusCode=$statusCode, " +
            "classifier=${classifier != null}, backendCode=$backendCode, errorCode=$errorCode)"

    companion object {
        const val STATUS_OK: Int = 0
        const val STATUS_NATIVE_UNAVAILABLE: Int = 1
        const val STATUS_WEIGHTS_INVALID: Int = 2
        const val STATUS_WEIGHTS_HASH_MISMATCH: Int = 3
        const val STATUS_UNSUPPORTED_FORMAT: Int = 4
        const val STATUS_FAILED: Int = 5

        const val ERROR_NONE: Int = 0
        const val ERROR_MISSING_NATIVE_DIR: Int = 1
        const val ERROR_MISSING_WEIGHTS_FILE: Int = 2
        const val ERROR_WEIGHTS_SIZE_MISMATCH: Int = 3
        const val ERROR_WEIGHTS_SHA256_MISMATCH: Int = 4
        const val ERROR_MODEL_PARSE_FAILED: Int = 5
        const val ERROR_RUNTIME_FAILURE: Int = 6
    }
}

/**
 * Capability provider for `host.media.visual_sr_cls` instantiated lazily from the plugin's
 * capability DEX.
 */
interface PluginSrSceneClassifierFactory {
    val factoryApiVersion: Int

    fun open(
        nativeDir: File,
        weightsFile: File,
        expectedSize: Long,
        expectedSha256: String
    ): PluginSrSceneClassifierOpenResult
}
