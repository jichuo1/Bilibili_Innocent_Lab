// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.content.SharedPreferences
import android.view.View
import android.view.ViewGroup
import com.Bilibili_Innocent_Lab.xposedmodule.settings.ModuleUiSettings
import io.github.jichuo1.meguviz.android.extensions.child
import io.github.jichuo1.meguviz.android.runtime.platform.MainThreadDispatcher

/** Activity-owned bindings; preferences are observed only until disposal. */
internal class SettingsDependencyBindings {
    private data class Node(val view: View, val enabled: Boolean, val focusable: Boolean,
        val touchFocusable: Boolean)
    private class Row(val view: View) {
        val ids = linkedSetOf<String>()
        var normalAlpha = 1f
        var nodes = emptyList<Node>()
        var available: Boolean? = null
    }
    private val rows = linkedMapOf<View, Row>()
    private val main by lazy { MainThreadDispatcher() }
    private var preferences: SharedPreferences? = null
    private var disposed = false
    private var started = false
    private var unavailableFishMode: String? = null

    fun available(id: String, settings: ModuleUiSettings): Boolean =
        SettingsDependencies.available(id, settings, unavailableFishMode)

    fun updateUnavailableFishMode(mode: String?): Boolean {
        if (unavailableFishMode == mode || disposed) return false
        unavailableFishMode = mode
        if (started) refresh.run()
        return true
    }
    private val refresh = Runnable { if (!disposed) apply(ModuleUiSettings.read(preferences)) }
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key in SettingsDependencies.parentKeys) {
            if (main.isOwnerThread()) refresh.run()
            else { main.remove(refresh); main.post(refresh) }
        }
    }

    fun bind(view: View, id: String) {
        if (id !in SettingsDependencies.requirements) return
        rows.getOrPut(view) { Row(view) }.ids += id
    }

    /** Called after inflation/styling, so normal emphasis and child states are authoritative. */
    fun start(source: SharedPreferences?) {
        if (disposed) return
        // Capture normal states once. A repeated start must not promote disabled/dimmed states
        // from the previous application to the new baseline.
        run {
            rows.values.filter { it.nodes.isEmpty() }.forEach { row ->
                row.normalAlpha = row.view.alpha
                val nodes = mutableListOf<Node>()
                fun collect(view: View) {
                    nodes += Node(view, view.isEnabled, view.isFocusable, view.isFocusableInTouchMode)
                    if (view is ViewGroup) for (i in 0 until view.childCount) collect(view.child(i))
                }
                collect(row.view)
                row.nodes = nodes
            }
            started = true
        }
        if (preferences !== source) {
            preferences?.unregisterOnSharedPreferenceChangeListener(listener)
            preferences = source
            source?.registerOnSharedPreferenceChangeListener(listener)
        }
        refresh.run()
    }

    private fun apply(settings: ModuleUiSettings) {
        rows.values.forEach { row ->
            val available = row.ids.all { available(it, settings) }
            if (row.available == available) return@forEach
            row.available = available
            row.view.alpha = row.normalAlpha * if (available) 1f else .45f
            row.nodes.forEach { node ->
                node.view.isEnabled = available && node.enabled
                node.view.isFocusable = available && node.focusable
                node.view.isFocusableInTouchMode = available && node.touchFocusable
            }
            if (!available) row.view.clearFocus()
        }
    }

    fun dispose() {
        disposed = true
        preferences?.unregisterOnSharedPreferenceChangeListener(listener)
        preferences = null
        main.remove(refresh)
        rows.clear()
    }
}
