// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.view.View
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentBindingViews
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CommentBindingViewsInstrumentedTest {
    private class Binding(val a: View, val renamed: View)
    private class WithAccessor(val a: View, private val actual: View) {
        fun getRoot(): View = actual
    }
    private class LeftHolder(val itemView: View)
    private class RightHolder(val itemView: View)

    @Test fun resolvesCurrentHierarchyAcrossBindingsAndHolderClasses() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = instrumentation.targetContext
            val parent = FrameLayout(context)
            val child = View(context)
            parent.addView(child)
            val separate = View(context)
            assertSame(parent, CommentBindingViews.root(Binding(child, parent)))
            assertSame(parent, CommentBindingViews.root(Binding(parent, child)))
            assertSame(child, CommentBindingViews.root(Binding(child, child)))
            assertNull(CommentBindingViews.root(Binding(child, separate)))
            assertSame(separate, CommentBindingViews.root(WithAccessor(child, separate)))
            assertSame(parent, CommentBindingViews.holderItemView(LeftHolder(parent)))
            assertSame(child, CommentBindingViews.holderItemView(RightHolder(child)))
        }
    }
}
