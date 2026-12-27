// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ModuleNativeLoader
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Optional ARM NEON JNI accelerator for [AutoSrSceneClassifier] packaged in the standalone
 * `libinnocent_visual_sr_cls.so` library (decoupled from Rust `danmaku-wire`). Automatically falls
 * back to pure-Kotlin loops when unavailable (e.g. JVM unit tests or incompatible host ABI) and
 * backs off permanently after repeated native rejections.
 */
internal object AutoSrClsNative {
    internal const val LIB_NAME = "innocent_visual_sr_cls"
    private const val EXPECTED_ABI_VERSION = 1
    private const val MAX_CONSECUTIVE_REJECTS = 8
    private const val NOT_TRIED = 0
    private const val AVAILABLE = 1
    private const val UNAVAILABLE = 2

    @Volatile
    private var state = NOT_TRIED

    @Volatile
    private var disabledForTest = false

    @Volatile
    var lastFailureReason: String? = null
        private set

    private val consecutiveRejects = AtomicInteger(0)
    private val fallbackCount = AtomicLong(0L)

    val nativeFallbackCount: Long get() = fallbackCount.get()

    val isAvailable: Boolean
        get() = !disabledForTest && ensureLoaded()

    internal fun setDisabledForTest(disabled: Boolean) {
        disabledForTest = disabled
    }

    internal fun resetForTest() {
        disabledForTest = false
        state = NOT_TRIED
        lastFailureReason = null
        consecutiveRejects.set(0)
        fallbackCount.set(0L)
    }

    private fun ensureLoaded(): Boolean {
        if (state == NOT_TRIED) {
            synchronized(this) {
                if (state == NOT_TRIED) {
                    state = try {
                        ModuleNativeLoader.load(LIB_NAME)
                        val abi = nativeAbiVersion()
                        if (abi == EXPECTED_ABI_VERSION) {
                            lastFailureReason = null
                            AVAILABLE
                        } else {
                            lastFailureReason = "abi_mismatch:$abi"
                            UNAVAILABLE
                        }
                    } catch (err: Throwable) {
                        lastFailureReason = err.javaClass.simpleName
                        UNAVAILABLE
                    }
                }
            }
        }
        return state == AVAILABLE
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
