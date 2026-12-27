// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.background

import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.Drawable
import android.graphics.Rect
import android.content.res.ColorStateList
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.SurfaceView
import android.view.TextureView
import android.webkit.WebView
import android.widget.ImageView
import android.widget.TextView
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.cards.HostVideoCardHostAccess
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.BoundedClassCache
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostRecyclerTypes
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostSystemBarsAppearance
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostViewResourceNames
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostViewVisibility
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** 布局变化时发现页面容器和当前可见行；滚动帧复用弱引用，媒体子树保持原样。 */
internal class HostBackgroundPages(
    private val background: HostBackgroundController,
    private val host: HostVideoCardHostAccess,
    private val onError: (Throwable) -> Unit
) {
    // 弱持有 Page：活跃页面由 root.addOnAttachStateChangeListener(page) 强持有；
    // 避免 Page 内部 session/Context 反向强引 root 导致未 detach 的 ViewGroup/Activity 永久泄漏。
    private val pages = WeakHashMap<ViewGroup, WeakReference<Page>>()
    private val detailBackgrounds: MutableMap<View, Drawable> = WeakDrawableMap()
    private val recyclerTypes = HostRecyclerTypes(excludeViewPager2 = true, maxDepth = 24)
    private val materialFills = BoundedClassCache.forReflection<Pair<java.lang.reflect.Method, java.lang.reflect.Method>>(
        maxEntries = 32,
        tag = "host.background.material_fills"
    )
    private var layoutManagerGetters: BoundedClassCache<java.lang.reflect.Method>? = null
    private var canScrollVerticalMethods: BoundedClassCache<java.lang.reflect.Method>? = null
    private val visiblePageBounds = Rect()
    private var systemClockAvailable = true
    val requiresNight: Boolean get() = background.requiresNight

    private fun safeUptimeMs(): Long {
        if (!systemClockAvailable) return 0L
        return try {
            SystemClock.uptimeMillis()
        } catch (_: Throwable) {
            systemClockAvailable = false
            0L
        }
    }

    /** 仅缓存可完整比较颜色/圆角/形状的纯色与渐变 Drawable；复合或自定义背景不跳过检测以防原地变色漏清。 */
    private class CheckedBg(
        drawable: Drawable,
        val color: Int,
        val extra: Int,
        val shape: Int,
        val cornerRadius: Float,
        val cornerRadiiHash: Int,
        val stateful: Boolean,
        val width: Int,
        val height: Int,
        val clickable: Boolean,
        val pageWidth: Int,
        val pageHeight: Int
    ) {
        val drawable = WeakReference(drawable)
        fun matches(
            current: Drawable,
            currentColor: Int,
            currentExtra: Int,
            currentShape: Int,
            currentCornerRadius: Float,
            currentCornerRadiiHash: Int,
            currentStateful: Boolean,
            currentWidth: Int,
            currentHeight: Int,
            currentClickable: Boolean,
            currentPageWidth: Int,
            currentPageHeight: Int
        ): Boolean = drawable.get() === current &&
            color == currentColor &&
            extra == currentExtra &&
            shape == currentShape &&
            cornerRadius == currentCornerRadius &&
            cornerRadiiHash == currentCornerRadiiHash &&
            stateful == currentStateful &&
            width == currentWidth &&
            height == currentHeight &&
            clickable == currentClickable &&
            pageWidth == currentPageWidth &&
            pageHeight == currentPageHeight
    }

    fun dispose() {
        pages.values.mapNotNull { it.get() }.forEach(Page::dispose)
        pages.clear()
        detailBackgrounds.clear()
        materialFills.close()
        layoutManagerGetters?.close()
        layoutManagerGetters = null
        canScrollVerticalMethods?.close()
        canScrollVerticalMethods = null
        recyclerTypes.clear()
    }

    fun attach(root: ViewGroup, kind: HostBackgroundPagePolicy.Kind, window: Window? = null) {
        if (protected(root) || HostDetailFloatLayers.contains(root)) return
        val owner = owner(root)
        if (owner === root || owner != null && kinds[owner] != HostBackgroundPagePolicy.Kind.NATIVE && kind != HostBackgroundPagePolicy.Kind.COMMENT) return
        // 内容 Layer 与外层评论 Fragment 属于同一面板，不能在标题栏下面重启壁纸。
        if (kind == HostBackgroundPagePolicy.Kind.COMMENT && owner != null && kinds[owner] == kind) return
        // 子 Fragment 可能比父页面先完成创建；整页接入后只保留一个壁纸原点。
        for (child in pages.keys.toList()) {
            var parent = child.parent as? View
            while (parent != null && parent !== root) parent = parent.parent as? View
            if (parent === root) {
                // 通用窗口不能吞掉首页/Compose/动态的专用处理；独立评论弹层保留页面边界。
                if (kind == HostBackgroundPagePolicy.Kind.NATIVE || kind != HostBackgroundPagePolicy.Kind.COMMENT && kinds[child] == HostBackgroundPagePolicy.Kind.COMMENT) continue
                pages.remove(child)?.get()?.dispose()
                kinds.remove(child)
                background.release(child)
            }
        }
        pages.remove(root)?.get()?.dispose()
        kinds[root] = kind
        val page = Page(root, kind, window)
        pages[root] = WeakReference(page)
        for (existing in pages.values) existing.get()?.invalidate()
        root.addOnAttachStateChangeListener(page)
        if (root.isAttachedToWindow) page.start()
    }

    fun attachHomeList(list: ViewGroup) {
        if (kind(list)?.let { it != HostBackgroundPagePolicy.Kind.NATIVE } == true || name(list) !in listNames || !recycler(list)) return
        var node = list.parent as? View
        var home = false
        while (node != null) {
            val id = name(node)
            if (id in protectedNames || node.javaClass.name.contains("Player") || node.javaClass.name.contains("ControlContainer")) return
            if (id == "primary_multi_page_layout") home = true
            node = node.parent as? View
        }
        if (!home) return
        if (vertical(list) == true) attach(list, HostBackgroundPagePolicy.Kind.FEED)
    }

    fun scroll(list: ViewGroup, dy: Int): Boolean {
        var node: View? = list
        while (node != null) {
            val page = pages[node]?.get()
            if (page != null) return page.scroll(list, dy)
            node = node.parent as? View
        }
        return false
    }

    private fun updateDetailWallpaper(panel: ViewGroup): Boolean {
        // 图文评论位于正文之后，继承正文已经滚过的距离；视频左右标签则各自从零开始。
        val opus = kinds[panel] == HostBackgroundPagePolicy.Kind.OPUS
        val baseOffset = if (opus) pages[panel]?.get()?.wallpaperOffset(includeHidden = true) ?: 0L else 0L
        var weightedOffset = 0.0
        var visibleWidth = 0L
        for ((root, pageRef) in pages) {
            val page = pageRef.get() ?: continue
            if (sharedWallpaperOwner(root) !== panel || !root.isShown || !root.getGlobalVisibleRect(visiblePageBounds)) continue
            val offset = page.wallpaperOffset() ?: continue
            val width = visiblePageBounds.width()
            weightedOffset += offset.toDouble() * width
            visibleWidth += width
        }
        // 左右滑动时两个标签都可见，按可见宽度连续过渡，避免最后一个回调抢走顶栏原点。
        if (visibleWidth > 0) {
            background.pageOffset(panel, baseOffset + kotlin.math.round(weightedOffset / visibleWidth).toLong())
            return true
        } else if (opus) {
            background.pageOffset(panel, baseOffset)
            return true
        }
        return false
    }

    private fun recycler(view: View): Boolean = recyclerTypes.matches(view.javaClass)

    private fun name(view: View) = HostViewResourceNames.name(view)

    private fun vertical(list: ViewGroup): Boolean? {
        val managerCache = layoutManagerGetters ?: BoundedClassCache.forReflection<java.lang.reflect.Method>(
            maxEntries = 32,
            tag = "host.background.layout_manager"
        ).also { layoutManagerGetters = it }
        val getManager = managerCache.getOrPutNullable(list.javaClass) { clazz ->
            KavaMemberLookup.inheritedMethodOrNull(clazz, "getLayoutManager")
        } ?: return null
        val manager = getManager.invoke(list) ?: return null
        val scrollCache = canScrollVerticalMethods ?: BoundedClassCache.forReflection<java.lang.reflect.Method>(
            maxEntries = 32,
            tag = "host.background.can_scroll_vertical"
        ).also { canScrollVerticalMethods = it }
        val canScroll = scrollCache.getOrPutNullable(manager.javaClass) { clazz ->
            KavaMemberLookup.inheritedMethodOrNull(clazz, "canScrollVertically")
        } ?: return null
        return canScroll.invoke(manager) as? Boolean
    }

    private fun media(view: View, depth: Int = 0): Boolean {
        if (protected(view)) return true
        if (depth >= 6 || view !is ViewGroup) return false
        for (i in 0 until view.childCount) if (media(view.getChildAt(i), depth + 1)) return true
        return false
    }

    private inner class Page(root: ViewGroup, private val kind: HostBackgroundPagePolicy.Kind, window: Window?) :
        View.OnAttachStateChangeListener, ViewTreeObserver.OnGlobalLayoutListener, ViewTreeObserver.OnPreDrawListener {
        private val root = WeakReference(root)
        private var observer: WeakReference<ViewTreeObserver>? = null
        private var structuralDirty = true
        private var layoutDirty = false
        private var lastDiscoverUptimeMs = 0L
        private var lastScrollUptimeMs = 0L
        private var lastRootWidth = -1
        private var lastRootHeight = -1
        private var trailingDiscoverPosted = false
        private var prepared = false
        private val visibleBounds = Rect()
        private var containers = emptyList<WeakReference<View>>()
        private var lists = emptyList<WeakReference<ViewGroup>>()
        private var texts = emptyList<WeakReference<TextView>>()
        private val textContrast = HostWallpaperText()
        private val positions = WeakHashMap<ViewGroup, Position>()
        private var checkedBackgrounds: WeakHashMap<View, CheckedBg>? = null
        private var trailingDiscover: Runnable? = null
        private var activeList: WeakReference<ViewGroup>? = null
        private val window = WeakReference(window)
        private val wallpaperSystemBars = background.requiresNight || window?.context?.javaClass?.name == HostBackgroundPagePolicy.SIDE_CENTER_ACTIVITY
        private var sideCenter: WeakReference<View>? = null
        private var windowBackground = WeakReference<Drawable>(null)
        private val detailSurfaces = if (kind == HostBackgroundPagePolicy.Kind.NATIVE && videoPanel(root) ||
            kind == HostBackgroundPagePolicy.Kind.COMMENT)
            HostDetailSurfaces(root, detailBackgrounds) else null
        private var opusChrome: HostOpusChrome? = null
        private var detailToolbarTransition: HostDetailToolbarTransition? = null
        private val pageChrome = if (kind == HostBackgroundPagePolicy.Kind.NATIVE || kind == HostBackgroundPagePolicy.Kind.DYNAMIC)
            HostPageChrome(root, detailBackgrounds) else null
        private val readingSurfaces = if (kind == HostBackgroundPagePolicy.Kind.NATIVE)
            HostReadingSurfaces(root, detailBackgrounds) else null
        private var mediaWindow = window?.context?.let { context ->
            HostBackgroundPagePolicy.mediaDetailActivity(generateSequence(context.javaClass as Class<*>?) { it.superclass }
                .map { it.name }.toList())
        } == true
        private val wholePage = kind != HostBackgroundPagePolicy.Kind.FEED && kind != HostBackgroundPagePolicy.Kind.LIVE
        private val nativeContainers = kind == HostBackgroundPagePolicy.Kind.NATIVE || kind == HostBackgroundPagePolicy.Kind.COMMENT ||
            kind == HostBackgroundPagePolicy.Kind.OPUS

        fun invalidate() { structuralDirty = true }

        private fun ensureCheckedBackgrounds(): WeakHashMap<View, CheckedBg> =
            checkedBackgrounds ?: WeakHashMap<View, CheckedBg>().also { checkedBackgrounds = it }

        private fun scheduleTrailingDiscover(page: ViewGroup, delayMs: Long) {
            if (trailingDiscoverPosted) return
            trailingDiscoverPosted = true
            val task = trailingDiscover ?: HostThreadGuard.runnable("host.background.page.trailing_discover") {
                trailingDiscoverPosted = false
                val current = root.get()?.takeIf { it.isAttachedToWindow && it.isShown } ?: return@runnable
                if (!structuralDirty && !layoutDirty) return@runnable
                HostViewResourceNames.inPass {
                    runCatching { discover(current) }.onFailure(onError)
                }
            }.also { trailingDiscover = it }
            page.postOnAnimationDelayed(task, delayMs.coerceAtLeast(1L))
        }

        private inner class Position(list: ViewGroup) {
            val top = HostBackgroundListPosition(list.javaClass)
            var offset = 0L
            var mayBeAtTop = true
            var lastScrollDownAtMs = 0L
            val topCheckGate = HostBackgroundScrollPolicy.ListTopCheckGate()
        }

        private val visibleListBounds = android.graphics.Rect()

        private fun visible(list: ViewGroup) = list.isShown && list.getGlobalVisibleRect(visibleListBounds)

        private fun position(list: ViewGroup) = positions.getOrPut(list) { Position(list) }.also {
            val childCount = list.childCount
            val firstChild = if (childCount > 0) list.getChildAt(0) else null
            val firstChildTop = firstChild?.top ?: 0
            val firstChildId = System.identityHashCode(firstChild)
            if (it.topCheckGate.shouldCheck(
                    offset = it.offset,
                    mayBeAtTop = it.mayBeAtTop,
                    lastScrollDownUptimeMs = it.lastScrollDownAtMs,
                    nowUptimeMs = safeUptimeMs(),
                    childCount = childCount,
                    firstChildTop = firstChildTop,
                    firstChildIdentity = firstChildId
                )
            ) {
                if (it.top.isAtTop(list)) {
                    it.offset = 0L
                    it.mayBeAtTop = true
                    it.topCheckGate.reset()
                } else {
                    it.topCheckGate.recordNotAtTop(
                        offset = it.offset,
                        childCount = childCount,
                        firstChildTop = firstChildTop,
                        firstChildIdentity = firstChildId
                    )
                }
            }
        }

        fun wallpaperOffset(includeHidden: Boolean = false): Long? {
            val page = root.get() ?: return null
            if (structuralDirty || layoutDirty || lists.isEmpty()) {
                discover(page)
            }
            val list = activeList?.get()?.takeIf { owner(it) === page && (includeHidden || visible(it)) }
                ?: lists.firstNotNullOfOrNull { it.get()?.takeIf { list -> owner(list) === page && (includeHidden || visible(list)) } }
            return list?.let { position(it).offset }
        }

        fun start() {
            val tree = root.get()?.viewTreeObserver ?: return
            if (!tree.isAlive || observer?.get() === tree) return
            stop()
            tree.addOnGlobalLayoutListener(this)
            tree.addOnPreDrawListener(this)
            observer = WeakReference(tree)
            structuralDirty = true
        }

        private fun stop() {
            if (trailingDiscoverPosted) {
                trailingDiscoverPosted = false
                trailingDiscover?.let { root.get()?.removeCallbacks(it) }
            }
            observer?.get()?.takeIf { it.isAlive }?.let {
                it.removeOnGlobalLayoutListener(this)
                it.removeOnPreDrawListener(this)
            }
            observer = null
            detailSurfaces?.detach()
            detailToolbarTransition?.close(); detailToolbarTransition = null
            opusChrome?.close(); opusChrome = null
            pageChrome?.close()
            readingSurfaces?.close()
            textContrast.restore()
        }

        fun dispose() {
            stop()
            root.get()?.let {
                it.removeOnAttachStateChangeListener(this)
                if (pages[it]?.get() === this) {
                    pages.remove(it)
                    kinds.remove(it)
                }
            }
            positions.clear()
            checkedBackgrounds?.clear()
            activeList = null
            containers = emptyList()
            lists = emptyList()
            texts = emptyList()
            sideCenter = null
            windowBackground = WeakReference(null)
        }

        override fun onViewAttachedToWindow(view: View) = HostThreadGuard.run("host.background.page.attach") { start() }
        override fun onViewDetachedFromWindow(view: View) = HostThreadGuard.run("host.background.page.detach") { stop() }
        override fun onGlobalLayout() = HostThreadGuard.run("host.background.page.layout") { layoutDirty = true }

        private fun discover(root: ViewGroup) {
            val nextContainers = ArrayList<WeakReference<View>>()
            val nextLists = ArrayList<WeakReference<ViewGroup>>()
            val nextTexts = ArrayList<WeakReference<TextView>>()
            val maxDepth = if (nativeContainers) 32 else 12
            fun visit(node: View, depth: Int) {
                if (depth > maxDepth) return
                if (node !== root && kinds.containsKey(node)) return
                // 标签末端的操作按钮也用页面底色；图片控件只登记背景，不触及图标内容。
                if (nativeContainers && tabActionSurface(node)) nextContainers += WeakReference(node)
                if (node is ImageView) return
                if (node is TextView) {
                    nextTexts += WeakReference(node)
                    return
                }
                val id = name(node)
                if (id == "sidecenter_layout") sideCenter = WeakReference(node)
                if (protected(node)) return
                if (kind == HostBackgroundPagePolicy.Kind.NATIVE && node !== root && node is ViewGroup &&
                    videoPanel(node) && node.width >= root.width * .9f) {
                    // 详情页的媒体层可以占满窗口；内容前景必须拥有自己的底板，不能透到播放器黑底。
                    attach(node, HostBackgroundPagePolicy.Kind.NATIVE)
                    mediaWindow = true
                    return
                }
                if (node is ViewGroup && recycler(node)) {
                    // 只认页面主列表，横向头像、Banner、分区标签不各自重画壁纸。
                    val vertical = vertical(node)
                    val main = vertical != false && (id in listNames || vertical == true && node.width >= root.width * .9f)
                    if (main && (kind != HostBackgroundPagePolicy.Kind.DYNAMIC ||
                            node.parent is android.widget.FrameLayout || id == "recycler")) {
                        nextLists += WeakReference(node)
                        if (wholePage) nextContainers += WeakReference(node)
                        if (!wholePage || kind == HostBackgroundPagePolicy.Kind.PAGE) {
                            for (i in 0 until node.childCount) {
                                val row = node.getChildAt(i)
                                if (row is ViewGroup && row.width >= node.width * .9f && !media(row))
                                    nextContainers += WeakReference(row)
                            }
                        }
                        var parent = node.parent as? View
                        while (parent != null && parent !== root) {
                            nextContainers += WeakReference(parent)
                            parent = parent.parent as? View
                        }
                    }
                    // 评论、详情、历史等原生列表的背景可能位于行内多层容器，且详情列表会嵌套评论列表。
                    // 只检查已经挂载的可见行，不遍历适配器、不触及图片和播放器。
                    if (nativeContainers || background.requiresNight)
                        for (i in 0 until node.childCount) visit(node.getChildAt(i), depth + 1)
                    return
                }
                if (node !== root && (wholePage || id in sectionNames)) nextContainers += WeakReference(node)
                if (node is ViewGroup) for (i in 0 until node.childCount) visit(node.getChildAt(i), depth + 1)
            }
            visit(root, 0)
            if (mediaWindow && detailToolbarTransition == null)
                detailToolbarTransition = HostDetailToolbarTransition.create(root)
            containers = nextContainers.distinctBy { it.get() }
            lists = nextLists
            texts = nextTexts
            detailSurfaces?.discover()
            pageChrome?.discover()
            readingSurfaces?.discover()
            structuralDirty = false
            layoutDirty = false
            lastDiscoverUptimeMs = safeUptimeMs()
            lastRootWidth = root.width
            lastRootHeight = root.height
        }

        override fun onPreDraw(): Boolean = HostThreadGuard.call("host.background.page.predraw", true) {
            HostViewResourceNames.inPass { runCatching {
                val page = root.get()?.takeIf { it.isShown } ?: return@runCatching
                // 预加载页也需一次初始适配，建立共享壁纸归属并清除旧底板；之后才跳过离屏帧。
                if (prepared && !HostViewVisibility.visible(page, visibleBounds)) return@runCatching
                if (page.width != lastRootWidth || page.height != lastRootHeight) {
                    structuralDirty = true
                }
                if (structuralDirty || layoutDirty) {
                    val delayMs = HostBackgroundScrollPolicy.remainingDiscoverDelayMs(
                        wholePage = wholePage,
                        structuralDirty = structuralDirty,
                        prepared = prepared,
                        lastDiscoverUptimeMs = lastDiscoverUptimeMs,
                        lastScrollUptimeMs = lastScrollUptimeMs,
                        nowUptimeMs = safeUptimeMs()
                    )
                    if (delayMs <= 0L) {
                        discover(page)
                    } else {
                        scheduleTrailingDiscover(page, delayMs)
                    }
                }
                prepared = true
                // 播放窗口保留原生材质；工具栏背景仅按实际收起距离连续过渡。
                if (mediaWindow) {
                    detailToolbarTransition?.apply()
                    return@runCatching
                }
                val night = host.isNight(page.context) || background.requiresNight
                if (kind == HostBackgroundPagePolicy.Kind.OPUS && opusChrome == null)
                    opusChrome = HostOpusChrome.create(page, detailBackgrounds)
                if (wallpaperSystemBars && kind == HostBackgroundPagePolicy.Kind.NATIVE && page === page.rootView) {
                    // 侧边中心默认使用白色状态栏文字；透明化后按壁纸主题同步对比度，覆盖晚到的 Compose 副作用。
                    val darkBars = night || (sideCenter?.get()?.background as? ColorDrawable)?.color == android.graphics.Color.BLACK
                    HostSystemBarsAppearance.applySystemBars(
                        view = page,
                        lightStatusBars = !darkBars,
                        lightNavigationBars = !darkBars
                    )
                }
                if (wholePage) background.apply(page, night)
                else for (ref in lists) ref.get()?.let { background.apply(it, night) }
                val wallpaperOwner = sharedWallpaperOwner(page)
                val cache = ensureCheckedBackgrounds()
                if (wallpaperOwner != null) {
                    // 首页和视频详情的顶栏、正文透出同一张壁纸，子页面不再从原点重画。
                    clearNeutral(page, page, false, cache)
                    for (ref in lists) ref.get()?.let {
                        // 列表绑定可早于 Fragment 接入，释放此前由卡片监听器创建的独立壁纸。
                        background.release(it)
                        clearNeutral(it, page, false, cache)
                    }
                }
                window.get()?.let { window ->
                    if (kind == HostBackgroundPagePolicy.Kind.NATIVE && !mediaWindow && Build.VERSION.SDK_INT < 35) {
                        // 宿主的抽屉/主题兼容层会在 Fragment 显示后重新 tint 系统栏；壁纸页必须持续保持透明。
                        @Suppress("DEPRECATION")
                        if (HostBackgroundPagePolicy.systemBarNeedsTransparency(window.statusBarColor))
                            window.statusBarColor = android.graphics.Color.TRANSPARENT
                        @Suppress("DEPRECATION")
                        if (HostBackgroundPagePolicy.systemBarNeedsTransparency(window.navigationBarColor))
                            window.navigationBarColor = android.graphics.Color.TRANSPARENT
                    }
                    val drawable = page.background
                    if (drawable != null && windowBackground.get() !== drawable) {
                        // 通过 Window 同步 Decor 的底色/回退背景，避免旧页面仍用主题白色填充系统栏空隙。
                        window.setBackgroundDrawable(drawable)
                        windowBackground = WeakReference(drawable)
                    }
                }
                for (ref in containers) {
                    val view = ref.get() ?: continue
                    if (view.background == null) continue
                    if (view === page || owner(view) === page) {
                        clearNeutral(view, page, nativeContainers, cache)
                    }
                }
                if (night) for (ref in texts) ref.get()?.takeIf { owner(it) === page }?.let { textContrast.apply(it, page) }
                else textContrast.restore()
                for (ref in lists) {
                    val list = ref.get() ?: continue
                    if (list === page || owner(list) === page) background.prepareList(list)
                }
                if ((wholePage || wallpaperOwner != null) && kind != HostBackgroundPagePolicy.Kind.COMPOSE) {
                    if (kind == HostBackgroundPagePolicy.Kind.OPUS) updateDetailWallpaper(page)
                    else if (wallpaperOwner != null) updateDetailWallpaper(wallpaperOwner)
                    else if (!updateDetailWallpaper(page)) wallpaperOffset()?.let { background.pageOffset(page, it) }
                }
                detailSurfaces?.apply(night)
                opusChrome?.apply(night)
                pageChrome?.apply(night)
                readingSurfaces?.apply(night)
            }.onFailure(onError) }
            true
        }

        fun scroll(list: ViewGroup, dy: Int): Boolean {
            val page = root.get() ?: return false
            val wallpaperOwner = sharedWallpaperOwner(page)
            if ((!wholePage && wallpaperOwner == null) || kind == HostBackgroundPagePolicy.Kind.COMPOSE) return false
            if (lists.none { it.get() === list } || !visible(list)) return false
            if (dy != 0) lastScrollUptimeMs = safeUptimeMs()
            val position = positions.getOrPut(list) { Position(list) }
            position.offset += dy
            if (dy > 0) {
                position.mayBeAtTop = false
                position.lastScrollDownAtMs = safeUptimeMs()
            } else if (dy < 0) {
                position.mayBeAtTop = true
            }
            activeList = WeakReference(list)
            if (kind == HostBackgroundPagePolicy.Kind.OPUS) updateDetailWallpaper(page)
            else if (wallpaperOwner != null) updateDetailWallpaper(wallpaperOwner)
            else background.pageOffset(page, position.offset)
            return true
        }
    }

    private fun clearNeutral(
        view: View,
        page: ViewGroup,
        nativeContainers: Boolean,
        checkedBackgrounds: MutableMap<View, CheckedBg>? = null
    ) {
        // 大部分行内容器已经透明。先排除空背景，避免每帧重新解析它们的保护规则。
        val drawable = view.background ?: return
        if (detailBackgrounds[view] === drawable) return
        val cacheable = drawable is ColorDrawable || drawable is GradientDrawable
        val bgColor: Int
        val bgExtra: Int
        val bgShape: Int
        val bgCornerRadius: Float
        val bgCornerRadiiHash: Int
        val bgStateful: Boolean
        if (drawable is ColorDrawable) {
            bgColor = drawable.color
            bgExtra = drawable.alpha
            bgShape = 0
            bgCornerRadius = 0f
            bgCornerRadiiHash = 0
            bgStateful = false
        } else if (drawable is GradientDrawable) {
            bgColor = drawable.color?.defaultColor ?: 0
            bgExtra = drawable.colors?.contentHashCode() ?: drawable.alpha
            bgShape = drawable.shape
            bgCornerRadius = drawable.cornerRadius
            bgCornerRadiiHash = drawable.cornerRadii?.contentHashCode() ?: 0
            bgStateful = drawable.color?.isStateful == true
        } else {
            // LayerDrawable / MaterialShapeDrawable / RippleDrawable 等可能原地修改子层/fillColor/状态，
            // 不能仅凭 Drawable 引用与 alpha 命中缓存跳过清理。
            checkedBackgrounds?.remove(view)
            applyClearNeutral(view, page, nativeContainers, drawable)
            return
        }
        val width = view.width
        val height = view.height
        val clickable = view.isClickable
        val pageWidth = page.width
        val pageHeight = page.height
        if (cacheable && checkedBackgrounds?.get(view)?.matches(
                drawable, bgColor, bgExtra, bgShape, bgCornerRadius, bgCornerRadiiHash, bgStateful,
                width, height, clickable, pageWidth, pageHeight
            ) == true
        ) {
            return
        }
        applyClearNeutral(view, page, nativeContainers, drawable)
        if (view.background === drawable) {
            checkedBackgrounds?.put(
                view,
                CheckedBg(
                    drawable, bgColor, bgExtra, bgShape, bgCornerRadius, bgCornerRadiiHash, bgStateful,
                    width, height, clickable, pageWidth, pageHeight
                )
            )
        } else {
            checkedBackgrounds?.remove(view)
        }
    }

    private fun applyClearNeutral(view: View, page: ViewGroup, nativeContainers: Boolean, drawable: Drawable) {
        if (nativeContainers && tabActionSurface(view)) {
            if (neutralTabActionBackground(drawable)) {
                val left = view.paddingLeft
                val top = view.paddingTop
                val right = view.paddingRight
                val bottom = view.paddingBottom
                view.background = null
                view.setPadding(left, top, right, bottom)
            }
            return
        }
        if (protected(view)) return
        // 侧边中心会随标签切换，把同一容器从 Bg2 改成黑色。媒体页白色顶栏依赖这块黑底。
        if ((view.background as? ColorDrawable)?.color == android.graphics.Color.BLACK && name(view) == "sidecenter_layout") return
        val left = view.paddingLeft
        val top = view.paddingTop
        val right = view.paddingRight
        val bottom = view.paddingBottom
        when (drawable) {
            is ColorDrawable -> if (HostBackgroundPagePolicy.neutral(drawable.color)) view.background = null
            is LayerDrawable -> {
                if (!nativeContainers || name(view) !in chromeNames || view.width < page.width * .9f) return
                // 先在原件上只读扫描；没有要改的层就不复制（宿主常把已处理或本就透明的 Drawable 留在 View 上）。
                val plan = layerReads.bind(drawable).let { reads ->
                    try {
                        HostLayerNeutralPlan.of(reads, view.width, view.height, (view.resources.displayMetrics.density * 4f).toInt())
                    } finally { reads.release() }
                } ?: return
                // 使用原状态的密度；重新传 Resources 会缩放程序创建的像素级分隔线。
                val copy = drawable.constantState?.newDrawable()?.mutate() as? LayerDrawable ?: return
                applyNeutralPlan(copy, plan)
                view.background = copy
            }
            is GradientDrawable -> {
                // 宿主的纯色矩形入口保留轮廓/描边；有渐变、圆角或业务色的材质不改。
                val gradient = drawable.colors
                val colors = drawable.color?.takeUnless { it.isStateful }
                val pageChrome = nativeContainers && view.width >= page.width * .9f && (!view.isClickable || name(view) in chromeNames)
                val neutralGradient = pageChrome && gradient != null && gradient.isNotEmpty() && gradient.all {
                    it ushr 24 == 0 || HostBackgroundPagePolicy.neutral(it or (0xff shl 24))
                }
                val pagePanel = pageChrome &&
                    (view.height >= page.height * .45f || name(view) in chromeNames)
                if (drawable.shape != GradientDrawable.RECTANGLE || !pagePanel && (drawable.cornerRadius != 0f ||
                    drawable.cornerRadii?.any { it != 0f } == true) || !neutralGradient && (gradient != null || colors == null || !HostBackgroundPagePolicy.neutral(colors.defaultColor))) return
                val copy = drawable.constantState?.newDrawable()?.mutate() as? GradientDrawable ?: return
                copy.setColor(android.graphics.Color.TRANSPARENT)
                view.background = copy
            }
            else -> {
                if (!nativeContainers || view.isClickable || view.width < page.width * .9f) return
                val access = materialFills.getOrPutNullable(drawable.javaClass) { clazz ->
                    if (!HostRecyclerTypes.inherits(clazz, MATERIAL_SHAPE_DRAWABLE, maxDepth = 24)) return@getOrPutNullable null
                    val read = KavaMemberLookup.inheritedMethodOrNull(clazz, "getFillColor") ?: return@getOrPutNullable null
                    val write = KavaMemberLookup.inheritedMethodOrNull(clazz, "setFillColor", ColorStateList::class.java) ?: return@getOrPutNullable null
                    read to write
                } ?: return
                val fill = access.first.invoke(drawable) as? ColorStateList ?: return
                if (fill.isStateful || !HostBackgroundPagePolicy.neutral(fill.defaultColor)) return
                // AppBarLayout 的 MaterialShapeDrawable 并非 ColorDrawable；保留形状、描边和阴影。
                val copy = drawable.constantState?.newDrawable()?.mutate() ?: return
                copy.setTintList(null)
                access.second.invoke(copy, ColorStateList.valueOf(android.graphics.Color.TRANSPARENT))
                view.background = copy
            }
        }
        if (view.paddingLeft != left || view.paddingTop != top || view.paddingRight != right || view.paddingBottom != bottom)
            view.setPadding(left, top, right, bottom)
    }

    private val layerReads = LayerReads()

    /** 把 [HostLayerNeutralPlan] 应用到已复制并 mutate 的 LayerDrawable；层结构与原件相同，下标直接对应。 */
    private fun applyNeutralPlan(copy: LayerDrawable, plan: HostLayerNeutralPlan) {
        if (plan.isBorderedInput) {
            // 宿主用两块全宽矩形模拟顶边线：保留露出的细线，把底层限制在线高而非整栏。
            copy.setLayerHeight(0, plan.borderLine)
            (copy.getDrawable(1) as GradientDrawable).setColor(android.graphics.Color.TRANSPARENT)
            return
        }
        for (index in plan.cleared) when (val layer = copy.getDrawable(index)) {
            is ColorDrawable -> layer.color = android.graphics.Color.TRANSPARENT
            is GradientDrawable -> layer.setColor(android.graphics.Color.TRANSPARENT)
        }
    }

    /** 复用的只读视图：每次判定前 [bind]，判定后立即 [release]，不持有宿主 Drawable。主线程使用。 */
    private inner class LayerReads : HostLayerSnapshot {
        private var layers: LayerDrawable? = null
        fun bind(value: LayerDrawable): LayerReads = apply { layers = value }
        fun release() { layers = null }
        private fun layers(): LayerDrawable = checkNotNull(layers)
        override val count: Int get() = layers().numberOfLayers
        override fun insetLeft(index: Int) = layers().getLayerInsetLeft(index)
        override fun insetTop(index: Int) = layers().getLayerInsetTop(index)
        override fun insetRight(index: Int) = layers().getLayerInsetRight(index)
        override fun insetBottom(index: Int) = layers().getLayerInsetBottom(index)
        override fun width(index: Int) = layers().getLayerWidth(index)
        override fun height(index: Int) = layers().getLayerHeight(index)
        override fun kind(index: Int): HostLayerKind = when (val layer = layers().getDrawable(index)) {
            is ColorDrawable -> if (HostBackgroundPagePolicy.neutral(layer.color)) HostLayerKind.NEUTRAL_COLOR else HostLayerKind.OTHER
            is GradientDrawable -> if (plainGradient(layer)) HostLayerKind.NEUTRAL_PLAIN_GRADIENT else HostLayerKind.OTHER
            else -> HostLayerKind.OTHER
        }
    }

    /** 弱持有 Drawable 值，避免 WeakHashMap<View, Drawable> 通过 Drawable.Callback 形成 Value→Key 环。 */
    private class WeakDrawableMap : AbstractMutableMap<View, Drawable>() {
        private val backing = WeakHashMap<View, WeakReference<Drawable>>()

        override val size: Int
            get() {
                prune()
                return backing.size
            }

        override fun containsKey(key: View): Boolean = get(key) != null

        override fun get(key: View): Drawable? {
            val ref = backing[key] ?: return null
            val value = ref.get()
            if (value == null) backing.remove(key)
            return value
        }

        override fun put(key: View, value: Drawable): Drawable? =
            backing.put(key, WeakReference(value))?.get()

        override fun remove(key: View): Drawable? = backing.remove(key)?.get()

        override fun clear() = backing.clear()

        override val entries: MutableSet<MutableMap.MutableEntry<View, Drawable>> =
            object : AbstractMutableSet<MutableMap.MutableEntry<View, Drawable>>() {
                override val size: Int get() = this@WeakDrawableMap.size

                override fun add(element: MutableMap.MutableEntry<View, Drawable>): Boolean {
                    put(element.key, element.value)
                    return true
                }

                override fun iterator(): MutableIterator<MutableMap.MutableEntry<View, Drawable>> {
                    prune()
                    val delegate = backing.entries.iterator()
                    return object : MutableIterator<MutableMap.MutableEntry<View, Drawable>> {
                        private var current: MutableMap.MutableEntry<View, Drawable>? = null
                        private var nextEntry: MutableMap.MutableEntry<View, Drawable>? = advance()

                        private fun advance(): MutableMap.MutableEntry<View, Drawable>? {
                            while (delegate.hasNext()) {
                                val raw = delegate.next()
                                val value = raw.value.get()
                                if (value == null) {
                                    delegate.remove()
                                    continue
                                }
                                return object : MutableMap.MutableEntry<View, Drawable> {
                                    override val key: View = raw.key
                                    override var value: Drawable = value
                                    override fun setValue(newValue: Drawable): Drawable {
                                        val prev = this.value
                                        this.value = newValue
                                        raw.setValue(WeakReference(newValue))
                                        return prev
                                    }
                                }
                            }
                            return null
                        }

                        override fun hasNext(): Boolean = nextEntry != null

                        override fun next(): MutableMap.MutableEntry<View, Drawable> {
                            val resolved = nextEntry ?: throw NoSuchElementException()
                            current = resolved
                            nextEntry = advance()
                            return resolved
                        }

                        override fun remove() {
                            checkNotNull(current)
                            delegate.remove()
                            current = null
                        }
                    }
                }
            }

        private fun prune() {
            val iterator = backing.entries.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().value.get() == null) iterator.remove()
            }
        }
    }

    private fun plainGradient(drawable: GradientDrawable): Boolean = drawable.shape == GradientDrawable.RECTANGLE &&
        drawable.cornerRadius == 0f && drawable.cornerRadii?.any { it != 0f } != true && drawable.colors == null &&
        drawable.color?.let { !it.isStateful && HostBackgroundPagePolicy.neutral(it.defaultColor) } == true

    private fun neutralTabActionBackground(drawable: Drawable): Boolean = when (drawable) {
        is ColorDrawable -> drawable.color ushr 24 == 0 || HostBackgroundPagePolicy.neutral(drawable.color)
        is GradientDrawable -> drawable.shape == GradientDrawable.RECTANGLE && drawable.cornerRadius == 0f &&
            drawable.cornerRadii?.any { it != 0f } != true && (drawable.colors?.let { colors ->
                colors.isNotEmpty() && colors.all { it ushr 24 == 0 || HostBackgroundPagePolicy.neutral(it or (0xff shl 24)) }
            } ?: drawable.color?.let { !it.isStateful && (it.defaultColor ushr 24 == 0 || HostBackgroundPagePolicy.neutral(it.defaultColor)) } == true)
        is LayerDrawable -> drawable.numberOfLayers > 0 &&
            (0 until drawable.numberOfLayers).all { neutralTabActionBackground(drawable.getDrawable(it)) }
        else -> false
    }

    companion object {
        private val kinds = WeakHashMap<ViewGroup, HostBackgroundPagePolicy.Kind>()
        fun owner(view: View): ViewGroup? {
            var node: View? = view
            while (node != null) {
                if (kinds.containsKey(node)) return node as? ViewGroup
                node = node.parent as? View
            }
            return null
        }
        fun kind(view: View): HostBackgroundPagePolicy.Kind? {
            return owner(view)?.let { kinds[it] }
        }
        fun nativeFeedOwner(page: ViewGroup): ViewGroup? {
            // 单个 UP 的正文和窗口头像栏也必须共享原点；不能在 dy_pager 下重新铺图。
            if (kinds[page] != HostBackgroundPagePolicy.Kind.FEED && kinds[page] != HostBackgroundPagePolicy.Kind.DYNAMIC) return null
            var node = page.parent as? View
            while (node != null) {
                if (node is ViewGroup && kinds[node] == HostBackgroundPagePolicy.Kind.NATIVE &&
                    page.width > 0 && page.width == node.width) return node
                node = node.parent as? View
            }
            return null
        }
        fun sharedWallpaperOwner(page: ViewGroup): ViewGroup? {
            nativeFeedOwner(page)?.let { return it }
            if (kinds[page] != HostBackgroundPagePolicy.Kind.COMMENT && kinds[page] != HostBackgroundPagePolicy.Kind.PAGE) return null
            var branch: View = page
            var node = page.parent as? View
            var opusPager = false
            while (node != null) {
                if (name(node) == "opus_pager") opusPager = true
                if (node is ViewGroup && kinds.containsKey(node)) {
                    // 仅共享正文中 opus_pager 下的主评论；楼中楼/独立弹层仍保有自己的底板。
                    if (kinds[node] == HostBackgroundPagePolicy.Kind.OPUS && opusPager && page.width > 0 && page.width == node.width)
                        return node
                    // 视频详情的前景面板包含简介/评论标签；壁纸不能提升到播放器所在的窗口。
                    return node.takeIf {
                        kinds[it] == HostBackgroundPagePolicy.Kind.NATIVE && videoPanel(it) && name(branch) == "pager" &&
                            page.width > 0 && page.width == it.width
                    }
                }
                branch = node
                node = node.parent as? View
            }
            return null
        }
        fun contains(view: View) = kind(view) != null
        fun protected(view: View): Boolean = view is ImageView || view is SurfaceView || view is TextureView || view is WebView ||
            HostBackgroundPagePolicy.imageViewer(view.javaClass.name) ||
            name(view) in protectedNames || HostDetailFloatLayers.slot(view) || selectionChrome(view) || searchSuggestions(view) || commentMask(view) ||
            view.javaClass.name.contains("Player") || view.javaClass.name.contains("ControlContainer") ||
            view.javaClass.name.startsWith("com.bilibili.video.story.") ||
            view.javaClass.name.startsWith("com.bilibili.cron.") || view.javaClass.name.startsWith("tv.danmaku.render.")

        fun protectedAncestor(view: View): Boolean {
            var node: View? = view
            while (node != null) {
                if (protected(node)) return true
                node = node.parent as? View
            }
            return false
        }

        fun pageRoot(view: View): Boolean = kinds.containsKey(view)

        private fun name(view: View) = HostViewResourceNames.name(view)
        private fun tabActionSurface(view: View): Boolean {
            val parent = view.parent as? View ?: return false
            // 收藏二级标签的渐变、按钮容器和图标各自持有 Bg1，需一起接到壁纸。
            val favoriteStrip = when {
                name(view) in favoriteButtonNames -> parent
                view is ImageView && name(view) in favoriteIconNames && name(parent) == "right_button" -> parent.parent as? View
                else -> null
            } as? ViewGroup
            if (favoriteStrip != null && name(favoriteStrip) == "top_container") {
                var hasTabLayout = false
                var hasRightButton = false
                for (i in 0 until favoriteStrip.childCount) {
                    when (name(favoriteStrip.getChildAt(i))) {
                        "tab_layout" -> hasTabLayout = true
                        "right_button" -> hasRightButton = true
                    }
                    if (hasTabLayout && hasRightButton) return true
                }
                return false
            }
            if (view is ImageView) return name(view) == "filter_icon" && name(parent) == "filter_icon_container" &&
                (parent.parent as? View)?.let(::name) == "container_strip"
            return view is ViewGroup && view.childCount == 1 && name(parent) == "tab_box" &&
                view.getChildAt(0).let { it is ImageView && name(it) == "history_manage" }
        }
        // 合集的吸顶信息栏遮住列表，固定标题栏遮住收起中的信息栏；两层都不能当作页面底板清空。
        private fun selectionChrome(view: View): Boolean {
            val name = name(view)
            if (name != "head_layout" && name != "top_layout") return false
            val parent = view.parent as? ViewGroup ?: return false
            return hasChildNamed(parent, "select_list")
        }
        private fun searchSuggestions(view: View): Boolean {
            if (view !is android.widget.ListView || name(view) != "suggest_list") return false
            val parent = view.parent as? ViewGroup ?: return false
            // ChannelSearchActivity 只显示/隐藏建议列表，底下的搜索结果仍可见；整层底板不能清空。
            return name(parent) == "content_frame" && hasChildNamed(parent, "recycler")
        }
        private fun commentMask(view: View): Boolean {
            val parent = view.parent as? ViewGroup ?: return false
            if (name(parent) != "root_container" || view !is ViewGroup || view.childCount != 1) return false
            val body = view.getChildAt(0) as? ViewGroup ?: return false
            if (!body.isClickable || !body.isFocusable) return false
            var hasClose = false
            var hasImage = false
            for (i in 0 until body.childCount) {
                val child = body.getChildAt(i)
                if (!hasClose && name(child) == "close") hasClose = true
                if (!hasImage && child is ImageView) hasImage = true
                if (hasClose && hasImage) break
            }
            if (!hasClose || !hasImage) return false
            if (!HostRecyclerTypes.inherits(view.javaClass, NESTED_SCROLL_VIEW, maxDepth = 24)) return false
            // 旧评论的课堂/青少年遮罩无根 id，动态盖在 root_container 上；正文仍在下层。
            var content: ViewGroup? = null
            for (i in 0 until parent.childCount) {
                val sibling = parent.getChildAt(i)
                if (name(sibling) == "content") {
                    content = sibling as? ViewGroup
                    break
                }
            }
            return content != null && hasChildNamed(content, "footer_container")
        }
        private fun videoPanel(view: View): Boolean {
            if (view !is ViewGroup || name(view) != "content_container") return false
            if ((view.parent as? View)?.let(::name) == "round_container") return true
            // 稍后再看播放页直接把前景面板放在 Theseus 根下，没有普通详情页的 round_container。
            var hasTabs = false
            var hasPager = false
            for (i in 0 until view.childCount) {
                when (name(view.getChildAt(i))) {
                    "tabs_back_board" -> hasTabs = true
                    "pager" -> hasPager = true
                }
                if (hasTabs && hasPager) return true
            }
            return false
        }
        private fun hasChildNamed(parent: ViewGroup, targetName: String): Boolean {
            for (i in 0 until parent.childCount) {
                if (name(parent.getChildAt(i)) == targetName) return true
            }
            return false
        }
        private const val MATERIAL_SHAPE_DRAWABLE = "com.google.android.material.shape.MaterialShapeDrawable"
        private const val NESTED_SCROLL_VIEW = "androidx.core.widget.NestedScrollView"
        private val favoriteButtonNames = setOf("right_button_start_bg", "right_button")
        private val favoriteIconNames = setOf("icon_1", "icon_2", "icon_3")
        private val listNames = setOf("recyclerView", "recycler_view", "dy_list", "recycler", "list", "opus_dy_list")
        private val sectionNames = setOf("sticky_container", "sub_sticky_container", "tab_recyclerView", "top_bar", "dy_app_bar", "dy_sticky_group")
        private val chromeNames = setOf("main_top_layout", "nav_top_bar", "top_bar", "mine_top_view", "fake_input_layout", "cmt3_page_title_container")
        private val protectedNames = setOf("splash_layout", "splash_container", "video_container", "video_area", "control_container", "player_wrapper", "video_cover_wrapper",
            "story_activity_root", "story_fragment_root", "story_list_item_container", "story_list_item_controller", "story_list_item_controller_image", "story_landscape",
            "cover", "cover_layout", "video_cover", "iv_cover", "cover_image", "image_cover", "cover_container", "thumbnail", "pic", "banner", "dy_tab_layout",
            "avatar", "avatar_container", "avatar_layer", "garb_bg", "high_light_view", "login_mask", "login_mask_container", "video_area_float_layer_container",
            "shortcut_video_view", "recycler_top_car", "cover_ground_layout")
    }
}
