// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.util.SparseArray
import android.view.View
import android.view.ViewGroup
import androidx.core.util.isEmpty
import androidx.core.view.isVisible
import java.util.WeakHashMap

/**
 * 仅挂在视频横屏全屏控制器实例子树上的视图过滤器。
 *
 * - 严格按横屏态与非竖屏全屏控制器门控；切回竖屏或视图离窗时立即还原由本过滤器隐藏的控件。
 * - `WeakHashMap` 的 value 不反向持住任何 `View`。
 * - `View.INVISIBLE` 目标（弹幕输入框）保持 ConstraintLayout / LinearLayout 链条占位，
 *   并在宿主直接 `INVISIBLE -> VISIBLE` 且不触发 layout 时通过 [reapplyInvisible] 在绘制前即时收敛。
 */
internal class PlayerLandscapeElementsViewFilter(
    selected: Set<PlayerLandscapeElement>,
    resourceId: (String) -> Int,
    targets: List<PlayerLandscapeTarget>,
    private val onHidden: (PlayerLandscapeElement) -> Unit
) {
    private class Rule(val target: PlayerLandscapeTarget, val ancestor: Int)
    private class OwnedState(var generation: Int, val hiddenVisibility: Int)

    private val byId = SparseArray<MutableList<Rule>>()
    private val byClass = mutableMapOf<String, MutableList<Rule>>()
    private val owned = WeakHashMap<View, OwnedState>()
    private val invisibleViews = WeakHashMap<View, PlayerLandscapeElement>()
    private val ids = HashMap<String, Int>()
    private val protectedIds = HashSet<Int>()
    private val unlockIds = HashSet<Int>()
    private val sideRecommendSelected = PlayerLandscapeElement.SIDE_RECOMMEND in selected
    private val endWidgetGroupId: Int
    private val verticalFullscreenSentinelIds: IntArray
    private var generation = 0
    private var remaining = 0

    val supported = mutableSetOf<PlayerLandscapeElement>()
    val hasHiddenInvisible: Boolean get() = invisibleViews.isNotEmpty()

    init {
        fun resolve(name: String): Int = ids.getOrPut(name) { resourceId(name) }

        PlayerLandscapeControlTargets.PROTECTED_VIEW_IDS.forEach { name ->
            val value = resolve(name)
            if (value != 0) protectedIds += value
        }
        PlayerLandscapeControlTargets.UNLOCK_VIEW_IDS.forEach { name ->
            val value = resolve(name)
            if (value != 0) unlockIds += value
        }
        endWidgetGroupId = resolve(PlayerLandscapeControlTargets.SIDE_RECOMMEND_CONTAINER_ID)
        verticalFullscreenSentinelIds = intArrayOf(
            resolve(PlayerLandscapeControlTargets.VERTICAL_FULLSCREEN_SENTINEL_ID),
            resolve(PlayerLandscapeControlTargets.VERTICAL_DANMAKU_SEND_SENTINEL_ID)
        )

        for (target in targets) {
            if (target.element !in selected) continue
            val ancestor = target.ancestorId?.let { resolve(it).takeIf { value -> value != 0 } ?: continue } ?: 0
            val rule = Rule(target, ancestor)
            if (target.viewId != null) {
                val value = resolve(target.viewId)
                if (value != 0) {
                    val list = byId[value] ?: arrayListOf<Rule>().also { byId.put(value, it) }
                    list.add(rule)
                    supported += target.element
                }
            } else if (target.className != null) {
                byClass.getOrPut(target.className) { arrayListOf() }.add(rule)
                supported += target.element
            }
        }
        if (sideRecommendSelected && endWidgetGroupId != 0) {
            supported += PlayerLandscapeElement.SIDE_RECOMMEND
        }
    }

    fun apply(root: View, landscape: Boolean) {
        if (!landscape || isVerticalFullscreenController(root)) {
            if (owned.isNotEmpty()) release()
            return
        }
        if (byId.isEmpty() && byClass.isEmpty() && (!sideRecommendSelected || endWidgetGroupId == 0)) {
            if (owned.isNotEmpty()) release()
            return
        }
        generation++
        remaining = MAX_VISITED_NODES
        visit(root, 0)
        // 即便遇到边界截断也释放未在本轮命中的所有权，避免宿主复用或切页后残留陈旧隐藏态。
        val iterator = owned.entries.iterator()
        while (iterator.hasNext()) {
            val (view, state) = iterator.next()
            if (state.generation != generation) {
                iterator.remove()
                invisibleViews.remove(view)
                if (view.visibility == state.hiddenVisibility) {
                    view.visibility = View.VISIBLE
                }
            }
        }
    }

    /**
     * Android 的 `INVISIBLE -> VISIBLE` 不会触发 `requestLayout()`，因而不会回调
     * `OnGlobalLayoutListener`；绘制前检查已记账的 `INVISIBLE` 控件，避免宿主显隐切换后闪回。
     */
    fun reapplyInvisible(landscape: Boolean) {
        if (invisibleViews.isEmpty()) return
        if (!landscape) {
            release()
            return
        }
        val iterator = invisibleViews.entries.iterator()
        while (iterator.hasNext()) {
            val (view, _) = iterator.next()
            val state = owned[view]
            if (state == null || state.hiddenVisibility != View.INVISIBLE) {
                iterator.remove()
            } else if (view.isVisible) {
                view.visibility = View.INVISIBLE
            }
        }
    }

    fun release() {
        for ((view, state) in owned) {
            if (view.visibility == state.hiddenVisibility) {
                view.visibility = View.VISIBLE
            }
        }
        owned.clear()
        invisibleViews.clear()
    }

    private fun isVerticalFullscreenController(root: View): Boolean {
        for (sentinelId in verticalFullscreenSentinelIds) {
            if (sentinelId != 0 && root.findViewById<View>(sentinelId) != null) return true
        }
        return false
    }

    private fun visit(view: View, depth: Int) {
        if (remaining-- <= 0 || depth > MAX_DEPTH) return
        val existing = owned[view]
        if (view.visibility != View.VISIBLE && existing == null) return
        val viewId = view.id
        if (viewId != View.NO_ID && viewId in protectedIds) return

        val name = view.javaClass.name
        if (name == PlayerLandscapeControlTargets.TRIPLE_WRAPPER_CLASS && view is ViewGroup) {
            val wrapped = PlayerLandscapeControlTargets.findTripleWrappedChild(view)
            val lifted = wrapped?.let { matchRule(it, requireTripleLift = true) }
            if (lifted != null) {
                hide(view, lifted.element, lifted.hiddenVisibility)
                return
            }
        }

        val target = matchRule(view, requireTripleLift = false)
        if (target != null) {
            if (target.element == PlayerLandscapeElement.SCREEN_LOCK && viewId != View.NO_ID && viewId in unlockIds) {
                return
            }
            hide(view, target.element, target.hiddenVisibility)
            return
        }

        if (sideRecommendSelected &&
            endWidgetGroupId != 0 &&
            hasAncestor(view, endWidgetGroupId) &&
            PlayerLandscapeControlTargets.isLegacySideRecommendHandle(view)
        ) {
            hide(view, PlayerLandscapeElement.SIDE_RECOMMEND, View.GONE)
            return
        }

        if (view !is ViewGroup) return
        for (i in 0 until view.childCount) {
            if (remaining <= 0) break
            visit(view.getChildAt(i), depth + 1)
        }
    }

    private fun matchRule(view: View, requireTripleLift: Boolean): PlayerLandscapeTarget? {
        val name = view.javaClass.name
        fun find(rules: List<Rule>?): PlayerLandscapeTarget? {
            if (rules == null) return null
            for (rule in rules) {
                if (requireTripleLift && !rule.target.liftTripleWrapper) continue
                if (rule.target.className != null && rule.target.className != name) continue
                if (rule.ancestor != 0 && !hasAncestor(view, rule.ancestor)) continue
                if (!runCatching { rule.target.mayHide(view) }.getOrDefault(false)) continue
                return rule.target
            }
            return null
        }
        return find(byId[view.id]) ?: find(byClass[name])
    }

    private fun hasAncestor(view: View, ancestorId: Int): Boolean {
        var parent = view.parent
        while (parent is View) {
            if (parent.id == ancestorId) return true
            parent = parent.parent
        }
        return false
    }

    private fun hide(view: View, element: PlayerLandscapeElement, visibility: Int) {
        if (view.isVisible) {
            view.visibility = visibility
            owned[view] = OwnedState(generation, visibility)
            if (visibility == View.INVISIBLE) {
                invisibleViews[view] = element
            } else {
                invisibleViews.remove(view)
            }
            onHidden(element)
        } else {
            val state = owned[view]
            if (state != null && view.visibility == state.hiddenVisibility) {
                state.generation = generation
                if (state.hiddenVisibility == View.INVISIBLE) {
                    invisibleViews[view] = element
                }
            }
        }
    }

    companion object {
        private const val MAX_VISITED_NODES = 1024
        private const val MAX_DEPTH = 40
    }
}
