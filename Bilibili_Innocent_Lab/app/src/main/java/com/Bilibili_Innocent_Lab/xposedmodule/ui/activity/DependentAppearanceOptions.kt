// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.view.View

/** Preserves each row's normal emphasis; disabling never changes the saved setting. */
internal class DependentAppearanceOptions(private val available: () -> Boolean) {
    private val rows = ArrayList<Pair<View, Float>>()

    fun add(view: View) {
        rows += view to view.alpha
        apply(view, view.alpha, available())
    }

    fun refresh() {
        val enabled = available()
        rows.forEach { (view, alpha) -> apply(view, alpha, enabled) }
    }

    private fun apply(view: View, normalAlpha: Float, enabled: Boolean) {
        view.alpha = normalAlpha * if (enabled) 1f else .45f
        // Enabled-state observers (favorites) must see the final visual state too.
        view.isEnabled = enabled
    }
}
