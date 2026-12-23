// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.chrome

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.background.HostBackgroundDrawable
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.bottom.HostBottomBarFxConfig
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.bottom.HostDockFitPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.top.HostTopCapsuleWidthPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.ContentRefreshCoalescer
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostChromeContentSource
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostDockClearanceReader
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostChromeTheme
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostChromeViewportSource
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostDockLayer
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostGlowView
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostMemoryPressureBridge
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostSurfaceStyle
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostTrimSeverity
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostUiPowerPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostUiSurfaceRuntime
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostViewVisibility
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.HostChromeAppearance
import com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.HostGlassMaterial
import com.lumen.coacervation.engine.host.LumenPrismGlass
import com.lumen.coacervation.engine.host.LumenPrismOptions
import com.lumen.coacervation.engine.host.LumenPrismShadowOptions
import com.lumen.coacervation.engine.host.LumenSurfaceBackend
import com.lumen.coacervation.engine.host.LumenSurfaceBinding
import com.lumen.coacervation.engine.host.LumenSurfaceFailure
import com.lumen.coacervation.engine.host.LumenSurfaceSampling
import com.lumen.coacervation.engine.host.LumenSurfaceSession
import com.lumen.coacervation.engine.host.LumenSurfaceSessionOptions
import io.github.jichuo1.meguviz.android.extensions.AndroidVersion
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/** Outer row geometry, top or bottom; [heightDp] is null where the host keeps its native row height. */
internal data class HostComposeDockLayout(val heightDp: Float?, val marginDp: Float, val bottomDp: Float)

/** A draw-only target: the host ComposeView and its native layout/input never move. */
internal class HostComposeChromePainter(
    owner: View, val glass: Boolean, private val touchGlow: Boolean,
    private val appearance: HostChromeAppearance, private val bottom: HostBottomBarFxConfig?, private val api: HostComposeChromeApi,
    private val onApplied: () -> Unit, private val onError: (Throwable) -> Unit,
    private val uptimeMs: () -> Long = SystemClock::uptimeMillis,
    private val viewWidth: (View) -> Int = View::getWidth,
    private val layoutObserverFactory: ((View, ViewTreeObserver.OnGlobalLayoutListener) -> AutoCloseable?)? = null
) {
    private class Target(owner: View) : View(owner.context), HostDockLayer {
        private val owner = WeakReference(owner)
        var wake: (() -> Unit)? = null
        override fun isShown() = visibility == VISIBLE && owner.get()?.let(HostViewVisibility::shown) == true
        // It is an engine lifecycle/coordinate target, never a second visible or interactive layer.
        @SuppressLint("MissingSuperCall") // Compose draws this background exactly once in its local canvas.
        override fun draw(canvas: Canvas) = Unit
        override fun invalidate() { super.invalidate(); wake?.invoke() }
    }
    private val owner = WeakReference(owner)
    private val theme = HostChromeTheme(owner.context)
    private val signal = api.signal()
    private val compositionSignal by lazy(LazyThreadSafetyMode.NONE) { api.signal() }
    private var compositionObserved = false
    private var compositionDirty = false
    private val layoutSignal by lazy(LazyThreadSafetyMode.NONE) { api.signal() }
    private var layoutObserved = false
    private var layoutDirty = false
    private var hasMeasuredWidth = false
    private var measuredWidthPx = -1
    private data class Original(val value: Any, val layer: HostChromeLayer)
    private val modifiers = mutableMapOf<HostChromeLayer, WeakHashMap<Any, WeakReference<Any>>>()
    private val originals = WeakHashMap<Any, Original>()
    private val nativeOwners = HostChromeModifierOwnership()
    private val rootClip = Path()
    private var rootClipWidth = 0f
    private var rootClipHeight = 0f
    private var tabCount = 1
    private var layoutWidth = -1
    private var layoutTabs = -1
    private var dockLayout: HostComposeDockLayout? = null
    private var dockInsetsSeen = false
    /** A decorated row has read the layout; a top row may legitimately read null on phones. */
    private var dockLayoutRead = false
    private var x = 0f
    private var y = 0f
    private var rootX = 0f
    private var rootY = 0f
    private var rootRelative = false
    private var width = 0
    private var height = 0
    private var positioned = false
    private var posted = false
    private var activeTouch = false
    private var failed = false
    private var replacementReady = false
    private var capsule: HostChromeTopCapsule? = null
    private val underlay = Paint()
    private var headerId = 0
    private val float = if (bottom == null) HostKhomeTopFloat() else null
    private val bottomFloat = if (bottom != null) HostKhomeBottomFloat() else null
    private var staleFrames = 0
    private var wallpaperBehindCached = false
    private var wallpaperBehindArmed = false
    private val header = HostChromeHeaderBackdrop(object : HostChromeHeaderBackdrop.Ops<View, ViewGroup> {
        override fun alpha(header: View) = header.alpha
        override fun setAlpha(header: View, alpha: Float) { header.alpha = alpha }
        override fun background(root: ViewGroup): Any? = root.background
        override fun setBackground(root: ViewGroup, value: Any?) { root.background = value as? ColorDrawable }
        override fun newFill(color: Int): Any = ColorDrawable(color)
        override fun recolor(fill: Any, color: Int) { (fill as ColorDrawable).let { if (it.color != color) it.color = color } }
    })
    private var target: Target? = null
    private var overlay: ViewGroup? = null
    private var session: LumenSurfaceSession? = null
    private var binding: LumenSurfaceBinding? = null
    private var prism: LumenPrismGlass? = null
    private var viewport: HostChromeViewportSource? = null
    private var source: HostChromeContentSource? = null
    private var colors = theme.read()
    private var glow: HostGlowView? = null
    private var observer: ViewTreeObserver? = null
    private var layoutLease: AutoCloseable? = null
    private var layoutLeaseTree: ViewTreeObserver? = null
    private var focusObserver: ViewTreeObserver? = null
    private var version: Long? = null
    private var paused = false
    private val degradeBreaker = HostUiSurfaceRuntime.SurfaceDegradeCircuitBreaker()
    private var pressureLease: AutoCloseable? = null
    private var hasWindowFocus = owner.hasWindowFocus()
    private var criticalPressurePaused = false
    private var currentSessionPrism = false
    private var activeAppearance = appearance
    private val gpuRecheckMs = LumenSurfaceSampling().minIntervalMs
    private var gpuCheckedAt = 0L
    private var gpuBacked = false
    private val coalescer = ContentRefreshCoalescer(gpuRecheckMs)
    private val contentRefresh = HostThreadGuard.runnable("host.chrome.content_refresh") { onContentRefreshTimer() }
    private val backdropRecovery = HostChromeBackdropRecovery<ViewGroup>()
    private var probeAt: Long? = null
    private val visibleBounds = Rect()
    private val sourceBounds = Rect()
    private val recyclerTypes = HostChromeRecyclerTypes()
    private val location = IntArray(2)
    private val sourceUsable: (ViewGroup) -> Boolean = {
        it.isAttachedToWindow && HostViewVisibility.visible(it, visibleBounds)
    }
    private val locateSource: () -> ViewGroup? = { this.owner.get()?.let(::independentContent) }
    /** 守卫要看见失败，计数和日志才有效：先按 [failure] 降级，再把异常交还守卫。 */
    private inline fun guarded(key: String, block: () -> Unit) = HostThreadGuard.run(key) {
        try { block() } catch (error: Throwable) { failure(error); throw error }
    }
    private val frameWake = Runnable {
        posted = false
        guarded("host.chrome.wake") {
            this.owner.get()?.takeIf { it.isAttachedToWindow }?.let {
                if (compositionDirty) { compositionDirty = false; compositionSignal.invalidate() }
                if (layoutDirty) { layoutDirty = false; layoutSignal.invalidate() }
                signal.invalidate(); it.invalidate()
            }
        }
    }
    private val backdropProbe = Runnable {
        probeAt = null
        guarded("host.chrome.backdrop") { wake() }
    }
    private val layoutChanged = ViewTreeObserver.OnGlobalLayoutListener {
        if (!glass || failed) return@OnGlobalLayoutListener
        guarded("host.chrome.dock") {
            if (target != null) float?.markDirty()
            this.owner.get()?.let(::syncBottom)
            refreshDockLayout()
        }
        if (target != null) guarded("host.chrome.layout") { requestBackdropRefresh() }
    }
    private val scrollChanged = ViewTreeObserver.OnScrollChangedListener {
        guarded("host.chrome.scroll") { requestBackdropRefresh() }
    }
    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        HostThreadGuard.call("host.chrome.predraw", true) {
            var proceed = true
            try {
                wallpaperBehindArmed = false
                val currentOwner = this.owner.get() ?: return@call true
                // The first composition can run before insets reach the window; correct it on a later
                // frame, then leave changes to the layout listener instead of re-measuring every frame.
                if (!dockInsetsSeen) refreshDockLayout()
                syncBottom(currentOwner)
                trackOwner(currentOwner)
                // A frame drawn before the relayout would show the feed at its old place; bound the retries.
                if (syncTop(currentOwner) && staleFrames < 2) { staleFrames++; proceed = false } else staleFrames = 0
                val visible = actuallyVisible(currentOwner)
                val thermal = HostUiSurfaceRuntime.currentThermalPressure()
                val previousTier = degradeBreaker.currentTier
                degradeBreaker.recordThermalPressure(thermal, SystemClock.uptimeMillis())
                val recovered = if (visible && (criticalPressurePaused || degradeBreaker.currentTier != HostUiSurfaceRuntime.DegradeTier.NONE)) {
                    tryAutoRecover(currentOwner, visible = true, hasFocus = hasWindowFocus || currentOwner.hasWindowFocus(), thermal = thermal)
                } else {
                    false
                }
                if (degradeBreaker.currentTier != previousTier || recovered) {
                    if (recovered) {
                        requestBackdropRefresh()
                        prism?.notifyPositionChanged()
                        session?.notifyContentChanged()
                    }
                    wake()
                }
                target?.visibility = if (visible && !criticalPressurePaused) View.VISIBLE else View.INVISIBLE
                val shouldPause = !visible || criticalPressurePaused
                if (paused != shouldPause) {
                    paused = shouldPause
                    if (shouldPause) {
                        session?.pause()
                    } else {
                        session?.resume()
                        requestBackdropRefresh()
                        prism?.notifyPositionChanged()
                        session?.notifyContentChanged()
                        wake()
                    }
                }
                if (!visible || criticalPressurePaused) {
                    cancelBackdropProbe()
                    cancelContentRefresh()
                    return@call proceed
                }
                val nextContent = selectContent()
                val currentContent = source?.coordinateView?.takeUnless { it === currentOwner }
                if (target != null && nextContent !== currentContent) {
                    release()?.let { throw it }
                    build(currentOwner, nextContent)
                    wake()
                }
                scheduleBackdropProbe(currentOwner)
                if (viewport?.sync() == true) session?.notifyPositionChanged()
                val next = viewport?.preDrawContentVersion()
                if (next != version) {
                    version = next
                    val now = SystemClock.uptimeMillis()
                    val retained = canRetainGpuFrame(now)
                    val wasArmed = coalescer.armed
                    val decision = coalescer.onChange(now, coalesce = retained)
                    if (decision == ContentRefreshCoalescer.NOW) {
                        if (wasArmed) currentOwner.removeCallbacks(contentRefresh)
                        notifyUpdatedContent()
                    } else if (decision > 0L) {
                        currentOwner.postOnAnimationDelayed(contentRefresh, decision)
                    }
                }
            } catch (error: Throwable) {
                failure(error)
                throw error
            }
            proceed
        }
    }
    private val attach = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = guarded("host.chrome.attach") {
            if (failed) return@guarded
            dockInsetsSeen = false
            hasMeasuredWidth = false
            measuredWidthPx = -1
            ensureRuntimeObservers(v)
            theme.invalidate()
            syncBottom(v)
            refreshDockLayout()
            requestBackdropRefresh()
            hasWindowFocus = v.hasWindowFocus()
            if (hasWindowFocus) {
                tryAutoRecover(v, visible = HostViewVisibility.shown(v), hasFocus = true)
            }
            wake()
        }
        override fun onViewDetachedFromWindow(v: View) = guarded("host.chrome.detach") {
            backdropRecovery.clear(); activeTouch = false
            release(dispose = true)?.let { throw it }
        }
    }

    private val windowFocusChanged = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
        guarded("host.chrome.focus") {
            hasWindowFocus = hasFocus
            val currentOwner = this.owner.get() ?: return@guarded
            if (hasFocus) {
                syncBottom(currentOwner)
                requestBackdropRefresh()
                val visible = currentOwner.isAttachedToWindow && actuallyVisible(currentOwner)
                val recovered = tryAutoRecover(currentOwner, visible = visible, hasFocus = true)
                if (visible && !criticalPressurePaused && !failed && session != null) {
                    if (paused) paused = false
                    session?.resume()
                    prism?.notifyPositionChanged()
                    session?.notifyContentChanged()
                    wake()
                } else if (recovered) {
                    wake()
                }
            } else {
                cancelContentRefresh()
            }
        }
    }

    init {
        owner.addOnAttachStateChangeListener(attach)
        if (owner.isAttachedToWindow) ensureRuntimeObservers(owner)
    }

    private fun resolvedAppearance(): HostChromeAppearance =
        degradeBreaker.resolveAppearance(appearance.compatible(Build.VERSION.SDK_INT))

    private fun ensureRuntimeObservers(view: View) {
        if (failed) return
        if (pressureLease == null) {
            pressureLease = HostUiSurfaceRuntime.registerSurfacePressureObserver("host.chrome.painter") { severity, thermal ->
                HostThreadGuard.run("host.chrome.pressure") {
                    onPressureNotification(severity, thermal)
                }
            }
        }
        val tree: ViewTreeObserver? = view.viewTreeObserver
        if (tree != null && tree.isAlive && focusObserver !== tree) {
            focusObserver?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(windowFocusChanged)
            focusObserver = tree
            tree.removeOnWindowFocusChangeListener(windowFocusChanged)
            tree.addOnWindowFocusChangeListener(windowFocusChanged)
        }
        if (glass) {
            val custom = layoutObserverFactory
            if (custom != null) {
                if (layoutLease == null) layoutLease = custom(view, layoutChanged)
            } else if (tree != null && tree.isAlive && layoutLeaseTree !== tree) {
                layoutLease?.close()
                layoutLeaseTree = tree
                // 先清当前活树上的同名监听，避免 FloatingTreeObserver merge 后重复残留导致 detach 泄漏。
                tree.removeOnGlobalLayoutListener(layoutChanged)
                tree.addOnGlobalLayoutListener(layoutChanged)
                val treeRef = WeakReference(tree)
                val ownerRef = owner
                layoutLease = AutoCloseable {
                    treeRef.get()?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(layoutChanged)
                    ownerRef.get()?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(layoutChanged)
                }
            }
        }
    }

    private fun releaseRuntimeObservers() {
        val oldFocus = focusObserver; focusObserver = null
        oldFocus?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(windowFocusChanged)
        owner.get()?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(windowFocusChanged)
        layoutLeaseTree = null
        val oldLayout = layoutLease; layoutLease = null
        oldLayout?.close()
        val lease = pressureLease; pressureLease = null
        lease?.close()
    }

    private fun onPressureNotification(severity: HostTrimSeverity, thermalPressure: Float) {
        if (failed) return
        val now = SystemClock.uptimeMillis()
        degradeBreaker.recordTrimSeverity(severity, now)
        degradeBreaker.recordThermalPressure(thermalPressure, now)
        val critical = severity == HostTrimSeverity.CRITICAL ||
            HostUiSurfaceRuntime.isCriticalGraphicsPressure(thermalPressure, criticalTrimActive = degradeBreaker.isCriticalTrimActive)
        when {
            critical -> {
                val entering = !criticalPressurePaused
                criticalPressurePaused = true
                if (entering && compositionObserved) compositionDirty = true
                if (!paused) {
                    paused = true
                    session?.pause()
                }
                session?.releaseGraphics()
                cancelBackdropProbe()
                cancelContentRefresh()
                target?.visibility = View.INVISIBLE
                owner.get()?.let { syncAppearanceOrSchedule(it) }
                wake()
            }
            severity == HostTrimSeverity.MODERATE -> {
                session?.releaseGraphics()
                owner.get()?.let { syncAppearanceOrSchedule(it) }
                wake()
            }
            severity == HostTrimSeverity.HIDDEN -> {
                if (!paused) {
                    paused = true
                    session?.pause()
                }
                session?.releaseGraphics()
                cancelBackdropProbe()
                cancelContentRefresh()
            }
        }
    }

    private fun tryAutoRecover(
        owner: View,
        visible: Boolean,
        hasFocus: Boolean,
        thermal: Float = HostUiSurfaceRuntime.currentThermalPressure()
    ): Boolean {
        if (failed || !glass) return false
        val now = SystemClock.uptimeMillis()
        val thermalCritical = HostUiSurfaceRuntime.isCriticalGraphicsPressure(thermal)
        val changed = degradeBreaker.tryRecover(
            visible = visible,
            hasWindowFocus = hasFocus,
            criticalPressure = thermalCritical,
            thermalPressure = thermal,
            nowMs = now
        )
        if (!visible || !hasFocus || thermalCritical) return changed
        var updated = changed
        if (criticalPressurePaused) {
            criticalPressurePaused = false
            if (compositionObserved) compositionDirty = true
            updated = true
        }
        if (paused) {
            paused = false
            session?.resume()
            updated = true
        }
        target?.visibility = View.VISIBLE
        if (syncAppearanceOrSchedule(owner)) updated = true
        return updated
    }

    private fun onSurfaceGpuFailure(owner: View) {
        if (failed) return
        val previousTier = degradeBreaker.currentTier
        val requested = appearance.compatible(Build.VERSION.SDK_INT)
        val nextTier = degradeBreaker.recordGpuFailure(SystemClock.uptimeMillis(), requested)
        if (nextTier != previousTier && owner.isAttachedToWindow) {
            wake()
        }
    }

    internal val backdropActive: Boolean
        get() {
            if (!glass || failed) return false
            // Each image/draw layer observes the same host Snapshot state as the surface.
            // Plain booleans alone leave an already recorded transparent layer cached on failure.
            // Keep Snapshot subscription alive across pressure pauses so recovery wakes native layers.
            signal.read()
            return !criticalPressurePaused && replacementReady
        }

    internal val omitBackdropImage: Boolean
        get() {
            if (!glass || failed) return false
            compositionObserved = true
            compositionSignal.read()
            return !criticalPressurePaused && replacementReady
        }

    /** No hierarchy search in a Hook callback; the next visible pre-draw performs the bounded probe. */
    fun requestBackdropRefresh() {
        if (failed) return
        if (backdropRecovery.request(uptimeMs())) {
            owner.get()?.takeIf { it.isAttachedToWindow }?.let(::scheduleBackdropProbe)
        }
    }

    private fun selectContent(): ViewGroup? = backdropRecovery.select(SystemClock.uptimeMillis(), sourceUsable, locateSource)

    private fun cancelBackdropProbe() {
        if (probeAt == null) return
        owner.get()?.removeCallbacks(backdropProbe)
        probeAt = null
    }

    private fun scheduleBackdropProbe(owner: View) {
        val now = SystemClock.uptimeMillis()
        val delay = backdropRecovery.retryAfter(now) ?: run { cancelBackdropProbe(); return }
        val due = now + delay
        if (probeAt?.let { it <= due } == true) return
        cancelBackdropProbe()
        if (owner.postDelayed(backdropProbe, delay)) probeAt = due
    }

    fun updateTabs(count: Int) {
        val nextTabs = count.coerceAtLeast(1)
        val tabsChanged = nextTabs != layoutTabs
        tabCount = nextTabs
        val view = owner.get() ?: return
        val currentWidth = viewWidth(view)
        if (api.hasDynamicLayout) {
            layoutWidth = currentWidth
            if (tabsChanged) {
                layoutTabs = nextTabs
                if (layoutObserved) {
                    layoutDirty = true
                    wake()
                }
            }
            return
        }
        if (currentWidth != layoutWidth || tabsChanged) {
            layoutWidth = currentWidth; layoutTabs = nextTabs
            modifiers.values.forEach { it.clear() }
        }
    }

    fun layout(): HostComposeDockLayout? = computeDockLayout().also { dockLayout = it; dockLayoutRead = true }

    internal fun currentDensity(): Float = owner.get()?.resources?.displayMetrics?.density ?: 0f

    internal fun measureLayout(constraintWidthPx: Int?): HostComposeDockLayout? {
        if (glass && !failed) {
            layoutObserved = true
            layoutSignal.read()
        }
        hasMeasuredWidth = true
        measuredWidthPx = constraintWidthPx ?: -1
        return computeDockLayout(constraintWidthPx).also {
            dockLayout = it
            dockLayoutRead = true
        }
    }

    /**
     * The khome bottom content never consumes navigation insets itself (9.16.11), so the
     * strip and handle are measured below this ComposeView. Native-height rows keep their
     * height and only gain margins and lift; compact/icon rows also take the fitted height.
     */
    private fun computeDockLayout(constraintWidthPx: Int? = null): HostComposeDockLayout? {
        if (!glass || failed) return null
        val owner = owner.get() ?: return null
        val ownerWidth = viewWidth(owner)
        if (owner.rootWindowInsets != null) {
            val layoutSynced = ownerWidth > 0 && owner.height > 0 && (constraintWidthPx == null || constraintWidthPx == ownerWidth)
            if (layoutSynced) dockInsetsSeen = true
        }
        if (constraintWidthPx != null && constraintWidthPx <= 0) return null
        val density = owner.resources.displayMetrics.density
        if (!density.isFinite() || density <= 0f) return null
        val available = constraintWidthPx ?: ownerWidth.takeIf { it > 0 } ?: owner.resources.displayMetrics.widthPixels
        if (available <= 0) return null
        val widthDp = available / density
        // 至少保留 1px 内容区，防止异常 cutout 或瞬态指标将内层压成 0 宽而跳过 draw/build。
        val maxSafeMarginDp = ((widthDp - 1f / density).coerceAtLeast(0f)) / 2f
        val config = bottom ?: run {
            // Top row: the host keeps its own width on phones; only wide windows and side cutouts
            // narrow it, and a null layout leaves the native modifier chain untouched.
            val margin = HostTopCapsuleWidthPolicy.marginDp(widthDp, 0f, HostDockClearanceReader.sideDp(owner, constraintWidthPx))
                .coerceIn(0f, maxSafeMarginDp)
            return if (margin > 0f) HostComposeDockLayout(null, margin, 0f) else null
        }
        // khome 底栏（WindowAwareComposeView）已由 HostKhomeBottomFloat 在 View 层托管胶囊几何，
        // 避免在 Compose BOTTOM_OUTER 叠放第二层内缩。
        if (managesBottomHost(owner)) return null
        val fontScale = owner.resources.configuration.fontScale
        val isRtl = owner.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val fit = HostDockFitPolicy.fit(config, widthDp, tabCount, HostDockClearanceReader.read(owner, HostDockFitPolicy::bottomDp, constraintWidthPx), fontScale, isRtl)
        val margin = fit.marginDp.coerceIn(0f, maxSafeMarginDp)
        return HostComposeDockLayout(fit.heightDp.takeIf { config.compact || config.iconOnly }, margin, fit.bottomDp)
    }

    /** Navigation mode, rotation or a host strip changed: invalidate measure or rebuild the modifier once. */
    private fun refreshDockLayout() {
        if (failed || !dockLayoutRead) return
        if (hasMeasuredWidth && measuredWidthPx == 0) return
        val widthForRefresh = if (hasMeasuredWidth) measuredWidthPx.takeIf { it > 0 } else null
        val next = computeDockLayout(widthForRefresh)
        if (next == dockLayout) return
        dockLayout = next
        if (api.hasDynamicLayout && layoutObserved) {
            layoutDirty = true
            wake()
            return
        }
        modifiers[if (bottom == null) HostChromeLayer.SURFACE else HostChromeLayer.BOTTOM_OUTER]?.clear()
        if (compositionObserved) { compositionDirty = true; wake() }
    }

    fun modifier(supplied: Any, layer: HostChromeLayer): Any {
        val original = originals[supplied]?.value ?: supplied
        if (failed) return original
        if (layer == HostChromeLayer.BOTTOM_OUTER && owner.get()?.let(::managesBottomHost) == true) {
            // View 层已接管 WindowAwareComposeView 外边距、底距、高度与圆角裁剪，
            // 不再在 SubcomposeLayout 的 Updater.set-impl 里订阅 compositionSignal 触发误重组。
            return original
        }
        // Register in the real row's own restart scope, after native defaults and dirty flags.
        // Sampling/position frames use a separate draw signal and never recompose this row.
        if (glass && (layer == HostChromeLayer.SURFACE || layer == HostChromeLayer.BOTTOM_OUTER)) {
            compositionObserved = true
            compositionSignal.read()
        }
        val cache = modifiers.getOrPut(layer) { WeakHashMap() }
        return cache[original]?.get() ?: api.decorate(original, this, layer).also {
            if (it !== original) {
                cache[original] = WeakReference(it); originals[it] = Original(original, layer)
                HostComposeChromeHooks.track(it, this)
            }
        }
    }

    fun nativeApplied(node: Any, modifier: Any) {
        val original = originals[modifier] ?: return
        nativeOwners.record(node, modifier, original.value)
    }

    /** Clips the original outer content once; the Row draws the material above that content's backdrop. */
    fun clipRoot(dimensions: () -> Long, canvas: () -> Canvas, content: () -> Unit) {
        var target: Canvas? = null
        var saved = -1
        if (!failed) runCatching {
            val packed = dimensions()
            val w = Float.fromBits((packed ushr 32).toInt()); val h = Float.fromBits(packed.toInt())
            if (w.isFinite() && h.isFinite() && w > 0 && h > 0) {
                if (rootClipWidth != w || rootClipHeight != h) {
                    rootClipWidth = w; rootClipHeight = h
                    rootClip.reset(); rootClip.addRoundRect(RectF(0f, 0f, w, h), h / 2f, h / 2f, Path.Direction.CW)
                }
                target = canvas()
                saved = requireNotNull(target).save()
                requireNotNull(target).clipPath(rootClip)
            }
        }.onFailure { error ->
            if (saved >= 0) runCatching { target?.restoreToCount(saved) }
            saved = -1
            failure(error)
        }
        try { content() } finally {
            if (saved >= 0) runCatching { target?.restoreToCount(saved) }.onFailure(::failure)
        }
    }

    fun position(x: Float, y: Float) = moveTo(x, y)

    /** [x]/[y] are relative to the owner AndroidComposeView; [trackOwner] adds its live window location. */
    fun rootPosition(x: Float, y: Float) {
        rootRelative = true; rootX = x; rootY = y
        owner.get()?.let(::trackOwner)
    }

    /**
     * AppBarLayout offsets and View translations move the owner without a Compose layout pass, so
     * the positioned callback stays silent. A stale position makes the glass sample the feed below
     * the row and lets the visibility test fail, which skips the base under the suppressed native row.
     */
    private fun trackOwner(owner: View) {
        if (!rootRelative) return
        owner.getLocationInWindow(location)
        moveTo(location[0] + rootX, location[1] + rootY)
    }

    private fun moveTo(x: Float, y: Float) {
        if (positioned && this.x == x && this.y == y) return
        runCatching {
            positioned = true; this.x = x; this.y = y
            syncTarget(); session?.notifyPositionChanged(); prism?.notifyPositionChanged(); wake()
        }.onFailure(::failure)
    }

    fun draw(dimensions: () -> Long, canvas: () -> Canvas) {
        runCatching {
            signal.read()
            val owner = owner.get() ?: return
            if (failed || !owner.isAttachedToWindow || !owner.isShown || !positioned) return
            val packed = dimensions()
            val w = Float.fromBits((packed ushr 32).toInt()); val h = Float.fromBits(packed.toInt())
            if (!w.isFinite() || !h.isFinite() || w <= 0 || h <= 0) return
            val nextW = w.roundToInt(); val nextH = h.roundToInt()
            if (width != nextW || height != nextH) {
                val minorJitter = target != null && width > 0 && height > 0 &&
                    abs(width - nextW) <= 1 && abs(height - nextH) <= 1
                width = nextW; height = nextH
                if (target != null) {
                    updateSessionGeometryInPlace(owner, minorJitter)
                }
            }
            trackOwner(owner)
            if (!actuallyVisible(owner) || criticalPressurePaused) {
                // Native layers remain suppressed during invisible-non-paused frames; on critical
                // pressure pause backdropActive/omitBackdropImage revert to native layers.
                if (!criticalPressurePaused && replacementReady) paintBase(owner, canvas(), w, h)
                return
            }
            val effective = resolvedAppearance()
            if (glass && target != null && effective != activeAppearance) {
                if ((effective.material == HostGlassMaterial.PRISM) != currentSessionPrism) {
                    release()?.let { throw it }
                } else {
                    applyAppearanceInPlace(owner, effective)
                }
            }
            val nextColors = theme.read()
            if (colors != nextColors) {
                colors = nextColors; source?.windowBaseColor = sampleBase()
                session?.updatePalette(colors.palette()); prism?.updatePalette(colors.palette())
                applyAppearanceInPlace(owner, effective)
                glow?.recolor(colors.accent)
                syncBottom(owner)
            }
            if (glass) syncBottom(owner)
            if (glass && target == null) build(owner)
            val destination = canvas()
            var drawn = false
            if (glass) {
                syncTarget()
                val target = target ?: return
                val background = target.background ?: return
                val drawStartNs = System.nanoTime()
                paintBase(owner, destination, w, h)
                val inset = capsule
                if (inset == null) background.setBounds(0, 0, width, height)
                else {
                    val dx = inset.insetX.roundToInt(); val dy = inset.insetY.roundToInt()
                    background.setBounds(dx, dy, width - dx, height - dy)
                }
                background.draw(destination)
                val drawMs = (System.nanoTime() - drawStartNs) / 1_000_000L
                val previousTier = degradeBreaker.currentTier
                val nextTier = degradeBreaker.recordFrameDuration(
                    drawMs,
                    SystemClock.uptimeMillis(),
                    appearance.compatible(Build.VERSION.SDK_INT)
                )
                if (nextTier != previousTier) wake()
                drawn = true
                if (!replacementReady) {
                    replacementReady = true
                    if (compositionObserved) compositionDirty = true
                    wake()
                }
            }
            if (touchGlow && activeTouch) {
                glow?.draw(destination)
                drawn = true
            }
            if (drawn) onApplied()
        }.onFailure(::failure)
    }

    /** Observation only; dispatchTouchEvent and all native pointer/click handlers retain control. */
    fun touch(view: View, event: MotionEvent) {
        runCatching { touchInternal(view, event) }.onFailure(::failure)
    }

    private fun touchInternal(view: View, event: MotionEvent) {
        if (!touchGlow || width <= 0 || height <= 0 || !positioned) return
        view.getLocationInWindow(location)
        val localX = event.x + location[0] - x
        val localY = event.y + location[1] - y
        val inside = localX in 0f..width.toFloat() && localY in 0f..height.toFloat()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> if (inside) activeTouch = true else return
            MotionEvent.ACTION_MOVE -> if (!activeTouch) return
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { if (!activeTouch) return; activeTouch = false; glow?.resetGestureState(); wake(); return }
            else -> return
        }
        val owner = owner.get() ?: return
        val glow = glow ?: HostGlowView(owner.context, colors.accent, owner.resources.displayMetrics.density, 0f).also {
            this.glow = it; it.layout(0, 0, width, height)
        }
        if (glow.left != 0 || glow.top != 0 || glow.right != width || glow.bottom != height) {
            glow.layout(0, 0, width, height)
        }
        glow.updateGesture(1f, 0f, 0f, localX, localY, width, height)
        wake()
    }

    private fun actuallyVisible(owner: View): Boolean {
        if (!owner.isAttachedToWindow || !HostViewVisibility.shown(owner) || !owner.getLocalVisibleRect(visibleBounds)) return false
        owner.getLocationInWindow(location)
        visibleBounds.offset(location[0], location[1])
        return x < visibleBounds.right && x + width > visibleBounds.left &&
            y < visibleBounds.bottom && y + height > visibleBounds.top
    }

    private fun radiusDp(owner: View) = (height / owner.resources.displayMetrics.density / 2f).coerceIn(0f, 128f)

    private fun prismOptions(owner: View): LumenPrismOptions {
        val density = owner.resources.displayMetrics.density
        val fitted = if (bottom == null) HostChromeTopCapsule.fit(width.toFloat(), height.toFloat(), density) else null
        capsule = fitted
        fitted ?: return LumenPrismOptions(cornerRadiusDp = radiusDp(owner))
        // The engine's 24dp default shadow lands entirely outside the row and is cut flat there.
        return LumenPrismOptions(cornerRadiusDp = (fitted.cornerRadius(height.toFloat()) / density).coerceIn(0f, 128f),
            shadow = LumenPrismShadowOptions(enabled = fitted.shadowRadius > 0f, radiusDp = fitted.shadowRadius / density,
                offsetYDp = 0f, opacity = HostChromeTopCapsule.SHADOW_OPACITY))
    }

    /**
     * The suppressed native row was the only paint there: the host leaves the Window (black)
     * behind it. Restore the scene base unless the module wallpaper shows through.
     */
    private fun paintBase(owner: View, destination: Canvas, w: Float, h: Float) {
        // A floating capsule shows the feed through the glass; only an empty row needs the base.
        if (bottom != null || float?.floating == true || consumeWallpaperBehind(owner)) return
        underlay.color = pageBase()
        destination.drawRect(0f, 0f, w, h, underlay)
    }

    /** The feed's own base (`Ga1`), so the row and the uncovered header blend into the page. */
    private fun pageBase(): Int = theme.pageBase(colors.dark) ?: (colors.palette().background or 0xFF000000.toInt())

    /** The top glass samples the same page base the feed shows; the bottom bar keeps its palette. */
    private fun sampleBase(): Int = if (bottom == null) pageBase() else colors.palette().background

    /**
     * khome only, while the capsule actually replaces the row: hide the native header base
     * (`main_top_layout`) and float the feed under the AppBar. An equipped garb keeps its header
     * artwork, like the native top bar path; a module wallpaper stays uncovered. Returns true when
     * host layout changed in this pre-draw.
     */
    private fun managesBottomHost(owner: View): Boolean =
        bottom != null && glass && !failed && bottomFloat?.canManage(owner) == true

    private fun syncBottom(owner: View) {
        val config = bottom ?: return
        val controller = bottomFloat ?: return
        if (!glass || failed) {
            controller.restore()
            return
        }
        controller.sync(owner, config, tabCount, hasGarb = colors.garbAccent != null)
    }

    private fun syncTop(owner: View): Boolean {
        val float = float ?: return false
        val active = glass && !failed && replacementReady && !criticalPressurePaused
        if (headerId == 0) headerId = owner.resources.getIdentifier("main_top_layout", "id", owner.context.packageName)
        // owner is the row's AndroidComposeView, one level inside its ComposeView.
        val frame = if (active) HostKhomeTopFloat.locate(owner, headerId) else null
        val wallpaper = frame != null && moduleWallpaperBehind(owner).also {
            wallpaperBehindCached = it
            wallpaperBehindArmed = true
        }
        val baseColor = if (frame != null && !wallpaper) pageBase() else null
        val target = frame?.header?.takeIf { frame.appBar.visibility == View.VISIBLE && colors.garbAccent == null }
        if (target == null) header.restore() else header.apply(target, frame.root, baseColor)
        return float.sync(frame, active, baseColor)
    }

    private fun consumeWallpaperBehind(owner: View): Boolean {
        if (wallpaperBehindArmed) {
            wallpaperBehindArmed = false
            return wallpaperBehindCached
        }
        return moduleWallpaperBehind(owner)
    }

    private fun moduleWallpaperBehind(owner: View): Boolean {
        var node: View? = owner
        var depth = 0
        while (node != null && depth++ < 128) {
            if (node.background is HostBackgroundDrawable) return true
            node = node.parent as? View
        }
        return false
    }

    private fun build(owner: View, content: ViewGroup? = selectContent()) {
        val root = owner.rootView as? ViewGroup ?: return
        ensureRuntimeObservers(owner)
        val effective = resolvedAppearance()
        activeAppearance = effective
        val usePrism = effective.material == HostGlassMaterial.PRISM
        currentSessionPrism = usePrism
        val target = Target(owner).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO; isClickable = false }
        this.target = target; overlay = root
        try {
            root.overlay.add(target)
            syncTarget()
            // 先挂 target.wake 与 owner.viewTreeObserver 再建 Prism/Session：
            // 1. 初始化期间的 target.invalidate() 不再丢失；
            // 2. 同一帧内 painter.preDraw 恒先于 LumenSurfaceSession.Group.onPreDraw 执行，
            //    从后台恢复时当帧即可完成 resume() 与录屏，避免停留在静态不透明回退帧。
            target.wake = ::wake
            observer = owner.viewTreeObserver.takeIf { it.isAlive }?.also {
                it.addOnPreDrawListener(preDraw)
                it.addOnScrollChangedListener(scrollChanged)
            }
            source = HostChromeContentSource(content ?: owner, sampleBase(),
                includeViewContent = content != null, composeWindowBase = bottom == null)
            viewport = HostChromeViewportSource.create(requireNotNull(source), compositeView = usePrism) {
                it(target, 0f, 0f, 72f * owner.resources.displayMetrics.density)
            }?.also { it.sync() }
            val active = LumenSurfaceSession(owner.context, colors.palette(), LumenSurfaceSessionOptions(pauseWhenWindowUnfocused = false))
            active.setListener { _, backend, failure, _ ->
                gpuBacked = backend == LumenSurfaceBackend.GPU && failure == LumenSurfaceFailure.NONE
                gpuCheckedAt = SystemClock.uptimeMillis()
                if (failure == LumenSurfaceFailure.GPU_FAILED || failure == LumenSurfaceFailure.GPU_UNAVAILABLE) {
                    this.owner.get()?.let(::onSurfaceGpuFailure)
                }
            }
            session = active
            if (usePrism) {
                prism = LumenPrismGlass(target, colors.palette(), prismOptions(owner), active, viewport?.coordinateView)
            } else {
                binding = active.bindSource(target, HostSurfaceStyle.floating(colors.dark, radiusDp(owner), effective), viewport).also {
                    HostMemoryPressureBridge.registerBinding(it)
                }
            }
            prism?.notifyPositionChanged()
            active.notifyContentChanged()
            scheduleBackdropProbe(owner)
            wake()
        } catch (failure: Throwable) { release()?.takeUnless { it === failure }?.let(failure::addSuppressed); throw failure }
    }

    private fun updateSessionGeometryInPlace(owner: View, minorJitter: Boolean) {
        syncTarget()
        viewport?.sync()
        if (!minorJitter) {
            if (currentSessionPrism) {
                prism?.update(prismOptions(owner))
            } else {
                binding?.update(HostSurfaceStyle.floating(colors.dark, radiusDp(owner), activeAppearance))
            }
            glow?.let {
                if (it.left != 0 || it.top != 0 || it.right != width || it.bottom != height) {
                    it.layout(0, 0, width, height)
                }
            }
        }
        session?.notifyPositionChanged()
        prism?.notifyPositionChanged()
        if (!minorJitter && width > 0 && height > 0) {
            session?.notifyContentChanged()
        }
    }

    private fun applyAppearanceInPlace(owner: View, effective: HostChromeAppearance) {
        activeAppearance = effective
        if (currentSessionPrism) {
            prism?.update(prismOptions(owner))
        } else {
            binding?.update(HostSurfaceStyle.floating(colors.dark, radiusDp(owner), effective))
        }
    }

    private fun syncAppearanceOrSchedule(owner: View): Boolean {
        val next = resolvedAppearance()
        if (next == activeAppearance) return false
        if (target == null) {
            activeAppearance = next
            return true
        }
        if ((next.material == HostGlassMaterial.PRISM) != currentSessionPrism) {
            return true
        }
        applyAppearanceInPlace(owner, next)
        return true
    }

    private fun syncTarget() {
        val target = target ?: return
        val root = overlay ?: return
        root.getLocationInWindow(location)
        val left = (x - location[0]).roundToInt(); val top = (y - location[1]).roundToInt()
        if (target.width != width || target.height != height)
            target.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        if (target.left != left || target.top != top || target.width != width || target.height != height)
            target.layout(left, top, left + width, top + height)
    }

    /** An independently drawn feed can be sampled; a full-screen Compose ancestor never can. */
    private fun independentContent(owner: View): ViewGroup? {
        val root = owner.rootView as? ViewGroup ?: return null
        val halo = (72f * owner.resources.displayMetrics.density).roundToInt()
        var seen = 0
        fun visit(group: ViewGroup, depth: Int): ViewGroup? {
            if (depth > 24 || ++seen > 2048 || !group.isShown || group.alpha <= 0f || group is HostDockLayer) return null
            val name = group.javaClass.name
            if (name.contains("biliplayer", true) || name.contains("player", true)) return null
            if (recyclerTypes.matches(group.javaClass) && HostViewVisibility.visible(group, sourceBounds)) {
                group.getLocationInWindow(location)
                if (location[0] < x + width + halo && location[0] + group.width > x - halo &&
                    location[1] < y + height + halo && location[1] + group.height > y - halo) return group
            }
            for (i in 0 until group.childCount) (group.getChildAt(i) as? ViewGroup)?.let { visit(it, depth + 1)?.let { found -> return found } }
            return null
        }
        return visit(root, 0)
    }

    private fun wake() {
        if (posted) return
        val owner = owner.get()?.takeIf { it.isAttachedToWindow } ?: return
        posted = true
        owner.postOnAnimation(frameWake)
    }

    internal fun failure(error: Throwable) {
        if (failed) return
        failed = true
        backdropRecovery.clear()
        owner.get()?.let { runCatching { it.removeOnAttachStateChangeListener(attach) } }.let { }
        release(dispose = true)?.takeUnless { it === error }?.let { runCatching { error.addSuppressed(it) } }
        val owned = nativeOwners.drain()
        // The surface and every native backdrop keep separate identity leases.
        if (owned.isNotEmpty()) runCatching {
            owner.get()?.post {
                HostThreadGuard.run("host.chrome.restore") {
                    var first: Throwable? = null
                    owned.forEach { (node, expected, original) ->
                        try {
                            api.restore(node, expected, original)
                        } catch (error: Throwable) {
                            val previous = first
                            if (previous == null) first = error else runCatching { previous.addSuppressed(error) }
                        }
                    }
                    first?.let { throw it }
                }
            }
        }
        if (compositionObserved) compositionDirty = true
        wake()
        runCatching { onError(error) }
    }

    /**
     * Clear ownership first, then release every resource even when one close operation fails.
     * A rebuild (new sample source or row size) keeps the host layout it is about to need again;
     * only [dispose] (failure, detach) gives the header and the feed layout back.
     */
    private fun release(dispose: Boolean = false): Throwable? {
        val currentOwner = owner.get()
        val hadProbe = probeAt != null
        probeAt = null; posted = false
        val oldObserver = observer; observer = null
        val oldTarget = target; target = null
        val oldOverlay = overlay; overlay = null
        val oldPrism = prism; prism = null
        val oldBinding = binding; binding = null
        val oldSession = session; session = null
        val oldViewport = viewport; viewport = null
        if (replacementReady && compositionObserved) compositionDirty = true
        source = null; version = null; paused = false; replacementReady = false; capsule = null
        wallpaperBehindArmed = false; wallpaperBehindCached = false
        gpuCheckedAt = 0L; gpuBacked = false
        if (dispose) theme.invalidate()
        oldTarget?.wake = null
        var failure: Throwable? = null
        fun close(action: () -> Unit) {
            runCatching(action).onFailure { error ->
                val previous = failure
                if (previous == null) failure = error else if (previous !== error) runCatching { previous.addSuppressed(error) }
            }
        }
        close { cancelContentRefresh() }
        if (hadProbe) close { currentOwner?.removeCallbacks(backdropProbe) }
        close { currentOwner?.removeCallbacks(frameWake) }
        close { oldObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(preDraw) }
        close { oldObserver?.takeIf { it.isAlive }?.removeOnScrollChangedListener(scrollChanged) }
        close { oldPrism?.close() }
        close { oldBinding?.close() }
        close { oldSession?.setListener(null) }
        close { oldSession?.close() }
        close { oldViewport?.close() }
        close { oldTarget?.let { oldOverlay?.overlay?.remove(it) } }
        close { glow?.resetGestureState() }
        if (dispose) {
            dockInsetsSeen = false
            hasMeasuredWidth = false
            measuredWidthPx = -1
            layoutObserved = false
            layoutDirty = false
            dockLayout = null
            dockLayoutRead = false
            close { releaseRuntimeObservers() }
            close { header.restore() }
            close { float?.restore() }
            close { bottomFloat?.restore() }
        }
        return failure
    }

    private fun canRetainGpuFrame(now: Long): Boolean =
        HostUiPowerPolicy.canRetainGpuFrame(HostUiPowerPolicy.current.retainsGpuFrames, AndroidVersion.code) {
            if (gpuCheckedAt == 0L || now - gpuCheckedAt >= gpuRecheckMs) {
                gpuBacked = surfaceGpuBacked()
                gpuCheckedAt = now
            }
            gpuBacked
        }

    private fun surfaceGpuBacked(): Boolean {
        val active = session?.diagnostics() ?: return false
        if (active.paused || active.lastFailure != LumenSurfaceFailure.NONE) return false
        val backend = prism?.diagnostics()?.backdropBackend ?: binding?.diagnostics()?.backend ?: return false
        return backend == LumenSurfaceBackend.GPU
    }

    private fun cancelContentRefresh() {
        owner.get()?.removeCallbacks(contentRefresh)
        coalescer.cancel()
    }

    private fun onContentRefreshTimer() {
        if (failed || paused) return
        val remaining = coalescer.onTimer(SystemClock.uptimeMillis())
        if (remaining == ContentRefreshCoalescer.NOW) notifyUpdatedContent()
        else if (remaining > 0L) owner.get()?.postOnAnimationDelayed(contentRefresh, remaining)
    }

    private fun notifyUpdatedContent() {
        if (canRetainGpuFrame(SystemClock.uptimeMillis())) viewport?.coordinateView?.invalidate()
        else session?.notifyContentChanged()
    }
}
