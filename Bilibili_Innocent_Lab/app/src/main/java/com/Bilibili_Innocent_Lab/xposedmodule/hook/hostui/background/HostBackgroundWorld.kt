// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.background

import kotlin.math.floor

/** 世界坐标不依赖视口高度或已加载条目数；Long 保留长列表累计距离。 */
internal object HostBackgroundWorld {
    /** 非周期的平滑走向；与星点密集带共用，避免正弦曲线反复出现相同蛇形。 */
    fun galaxyCenter(y: Double): Double =
        (fractal(3.4, y * .28) - .5) * 1.2 + (fractal(18.2, y * 1.3) - .5) * .45

    fun seed(band: Long, preset: HostBackgroundPreset): Long {
        var value = band + when (preset) {
            HostBackgroundPreset.NEBULA -> 7021L
            HostBackgroundPreset.METEOR -> 9043L
            else -> 5039L
        }
        value = (value xor (value ushr 30)) * -4658895280553007687L
        value = (value xor (value ushr 27)) * -7723592293110705685L
        return value xor (value ushr 31)
    }

    fun fractal(x: Double, y: Double): Double {
        var frequency = 1.0
        var amplitude = .5
        var result = 0.0
        repeat(6) {
            result += noise(x * frequency, y * frequency) * amplitude
            frequency *= 2.07
            amplitude *= .5
        }
        return result / .984375
    }

    private fun noise(x: Double, y: Double): Double {
        val ix = floor(x).toLong()
        val iy = floor(y).toLong()
        val dx = x - ix
        val dy = y - iy
        val sx = dx * dx * (3 - 2 * dx)
        val sy = dy * dy * (3 - 2 * dy)
        val top = hash(ix, iy) * (1 - sx) + hash(ix + 1, iy) * sx
        val bottom = hash(ix, iy + 1) * (1 - sx) + hash(ix + 1, iy + 1) * sx
        return top * (1 - sy) + bottom * sy
    }

    private fun hash(x: Long, y: Long): Double {
        val value = seed(x * 374761393L + y * 668265263L, HostBackgroundPreset.NEBULA)
        return (value ushr 11).toDouble() / 9007199254740991.0
    }
}
