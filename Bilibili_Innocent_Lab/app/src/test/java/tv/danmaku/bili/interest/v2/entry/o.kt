// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package tv.danmaku.bili.interest.v2.entry

/** Test fixture: the 9.15.2+ entry decision, `(int, String, ref, boolean, ref): boolean`. */
class o {
    var started = 0
    fun a(action: Int, source: String?, params: Any?, firstResponseOnly: Boolean, step: Any?): Boolean {
        started++
        return true
    }
    fun other(x: Int): Boolean = x > 0
}
