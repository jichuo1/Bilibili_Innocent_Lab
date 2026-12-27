// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.visual.srcls

import com.bilab.plugin.api.spi.PluginSrSceneClassifier
import com.bilab.plugin.api.spi.PluginSrSceneClassifierFactory
import com.bilab.plugin.api.spi.PluginSrSceneClassifierOpenResult
import com.bilab.plugin.api.spi.PluginSrScenePrediction
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Capability-DEX SPI factory instantiated lazily inside the isolated `host.media.visual_sr_cls`
 * plugin ClassLoader when Auto SR mode activates.
 */
class VisualSrClsPluginFactory : PluginSrSceneClassifierFactory {

    override val factoryApiVersion: Int = FACTORY_API_VERSION

    override fun open(
        nativeDir: File,
        weightsFile: File,
        expectedSize: Long,
        expectedSha256: String
    ): PluginSrSceneClassifierOpenResult {
        val canonicalNativeDir = try {
            nativeDir.canonicalFile
        } catch (_: Throwable) {
            return PluginSrSceneClassifierOpenResult(
                statusCode = PluginSrSceneClassifierOpenResult.STATUS_NATIVE_UNAVAILABLE,
                classifier = null,
                backendCode = PluginSrSceneClassifier.BACKEND_UNKNOWN,
                errorCode = PluginSrSceneClassifierOpenResult.ERROR_MISSING_NATIVE_DIR
            )
        }
        if (!canonicalNativeDir.isDirectory) {
            return PluginSrSceneClassifierOpenResult(
                statusCode = PluginSrSceneClassifierOpenResult.STATUS_NATIVE_UNAVAILABLE,
                classifier = null,
                backendCode = PluginSrSceneClassifier.BACKEND_UNKNOWN,
                errorCode = PluginSrSceneClassifierOpenResult.ERROR_MISSING_NATIVE_DIR
            )
        }

        val canonicalWeights = try {
            weightsFile.canonicalFile
        } catch (_: Throwable) {
            return PluginSrSceneClassifierOpenResult(
                statusCode = PluginSrSceneClassifierOpenResult.STATUS_WEIGHTS_INVALID,
                classifier = null,
                backendCode = PluginSrSceneClassifier.BACKEND_UNKNOWN,
                errorCode = PluginSrSceneClassifierOpenResult.ERROR_MISSING_WEIGHTS_FILE
            )
        }
        if (!canonicalWeights.isFile) {
            return PluginSrSceneClassifierOpenResult(
                statusCode = PluginSrSceneClassifierOpenResult.STATUS_WEIGHTS_INVALID,
                classifier = null,
                backendCode = PluginSrSceneClassifier.BACKEND_UNKNOWN,
                errorCode = PluginSrSceneClassifierOpenResult.ERROR_MISSING_WEIGHTS_FILE
            )
        }
        if (expectedSize !in 1L..AutoSrSceneClassifier.MAX_WEIGHT_FILE_BYTES.toLong() ||
            canonicalWeights.length() != expectedSize
        ) {
            return PluginSrSceneClassifierOpenResult(
                statusCode = PluginSrSceneClassifierOpenResult.STATUS_WEIGHTS_INVALID,
                classifier = null,
                backendCode = PluginSrSceneClassifier.BACKEND_UNKNOWN,
                errorCode = PluginSrSceneClassifierOpenResult.ERROR_WEIGHTS_SIZE_MISMATCH
            )
        }
        if (!SHA256_HEX_REGEX.matches(expectedSha256)) {
            return PluginSrSceneClassifierOpenResult(
                statusCode = PluginSrSceneClassifierOpenResult.STATUS_WEIGHTS_HASH_MISMATCH,
                classifier = null,
                backendCode = PluginSrSceneClassifier.BACKEND_UNKNOWN,
                errorCode = PluginSrSceneClassifierOpenResult.ERROR_WEIGHTS_SHA256_MISMATCH
            )
        }

        try {
            AutoSrClsNative.ensureLoaded(canonicalNativeDir)
        } catch (_: IllegalStateException) {
            // Native library was already loaded from a different directory in this process.
            return PluginSrSceneClassifierOpenResult(
                statusCode = PluginSrSceneClassifierOpenResult.STATUS_FAILED,
                classifier = null,
                backendCode = PluginSrSceneClassifier.BACKEND_UNKNOWN,
                errorCode = PluginSrSceneClassifierOpenResult.ERROR_RUNTIME_FAILURE
            )
        } catch (_: Throwable) {
            // Unexpected non-conflict native bind error falls back cleanly to pure-Kotlin loops.
        }
        val backend = AutoSrClsNative.currentBackendCode()

        val instance = try {
            AutoSrSceneClassifier.loadFromFile(
                weightsFile = canonicalWeights,
                expectedSize = expectedSize,
                expectedSha256Hex = expectedSha256
            )
        } catch (_: AutoSrSceneClassifier.WeightsSizeMismatchException) {
            return PluginSrSceneClassifierOpenResult(
                statusCode = PluginSrSceneClassifierOpenResult.STATUS_WEIGHTS_INVALID,
                classifier = null,
                backendCode = backend,
                errorCode = PluginSrSceneClassifierOpenResult.ERROR_WEIGHTS_SIZE_MISMATCH
            )
        } catch (_: AutoSrSceneClassifier.WeightsHashMismatchException) {
            return PluginSrSceneClassifierOpenResult(
                statusCode = PluginSrSceneClassifierOpenResult.STATUS_WEIGHTS_HASH_MISMATCH,
                classifier = null,
                backendCode = backend,
                errorCode = PluginSrSceneClassifierOpenResult.ERROR_WEIGHTS_SHA256_MISMATCH
            )
        } catch (_: AutoSrSceneClassifier.WeightsUnsupportedFormatException) {
            return PluginSrSceneClassifierOpenResult(
                statusCode = PluginSrSceneClassifierOpenResult.STATUS_UNSUPPORTED_FORMAT,
                classifier = null,
                backendCode = backend,
                errorCode = PluginSrSceneClassifierOpenResult.ERROR_MODEL_PARSE_FAILED
            )
        } catch (_: IllegalArgumentException) {
            return PluginSrSceneClassifierOpenResult(
                statusCode = PluginSrSceneClassifierOpenResult.STATUS_WEIGHTS_INVALID,
                classifier = null,
                backendCode = backend,
                errorCode = PluginSrSceneClassifierOpenResult.ERROR_MODEL_PARSE_FAILED
            )
        } catch (_: Throwable) {
            return PluginSrSceneClassifierOpenResult(
                statusCode = PluginSrSceneClassifierOpenResult.STATUS_FAILED,
                classifier = null,
                backendCode = backend,
                errorCode = PluginSrSceneClassifierOpenResult.ERROR_RUNTIME_FAILURE
            )
        }

        return PluginSrSceneClassifierOpenResult(
            statusCode = PluginSrSceneClassifierOpenResult.STATUS_OK,
            classifier = ClassifierSession(instance),
            backendCode = backend,
            errorCode = PluginSrSceneClassifierOpenResult.ERROR_NONE
        )
    }

    private class ClassifierSession(
        classifier: AutoSrSceneClassifier
    ) : PluginSrSceneClassifier {
        private val inferLock = Any()
        private val closed = AtomicBoolean(false)
        private var delegate: AutoSrSceneClassifier? = classifier

        override val inputSize: Int = classifier.inputSize
        override val enterAnimeThreshold: Float = classifier.enterAnimeThreshold
        override val exitAnimeThreshold: Float = classifier.exitAnimeThreshold

        override val isAvailable: Boolean
            get() = !closed.get()

        override val isNativeLoaded: Boolean
            get() = !closed.get() && AutoSrClsNative.isAvailable

        override val backendCode: Int
            get() = if (closed.get()) {
                PluginSrSceneClassifier.BACKEND_UNKNOWN
            } else {
                AutoSrClsNative.currentBackendCode()
            }

        override fun classifyRgba(
            rgba: ByteArray,
            width: Int,
            height: Int,
            flipVertical: Boolean
        ): PluginSrScenePrediction {
            if (closed.get()) {
                return PluginSrScenePrediction(
                    statusCode = PluginSrScenePrediction.STATUS_CLOSED,
                    animeProb = 0f,
                    liveProb = 0f,
                    uiProb = 0f,
                    isTransition = false,
                    errorCode = PluginSrScenePrediction.ERROR_SESSION_CLOSED
                )
            }
            if (width !in 1..MAX_FRAME_DIM || height !in 1..MAX_FRAME_DIM) {
                return PluginSrScenePrediction(
                    statusCode = PluginSrScenePrediction.STATUS_INVALID_INPUT,
                    animeProb = 0f,
                    liveProb = 0f,
                    uiProb = 0f,
                    isTransition = false,
                    errorCode = PluginSrScenePrediction.ERROR_INVALID_DIMENSIONS
                )
            }
            val neededBytes = width.toLong() * height.toLong() * 4L
            if (rgba.size.toLong() < neededBytes) {
                return PluginSrScenePrediction(
                    statusCode = PluginSrScenePrediction.STATUS_INVALID_INPUT,
                    animeProb = 0f,
                    liveProb = 0f,
                    uiProb = 0f,
                    isTransition = false,
                    errorCode = PluginSrScenePrediction.ERROR_BUFFER_TOO_SMALL
                )
            }

            return synchronized(inferLock) {
                val active = if (closed.get()) null else delegate
                if (active == null) {
                    return@synchronized PluginSrScenePrediction(
                        statusCode = PluginSrScenePrediction.STATUS_CLOSED,
                        animeProb = 0f,
                        liveProb = 0f,
                        uiProb = 0f,
                        isTransition = false,
                        errorCode = PluginSrScenePrediction.ERROR_SESSION_CLOSED
                    )
                }
                try {
                    val pred = active.classifyRgba(rgba, width, height, flipVertical)
                    if (pred.isTransition) {
                        PluginSrScenePrediction(
                            statusCode = PluginSrScenePrediction.STATUS_TRANSITION,
                            animeProb = pred.probAnime,
                            liveProb = pred.probLive,
                            uiProb = pred.probUi,
                            isTransition = true,
                            errorCode = PluginSrScenePrediction.ERROR_NONE
                        )
                    } else if (!pred.probAnime.isFinite() || !pred.probLive.isFinite() || !pred.probUi.isFinite()) {
                        PluginSrScenePrediction(
                            statusCode = PluginSrScenePrediction.STATUS_INFERENCE_ERROR,
                            animeProb = 0f,
                            liveProb = 0f,
                            uiProb = 0f,
                            isTransition = false,
                            errorCode = PluginSrScenePrediction.ERROR_RUNTIME_FAILURE
                        )
                    } else {
                        PluginSrScenePrediction(
                            statusCode = PluginSrScenePrediction.STATUS_OK,
                            animeProb = pred.probAnime,
                            liveProb = pred.probLive,
                            uiProb = pred.probUi,
                            isTransition = false,
                            errorCode = PluginSrScenePrediction.ERROR_NONE
                        )
                    }
                } catch (_: LinkageError) {
                    PluginSrScenePrediction(
                        statusCode = PluginSrScenePrediction.STATUS_INFERENCE_ERROR,
                        animeProb = 0f,
                        liveProb = 0f,
                        uiProb = 0f,
                        isTransition = false,
                        errorCode = PluginSrScenePrediction.ERROR_NATIVE_FAILURE
                    )
                } catch (_: Throwable) {
                    PluginSrScenePrediction(
                        statusCode = PluginSrScenePrediction.STATUS_INFERENCE_ERROR,
                        animeProb = 0f,
                        liveProb = 0f,
                        uiProb = 0f,
                        isTransition = false,
                        errorCode = PluginSrScenePrediction.ERROR_RUNTIME_FAILURE
                    )
                }
            }
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            synchronized(inferLock) {
                delegate = null
            }
        }
    }

    companion object {
        const val FACTORY_API_VERSION = 1
        private const val MAX_FRAME_DIM = 4096
        private val SHA256_HEX_REGEX = Regex("^[0-9a-fA-F]{64}$")
    }
}
