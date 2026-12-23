// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.privacy

/** A local stream lifecycle: accepts activity without buffering it for a future network session. */
internal class IncognitoStreamSink(
    private val acknowledge: (Long) -> Unit,
    private val complete: () -> Unit
) {
    private var closed = false
    private var sequence = 0L

    @Synchronized fun acceptForAck(): Long {
        if (closed) return 0L
        val id = ++sequence
        acknowledge(id)
        return id
    }

    @Synchronized fun close() {
        if (closed) return
        closed = true
        complete()
    }
}
