// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later AND MIT
//
// Portions derived from ArtCNN-C4F16-DS, MIT License,
// Copyright (c) 2024 João Chrisóstomo (https://github.com/Artoriuz/ArtCNN),
// transpiled to split 2-MRT GLES 3.00 es (`mediump` FP16, upright GL FBO orientation) and packed
// into `bil_sr/anime_shaders.bin.gz`.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

/**
 * Lazy accessors for ArtCNN-C4F16-DS (split 2-MRT 14-pass conv with skip + 4-tap 2x subpixel
 * bilinear D2S) GLES 3.00 es shaders stored compressed in `bil_sr/anime_shaders.bin.gz`.
 */
internal object VisualSrArtCnnShaders {
    private val PASS_KEYS = arrayOf(
        "artcnn.PASS_0A_CONV0",
        "artcnn.PASS_0B_CONV0",
        "artcnn.PASS_1A_CONV1_RELU",
        "artcnn.PASS_1B_CONV1_RELU",
        "artcnn.PASS_2A_CONV2_RELU",
        "artcnn.PASS_2B_CONV2_RELU",
        "artcnn.PASS_3A_CONV3_RELU",
        "artcnn.PASS_3B_CONV3_RELU",
        "artcnn.PASS_4A_CONV4_RELU",
        "artcnn.PASS_4B_CONV4_RELU",
        "artcnn.PASS_5A_CONV5",
        "artcnn.PASS_5B_CONV5",
        "artcnn.PASS_6_CONV6_SKIP",
        "artcnn.PASS_7_DEPTH_TO_SPACE"
    )

    val PASS_0A_CONV0: String get() = VisualSrAnimeShaderBundle.require(PASS_KEYS[0])
    val PASS_0B_CONV0: String get() = VisualSrAnimeShaderBundle.require(PASS_KEYS[1])
    val PASS_1A_CONV1_RELU: String get() = VisualSrAnimeShaderBundle.require(PASS_KEYS[2])
    val PASS_1B_CONV1_RELU: String get() = VisualSrAnimeShaderBundle.require(PASS_KEYS[3])
    val PASS_2A_CONV2_RELU: String get() = VisualSrAnimeShaderBundle.require(PASS_KEYS[4])
    val PASS_2B_CONV2_RELU: String get() = VisualSrAnimeShaderBundle.require(PASS_KEYS[5])
    val PASS_3A_CONV3_RELU: String get() = VisualSrAnimeShaderBundle.require(PASS_KEYS[6])
    val PASS_3B_CONV3_RELU: String get() = VisualSrAnimeShaderBundle.require(PASS_KEYS[7])
    val PASS_4A_CONV4_RELU: String get() = VisualSrAnimeShaderBundle.require(PASS_KEYS[8])
    val PASS_4B_CONV4_RELU: String get() = VisualSrAnimeShaderBundle.require(PASS_KEYS[9])
    val PASS_5A_CONV5: String get() = VisualSrAnimeShaderBundle.require(PASS_KEYS[10])
    val PASS_5B_CONV5: String get() = VisualSrAnimeShaderBundle.require(PASS_KEYS[11])
    val PASS_6_CONV6_SKIP: String get() = VisualSrAnimeShaderBundle.require(PASS_KEYS[12])
    val PASS_7_DEPTH_TO_SPACE: String get() = VisualSrAnimeShaderBundle.require(PASS_KEYS[13])

    fun loadPassesOrNull(): Array<String>? = VisualSrAnimeShaderBundle.loadGroupOrNull(PASS_KEYS)
}
