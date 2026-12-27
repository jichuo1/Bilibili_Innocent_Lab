// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later AND LGPL-3.0-or-later
//
// Portions derived from CuNNy-fast-DS, GNU Lesser General Public License v3.0 or later
// (LGPL-3.0-or-later), Copyright (c) 2024 funnyplanter (https://github.com/funnyplanter/CuNNy),
// transpiled to GLES 3.00 es (`mediump` FP16, upright GL FBO orientation) and packed into
// `bil_sr/anime_shaders.bin.gz`.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

/**
 * Lazy accessors for CuNNy-fast-DS (3-MRT 4-pass conv + 4-tap 2x subpixel bilinear D2S)
 * GLES 3.00 es shaders stored compressed in `bil_sr/anime_shaders.bin.gz`.
 */
internal object VisualSrCunnyShaders {
    private val PASS_KEYS = arrayOf(
        "cunny.PASS_0_IN",
        "cunny.PASS_1_CONV1",
        "cunny.PASS_2_CONV2",
        "cunny.PASS_3_OUT",
        "cunny.PASS_4_DEPTH_TO_SPACE"
    )

    val PASS_0_IN: String get() = VisualSrAnimeShaderBundle.require(PASS_KEYS[0])
    val PASS_1_CONV1: String get() = VisualSrAnimeShaderBundle.require(PASS_KEYS[1])
    val PASS_2_CONV2: String get() = VisualSrAnimeShaderBundle.require(PASS_KEYS[2])
    val PASS_3_OUT: String get() = VisualSrAnimeShaderBundle.require(PASS_KEYS[3])
    val PASS_4_DEPTH_TO_SPACE: String get() = VisualSrAnimeShaderBundle.require(PASS_KEYS[4])

    fun loadPassesOrNull(): Array<String>? = VisualSrAnimeShaderBundle.loadGroupOrNull(PASS_KEYS)
}
