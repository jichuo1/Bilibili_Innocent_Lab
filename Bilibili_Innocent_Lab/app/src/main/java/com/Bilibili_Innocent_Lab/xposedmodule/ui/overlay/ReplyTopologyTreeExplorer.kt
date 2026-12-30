// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.ui.overlay

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.TextUtils
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import io.github.jichuo1.meguviz.android.extensions.toast
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.overlays.HostOverlaySurfaces
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.replytopology.ReplyTopologyGraph
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.replytopology.ReplyTopologyNodeFlags
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.replytopology.ReplyTopologyPath
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.replytopology.ReplyTopologyTreeLayout
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.PredictiveBackApi33
import kotlin.math.roundToInt

/** 宿主同窗口内的全屏覆盖层；不创建 Activity/Dialog，也不改宿主窗口标志。 */
internal class ReplyTopologyTreeExplorer(
    context: Context,
    private val theme: ReplyTopologyPanelTheme,
    private val strings: ReplyTopologyPanelStrings,
    onLocate: (Long) -> Boolean,
    onText: (View, CharSequence) -> Unit,
    onRetry: () -> Unit,
    onContinue: () -> Unit,
    onClose: (ReplyTopologyTreeExplorer) -> Unit,
    onProbeVisibility: ((Long) -> Unit)? = null,
    onForceRefreshVisibility: ((Long) -> Unit)? = null,
    onAppealVisibility: ((Long) -> Unit)? = null
) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private val surfaces = HostOverlaySurfaces(this, theme.backgroundColor, theme.strokeColor,
        Color.red(theme.backgroundColor) < 128, radiusDp = 0f)
    private val controls = ArrayList<TextView>()
    private val safeInsets = Rect()
    private val title = TextView(context)
    private val scope = TextView(context)
    private val selection = TextView(context)
    private val visibilityStatus = TextView(context)
    private val status = TextView(context)
    private val retryButton = chip(strings.retry)
    private val continueButton = chip(strings.continueLoading)
    private val pathButton = chip(strings.viewPath)
    private val locateButton = chip(strings.treeLocate)
    private val textButton = chip(strings.treeText)
    private val probeButton = chip(strings.probeVisibility)
    private val appealButton = chip(strings.probeAppealAction)
    private val fullButton = chip(strings.completeTree)
    private var graph: ReplyTopologyGraph? = null
    private var pathIndex: ReplyTopologyPath.Index? = null
    private var layout: ReplyTopologyTreeLayout? = null
    private var selectedRpid: Long? = null
    private var pathRpid: Long? = null
    private var canProbeVisibility = false
    private var probingVisibility = false
    private var canAppealVisibility = false
    private var selfMid: Long = 0L
    private var selfSentRpids: Set<Long> = emptySet()
    private var locate: ((Long) -> Boolean)? = onLocate
    private var text: ((View, CharSequence) -> Unit)? = onText
    private var retry: (() -> Unit)? = onRetry
    private var continueLoading: (() -> Unit)? = onContinue
    private var close: ((ReplyTopologyTreeExplorer) -> Unit)? = onClose
    private var probeVisibility: ((Long) -> Unit)? = onProbeVisibility
    private var forceRefreshVisibility: ((Long) -> Unit)? = onForceRefreshVisibility
    private var appealVisibility: ((Long) -> Unit)? = onAppealVisibility
    private var released = false
    private var backDispatcher: Any? = null
    private var backCallback: Any? = null
    private val tree = ReplyTopologyTreeCanvas(context, theme, strings) {
        selectedRpid = it
        pathRpid = it
        treeFocusChanged()
        updateSelection()
    }

    init {
        orientation = VERTICAL
        isClickable = true
        isFocusable = true
        isFocusableInTouchMode = true
        val header = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
        title.apply { textSize = 17f; setTextColor(theme.primaryTextColor); maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        val closeButton = chip("×").apply { contentDescription = strings.closeTree; textSize = 24f }
        closeButton.setOnClickListener { HostThreadGuard.run("reply_topology.tree_close") { close?.invoke(this) } }
        header.addView(title, LayoutParams(0, dp(46), 1f))
        header.addView(closeButton, LayoutParams(dp(44), dp(44)))
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, dp(48)))
        scope.apply { textSize = 11f; setTextColor(theme.secondaryTextColor); maxLines = 2 }
        addView(scope, LayoutParams(LayoutParams.MATCH_PARENT, dp(38)))
        val toolbar = LinearLayout(context).apply { orientation = HORIZONTAL }
        val fit = chip(strings.treeFit)
        val center = chip(strings.treeCenter)
        val minus = chip("−")
        val plus = chip("+")
        fit.setOnClickListener { HostThreadGuard.run("reply_topology.tree_fit") { tree.fitView() } }
        center.setOnClickListener { HostThreadGuard.run("reply_topology.tree_center") { tree.centerSelected() } }
        minus.setOnClickListener { HostThreadGuard.run("reply_topology.tree_zoom_out") { tree.zoomBy(0.8) } }
        plus.setOnClickListener { HostThreadGuard.run("reply_topology.tree_zoom_in") { tree.zoomBy(1.25) } }
        fullButton.setOnClickListener { HostThreadGuard.run("reply_topology.tree_full") { showFull() } }
        listOf(fullButton, fit, center, minus, plus).forEach { toolbar.addView(it, LayoutParams(LayoutParams.WRAP_CONTENT, dp(34))) }
        addView(scroll(toolbar), LayoutParams(LayoutParams.MATCH_PARENT, dp(38)))
        val stateRow = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
        status.apply { textSize = 11f; setTextColor(theme.secondaryTextColor); maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        retryButton.setOnClickListener { HostThreadGuard.run("reply_topology.tree_retry") { retry?.invoke() } }
        continueButton.setOnClickListener { HostThreadGuard.run("reply_topology.tree_continue") { continueLoading?.invoke() } }
        stateRow.addView(status, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        stateRow.addView(retryButton, LayoutParams(LayoutParams.WRAP_CONTENT, dp(32)))
        stateRow.addView(continueButton, LayoutParams(LayoutParams.WRAP_CONTENT, dp(32)))
        addView(stateRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(44)))
        addView(tree, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        selection.apply { textSize = 12f; setTextColor(theme.secondaryTextColor); maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        addView(selection, LayoutParams(LayoutParams.MATCH_PARENT, dp(28)))
        visibilityStatus.apply {
            textSize = 11f
            setTextColor(theme.secondaryTextColor)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        addView(visibilityStatus, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val actions = LinearLayout(context).apply { orientation = HORIZONTAL }
        pathButton.setOnClickListener {
            HostThreadGuard.run("reply_topology.tree_path") { selectedRpid?.let { showPath(it) } }
        }
        locateButton.setOnClickListener {
            HostThreadGuard.run("reply_topology.tree_locate") {
                val rpid = selectedRpid ?: return@run
                if (locate?.invoke(rpid) == true) close?.invoke(this)
                else context.toast(strings.treeFilteredTarget)
            }
        }
        textButton.setOnClickListener {
            HostThreadGuard.run("reply_topology.tree_text") {
                val value = graph ?: return@run
                val index = selectedRpid?.let { pathIndex?.indexOf(it) } ?: -1
                if (index >= 0 && textAllowed(value, index)) text?.invoke(textButton, value.messagePreviews[index])
            }
        }
        probeButton.setOnClickListener {
            HostThreadGuard.run("reply_topology.tree_probe_visibility") {
                val rpid = selectedRpid ?: return@run
                if (canProbeVisibility && !probingVisibility) probeVisibility?.invoke(rpid)
            }
        }
        probeButton.setOnLongClickListener {
            var handled = false
            HostThreadGuard.run("reply_topology.tree_probe_refresh") {
                val rpid = selectedRpid ?: return@run
                if (canProbeVisibility && !probingVisibility) {
                    forceRefreshVisibility?.invoke(rpid)
                    handled = true
                }
            }
            handled
        }
        appealButton.visibility = View.GONE
        appealButton.setOnClickListener {
            HostThreadGuard.run("reply_topology.tree_probe_appeal") {
                val rpid = selectedRpid ?: return@run
                if (canProbeVisibility && canAppealVisibility && !probingVisibility) {
                    appealVisibility?.invoke(rpid)
                }
            }
        }
        listOf(pathButton, locateButton, textButton, probeButton, appealButton).forEach {
            actions.addView(it, LayoutParams(LayoutParams.WRAP_CONTENT, dp(36)))
        }
        addView(scroll(actions), LayoutParams(LayoutParams.MATCH_PARENT, dp(40)))
        updateState(ReplyTopologyPanelState(ReplyTopologyPanelPhase.IDLE))
        updateSelection()
    }

    fun submit(value: ReplyTopologyGraph, selected: Long? = selectedRpid, initialPath: Long? = null) {
        if (released) return
        if (graph != null && graph?.key != value.key) { close?.invoke(this); return }
        if (graph === value && selectedRpid == selected && initialPath == null) return
        val initial = graph == null
        if (graph !== value) {
            pathIndex = ReplyTopologyPath.Index(value)
            layout = ReplyTopologyTreeLayout(value)
        }
        graph = value
        selectedRpid = selected?.takeIf { requireNotNull(pathIndex).indexOf(it) >= 0 }
        if (initial) pathRpid = initialPath
        if (pathRpid != null && requireNotNull(pathIndex).indexOf(requireNotNull(pathRpid)) < 0) pathRpid = null
        rebuild(reset = initial)
    }

    fun showFull() { if (released) return; pathRpid = null; treeFocusChanged() }
    fun selection(): Long? = selectedRpid
    fun showPath(rpid: Long) {
        if (released || pathIndex?.indexOf(rpid)?.takeIf { it >= 0 } == null) return
        selectedRpid = rpid
        pathRpid = rpid
        rebuild(reset = false)
        tree.centerSelected()
    }

    private fun rebuild(reset: Boolean) {
        if (graph == null) return
        title.text = strings.completeTree
        tree.submit(requireNotNull(layout), selectedRpid, reset)
        treeFocusChanged()
        updateSelection()
    }

    private fun treeFocusChanged() {
        val value = graph ?: return
        val focus = pathRpid?.let { pathIndex?.focus(it) }
        tree.setFocus(focus)
        scope.text = if (focus == null) "${strings.treeLoadedFormat.format(value.size)} · ${strings.treeGestureHint}" else strings.pathScopeHint
        fullButton.visibility = if (focus == null) View.GONE else View.VISIBLE
    }

    fun updateState(state: ReplyTopologyPanelState) {
        if (released) return
        val message = state.message?.takeIf { it.isNotBlank() } ?: when (state.phase) {
            ReplyTopologyPanelPhase.IDLE -> strings.idleMessage
            ReplyTopologyPanelPhase.LOADING -> strings.loadingMessage
            ReplyTopologyPanelPhase.COMPLETE -> strings.completeMessage
            ReplyTopologyPanelPhase.PARTIAL -> strings.partialMessage
            ReplyTopologyPanelPhase.ERROR -> strings.errorMessage
            ReplyTopologyPanelPhase.RESOURCE_LIMIT -> strings.resourceLimitMessage
            ReplyTopologyPanelPhase.LOCATING -> strings.locatingMessage
        }
        val progress = state.expectedCount?.takeIf { it > 0 }?.let { "${state.loadedCount}/$it" } ?: state.loadedCount.toString()
        status.text = "$message · $progress"
        status.setTextColor(if (state.phase == ReplyTopologyPanelPhase.ERROR) theme.errorColor else theme.secondaryTextColor)
        retryButton.visibility = if (state.canRetry) View.VISIBLE else View.GONE
        continueButton.visibility = if (state.canContinue) View.VISIBLE else View.GONE
        canProbeVisibility = state.canProbeVisibility
        probingVisibility = state.probingVisibility
        canAppealVisibility = state.canAppealVisibility
        selfMid = state.selfMid
        selfSentRpids = state.selfSentRpids
        val visText = state.visibilityMessage?.takeIf { it.isNotBlank() }
        visibilityStatus.visibility = if (visText != null) View.VISIBLE else View.GONE
        visibilityStatus.text = visText.orEmpty()
        updateProbeButtonState()
    }

    private fun updateProbeButtonState() {
        val value = graph
        val index = selectedRpid?.let { pathIndex?.indexOf(it) } ?: -1
        val canProbeNode = value != null && index >= 0 &&
            probeAllowed(value, index) &&
            isSelfAuthoredNode(value, index)
        probeButton.visibility = if (canProbeVisibility && canProbeNode) View.VISIBLE else View.GONE
        probeButton.isEnabled = canProbeVisibility && !probingVisibility && canProbeNode
        probeButton.text = if (probingVisibility) strings.probingVisibilityChip else strings.probeVisibility
        probeButton.alpha = if (probeButton.isEnabled) 1f else 0.45f
        val showAppeal = canProbeVisibility && canAppealVisibility && !probingVisibility && canProbeNode
        appealButton.visibility = if (showAppeal) View.VISIBLE else View.GONE
        appealButton.isEnabled = showAppeal
    }

    private fun isSelfAuthoredNode(value: ReplyTopologyGraph, index: Int): Boolean {
        val authorMid = value.authorMids[index]
        if (selfMid > 0L && authorMid > 0L && authorMid == selfMid) return true
        val rpid = value.rpids[index]
        return rpid > 0L && rpid in selfSentRpids
    }

    private fun updateSelection() {
        val value = graph
        val index = selectedRpid?.let { pathIndex?.indexOf(it) } ?: -1
        pathButton.isEnabled = index >= 0
        locateButton.isEnabled = index >= 0
        textButton.isEnabled = value != null && index >= 0 && textAllowed(value, index)
        listOf(pathButton, locateButton, textButton).forEach { it.alpha = if (it.isEnabled) 1f else 0.45f }
        updateProbeButtonState()
        selection.text = if (value != null && index >= 0) {
            "${value.authorNames[index].ifBlank { strings.unknownAuthor }} · ${strings.depthLabel(value.depths[index])}"
        } else strings.treeSelectHint
    }

    private fun probeAllowed(value: ReplyTopologyGraph, index: Int): Boolean =
        value.rpids[index] > 0L && value.flags[index] and
            (ReplyTopologyNodeFlags.PLACEHOLDER or ReplyTopologyNodeFlags.UNAVAILABLE) == 0

    private fun textAllowed(value: ReplyTopologyGraph, index: Int): Boolean =
        value.messagePreviews[index].isNotBlank() && value.flags[index] and
            (ReplyTopologyNodeFlags.PLACEHOLDER or ReplyTopologyNodeFlags.FILTERED or ReplyTopologyNodeFlags.UNAVAILABLE) == 0

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK && !released) {
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) HostThreadGuard.run("reply_topology.tree_back") { close?.invoke(this) }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        HostThreadGuard.run("reply_topology.tree_attach") {
            updateInsets()
            requestFocus()
            if (Build.VERSION.SDK_INT >= 33) {
                val callback = PredictiveBackApi33.plainCallback { HostThreadGuard.run("reply_topology.tree_predictive_back") { close?.invoke(this) } }
                val dispatcher = PredictiveBackApi33.registerView(this, callback)
                if (dispatcher != null) { backCallback = callback; backDispatcher = dispatcher }
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!released) HostThreadGuard.run("reply_topology.tree_resize") { updateInsets() }
    }

    private fun updateInsets() {
        replyTopologyWindowInsets(this, safeInsets)
        val left = safeInsets.left + dp(10)
        val top = safeInsets.top + dp(6)
        val right = safeInsets.right + dp(10)
        val bottom = safeInsets.bottom + dp(6)
        if (paddingLeft != left || paddingTop != top || paddingRight != right || paddingBottom != bottom) {
            setPadding(left, top, right, bottom)
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        HostThreadGuard.run("reply_topology.tree_detach") {
            if (!released) close?.invoke(this)
            release()
        }
    }

    fun release() {
        if (released) return
        released = true
        surfaces.close()
        animate().cancel()
        if (Build.VERSION.SDK_INT >= 33) {
            val dispatcher = backDispatcher
            val callback = backCallback
            if (dispatcher != null && callback != null) runCatching { PredictiveBackApi33.unregister(dispatcher, callback) }
        }
        backDispatcher = null; backCallback = null
        tree.release()
        controls.forEach { it.setOnClickListener(null) }
        controls.forEach { it.setOnLongClickListener(null) }
        controls.clear()
        graph = null; pathIndex = null; layout = null; selectedRpid = null; pathRpid = null
        selfSentRpids = emptySet()
        locate = null; text = null; retry = null; continueLoading = null; close = null
        probeVisibility = null; forceRefreshVisibility = null; appealVisibility = null
    }

    private fun chip(label: String) = TextView(context).apply {
        text = label; textSize = 12f; setTextColor(theme.accentColor)
        gravity = android.view.Gravity.CENTER
        setPadding(dp(10), 0, dp(10), 0)
        isClickable = true; isFocusable = true
        surfaces.chip(this, ReplyTopologyPanelTheme.blendColor(theme.backgroundColor, theme.accentColor, 0.12f), 10f)
        foreground = RippleDrawable(ColorStateList.valueOf(theme.rippleColor), null, null)
    }.also { controls += it }

    private fun scroll(row: LinearLayout) = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(row, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }
    private fun dp(value: Int): Int = (value * density).roundToInt()
}
