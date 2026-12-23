// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilab.plugin.comment.classifier

import com.bilab.plugin.api.spi.PluginCommentClassifier
import com.bilab.plugin.api.spi.PluginCommentClassifierFactory
import java.io.File

/**
 * Reflection/SPI factory instantiated lazily in capability classloader when comment AI filtering runs.
 */
class CommentClassifierPluginFactory : PluginCommentClassifierFactory {

    override fun open(
        nativeDir: File,
        modelDirs: Map<String, File>,
        intraOpThreads: Int
    ): PluginCommentClassifier {
        ensureNativeLoaded(nativeDir)
        return UnifiedCommentOrtClassifier(modelDirs = modelDirs, intraOpThreads = intraOpThreads)
    }

    companion object {
        const val SHARED_RUNTIME_PROTOCOL = "bilab.shared_runtime.onnxruntime.v1"

        private const val LIB_ORT = "libonnxruntime.so"
        private const val LIB_ORT_JNI = "libonnxruntime4j_jni.so"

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
                val factoryLoader = CommentClassifierPluginFactory::class.java.classLoader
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
