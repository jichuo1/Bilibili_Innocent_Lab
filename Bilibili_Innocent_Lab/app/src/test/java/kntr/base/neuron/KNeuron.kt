// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package kntr.base.neuron

/** Fixture with a subset of the 9.16.1 KNeuron producer surface plus non-producer members. */
@Suppress("UNUSED_PARAMETER")
class KNeuron {
    fun reportClick(force: Boolean, event: String, extras: Map<String, String>) = Unit
    fun trackT(force: Boolean, event: String, extras: Map<String, String>, condition: () -> Boolean) = Unit
    fun simpleTrackT(event: String, extras: Map<String, String>) = Unit
    fun onForeground() = Unit
    fun getInstalledKmpEngine(): Any? = null
}
