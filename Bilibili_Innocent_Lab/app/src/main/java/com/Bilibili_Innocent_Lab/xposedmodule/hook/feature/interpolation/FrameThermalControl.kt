// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation

/** Only the interpolation temperature pause is optional; all other admission and capacity gates remain. */
internal object FrameThermalControl {
    const val DEFAULT_EARLY_EXIT_HEADROOM = 0.85f

    /** 1.0 means severe throttling; retain the existing 0.85 early-exit boundary. */
    inline fun pauseHeadroom(
        enabled: Boolean,
        threshold: Float = DEFAULT_EARLY_EXIT_HEADROOM,
        query: () -> Float?
    ): Float? {
        if (!enabled) return null
        return query()?.takeIf { it >= threshold }
    }
}
