// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

@file:Suppress("SetTextI18n")

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui.PluginManagementDialogController
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui.PluginManagerSnapshotCache
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui.PluginModalHost
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui.PluginPermissionCenter
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostReceiptClient
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.settings.prefs
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsConsentStore
import com.Bilibili_Innocent_Lab.xposedmodule.ui.PredictiveBack
import com.Bilibili_Innocent_Lab.xposedmodule.ui.skin.activity.SkinnedActivity
import com.Bilibili_Innocent_Lab.xposedmodule.ui.theme.MonetColors
import com.lumen.coacervation.engine.liquid.LiquidStaticBackdropHost
import com.lumen.coacervation.engine.motion.morph.ContainerMorphController
import com.lumen.coacervation.engine.motion.morph.ContainerMorphOrigin
import io.github.jichuo1.meguviz.android.runtime.core.Registration

/** 独立「插件权限详情」子页面：使用 Lumen 标准容器形变与标题飞行连贯展开，承接单插件授权与撤销操作。 */
class PluginPermissionDetailActivity : SkinnedActivity(),
    LiquidStaticBackdropHost {

    companion object {
        private const val EXTRA_PLUGIN_ID = "plugin_permission_plugin_id"
        private const val EXTRA_PLUGIN_DISPLAY_NAME = "plugin_permission_plugin_display_name"
        private const val KEY_DETAIL_STATE = "plugin_permission_detail_state"

        internal fun populateIntent(intent: Intent, pluginId: String, displayName: String? = null): Intent = intent.apply {
            putExtra(EXTRA_PLUGIN_ID, pluginId)
            if (!displayName.isNullOrBlank()) {
                putExtra(EXTRA_PLUGIN_DISPLAY_NAME, displayName)
            }
        }

        internal fun openIntent(context: Context, pluginId: String, displayName: String? = null): Intent =
            populateIntent(Intent(context, classOf<PluginPermissionDetailActivity>()), pluginId, displayName)
    }

    private val morphDelegate by lazy(LazyThreadSafetyMode.NONE) {
        ContainerMorphActivityDelegate(this)
    }
    private val mainHandler get() = morphDelegate.mainHandler

    private lateinit var motionHost: SettingsBackupMotionHost
    private lateinit var motionController: ContainerMorphController
    private lateinit var permissionContent: LinearLayout
    private var permissionCenter: PluginPermissionCenter? = null
    private var toolbarTitleView: TextView? = null
    private var insetsRegistration: Registration? = null

    private var activeDialog: Dialog? = null
    private var diagnosticsQueryGen = 0L

    private val pluginModalHost: PluginModalHost = object : PluginModalHost {
        override val activity: SkinnedActivity
            get() = this@PluginPermissionDetailActivity
        override val monetColors: MonetColors
            get() = this@PluginPermissionDetailActivity.monetColors
        override val isLiquidSkinEffective: Boolean
            get() = this@PluginPermissionDetailActivity.isLiquidSkinEffective
        override val isMaterialYouSkinEffective: Boolean
            get() = this@PluginPermissionDetailActivity.isMaterialYouSkinEffective

        override fun skinCardBackground(color: Int, radiusDp: Float): Drawable =
            this@PluginPermissionDetailActivity.skinCardBackground(color, radiusDp)

        override fun skinModalBackground(color: Int, radiusDp: Float): Drawable =
            this@PluginPermissionDetailActivity.skinModalBackground(color, radiusDp)

        override fun skinActionButton(view: TextView, filled: Boolean, radiusDp: Float) =
            this@PluginPermissionDetailActivity.skinActionButton(view, filled, radiusDp)

        override fun skinStatusChip(view: TextView, accent: Int, radiusDp: Float) =
            this@PluginPermissionDetailActivity.skinStatusChip(view, accent, radiusDp)

        override fun stylePreparedSkinControls(root: View) =
            this@PluginPermissionDetailActivity.stylePreparedSkinControls(root)

        override fun notifyPreparedSkinPositionChanged() =
            this@PluginPermissionDetailActivity.notifyPreparedSkinPositionChanged()

        override fun currentActiveDialog(): Dialog? = activeDialog

        override fun onActiveDialogChanged(dialog: Dialog?) {
            activeDialog = dialog
        }

        override fun installModalScrollStretch(scrollTarget: View, isStretchAllowed: () -> Boolean): View? =
            this@PluginPermissionDetailActivity.installPreparedLiquidStretch(scrollTarget, isStretchAllowed)

        override fun launchImportPluginPicker() = Unit
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!UserTermsConsentStore.readOrInitialize(applicationContext).isAuthorized) {
            finish()
            return
        }
        val pluginId = intent?.getStringExtra(EXTRA_PLUGIN_ID)?.takeIf { it.isNotBlank() }
        if (pluginId == null) {
            finish()
            return
        }
        prepareSkinSession()
        morphDelegate.suppressSystemTransitions()
        window.decorView.setBackgroundColor(Color.TRANSPARENT)

        val launchOrigin = ContainerMorphOrigin.from(intent)
        val allowLaunchOriginForExit = savedInstanceState == null
        val savedState = savedInstanceState?.getBundle(KEY_DETAIL_STATE)
        val initialTitle = intent?.getStringExtra(EXTRA_PLUGIN_DISPLAY_NAME)?.takeIf { it.isNotBlank() }
            ?: PluginManagementDialogController.peekPermissionCenterItems()
                ?.firstOrNull { it.state.entry.pluginId == pluginId }
                ?.displayName
            ?: pluginId

        val collapsedSurfaceColor = if (isLiquidSkinEffective) {
            ColorUtils.setAlphaComponent(monetColors.surface, 0x74)
        } else monetColors.surfaceVariant
        val expandedSurfaceColor = if (isLiquidSkinEffective) {
            ColorUtils.setAlphaComponent(monetColors.surface, 0x28)
        } else monetColors.background
        motionHost = SettingsBackupMotionHost(
            context = this,
            collapsedSurfaceColor = collapsedSurfaceColor,
            expandedSurfaceColor = expandedSurfaceColor,
            titleColor = getColor(R.color.colorTextGray),
            sourceTitle = initialTitle
        )
        motionHost.followScreenCorners = true
        motionHost.setMotionSurfaceBackground(skinMotionSurfaceBackground(monetColors.surfaceVariant, 15f))
        motionController = ContainerMorphController(
            activity = this,
            host = motionHost,
            notifyPositionChanged = ::notifyPreparedSkinPositionChanged,
            destination = PluginPermissionDetailActivity::class.java,
            launchOrigin = launchOrigin,
            allowLaunchOriginForExit = allowLaunchOriginForExit,
            destinationTitle = { toolbarTitleView },
            collapsedCornerRadiusDp = 15f,
            isBusinessBlocked = { activeDialog != null },
            onMotionStarted = ::onMotionStarted,
            onExpanded = ::onMotionExpanded
        )

        val root = buildRoot(pluginId, initialTitle, savedState)
        setContentView(motionHost)
        motionHost.replacePage(root, requireNotNull(toolbarTitleView))
        installMorphContentInsets(root)
        bindPreparedSkinRoot(motionHost.liquidBackdropRoot()) {
            if (!isFinishing && !isDestroyed) recreate()
        }
        morphDelegate.attachPredictiveBack(
            motionController,
            animateProgress = PredictiveBack.isSystemEnforced ||
                prefs().getBoolean(HookEntry.PREF_PREDICTIVE_BACK_ENABLED, false)
        )
        motionController.start(savedInstanceState == null)
    }

    override fun onStart() {
        super.onStart()
        queryLiveDiagnosticsAsync()
        permissionCenter?.refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        permissionCenter?.saveState()?.let { outState.putBundle(KEY_DETAIL_STATE, it) }
    }

    override fun onDestroy() {
        diagnosticsQueryGen++
        insetsRegistration?.close()
        insetsRegistration = null
        permissionCenter?.close()
        permissionCenter = null
        activeDialog?.dismiss()
        activeDialog = null
        toolbarTitleView = null
        if (::motionController.isInitialized) motionController.onDestroy()
        morphDelegate.onDestroy(null, ::finishPreparedLiquidStretch)
        super.onDestroy()
    }

    private fun handleBack() = motionController.commitBack()

    private fun queryLiveDiagnosticsAsync() {
        val token = ++diagnosticsQueryGen
        val baseline = PluginManagementDialogController.peekRuntimeDiagnostics()
        HostReceiptClient.queryPluginDiagnostics(applicationContext, allowWake = false) { snapshot ->
            mainHandler.post {
                if (isFinishing || isDestroyed || token != diagnosticsQueryGen) return@post
                PluginManagementDialogController.recordDiagnostics(snapshot)
                if (!PluginManagerSnapshotCache.areDiagnosticsVisuallyEquivalent(baseline, snapshot)) {
                    permissionCenter?.refresh()
                }
            }
        }
    }

    private fun onMotionStarted() {
        motionHost.followScreenCorners = true
        finishPageStretch()
    }

    private fun onMotionExpanded() {
        motionHost.followScreenCorners = false
        installPageStretch()
    }

    private fun installPageStretch() {
        val target = permissionCenter?.scrollTarget ?: return
        morphDelegate.installStretch(target) { scroll ->
            installPreparedLiquidStretch(scroll) {
                motionController.isSettledExpanded
            }
        }
    }

    private fun finishPageStretch() {
        morphDelegate.finishStretch(::finishPreparedLiquidStretch)
    }

    private fun installMorphContentInsets(pageRoot: View) {
        insetsRegistration?.close()
        insetsRegistration = observeModuleInsets(motionHost) { snapshot ->
            val safe = snapshot.combined(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            motionHost.setPadding(0, 0, 0, 0)
            val pageContainer = (pageRoot.parent as? View)?.takeIf { it.parent === motionHost }
                ?: motionHost.getChildAt(2)
            pageContainer?.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            if (Build.VERSION.SDK_INT >= 31) {
                motionHost.rootWindowInsets?.let { motionHost.onApplyWindowInsets(it) }
            }
        }
        ViewCompat.requestApplyInsets(motionHost)
    }

    private fun buildRoot(pluginId: String, initialTitle: String, savedState: Bundle?): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        ViewCompat.setAccessibilityPaneTitle(root, initialTitle)
        root.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE

        val toolbar = buildToolbar(initialTitle)
        root.addView(
            toolbar,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        permissionContent = LinearLayout(this).apply {
            id = R.id.plugin_permission_center_content
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPaddingRelative(dp(15), dp(10), dp(15), dp(24))
        }
        val center = PluginPermissionCenter(
            host = pluginModalHost,
            content = permissionContent,
            route = PluginPermissionCenter.Route.PluginDetail(pluginId),
            onTitleResolved = { resolved ->
                if (toolbarTitleView?.text?.toString() != resolved) {
                    toolbarTitleView?.text = resolved
                    ViewCompat.setAccessibilityPaneTitle(root, resolved)
                }
            },
            savedState = savedState
        )
        permissionCenter = center
        bindPreparedSkinScrollHost(center.scrollTarget)
        root.addView(permissionContent, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        root.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            val w = right - left
            val h = root.height
            if (w <= 0 || h <= 0) return@addOnLayoutChangeListener
            val density = resources.displayMetrics.density
            val metrics = AdaptiveWindowLayout.classifyPx(w, h, density)
            val maxW = AdaptiveWindowLayout.contentMaxWidthPx(metrics, density)
            val sidePad = AdaptiveWindowLayout.horizontalContentPaddingPx(w, maxW, dp(15))
            if (permissionContent.paddingStart != sidePad || permissionContent.paddingEnd != sidePad) {
                permissionContent.setPaddingRelative(sidePad, dp(10), sidePad, dp(24))
            }
            val toolbarStart = maxOf(dp(4), sidePad - dp(11))
            val toolbarEnd = maxOf(dp(12), sidePad)
            if (toolbar.paddingStart != toolbarStart || toolbar.paddingEnd != toolbarEnd) {
                toolbar.setPaddingRelative(toolbarStart, dp(4), toolbarEnd, dp(4))
            }
        }
        return root
    }

    private fun buildToolbar(titleText: String): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(60)
        clipChildren = false
        clipToPadding = false
        setPadding(dp(4), dp(4), dp(12), dp(4))

        addView(TextView(this@PluginPermissionDetailActivity).apply {
            text = "←"
            contentDescription = getString(R.string.plugin_manager_back)
            gravity = Gravity.CENTER
            textSize = 22f
            setTextColor(getColor(R.color.colorTextGray))
            isClickable = true
            isFocusable = true
            background = skinSelfRippleBackground(24f)
            setOnClickListener { handleBack() }
            motionHost.registerNavigationBack(this)
        }, LinearLayout.LayoutParams(dp(48), dp(48)))

        addView(TextView(this@PluginPermissionDetailActivity).apply {
            toolbarTitleView = this
            text = titleText
            textSize = 17f
            setTextColor(getColor(R.color.colorTextGray))
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(8)
        })
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
