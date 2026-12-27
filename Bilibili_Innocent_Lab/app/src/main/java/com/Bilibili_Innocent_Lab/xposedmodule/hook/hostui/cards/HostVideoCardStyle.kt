// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.cards

import android.graphics.Outline
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.util.SparseIntArray
import android.util.TypedValue
import com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.HostCardMaterial
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostRecyclerTypes
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostViewResourceNames
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostViewVisibility
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.TextView
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** 处理宿主 RecyclerView 视频条目及其不感兴趣反馈占位卡；不遍历 Activity 或播放器。 */
internal class HostVideoCardStyle(
    private val grid: HostVideoCardGridAccess?,
    private val host: HostVideoCardHostAccess,
    private val radiusDp: Int,
    private val onApplied: () -> Unit,
    private val onError: (Throwable) -> Unit,
    private val decorateCards: Boolean = true,
    private val background: com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.background.HostBackgroundController? = null,
    private val homeSpacing: HostHomeCardSpacingSpec = HostHomeCardSpacingSpec(),
    private val material: HostCardMaterial = HostCardMaterial.ORIGINAL
) {
    private class Cover(view: View) {
        val view = WeakReference(view)
        var width = -1
        var height = -1
        var nativeRadius = -1f
    }

    private class Panel(view: View) {
        val view = WeakReference(view)
        private var original: Drawable? = null
        private val materialOnly = view.javaClass.name == "com.bilibili.magicasakura.widgets.TintView"
        private var cleared = false
        fun blocks(shared: Boolean) = (!materialOnly || shared) && view.get()?.background != null
        fun clear(shared: Boolean) { if (!materialOnly || shared) view.get()?.let {
            if (it.background != null) { original = it.background; it.background = null; cleared = true }
        } }
        fun restore() {
            if (cleared) view.get()?.let { if (it.background == null) it.background = original }
            original = null
            cleared = false
        }
    }

    private class State(
        val childCount: Int,
        val covers: Array<Cover>,
        val info: WeakReference<View>?,
        val spacing: HostVideoCardSpacing,
        val feedback: Boolean,
        val livePanel: Boolean,
        val nativePanels: Array<Panel>
    ) : ViewOutlineProvider() {
        private var surfaceRef: WeakReference<Drawable>? = null
        var surfaceRadius = -1f
        var surfaceScope: WeakReference<HostVideoCardSurface.Scope>? = null
        var surfaceX = Float.NaN
        var surfaceY = Float.NaN
        val geometry = HostVideoCardGeometry()
        var decorated = false
        var color = 0
        var integratedCover = false

        fun surface(): Drawable? {
            val ref = surfaceRef ?: return null
            val current = ref.get()
            if (current == null) {
                surfaceRef = null
            }
            return current
        }

        fun setSurface(value: Drawable?) {
            surfaceRef = value?.let(::WeakReference)
        }

        fun updateGeometry(width: Int, height: Int, radius: Float): Boolean {
            return geometry.update(width, height, radius)
        }

        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, geometry.radius)
        }
    }

    // 值只弱引用子 View，避免 WeakHashMap 的值经 child.parent 反向持有 key。
    private val states = WeakHashMap<View, State>()
    private val homeRoots = WeakHashMap<View, Boolean>()

    fun markHome(root: View) { homeRoots[root] = true }

    private fun isInHome(root: View): Boolean {
        var current: View? = root
        while (current != null) {
            if (homeRoots.containsKey(current)) return true
            current = current.parent as? View
        }
        return false
    }
    private val excluded = WeakHashMap<View, Int>()
    private val listWatchers = WeakHashMap<ViewGroup, WeakReference<ListWatcher>>()
    private val resourceKinds = SparseIntArray()
    private val recyclerTypes = HostRecyclerTypes(maxEntries = MAX_RECYCLER_TYPES, maxDepth = 24, clearOnOverflow = true)

    init {
        synchronized(instancesLock) { instances[this] = Unit }
    }
    private val rowDecorations = android.graphics.Rect()
    private val coverNames = setOf("cover_layout", "cover", "video_cover", "iv_cover", "cover_image", "image_cover", "cover_container", "thumbnail", "pic", "ivCover")
    private val titleNames = setOf("title", "title_layout", "title_v2", "video_title", "tv_title", "tvTitle")
    private val coverOutline = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height,
                HostVideoCardStyleSpec.coverRadius(view.width, view.height, radiusDp, view.resources.displayMetrics.density))
        }
    }
    private val layoutListener = View.OnLayoutChangeListener { view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
        HostThreadGuard.run("host.card.layout") {
            // 滚动只改变位置，跳过所有查找、反射、遍历和轮廓重建。
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) safelyApply(view)
        }
    }
    private val attachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = HostThreadGuard.run("host.card.attach") { safelyApply(view) }
        override fun onViewDetachedFromWindow(view: View) = HostThreadGuard.run("host.card.detach") {
            states[view]?.let { state ->
                state.surfaceScope?.get()?.release(view)
                state.surfaceScope = null
                state.setSurface(null)
                state.nativePanels.forEach(Panel::restore)
            }
        }
    }

    /** 每帧每个列表只读一次宿主主题；平时仅比较缓存值，不扫描子树或重新测量。 */
    private inner class ListWatcher(parent: ViewGroup) : ViewTreeObserver.OnPreDrawListener,
        View.OnAttachStateChangeListener {
        private val parent = WeakReference(parent)
        private var observer: WeakReference<ViewTreeObserver>? = null
        private var surfaces: HostVideoCardSurface.Scope? = null
        private val visibleBounds = Rect()
        private var cachedColorNight: Boolean? = null
        private var cachedColorThemeKey: Int = 0
        private var cachedColor: Int = 0
        private var colorReadAt: Long = 0L

        fun surfaceScope(night: Boolean, context: android.content.Context): HostVideoCardSurface.Scope? {
            val list = parent.get() ?: return null
            // 仅加载宿主资源的 Context 没有应用生命周期，Fluent 的系统服务需要真实应用。
            if (context.applicationContext == null) return null
            return (surfaces ?: HostVideoCardSurface.Scope(list, night, context, material).also { surfaces = it })
                .also { it.refresh(night) }
        }

        fun start() {
            val current = parent.get()?.viewTreeObserver ?: return
            if (!current.isAlive || observer?.get() === current) return
            stop()
            current.addOnPreDrawListener(this)
            observer = WeakReference(current)
        }

        private fun stop() {
            observer?.get()?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
            observer = null
        }

        override fun onViewAttachedToWindow(view: View) = HostThreadGuard.run("host.card.list.attach") { start() }
        override fun onViewDetachedFromWindow(view: View) = HostThreadGuard.run("host.card.list.detach") {
            stop()
            cachedColorNight = null
            cachedColorThemeKey = 0
            colorReadAt = 0L
            surfaces?.close()
            surfaces = null
            view.removeOnAttachStateChangeListener(this)
            if (view is ViewGroup && listWatchers[view]?.get() === this) {
                listWatchers.remove(view)
            }
        }

        override fun onPreDraw(): Boolean = HostThreadGuard.call("host.card.list.predraw", true) {
            val list = parent.get() ?: return@call true
            if (!HostViewVisibility.visible(list, visibleBounds) || isInPlayer(list)) return@call true
            val night = host.isNight(list.context)
            background?.apply(list, night)
            if (!decorateCards) return@call true
            surfaces?.refresh(night)
            val now = safeUptimeMs()
            val config = list.context.resources?.configuration
            val themeKey = (config?.uiMode ?: 0) * 31 + System.identityHashCode(list.context.theme)
            val color = if (now > 0L && cachedColorNight == night && cachedColorThemeKey == themeKey &&
                colorReadAt > 0L && now >= colorReadAt && now - colorReadAt < COLOR_CACHE_TTL_MS
            ) {
                cachedColor
            } else {
                HostVideoCardSurface.color(night, list.context).also {
                    cachedColorNight = night
                    cachedColorThemeKey = themeKey
                    cachedColor = it
                    colorReadAt = now
                }
            }
            // 宿主换肤可能同时替换列表背景和卡片背景，当前帧绘制前一并恢复。
            for (i in 0 until list.childCount) {
                val root = list.getChildAt(i) as? ViewGroup ?: continue
                val state = states[root] ?: continue
                if (!state.decorated) continue
                if (state.surfaceX != root.x || state.surfaceY != root.y) {
                    state.surfaceX = root.x
                    state.surfaceY = root.y
                    surfaces?.positionChanged(root)
                }
                val expectedSurface = state.surface()
                var changed = state.surfaceScope?.get() !== surfaces || state.color != color ||
                    expectedSurface == null || root.background !== expectedSurface ||
                    root.outlineProvider !== state || !root.clipToOutline
                if (!changed) changed = state.nativePanels.any { it.blocks(material.usesSharedField) }
                if (!changed) for (cached in state.covers) {
                    val cover = cached.view.get() ?: continue
                    val outline = if (state.integratedCover) ViewOutlineProvider.BOUNDS else coverOutline
                    if (cover.outlineProvider !== outline || cover.clipToOutline == state.integratedCover ||
                        cover.width != cached.width || cover.height != cached.height) {
                        changed = true
                        break
                    }
                }
                if (changed) safelyApply(root, night)
            }
            true
        }
    }

    fun replacesSeparators(list: ViewGroup): Boolean {
        if (!decorateCards || isInPlayer(list)) return false
        for (index in 0 until list.childCount) {
            val child = list.getChildAt(index)
            val state = states[child] ?: continue
            val expectedSurface = state.surface()
            if (state.decorated && expectedSurface != null && child.background === expectedSurface) return true
        }
        return false
    }

    fun bind(root: View, feedback: Boolean = false) {
        if (root !is ViewGroup) return
        if (isInPlayer(root)) return
        var state = states[root]
        if (state == null || state.feedback != feedback || state.childCount != root.childCount || !coversBelongTo(root, state)) {
            if (!feedback && state == null && excluded[root] == root.childCount) return
            val discovered = discover(root, state?.spacing, feedback)
            if (discovered == null) {
                excluded[root] = root.childCount
                return
            }
            if (state == null && (decorateCards || background != null)) {
                root.addOnLayoutChangeListener(layoutListener)
                root.addOnAttachStateChangeListener(attachListener)
            }
            state?.surfaceScope?.get()?.release(root)
            state?.surfaceScope = null
            state?.setSurface(null)
            state?.nativePanels?.forEach(Panel::restore)
            state = discovered
            states[root] = state
            excluded.remove(root)
        }
        // 字号和封面信息留白在绑定/首次测量前设置，布局回调不再修改 LayoutParams。
        if (decorateCards) {
            configureInfo(root, state)
            // 历史等横向条目的封面原本贴着透明条目边缘；卡片化后补齐内侧留白。
            val cover = state.covers.singleOrNull()?.view?.get()
            val params = cover?.layoutParams as? ViewGroup.MarginLayoutParams
            if (root.layoutParams?.width == ViewGroup.LayoutParams.MATCH_PARENT &&
                cover?.parent === root && params != null && params.width > 0 && params.leftMargin == 0) {
                val inset = (10f * root.resources.displayMetrics.density).toInt()
                if (root.paddingLeft < inset) root.setPadding(inset, root.paddingTop, root.paddingRight, root.paddingBottom)
            }
        }
        safelyApply(root)
    }

    private fun coversBelongTo(root: ViewGroup, state: State): Boolean {
        for (cached in state.covers) {
            var parent = cached.view.get()?.parent ?: return false
            var found = false
            for (depth in 0..10) {
                if (parent === root) { found = true; break }
                parent = parent.parent ?: break
            }
            if (!found) return false
        }
        return true
    }

    /** GridLayoutManager 已分配 span、尚未测量子项时调用；不发送 requestLayout。 */
    fun prepareMeasurement(manager: Any, root: View) {
        if (!decorateCards && !homeSpacing.enabled) return
        val state = states[root] ?: return
        if (isInPlayer(root)) return
        if (state.livePanel && !isInLiveHome(root)) return
        val params = root.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val span = grid?.spacingSpan(manager, params) ?: -1
        val spacing = state.spacing
        val custom = homeSpacing.enabled && isInHome(root)
        // 直接更新已被宿主持有的参数，原测量流程一次得到正确尺寸。
        val parent = root.parent as? View
        rowDecorations.setEmpty()
        if (span == 2 || custom) grid?.decorations(manager, root, rowDecorations)
        val density = root.resources.displayMetrics.density
        val left = spacing.left(if (decorateCards) span else -1, (parent?.paddingLeft ?: 0) + rowDecorations.left)
        val right = spacing.right(if (decorateCards) span else -1, (parent?.paddingRight ?: 0) + rowDecorations.right)
        val top = spacing.top(if (decorateCards) span else -1)
        val bottom = spacing.bottom(if (decorateCards) span else -1)
        params.setMargins(
            if (custom) homeSpacing.horizontalMargin(span, true, parent?.paddingLeft ?: 0, rowDecorations.left, density) ?: left else left,
            if (custom) homeSpacing.verticalMargin(span, true, rowDecorations.top, density) ?: top else top,
            if (custom) homeSpacing.horizontalMargin(span, false, parent?.paddingRight ?: 0, rowDecorations.right, density) ?: right else right,
            if (custom) homeSpacing.verticalMargin(span, false, rowDecorations.bottom, density) ?: bottom else bottom)
        if (custom && span in 0..3) onApplied()
    }

    private fun discover(root: ViewGroup, previousSpacing: HostVideoCardSpacing?, feedback: Boolean): State? {
        val covers = ArrayList<Cover>(1)
        var hasTitle = false
        var playerContent = false
        var info: WeakReference<View>? = null
        var liveInfo: View? = null
        var livePanel = root.javaClass.name == "tv.danmaku.bili.widget.RoundRectFrameLayout"
        val panels = ArrayList<View>()
        fun visit(view: View, depth: Int) {
            if (depth > 10 || depth > 0 && isRecycler(view.javaClass)) return
            // 首页信息区的纯背景 TintView 会完全遮住整卡亚克力；普通卡常无 id，直播卡使用 bottom_background。
            if (depth == 1 && view.javaClass.name == "com.bilibili.magicasakura.widgets.TintView" &&
                (view.id == View.NO_ID || resourceName(view) == "bottom_background")) panels += view
            when (resourceName(view)) {
                "bottomContaner", "title_area" -> liveInfo = view
                "ivCover", "inline_area" -> livePanel = true
                "home_head_layout" -> { livePanel = true; liveInfo = view }
            }
            when (resourceKind(view)) {
                PLAYER -> { playerContent = true; return }
                COVER -> if (view is ImageView || view is ViewGroup) {
                    covers += Cover(view)
                    return // 容器统一裁切图片、渐变和角标。
                }
                TITLE -> if (view is TextView || view is ViewGroup) hasTitle = true
                INFO -> if (depth == 1) info = WeakReference(view)
            }
            if (view is ViewGroup) for (i in 0 until view.childCount) visit(view.getChildAt(i), depth + 1)
        }
        // 占位卡保留整卡裁切、柔影与双列留白，不修改反馈内容的内部布局。
        if (!feedback) visit(root, 0)
        if (playerContent || !feedback && (!hasTitle || covers.isEmpty() && !livePanel)) return null
        val params = root.layoutParams as? ViewGroup.MarginLayoutParams
        val spacing = previousSpacing ?: HostVideoCardSpacing(params?.leftMargin ?: 0,
            params?.topMargin ?: 0, params?.rightMargin ?: 0, params?.bottomMargin ?: 0,
            root.resources.displayMetrics.density)
        if (livePanel) liveInfo?.let(panels::add)
        return State(root.childCount, covers.toTypedArray(), info, spacing, feedback, livePanel,
            panels.distinct().map(::Panel).toTypedArray())
    }

    private fun configureInfo(root: ViewGroup, state: State) {
        val child = state.info?.get() ?: return
        val params = child.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val density = root.resources.displayMetrics.density
        val inset = (12f * density).toInt()
        val bottom = (9f * density).toInt()
        if (params.leftMargin != inset || params.rightMargin != inset || params.bottomMargin < bottom) {
            params.leftMargin = inset
            params.rightMargin = inset
            params.bottomMargin = maxOf(params.bottomMargin, bottom)
            child.layoutParams = params
        }
        if (child is ViewGroup) for (i in 0 until child.childCount) {
            val text = child.getChildAt(i) as? TextView ?: continue
            val target = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10f, text.resources.displayMetrics)
            if (text.textSize != target) text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            // 图标独立保持原来的 9sp 尺寸，调整字号时不再一起改变图标。
            val iconTarget = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 9f, text.resources.displayMetrics)
            val icons = text.compoundDrawables
            var iconsChanged = false
            for (icon in icons) {
                if (icon == null) continue
                val width = icon.bounds.width()
                val height = icon.bounds.height()
                val size = maxOf(width, height)
                if (size <= iconTarget || size <= 0) continue
                val scale = iconTarget / size
                icon.setBounds(0, 0, (width * scale).toInt().coerceAtLeast(1),
                    (height * scale).toInt().coerceAtLeast(1))
                iconsChanged = true
            }
            if (iconsChanged) text.setCompoundDrawables(icons[0], icons[1], icons[2], icons[3])
        }
    }

    private fun safelyApply(view: View, night: Boolean? = null) {
        if (!decorateCards && background == null) return
        val root = view as? ViewGroup ?: return
        val state = states[root] ?: return
        runCatching { apply(root, state, night) }.onFailure(onError)
    }

    private fun apply(root: ViewGroup, state: State, nightOverride: Boolean?) {
        val parent = root.parent as? ViewGroup ?: return
        if (!isRecycler(parent.javaClass)) return
        if (isInPlayer(parent)) return
        if (state.livePanel && !isInLiveHome(root)) return
        val night = nightOverride ?: host.isNight(root.context)
        background?.apply(parent, night)
        watch(parent)
        if (!decorateCards) return
        var count = 0
        var single: View? = null
        for (cached in state.covers) {
            val cover = cached.view.get() ?: continue
            // 不改变 Story 竖屏播放器或全屏媒体容器。
            if (cover.width <= 0 || cover.height <= 0 || !state.livePanel && cover.height >= parent.height * 0.7f) continue
            count++
            single = cover
        }
        if (count == 0 && !state.feedback && !state.livePanel) return
        // 贴满卡片顶部的封面由整个卡片统一裁切，底边保持直线，避免圆角切出异色缺口。
        val integrated = count == 1 && single != null && integratedCover(root, single)
        state.integratedCover = integrated
        for (cached in state.covers) {
            val cover = cached.view.get() ?: continue
            if (cover.width <= 0 || cover.height <= 0 || !state.livePanel && cover.height >= parent.height * 0.7f) continue
            val resized = cached.width != cover.width || cached.height != cover.height
            cached.width = cover.width
            cached.height = cover.height
            val outline = if (integrated) ViewOutlineProvider.BOUNDS else coverOutline
            val replaced = cover.outlineProvider !== outline
            val nativeRadius = if (integrated) 0f else HostVideoCardStyleSpec.coverRadius(
                cover.width, cover.height, radiusDp, cover.resources.displayMetrics.density)
            if (cached.nativeRadius != nativeRadius || replaced) {
                host.setCoverRadius(cover, nativeRadius)
                cached.nativeRadius = nativeRadius
            }
            if (cover.outlineProvider !== outline) cover.outlineProvider = outline
            if (cover.clipToOutline == integrated) cover.clipToOutline = !integrated
            if (resized && !replaced) cover.invalidateOutline()
        }
        val density = root.resources.displayMetrics.density
        val radius = if (integrated)
            HostVideoCardStyleSpec.coverRadius(single.width, single.height, radiusDp, density)
            else HostVideoCardStyleSpec.cardRadius(root.width, root.height, radiusDp, density)
        val resized = state.updateGeometry(root.width, root.height, radius)
        val color = HostVideoCardSurface.color(night, root.context)
        val scope = if (material.usesSharedField) listWatchers[parent]?.get()?.surfaceScope(night, root.context) ?: return else null
        var activeSurface = state.surface()
        if (state.surfaceScope?.get() !== scope || activeSurface == null || root.background !== activeSurface ||
            state.surfaceRadius != radius || state.color != color) {
            if (state.surfaceScope?.get() !== scope) state.surfaceScope?.get()?.release(root)
            val surface = if (scope != null) scope.apply(root, radius)
                else HostVideoCardSurface.create(root, radius, night) ?: return
            state.surfaceScope = scope?.let(::WeakReference)
            state.color = color
            state.surfaceRadius = radius
            state.setSurface(surface)
            activeSurface = surface
        }
        if (!state.decorated) {
            if (!material.usesSharedField) HostVideoCardShadow.apply(root)
            state.decorated = true
            onApplied()
        }
        if (root.background !== activeSurface) root.background = activeSurface
        // 信息区保留宿主约束和点击目标，背景由整卡统一承载，换肤后也不会重新出现方形底板。
        state.nativePanels.forEach { it.clear(material.usesSharedField) }
        val replaced = root.outlineProvider !== state
        if (replaced) root.outlineProvider = state
        // 引擎背景、裁切与平台柔影共用半径。
        if (!root.clipToOutline) root.clipToOutline = true
        if (parent.clipChildren) parent.clipChildren = false
        if (resized && !replaced) root.invalidateOutline()
    }

    private fun watch(parent: ViewGroup) {
        if (listWatchers[parent]?.get() == null) {
            val watcher = ListWatcher(parent)
            listWatchers[parent] = WeakReference(watcher)
            parent.addOnAttachStateChangeListener(watcher)
            if (parent.isAttachedToWindow) watcher.start()
        }
    }
    private fun resourceKind(view: View): Int {
        // Story 条目在 bind 时可能还没挂到页面，先由子树中的播放器/控制器类识别。
        if (view.javaClass.name.startsWith("com.bilibili.video.story.")) return PLAYER
        val id = view.id
        if (id == View.NO_ID) return OTHER
        val cached = resourceKinds.get(id, -1)
        if (cached >= 0) return cached
        val name = HostViewResourceNames.name(view)
        val kind = when {
            // 结束页卡片在 bind 时可能尚未挂到播放器；其进度占位 ViewStub 可提前识别。
            name == "endpage_progess_root" || name == "endpage_progress_root" ||
                name == "video_container" || name == "video_area" || name == "control_container" ||
                name == "story_activity_root" || name == "story_fragment_root" || name == "story_list_item_container" ||
                name == "story_list_item_controller" || name == "story_list_item_controller_image" || name == "story_landscape" ||
                name == "recycler_top_car" || name == "shortcut_video_view" -> PLAYER
            name in coverNames -> COVER
            name in titleNames -> TITLE
            name == "cover_bottom_info_container" -> INFO
            else -> OTHER
        }
        if (resourceKinds.size() >= MAX_RESOURCE_KINDS) resourceKinds.clear()
        resourceKinds.put(id, kind)
        return kind
    }

    private fun resourceName(view: View): String = HostViewResourceNames.name(view)

    private fun isInLiveHome(view: View): Boolean {
        var node: View? = view
        while (node != null) {
            if (resourceName(node) == "liveTabContainer") return true
            node = node.parent as? View
        }
        return false
    }

    private fun integratedCover(root: ViewGroup, cover: View): Boolean {
        var node = cover
        var left = cover.left
        var top = cover.top
        while (node.parent !== root) {
            node = node.parent as? View ?: return false
            left += node.left
            top += node.top
        }
        val tolerance = (2 * root.resources.displayMetrics.density).toInt()
        return left in 0..tolerance && top in 0..tolerance &&
            root.width - cover.width in 0..tolerance
    }

    /** 播放器结束页采用固定深色背景/浅色标题，不能套用页面卡片的主题表面。 */
    private fun isInPlayer(view: View): Boolean {
        var current: View? = view
        while (current != null) {
            if (resourceKind(current) == PLAYER ||
                current.javaClass.name == "tv.danmaku.biliplayerimpl.controlcontainer.ControlContainer") return true
            current = current.parent as? View
        }
        return false
    }

    private fun isRecycler(type: Class<*>): Boolean = recyclerTypes.matches(type)

    fun trimCaches() {
        resourceKinds.clear()
        recyclerTypes.clear()
        val stateIterator = states.entries.iterator()
        while (stateIterator.hasNext()) {
            val (view, state) = stateIterator.next()
            val liveSurface = state.surface()
            val liveScope = state.surfaceScope?.get()
            if (liveSurface == null && liveScope == null) {
                state.surfaceScope = null
            }
            if (!view.isAttachedToWindow && state.decorated && liveSurface == null) {
                state.surfaceScope?.get()?.release(view)
                state.surfaceScope = null
                state.setSurface(null)
            }
        }
        val watcherIterator = listWatchers.entries.iterator()
        while (watcherIterator.hasNext()) {
            if (watcherIterator.next().value.get() == null) watcherIterator.remove()
        }
    }

    companion object {
        private const val OTHER = 0
        private const val COVER = 1
        private const val TITLE = 2
        private const val INFO = 3
        private const val PLAYER = 4
        private const val MAX_RESOURCE_KINDS = 256
        private const val MAX_RECYCLER_TYPES = 128
        private const val COLOR_CACHE_TTL_MS = 250L
        @Volatile
        private var clockAvailable = true

        private fun safeUptimeMs(): Long {
            if (!clockAvailable) return 0L
            return try {
                SystemClock.uptimeMillis()
            } catch (_: Throwable) {
                clockAvailable = false
                0L
            }
        }

        private val instancesLock = Any()
        private val instances = WeakHashMap<HostVideoCardStyle, Unit>()

        fun trimAllCaches() {
            val snapshot = synchronized(instancesLock) { instances.keys.toList() }
            snapshot.forEach { it.trimCaches() }
        }
    }
}
