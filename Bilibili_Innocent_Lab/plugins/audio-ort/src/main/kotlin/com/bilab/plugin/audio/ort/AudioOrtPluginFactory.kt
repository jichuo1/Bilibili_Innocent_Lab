// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilab.plugin.audio.ort

import com.bilab.plugin.api.spi.PluginAudioSpeechFactory
import com.bilab.plugin.api.spi.PluginSpeechModel
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Locale

/**
 * Reflection/SPI factory instantiated lazily when the host audio pipeline enables voice denoising.
 */
class AudioOrtPluginFactory : PluginAudioSpeechFactory {

    override fun open(
        nativeDir: File,
        modelFile: File,
        expectedSize: Long,
        expectedSha256: String,
        bufferAllocator: (Int) -> ByteBuffer
    ): PluginSpeechModel {
        require(expectedSize in 1L..MAX_MODEL_BYTES) { "Invalid expected model size: $expectedSize" }
        require(modelFile.isFile && modelFile.length() == expectedSize) {
            "Unexpected GTCRN model file size: ${modelFile.length()}"
        }
        val expectedNormalized = expectedSha256.lowercase(Locale.ROOT)
        val buffer = bufferAllocator(expectedSize.toInt())
        buffer.clear()
        val digest = MessageDigest.getInstance("SHA-256")
        val chunk = ByteArray(16 * 1024)
        var total = 0L
        modelFile.inputStream().buffered().use { input ->
            while (true) {
                val read = input.read(chunk)
                if (read < 0) break
                if (read == 0) continue
                total += read.toLong()
                require(total <= expectedSize) { "Model stream exceeded expectedSize" }
                digest.update(chunk, 0, read)
                buffer.put(chunk, 0, read)
            }
        }
        require(total == expectedSize) { "Incomplete model stream: $total != $expectedSize" }
        val actualSha = digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
        require(MessageDigest.isEqual(
            actualSha.toByteArray(Charsets.US_ASCII),
            expectedNormalized.toByteArray(Charsets.US_ASCII)
        )) {
            "GTCRN model digest mismatch"
        }
        buffer.flip()
        return openFromBuffer(nativeDir, buffer.asReadOnlyBuffer())
    }

    override fun openFromBuffer(
        nativeDir: File,
        modelBuffer: ByteBuffer
    ): PluginSpeechModel {
        ensureNativeLoaded(nativeDir)
        return GtcrnSpeechModel(modelBuffer)
    }

    companion object {
        const val SHARED_RUNTIME_PROTOCOL = "bilab.shared_runtime.onnxruntime.v1"

        private const val LIB_ORT = "libonnxruntime.so"
        private const val LIB_ORT_JNI = "libonnxruntime4j_jni.so"
        private const val MAX_MODEL_BYTES = 16L * 1024L * 1024L

        private val loadLock = Any()

        @Volatile
        private var loadedDirCanonical: String? = null

        @Suppress("UnsafeDynamicallyLoadedCode")
        private fun ensureNativeLoaded(nativeDir: File) {
            val canonicalDir = nativeDir.canonicalFile
            val pathKey = canonicalDir.path
            if (loadedDirCanonical == pathKey) return
            synchronized(loadLock) {
                if (loadedDirCanonical == pathKey) return
                val ort = File(canonicalDir, LIB_ORT)
                val ortJni = File(canonicalDir, LIB_ORT_JNI)
                check(ort.isFile && ortJni.isFile) {
                    "Missing ORT native libraries under $canonicalDir"
                }
                val factoryLoader = AudioOrtPluginFactory::class.java.classLoader
                val ortLoader = ai.onnxruntime.OrtEnvironment::class.java.classLoader
                if (factoryLoader != null &&
                    ortLoader != null &&
                    ortLoader !== factoryLoader &&
                    SHARED_RUNTIME_PROTOCOL.isNotEmpty()
                ) {
                    // Shared parent ClassLoader owns ai.onnxruntime.* and its native bindings.
                    loadedDirCanonical = pathKey
                    return
                }
                check(loadedDirCanonical == null) {
                    "ORT natives already bound to a different native directory"
                }
                System.load(ort.absolutePath)
                System.load(ortJni.absolutePath)
                loadedDirCanonical = pathKey
            }
        }
    }
}
