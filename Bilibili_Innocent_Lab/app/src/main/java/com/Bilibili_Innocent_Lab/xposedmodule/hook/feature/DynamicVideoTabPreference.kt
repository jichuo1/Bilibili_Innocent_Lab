// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.view.View
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

/** 等宿主初始 Fragment 事务落地后再切页，避免两个尚不可见的页面同时被 add。 */
internal class DynamicVideoTabPreference {
    private val scheduled = Collections.newSetFromMap(WeakHashMap<View, Boolean>())

    fun schedule(layout: View, tab: Any, onSelected: () -> Unit, onError: (Throwable) -> Unit) {
        if (!scheduled.add(layout)) return
        if (layout.isAttachedToWindow) {
            postSelection(layout, tab, onSelected, onError)
            return
        }
        val layoutRef = WeakReference(layout)
        val tabRef = WeakReference(tab)
        layout.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                HostThreadGuard.run("dynamic_tab.select.attach") {
                    view.removeOnAttachStateChangeListener(this)
                    val targetTab = tabRef.get()
                    if (targetTab == null) {
                        scheduled.remove(view)
                        return@run
                    }
                    postSelection(view, targetTab, onSelected, onError)
                }
            }

            override fun onViewDetachedFromWindow(view: View) {
                HostThreadGuard.run("dynamic_tab.select.detach") {
                    view.removeOnAttachStateChangeListener(this)
                    layoutRef.get()?.let(scheduled::remove)
                }
            }
        })
    }

    private fun postSelection(layout: View, tab: Any, onSelected: () -> Unit, onError: (Throwable) -> Unit) {
        val layoutRef = WeakReference(layout)
        val tabRef = WeakReference(tab)
        layout.postOnAnimation(HostThreadGuard.runnable("dynamic_tab.select.anim") {
            val attached = layoutRef.get() ?: return@runnable
            // 帧回调可能先于已排队的 commit；再排回主线程，等事务及本帧布局完成。
            attached.post(HostThreadGuard.runnable("dynamic_tab.select.post") {
                val currentLayout = layoutRef.get() ?: return@runnable
                val currentTab = tabRef.get()
                if (currentTab == null) {
                    scheduled.remove(currentLayout)
                    return@runnable
                }
                selectVideo(currentLayout, currentTab, onSelected, onError)
            })
        })
    }

    private fun selectVideo(layout: View, tab: Any, onSelected: () -> Unit, onError: (Throwable) -> Unit) {
        if (!layout.isAttachedToWindow) {
            scheduled.remove(layout)
            return
        }
        runCatching {
            val position = KavaMemberLookup.inheritedMethodOrNull(tab.javaClass, "getPosition")
                ?.invoke(tab) as? Int ?: return@runCatching
            if (position < 0) return@runCatching
            val current = KavaMemberLookup.inheritedMethodOrNull(layout.javaClass, "getTabAt",
                Int::class.javaPrimitiveType!!)?.invoke(layout, position)
            // 宿主可能在回调执行前重建标签；旧 Tab 不能再驱动新页面。
            if (current !== tab) {
                scheduled.remove(layout)
                return@runCatching
            }
            val selected = KavaMemberLookup.inheritedMethodOrNull(tab.javaClass, "isSelected")
                ?.invoke(tab) as? Boolean ?: return@runCatching
            if (!selected) {
                val select = KavaMemberLookup.inheritedMethodOrNull(tab.javaClass, "select")
                    ?: return@runCatching
                select.invoke(tab)
            }
            onSelected()
        }.onFailure(onError)
    }
}
