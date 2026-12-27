// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later AND MIT
//
// Portions derived from Anime4K v4.0.1 Restore CNN (S) + Clamp_Highlights, MIT License,
// Copyright (c) 2019 bloc97 (https://github.com/bloc97/Anime4K),
// transpiled to GLES 3.00 es (`mediump` FP16) with GL upright FBO Y-axis flip and packed into
// `bil_sr/anime_shaders.bin.gz`.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

/**
 * Lazy accessors for Anime4K v4.0.1 Restore CNN (S) + fused 5x5 Clamp_Highlights GLES 3.00 es
 * shaders stored compressed in `bil_sr/anime_shaders.bin.gz`.
 */
internal object VisualSrAnime4kShaders {
    private val PASS_KEYS = arrayOf(
        "anime4k.RESTORE_PASS_0_CONV0",
        "anime4k.RESTORE_PASS_1_CONV1",
        "anime4k.RESTORE_PASS_2_CONV2",
        "anime4k.CLAMP_HIGHLIGHTS_H",
        "anime4k.RESTORE_PASS_3_CONV3_CLAMP"
    )

    val RESTORE_PASS_0_CONV0: String get() = VisualSrAnimeShaderBundle.require(PASS_KEYS[0])
    val RESTORE_PASS_1_CONV1: String get() = VisualSrAnimeShaderBundle.require(PASS_KEYS[1])
    val RESTORE_PASS_2_CONV2: String get() = VisualSrAnimeShaderBundle.require(PASS_KEYS[2])
    val CLAMP_HIGHLIGHTS_H: String get() = VisualSrAnimeShaderBundle.require(PASS_KEYS[3])
    val RESTORE_PASS_3_CONV3_CLAMP: String get() = VisualSrAnimeShaderBundle.require(PASS_KEYS[4])

    fun loadPassesOrNull(): Array<String>? = VisualSrAnimeShaderBundle.loadGroupOrNull(PASS_KEYS)
}
