// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.background

import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostMemoryPressureBridge
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostRecyclerTypes
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostViewResourceNames
import io.github.jichuo1.meguviz.android.extensions.setMargins
import com.lumen.coacervation.engine.host.LumenSurfaceBinding
import com.lumen.coacervation.engine.host.LumenSurfaceMaterial
import com.lumen.coacervation.engine.host.LumenSurfaceOptions
import com.lumen.coacervation.engine.host.LumenSurfaceSampling
import com.lumen.coacervation.engine.host.LumenSurfaceSession
import com.lumen.coacervation.engine.host.LumenSurfaceSessionOptions
import com.lumen.coacervation.engine.model.LumenPalette
import com.lumen.coacervation.engine.model.SurfaceRole
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.roundToInt

/** 为文字列表和功能分组保留阅读层；不逐行模糊，不接管列表、点击或媒体。 */
internal class HostReadingSurfaces(root: ViewGroup, private val owned: MutableMap<View, Drawable>) : AutoCloseable {
    private enum class Role { READING, GROUP, MINE }
    private class Target(val role: Role) {
        // 存于 WeakHashMap<View, Target>：binding、drawable 与 mine 均弱持有，避免通过 View 回调/overlay 形成 Value→Key 环。
        private var bindingRef: WeakReference<LumenSurfaceBinding>? = null
        private var drawableRef: WeakReference<Drawable>? = null
        private var mineRef: WeakReference<HostMineReadingCard>? = null
        var spacing: Spacing? = null

        var binding: LumenSurfaceBinding?
            get() = bindingRef?.get()
            set(value) { bindingRef = value?.let(::WeakReference) }

        var drawable: Drawable?
            get() = drawableRef?.get()
            set(value) { drawableRef = value?.let(::WeakReference) }

        var mine: HostMineReadingCard?
            get() = mineRef?.get()
            set(value) { mineRef = value?.let(::WeakReference) }
    }

    private class Style(night: Boolean) {
        val palette = LumenPalette.neutral(night)
        val reading = options(night, reading = true)
        val card = options(night, reading = false)

        private fun options(night: Boolean, reading: Boolean) = LumenSurfaceOptions(
            material = LumenSurfaceMaterial.STATIC, role = SurfaceRole.CARD,
            radiusDp = if (reading) 0f else 16f,
            color = if (night) (if (reading) 0xFF181A20.toInt() else 0xFF242731.toInt()) else 0xFFF8F9FC.toInt(),
            edgeEnabled = false,
            sampling = LumenSurfaceSampling(enabled = false)
        ).withTint(if (night) .90f else .94f)
    }

    private class Spacing(
        view: View,
        params: ViewGroup.MarginLayoutParams,
        val topInset: Int,
        val bottomInset: Int,
        val density: Float
    ) {
        val view = WeakReference(view)
        val params = WeakReference(params)
        val top = params.topMargin
        val bottom = params.bottomMargin
        fun restore() {
            val view = view.get() ?: return
            val current = params.get()?.takeIf { it === view.layoutParams } ?: return
            view.setMargins(current.leftMargin,
                if (current.topMargin == top + topInset) top else current.topMargin,
                current.rightMargin,
                if (current.bottomMargin == bottom + bottomInset) bottom else current.bottomMargin)
        }
    }
    private val root = WeakReference(root)
    private val targets = WeakHashMap<View, Target>()
    private val recyclerTypes = HostRecyclerTypes(excludeViewPager2 = true, maxDepth = 24)
    private var session: LumenSurfaceSession? = null
    private var dark: Boolean? = null

    fun discover() {
        val root = root.get() ?: return
        val found = HashMap<View, Role>()
        val protectedRoot = HostBackgroundPages.protectedAncestor(root)
        val externalOwner = HostBackgroundPages.owner(root)?.let { it !== root } == true
        fun visit(view: View, depth: Int) {
            if (depth > 32 || protectedRoot || HostBackgroundPages.protected(view)) return
            if (view !== root && (externalOwner || HostBackgroundPages.pageRoot(view))) return
            if (view !is ViewGroup) return
            val name = name(view)
            val parentName = (view.parent as? View)?.let(::name)
            when {
                name == "mine_recycle" -> {
                    found[view] = Role.MINE
                    return
                }
                name == "search_discover_list" -> {
                    for (i in 0 until view.childCount) {
                        val section = view.getChildAt(i) as? ViewGroup ?: continue
                        if (hasChild(section, "title")) found[section] = Role.GROUP
                    }
                    return
                }
                name == "rv_messages" -> {
                    found[view] = Role.READING
                    for (i in 0 until view.childCount) {
                        val entry = view.getChildAt(i) as? ViewGroup ?: continue
                        if (hasChild(entry, "im_top_hint")) found[entry] = Role.GROUP
                    }
                    return
                }
                parentName == "list_container" && (view.parent as View).id == android.R.id.list_container -> {
                    found[view] = Role.READING
                    return
                }
            }
            // 只进入页面容器及 ViewPager2；其他列表内已有视频、动态、评论等专用材质。
            if (recyclerTypes.matches(view.javaClass)) return
            for (i in 0 until view.childCount) visit(view.getChildAt(i), depth + 1)
        }
        visit(root, 0)
        for (view in targets.keys.toList()) if (view !in found) release(view)
        for ((view, role) in found) targets.getOrPut(view) { Target(role) }
    }

    fun apply(night: Boolean) {
        val root = root.get() ?: return
        if (targets.isEmpty()) return
        val style = if (night) darkStyle else lightStyle
        val palette = style.palette
        val changed = dark != night
        val active = session ?: LumenSurfaceSession(root.context, palette,
            LumenSurfaceSessionOptions(maxSurfaces = 12, pauseWhenWindowUnfocused = false)).also { session = it }
        if (changed) { active.updatePalette(palette); dark = night }
        for ((view, target) in targets) {
            if (!view.isShown) continue
            if (target.role == Role.MINE && view is ViewGroup) {
                val card = target.mine ?: HostMineReadingCard(view).also { target.mine = it }
                card.sync(night)
            }
            if (target.role == Role.GROUP || target.role == Role.MINE) {
                // 下拉刷新容器自行定位列表，间距放在其外层，避免列表 margin 被忽略。
                val spacingView = if (target.role == Role.MINE)
                    (view.parent as? View)?.takeIf { name(it) == "refresh_layout" } ?: view
                else view
                val params = spacingView.layoutParams as? ViewGroup.MarginLayoutParams
                val density = view.resources.displayMetrics.density
                val existingSpacing = target.spacing
                if (params != null && (existingSpacing?.params?.get() !== params || existingSpacing.density != density)) {
                    existingSpacing?.restore()
                    val topInset = if (target.role == Role.MINE)
                        ((12 * density).roundToInt() - params.topMargin).coerceAtLeast(0)
                    else (4 * density).roundToInt()
                    val bottomInset = if (target.role == Role.MINE) 0 else topInset
                    target.spacing = Spacing(spacingView, params, topInset, bottomInset, density)
                    // 个人中心只在整张列表卡片上方留白，内部各组不增加间距；保留宿主横向布局。
                    spacingView.setMargins(params.leftMargin, params.topMargin + topInset,
                        params.rightMargin, params.bottomMargin + bottomInset)
                }
            }
            val binding = active.ensure(view, if (target.role == Role.READING) style.reading else style.card)
            if (binding !== target.binding) {
                target.binding = binding
                HostMemoryPressureBridge.registerBinding(binding)
                val drawable = view.background
                target.drawable = drawable
                drawable?.let { owned[view] = it }
            }
        }
    }

    private fun release(view: View) {
        val target = targets.remove(view) ?: return
        if (owned[view] === target.drawable) owned.remove(view)
        target.binding?.close()
        target.binding = null
        target.drawable = null
        target.mine?.close()
        target.mine = null
        target.spacing?.restore()
        target.spacing = null
    }

    override fun close() {
        for (view in targets.keys.toList()) release(view)
        session?.close(); session = null; dark = null
    }

    private fun hasChild(view: ViewGroup, childName: String) =
        (0 until view.childCount).any { name(view.getChildAt(it)) == childName }

    private fun name(view: View) = HostViewResourceNames.name(view)

    private companion object {
        val lightStyle = Style(night = false)
        val darkStyle = Style(night = true)
    }
}
