// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.visual.srcls

import com.bilab.plugin.api.spi.PluginSrSceneClassifier
import dalvik.system.BaseDexClassLoader
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Optional ARM NEON JNI accelerator for [AutoSrSceneClassifier] packaged in the plugin-private
 * `libbil_visual_sr_cls.so` library.
 *
 * Loads strictly from the validated canonical plugin native directory (with a
 * `BaseDexClassLoader.findLibrary` fallback), guards against cross-directory rebinding inside the
 * same process, and falls back transparently to bit-exact pure-Kotlin loops when unavailable or
 * after repeated native rejections.
 */
internal object AutoSrClsNative {
    internal const val LIB_NAME = "bil_visual_sr_cls"
    internal const val SO_FILE_NAME = "libbil_visual_sr_cls.so"
    private const val EXPECTED_ABI_VERSION = 1
    private const val MAX_CONSECUTIVE_REJECTS = 8
    private const val NOT_TRIED = 0
    private const val AVAILABLE = 1
    private const val UNAVAILABLE = 2

    private val loadLock = Any()

    @Volatile
    private var state = NOT_TRIED

    @Volatile
    private var loadedDirCanonical: String? = null

    @Volatile
    private var disabledForTest = false

    @Volatile
    var lastFailureReason: String? = null
        private set

    private val consecutiveRejects = AtomicInteger(0)
    private val fallbackCount = AtomicLong(0L)

    val nativeFallbackCount: Long get() = fallbackCount.get()

    val isAvailable: Boolean
        get() = !disabledForTest && state == AVAILABLE

    fun currentBackendCode(): Int =
        if (isAvailable) PluginSrSceneClassifier.BACKEND_NEON else PluginSrSceneClassifier.BACKEND_KOTLIN

    internal fun setDisabledForTest(disabled: Boolean) {
        disabledForTest = disabled
    }

    internal fun resetForTest() {
        synchronized(loadLock) {
            disabledForTest = false
            state = NOT_TRIED
            loadedDirCanonical = null
            lastFailureReason = null
            consecutiveRejects.set(0)
            fallbackCount.set(0L)
        }
    }

    /**
     * Attempts to bind `libbil_visual_sr_cls.so` from [nativeDir].
     *
     * Throws [IllegalStateException] if a different canonical native directory was already loaded
     * in this process (caller must require process restart rather than mixing native versions).
     * Returns `false` (leaving pure-Kotlin fallback active) when the library is missing or cannot
     * be loaded on the current runtime (e.g. JVM unit tests or restricted SELinux policies).
     */
    @Suppress("UnsafeDynamicallyLoadedCode")
    fun ensureLoaded(nativeDir: File): Boolean {
        val canonicalDir = try {
            nativeDir.canonicalFile
        } catch (err: Throwable) {
            lastFailureReason = err.javaClass.simpleName
            return false
        }
        val pathKey = canonicalDir.path
        if (state == AVAILABLE) {
            val bound = loadedDirCanonical
            check(bound == null || bound == pathKey) {
                "SR classifier native already bound to a different directory"
            }
            return !disabledForTest
        }
        if (state == UNAVAILABLE) {
            return false
        }
        synchronized(loadLock) {
            if (state == AVAILABLE) {
                val bound = loadedDirCanonical
                check(bound == null || bound == pathKey) {
                    "SR classifier native already bound to a different directory"
                }
                return !disabledForTest
            }
            if (state == UNAVAILABLE) {
                return false
            }

            val soFile = try {
                File(canonicalDir, SO_FILE_NAME).canonicalFile
            } catch (err: Throwable) {
                lastFailureReason = err.javaClass.simpleName
                state = UNAVAILABLE
                return false
            }

            var loaded = false
            var primaryFailure: Throwable? = null
            if (canonicalDir.isDirectory && soFile.parentFile == canonicalDir && soFile.isFile) {
                try {
                    System.load(soFile.path)
                    loaded = true
                } catch (err: Throwable) {
                    primaryFailure = err
                }
            } else {
                primaryFailure = IllegalStateException("missing_so")
            }

            if (!loaded) {
                val resolvedPath = findLibraryViaClassLoader()
                if (!resolvedPath.isNullOrEmpty()) {
                    val resolvedFile = runCatching { File(resolvedPath).canonicalFile }.getOrNull()
                    if (resolvedFile != null && resolvedFile.isFile && resolvedFile.name == SO_FILE_NAME) {
                        try {
                            System.load(resolvedFile.path)
                            loaded = true
                        } catch (err: Throwable) {
                            primaryFailure = err
                        }
                    }
                }
            }

            if (!loaded) {
                lastFailureReason = primaryFailure?.javaClass?.simpleName ?: "load_failed"
                state = UNAVAILABLE
                return false
            }

            val abi = try {
                nativeAbiVersion()
            } catch (err: Throwable) {
                lastFailureReason = err.javaClass.simpleName
                state = UNAVAILABLE
                return false
            }

            if (abi == EXPECTED_ABI_VERSION) {
                loadedDirCanonical = pathKey
                lastFailureReason = null
                state = AVAILABLE
                return !disabledForTest
            }
            lastFailureReason = "abi_mismatch:$abi"
            state = UNAVAILABLE
            return false
        }
    }

    private fun findLibraryViaClassLoader(): String? = try {
        (AutoSrClsNative::class.java.classLoader as? BaseDexClassLoader)?.findLibrary(LIB_NAME)
    } catch (_: Throwable) {
        null
    }

    internal fun executeWithBackoff(block: () -> Boolean): Boolean {
        if (!isAvailable) {
            fallbackCount.incrementAndGet()
            return false
        }
        return try {
            val ok = block()
            if (ok) {
                consecutiveRejects.set(0)
            } else {
                recordReject("native_rejected")
            }
            ok
        } catch (err: LinkageError) {
            lastFailureReason = err.javaClass.simpleName
            fallbackCount.incrementAndGet()
            state = UNAVAILABLE
            false
        } catch (err: Throwable) {
            recordReject(err.javaClass.simpleName)
            false
        }
    }

    private fun recordReject(reason: String) {
        lastFailureReason = reason
        fallbackCount.incrementAndGet()
        if (consecutiveRejects.incrementAndGet() >= MAX_CONSECUTIVE_REJECTS) {
            lastFailureReason = "repeated_reject"
            state = UNAVAILABLE
        }
    }

    fun conv1x1(
        src: FloatArray,
        inC: Int,
        outC: Int,
        plane: Int,
        w: FloatArray,
        b: FloatArray,
        act: Int,
        dst: FloatArray
    ): Boolean = executeWithBackoff {
        nativeConv1x1(src, inC, outC, plane, w, b, act, dst)
    }

    fun dwConv(
        src: FloatArray,
        inH: Int,
        inW: Int,
        channels: Int,
        k: Int,
        stride: Int,
        w: FloatArray,
        b: FloatArray,
        act: Int,
        dst: FloatArray,
        outH: Int,
        outW: Int
    ): Boolean = executeWithBackoff {
        nativeDwConv(src, inH, inW, channels, k, stride, w, b, act, dst, outH, outW)
    }

    fun stdConv(
        src: FloatArray,
        inH: Int,
        inW: Int,
        inC: Int,
        outC: Int,
        k: Int,
        stride: Int,
        w: FloatArray,
        b: FloatArray,
        act: Int,
        dst: FloatArray,
        outH: Int,
        outW: Int
    ): Boolean = executeWithBackoff {
        nativeStdConv(src, inH, inW, inC, outC, k, stride, w, b, act, dst, outH, outW)
    }

    @JvmStatic
    private external fun nativeAbiVersion(): Int

    @JvmStatic
    private external fun nativeConv1x1(
        src: FloatArray,
        inC: Int,
        outC: Int,
        plane: Int,
        w: FloatArray,
        b: FloatArray,
        act: Int,
        dst: FloatArray
    ): Boolean

    @JvmStatic
    private external fun nativeDwConv(
        src: FloatArray,
        inH: Int,
        inW: Int,
        channels: Int,
        k: Int,
        stride: Int,
        w: FloatArray,
        b: FloatArray,
        act: Int,
        dst: FloatArray,
        outH: Int,
        outW: Int
    ): Boolean

    @JvmStatic
    private external fun nativeStdConv(
        src: FloatArray,
        inH: Int,
        inW: Int,
        inC: Int,
        outC: Int,
        k: Int,
        stride: Int,
        w: FloatArray,
        b: FloatArray,
        act: Int,
        dst: FloatArray,
        outH: Int,
        outW: Int
    ): Boolean
}
