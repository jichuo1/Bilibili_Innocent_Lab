// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.pegasus.widget
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.recyclerview.widget.RecyclerView
class RenamedDivider(@JvmField val context: Context) : RecyclerView.ItemDecoration() {
    @JvmField val first: Paint? = null
    @JvmField val second: Paint? = null
    @JvmField val rect: RectF? = null
    @JvmField val disabled: Boolean = false
    override fun onDrawOver(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) = Unit
}
class WrongDivider : RecyclerView.ItemDecoration() {
    override fun onDrawOver(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) = Unit
}

class LazyDivider(@JvmField val context: Context) : RecyclerView.ItemDecoration() {
    @JvmField val first: Paint? = null
    @JvmField val second: Paint? = null
    @JvmField val rect: RectF? = null
    @JvmField val disabled: Boolean = false
    val firstSize by lazy { 1 }
    val secondSize by lazy { 2 }
    override fun onDrawOver(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) = Unit
}
