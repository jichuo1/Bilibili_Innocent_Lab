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
import android.widget.LinearLayout
import java.util.WeakHashMap

internal data class LiveRoomTarget(
    val element: LiveRoomElement,
    val viewId: String? = null,
    val className: String? = null,
    val ancestorId: String? = null,
    val mayHide: (View) -> Boolean = { true }
)

/** Installed only on the native live room's own decor. Resource IDs are resolved for that host. */
internal class LiveRoomElementsViewFilter(
    selected: Set<LiveRoomElement>,
    resourceId: (String) -> Int,
    landscapeTargets: List<LiveRoomTarget>,
    portraitTargets: List<LiveRoomTarget>,
    sharedTargets: List<LiveRoomTarget>,
    private val controllerClasses: Set<String>,
    private val onHidden: (LiveRoomElement) -> Unit
) {
    private class Rule(val target: LiveRoomTarget, val ancestor: Int, val controllerOnly: Boolean)
    private class Index {
        val byId = SparseArray<MutableList<Rule>>()
        val byClass = mutableMapOf<String, MutableList<Rule>>()
    }
    private val horizontal = Index()
    private val vertical = Index()
    private val owned = WeakHashMap<View, Int>()
    private val locks = WeakHashMap<View, LiveRoomTarget>()
    val hasHiddenLock: Boolean get() = locks.isNotEmpty()
    private var generation = 0
    private val shopping: Boolean
    private val game: Boolean
    private val ids = HashMap<String, Int>()
    private fun id(name: String) = ids[name] ?: 0
    val supported = mutableSetOf<LiveRoomElement>()

    init {
        fun resolve(name: String) = ids.getOrPut(name) { resourceId(name) }
        fun add(index: Index, target: LiveRoomTarget, controllerOnly: Boolean) {
            if (target.element !in selected) return
            val ancestor = target.ancestorId?.let { resolve(it).takeIf { value -> value != 0 } ?: return } ?: 0
            val rule = Rule(target, ancestor, controllerOnly)
            if (target.viewId != null) {
                val value = resolve(target.viewId)
                if (value != 0) {
                    val list = index.byId[value] ?: arrayListOf<Rule>().also { index.byId.put(value, it) }
                    list.add(rule)
                    supported += target.element
                }
            } else if (target.className != null) {
                index.byClass.getOrPut(target.className) { arrayListOf() }.add(rule)
                supported += target.element
            }
        }
        landscapeTargets.forEach { add(horizontal, it, true) }
        portraitTargets.forEach { add(vertical, it, false) }
        sharedTargets.forEach { add(horizontal, it, false); add(vertical, it, false) }
        add(horizontal, LiveRoomTarget(LiveRoomElement.GIFT, "send_gift_layout", "android.widget.RelativeLayout"), true)
        add(vertical, LiveRoomTarget(LiveRoomElement.GIFT, "send_gift_layout", "android.widget.FrameLayout",
            ancestorId = "bottom_controllers_group"), false)
        // A selected option without a complete host layout contributes no traversal rule.
        shopping = if (LiveRoomElement.SHOPPING_CARD in selected) {
            listOf("root_container", "shopping_card_motion_layout", "shopping_type_container", "shopping_close_hotzone", "iv_triangle", "space",
                "container_top", "container_hot_sale", "num_flipper_view", "card_container", "card_close_container").forEach(::resolve)
            listOf("root_container", "shopping_card_motion_layout", "shopping_type_container", "shopping_close_hotzone").all { id(it) != 0 } ||
                listOf("container_top", "container_hot_sale", "num_flipper_view", "card_container", "card_close_container").all { id(it) != 0 }
        } else false
        if (shopping) supported += LiveRoomElement.SHOPPING_CARD
        game = LiveRoomElement.GAME_PROMOTION in selected &&
            listOf("live_game_card_top", "live_game_card_root_view", "live_game_card_auth", "live_game_card_policy",
                "live_game_card_btn").all { resolve(it) != 0 }
        if (game) supported += LiveRoomElement.GAME_PROMOTION
    }

    fun apply(root: View, landscape: Boolean) {
        val index = if (landscape) horizontal else vertical
        if (index.byId.size() == 0 && index.byClass.isEmpty() && !shopping && (landscape || !game)) {
            if (owned.isNotEmpty()) release()
            return
        }
        generation++
        restoreUnlockButtons(landscape)
        remaining = 4096
        visit(root, index, false, landscape, 0)
        // Release even on a bounded pass. Leaving a control visible is safer than retaining
        // stale ownership after a rotation or after a host recycles a shared widget.
        val iterator = owned.entries.iterator()
        while (iterator.hasNext()) {
            val (view, seen) = iterator.next()
            if (seen != generation) {
                iterator.remove()
                locks.remove(view)
                if (view.visibility == View.GONE) view.visibility = View.VISIBLE
            }
        }
    }

    fun release() {
        for (view in owned.keys) if (view.visibility == View.GONE) view.visibility = View.VISIBLE
        owned.clear()
        locks.clear()
    }

    /** Changing the host's drawable level can invalidate a frame without requesting layout. */
    fun restoreUnlockButtons(landscape: Boolean) {
        if (locks.isEmpty()) return
        val iterator = locks.entries.iterator()
        while (iterator.hasNext()) {
            val (view, target) = iterator.next()
            if (!landscape || !runCatching { target.mayHide(view) }.getOrDefault(false)) {
                iterator.remove()
                if (owned.remove(view) != null && view.visibility == View.GONE) view.visibility = View.VISIBLE
            }
        }
    }

    private var remaining = 0

    private fun visit(view: View, index: Index, inController: Boolean, landscape: Boolean, depth: Int) {
        if (remaining-- <= 0 || depth > 80) return
        // A previously hidden frame can have been rebound to different room content.
        if (view.visibility != View.VISIBLE && !owned.containsKey(view)) return
        val name = view.javaClass.name
        val controller = inController || (landscape && name in controllerClasses)
        fun match(rules: List<Rule>?): LiveRoomTarget? {
            if (rules != null) for (rule in rules) {
                if ((!rule.controllerOnly || controller) && (rule.target.className == null || rule.target.className == name) &&
                    (rule.ancestor == 0 || hasAncestor(view, rule.ancestor)) &&
                    runCatching { rule.target.mayHide(view) }.getOrDefault(false)) return rule.target
            }
            return null
        }
        val target = match(index.byId[view.id]) ?: match(index.byClass[name])
        if (target != null) {
            hide(view, target.element)
            if (target.element == LiveRoomElement.SCREEN_LOCK && owned.containsKey(view)) locks[view] = target
            return
        }
        if (view !is ViewGroup) return
        if (shopping && hideShoppingCard(view)) return
        if (game && !landscape && view is LinearLayout && view.childCount >= 2) {
            val card = directChild(view, "live_game_card_root_view") as? ViewGroup
            val top = card?.let { directChild(view, "live_game_card_top") }
            if (card != null && top != null && hasId(card, "live_game_card_auth") &&
                hasId(card, "live_game_card_policy") && hasId(card, "live_game_card_btn")) {
                if (view.childCount == 2) {
                    hide(view, LiveRoomElement.GAME_PROMOTION)
                    return
                } else {
                    hide(top, LiveRoomElement.GAME_PROMOTION)
                    hide(card, LiveRoomElement.GAME_PROMOTION)
                }
            }
        }
        // Frontmost room widgets take priority over long lists of chat messages underneath.
        for (i in view.childCount - 1 downTo 0) {
            if (remaining <= 0) break
            visit(view.getChildAt(i), index, controller, landscape, depth + 1)
        }
    }

    /** Shared room containers can acquire ordinary siblings when a card is rebound. */
    private fun hideShoppingCard(view: ViewGroup): Boolean {
        val first: View
        val second: View?
        val third: View?
        when {
            view.id == id("root_container") -> {
                val motion = directChild(view, "shopping_card_motion_layout") as? ViewGroup ?: return false
                if (!hasId(motion, "shopping_type_container") || !hasId(motion, "shopping_close_hotzone")) return false
                first = motion
                second = directChild(view, "iv_triangle")
                third = directChild(view, "space")
            }
            view.id == View.NO_ID && view.childCount >= 3 -> {
                val top = directChild(view, "container_top") as? ViewGroup ?: return false
                val hotSale = top.findViewById<View>(id("container_hot_sale")) as? ViewGroup ?: return false
                if (!hasId(hotSale, "num_flipper_view")) return false
                first = top
                second = directChild(view, "card_container") ?: return false
                third = directChild(view, "card_close_container") ?: return false
            }
            else -> return false
        }
        val hasOtherChildren = (0 until view.childCount).any {
            val child = view.getChildAt(it)
            child !== first && child !== second && child !== third
        }
        if (!hasOtherChildren) {
            hide(view, LiveRoomElement.SHOPPING_CARD)
            return true
        }
        hide(first, LiveRoomElement.SHOPPING_CARD)
        second?.let { hide(it, LiveRoomElement.SHOPPING_CARD) }
        third?.let { hide(it, LiveRoomElement.SHOPPING_CARD) }
        return false
    }

    private fun hasAncestor(view: View, id: Int): Boolean {
        var parent = view.parent
        while (parent is View) {
            if (parent.id == id) return true
            parent = parent.parent
        }
        return false
    }

    private fun directChild(parent: ViewGroup, key: String): View? {
        val target = id(key)
        if (target != 0) for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (child.id == target) return child
        }
        return null
    }

    private fun hasId(view: ViewGroup, name: String): Boolean =
        id(name).let { it != 0 && view.findViewById<View>(it) != null }

    private fun hide(view: View, element: LiveRoomElement) {
        if (view.visibility == View.VISIBLE) {
            view.visibility = View.GONE
            owned[view] = generation
            onHidden(element)
        } else if (view.visibility == View.GONE && owned.containsKey(view)) owned[view] = generation
    }
}
