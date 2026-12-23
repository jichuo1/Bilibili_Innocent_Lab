// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

@file:Suppress("ClassName", "unused", "UNUSED_PARAMETER")

package playbackfixture.ambiguous

import playbackfixture.Accounts
import playbackfixture.Playable

/** Two void(long) methods: the seal cannot be told apart, so the locator must return null. */
class b(private val accounts: Accounts, private val playable: Playable) {
    fun a(time: Long) {}
    fun d(time: Long) {}
}

class `TheseusHistoryService$run$2`(@JvmField val owner: b)
