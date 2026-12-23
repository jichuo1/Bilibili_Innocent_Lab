// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.lib.neuron.api

@Suppress("UNUSED_PARAMETER")
class Neurons {
    fun reportClick(event: String) = Unit
    fun trackT(event: String, condition: () -> Boolean) = Unit
    fun track(event: String) = Unit
    fun reportCountAfterLastFetch(): Pair<Int, Int> = 0 to 0
    fun initialize() = Unit
    fun getUUID(): String = "persistent-account-identity"
    fun setUUID(uuid: String) = Unit
}
