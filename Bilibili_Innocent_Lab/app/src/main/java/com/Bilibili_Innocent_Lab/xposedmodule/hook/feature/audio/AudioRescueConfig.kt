// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio

internal data class AudioRescueConfig(
    val peakGuard: Boolean = false,
    val channels: Int = 0,
    val noiseReduction: Boolean = false,
    val voiceFocus: Boolean = false
) {
    val enabled get() = peakGuard || channels in 1..2 || noiseReduction || voiceFocus

    companion object {
        const val ORIGINAL = 0
        const val MONO = 1
        const val AUTO_REPAIR = 2
    }
}
