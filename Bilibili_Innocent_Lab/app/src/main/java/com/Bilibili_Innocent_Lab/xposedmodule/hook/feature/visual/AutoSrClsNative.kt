// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ModuleNativeLoader

/**
 * Optional ARM NEON JNI accelerator for [AutoSrSceneClassifier] bundled inside existing
 * `libinnocent_danmaku_wire.so`. Automatically falls back to pure-Kotlin loops when unavailable
 * (e.g. JVM unit tests or incompatible host ABI).
 */
internal object AutoSrClsNative {
    private const val EXPECTED_ABI_VERSION = 1
    private const val NOT_TRIED = 0
    private const val AVAILABLE = 1
    private const val UNAVAILABLE = 2

    @Volatile
    private var state = NOT_TRIED

    @Volatile
    private var disabledForTest = false

    val isAvailable: Boolean
        get() = !disabledForTest && ensureLoaded()

    internal fun setDisabledForTest(disabled: Boolean) {
        disabledForTest = disabled
    }

    private fun ensureLoaded(): Boolean {
        if (state == NOT_TRIED) {
            synchronized(this) {
                if (state == NOT_TRIED) {
                    state = try {
                        ModuleNativeLoader.load("innocent_danmaku_wire")
                        if (nativeAbiVersion() == EXPECTED_ABI_VERSION) AVAILABLE else UNAVAILABLE
                    } catch (_: Throwable) {
                        UNAVAILABLE
                    }
                }
            }
        }
        return state == AVAILABLE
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
    ): Boolean {
        if (!isAvailable) return false
        return try {
            nativeConv1x1(src, inC, outC, plane, w, b, act, dst)
        } catch (_: LinkageError) {
            state = UNAVAILABLE
            false
        } catch (_: Throwable) {
            false
        }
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
    ): Boolean {
        if (!isAvailable) return false
        return try {
            nativeDwConv(src, inH, inW, channels, k, stride, w, b, act, dst, outH, outW)
        } catch (_: LinkageError) {
            state = UNAVAILABLE
            false
        } catch (_: Throwable) {
            false
        }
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
    ): Boolean {
        if (!isAvailable) return false
        return try {
            nativeStdConv(src, inH, inW, inC, outC, k, stride, w, b, act, dst, outH, outW)
        } catch (_: LinkageError) {
            state = UNAVAILABLE
            false
        } catch (_: Throwable) {
            false
        }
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
