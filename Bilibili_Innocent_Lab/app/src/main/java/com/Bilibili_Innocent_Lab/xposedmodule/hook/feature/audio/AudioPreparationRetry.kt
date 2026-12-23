// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio

/** Recovery for delayed framework publication, with finite worker lifetime and no busy loop. */
internal object AudioPreparationRetry {
    fun delay(attempt: Int, nativeLoadingStarted: Boolean): Long? =
        if (nativeLoadingStarted) null else listOf(1_000L, 4_000L, 15_000L, 45_000L).getOrNull(attempt)
}
