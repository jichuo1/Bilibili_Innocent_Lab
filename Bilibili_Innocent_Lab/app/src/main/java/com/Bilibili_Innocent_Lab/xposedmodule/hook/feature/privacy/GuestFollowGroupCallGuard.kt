// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.privacy

/** Distinguishes unrelated calls from local calls that must never fall through to the network. */
internal class GuestFollowGroupCallGuard<T : Any>(
    private val bindings: GuestFollowGroupBindings<T>,
    private val valid: (T) -> Boolean
) {
    sealed interface Decision<out T : Any> {
        data object Unrelated : Decision<Nothing>
        data object Blocked : Decision<Nothing>
        data class Local<T : Any>(val binding: GuestFollowGroupBindings.Binding<T>) : Decision<T>
    }

    fun decide(call: Any): Decision<T> {
        return try {
            val tagged = bindings.tagged(call) ?: return Decision.Unrelated
            val binding = tagged.binding ?: return Decision.Blocked
            if (valid(binding.token)) Decision.Local(binding) else Decision.Blocked
        } catch (_: Exception) {
            // A failure to classify a possible local call cannot authorize a network request.
            Decision.Blocked
        }
    }
}
