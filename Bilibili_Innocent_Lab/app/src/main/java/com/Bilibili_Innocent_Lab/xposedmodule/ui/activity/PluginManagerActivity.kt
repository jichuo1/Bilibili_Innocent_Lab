@file:Suppress("SetTextI18n")

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeDiagnosticsSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui.PluginManagementDialogController
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui.PluginModalHost
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostReceiptClient
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.settings.prefs
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsConsentStore
import com.Bilibili_Innocent_Lab.xposedmodule.ui.skin.activity.SkinnedActivity
import com.Bilibili_Innocent_Lab.xposedmodule.ui.theme.MonetColors
import com.lumen.coacervation.engine.liquid.LiquidStaticBackdropHost
import com.lumen.coacervation.engine.motion.morph.ContainerMorphController
import io.github.jichuo1.meguviz.android.runtime.core.Registration

/** 独立「插件管理」全屏二级页面：承接容器形变、滚动视口拉伸、折叠屏自适应布局与离线/联机双态目录。 */
class PluginManagerActivity : SkinnedActivity(),
    LiquidStaticBackdropHost {

    companion object {
        const val EXTRA_HIGHLIGHT_PLUGIN_ID = "highlight_plugin_id"
        private const val KEY_SCROLL_Y = "plugin_manager_scroll_y"
        private const val CONTENT_TRAVEL_DP = 24f

        fun openIntent(context: Context, highlightPluginId: String? = null): Intent =
            Intent(context, classOf<PluginManagerActivity>()).apply {
                if (!highlightPluginId.isNullOrBlank()) {
                    putExtra(EXTRA_HIGHLIGHT_PLUGIN_ID, highlightPluginId)
                }
            }
    }

    private val morphDelegate by lazy(LazyThreadSafetyMode.NONE) {
        ContainerMorphActivityDelegate(this)
    }
    private val mainHandler get() = morphDelegate.mainHandler

    private lateinit var motionHost: SettingsBackupMotionHost
    private lateinit var motionController: ContainerMorphController
    private lateinit var content: LinearLayout

    private var launchOrigin: PluginManagerTransitionOrigin? = null
    private var allowLaunchOriginForExit = true
    private var pickerOpen = false
    private var activeDialog: Dialog? = null
    private var embeddedAttached = false
    private var latestDiagnostics: PluginRuntimeDiagnosticsSnapshot? = null
    private var diagnosticsQueryGen = 0L
    private var scrollView: NestedScrollView? = null
    private var toolbarTitleView: TextView? = null
    private var insetsRegistration: Registration? = null
    private var pendingRestoreScrollY = 0
    private var highlightPluginId: String? = null

    private val openPluginDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        pickerOpen = false
        if (uri != null && !isFinishing && !isDestroyed) {
            PluginManagementDialogController.handlePickedPackageUri(
                host = pluginModalHost,
                uri = uri,
                diagnosticsSnapshot = latestDiagnostics
            )
        }
    }

    private val pluginModalHost: PluginModalHost = object : PluginModalHost {
        override val activity: SkinnedActivity
            get() = this@PluginManagerActivity
        override val monetColors: MonetColors
            get() = this@PluginManagerActivity.monetColors
        override val isLiquidSkinEffective: Boolean
            get() = this@PluginManagerActivity.isLiquidSkinEffective
        override val isMaterialYouSkinEffective: Boolean
            get() = this@PluginManagerActivity.isMaterialYouSkinEffective

        override fun skinCardBackground(color: Int, radiusDp: Float): Drawable =
            this@PluginManagerActivity.skinCardBackground(color, radiusDp)

        override fun skinModalBackground(color: Int, radiusDp: Float): Drawable =
            this@PluginManagerActivity.skinModalBackground(color, radiusDp)

        override fun skinActionButton(view: TextView, filled: Boolean, radiusDp: Float) =
            this@PluginManagerActivity.skinActionButton(view, filled, radiusDp)

        override fun skinStatusChip(view: TextView, accent: Int, radiusDp: Float) =
            this@PluginManagerActivity.skinStatusChip(view, accent, radiusDp)

        override fun stylePreparedSkinControls(root: View) =
            this@PluginManagerActivity.stylePreparedSkinControls(root)

        override fun notifyPreparedSkinPositionChanged() =
            this@PluginManagerActivity.notifyPreparedSkinPositionChanged()

        override fun currentActiveDialog(): Dialog? = activeDialog

        override fun onActiveDialogChanged(dialog: Dialog?) {
            activeDialog = dialog
        }

        override fun installModalScrollStretch(scrollTarget: View, isStretchAllowed: () -> Boolean): View? =
            this@PluginManagerActivity.installPreparedLiquidStretch(scrollTarget, isStretchAllowed)

        override fun launchImportPluginPicker() {
            if (pickerOpen || isFinishing || isDestroyed) return
            pickerOpen = true
            runCatching {
                openPluginDocumentLauncher.launch(arrayOf("*/*"))
            }.onFailure {
                pickerOpen = false
                Toast.makeText(
                    this@PluginManagerActivity,
                    PluginManagementDialogController.importPickerFailedMessage(this@PluginManagerActivity),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!UserTermsConsentStore.readOrInitialize(applicationContext).isAuthorized) {
            finish()
            return
        }
        prepareSkinSession()
        morphDelegate.suppressSystemTransitions()
        window.decorView.setBackgroundColor(Color.TRANSPARENT)

        launchOrigin = PluginManagerTransitionOrigin.from(intent)
        allowLaunchOriginForExit = savedInstanceState == null
        pendingRestoreScrollY = savedInstanceState?.getInt(KEY_SCROLL_Y, 0)?.coerceAtLeast(0) ?: 0
        highlightPluginId = intent?.getStringExtra(EXTRA_HIGHLIGHT_PLUGIN_ID)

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
            sourceTitle = getString(R.string.plugin_manager_title)
        )
        motionHost.followScreenCorners = true
        motionHost.setMotionSurfaceBackground(skinMotionSurfaceBackground(monetColors.surfaceVariant, 15f))
        motionController = ContainerMorphController(
            activity = this,
            host = motionHost,
            notifyPositionChanged = ::notifyPreparedSkinPositionChanged,
            destination = PluginManagerActivity::class.java,
            launchOrigin = null,
            allowLaunchOriginForExit = allowLaunchOriginForExit,
            destinationTitle = { toolbarTitleView },
            isBusinessBlocked = { pickerOpen || activeDialog != null },
            onMotionStarted = ::onMotionStarted,
            onExpanded = ::onMotionExpanded,
            resolveGeometry = { resolveMotionGeometry(it) },
            hasLaunchOrigin = { launchOrigin != null || PluginManagerTransitionOriginRegistry.snapshot() != null }
        )

        val root = buildRoot()
        setContentView(motionHost)
        motionHost.replacePage(root, requireNotNull(toolbarTitleView))
        installMorphContentInsets(root)
        bindPreparedSkinRoot(motionHost.liquidBackdropRoot()) {
            if (!isFinishing && !isDestroyed) recreate()
        }
        morphDelegate.applyPredictiveBack(
            prefs().getBoolean(HookEntry.PREF_PREDICTIVE_BACK_ENABLED, false)
        )
        morphDelegate.attachPredictiveBack(motionController)
        motionController.start(savedInstanceState == null)
    }

    override fun onStart() {
        super.onStart()
        queryLiveDiagnosticsAsync()
        if (embeddedAttached && motionController.isExpanded) {
            PluginManagementDialogController.refreshEmbedded(pluginModalHost)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_SCROLL_Y, scrollView?.scrollY ?: pendingRestoreScrollY)
    }

    override fun onDestroy() {
        diagnosticsQueryGen++
        insetsRegistration?.close()
        insetsRegistration = null
        PluginManagementDialogController.detachEmbedded(this)
        activeDialog?.dismiss()
        activeDialog = null
        scrollView = null
        toolbarTitleView = null
        if (::motionController.isInitialized) motionController.onDestroy()
        morphDelegate.onDestroy(null, ::finishPreparedLiquidStretch)
        super.onDestroy()
    }

    private fun handleBack() = motionController.commitBack()

    private fun onMotionStarted() {
        motionHost.followScreenCorners = true
        finishPageStretch()
    }

    private fun onMotionExpanded() {
        motionHost.followScreenCorners = false
        installPageStretch()
        if (!embeddedAttached) {
            embeddedAttached = true
            PluginManagementDialogController.attachEmbedded(
                host = pluginModalHost,
                bodyContainer = content,
                diagnosticsSnapshot = latestDiagnostics,
                highlightPluginId = highlightPluginId
            )
            applyPendingScrollRestore()
        } else {
            PluginManagementDialogController.updateDiagnostics(latestDiagnostics)
        }
    }

    private fun installPageStretch() {
        morphDelegate.installStretch(scrollView) { target ->
            installPreparedLiquidStretch(target) {
                motionController.isSettledExpanded
            }
        }
    }

    private fun finishPageStretch() {
        morphDelegate.finishStretch(::finishPreparedLiquidStretch)
    }

    private fun queryLiveDiagnosticsAsync() {
        val token = ++diagnosticsQueryGen
        HostReceiptClient.queryPluginDiagnostics(applicationContext, allowWake = false) { snapshot ->
            mainHandler.post {
                if (isFinishing || isDestroyed || token != diagnosticsQueryGen) return@post
                latestDiagnostics = snapshot
                if (embeddedAttached && motionController.isExpanded) {
                    PluginManagementDialogController.updateDiagnostics(snapshot)
                }
            }
        }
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

    private fun buildRoot(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val titleText = getString(R.string.plugin_manager_title)
        ViewCompat.setAccessibilityPaneTitle(root, titleText)
        root.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE

        val toolbar = buildToolbar(titleText)
        root.addView(toolbar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(60)))

        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(15), dp(12), dp(15), dp(28))
            addView(LinearLayout(this@PluginManagerActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(0, dp(32), 0, dp(32))
                addView(
                    ProgressBar(this@PluginManagerActivity),
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
            })
        }
        val scroll = NestedScrollView(this).apply {
            isFillViewport = true
            isVerticalFadingEdgeEnabled = false
            clipToPadding = false
            addView(
                content,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        scrollView = scroll
        bindPreparedSkinScrollHost(scroll)

        root.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            val w = right - left
            val h = root.height
            if (w <= 0 || h <= 0) return@addOnLayoutChangeListener
            val density = resources.displayMetrics.density
            val metrics = AdaptiveWindowLayout.classifyPx(w, h, density)
            val maxW = AdaptiveWindowLayout.contentMaxWidthPx(metrics, density)
            val sidePad = AdaptiveWindowLayout.horizontalContentPaddingPx(w, maxW, dp(15))
            if (content.paddingStart != sidePad || content.paddingEnd != sidePad) {
                content.setPaddingRelative(sidePad, dp(12), sidePad, dp(28))
            }
            val toolbarStart = maxOf(dp(4), sidePad - dp(11))
            val toolbarEnd = maxOf(dp(12), sidePad)
            if (toolbar.paddingStart != toolbarStart || toolbar.paddingEnd != toolbarEnd) {
                toolbar.setPaddingRelative(toolbarStart, dp(4), toolbarEnd, dp(4))
            }
        }

        root.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        return root
    }

    private fun buildToolbar(titleText: String): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(4), dp(12), dp(4))

        addView(TextView(this@PluginManagerActivity).apply {
            text = "←"
            contentDescription = getString(R.string.plugin_manager_back)
            gravity = Gravity.CENTER
            textSize = 22f
            setTextColor(getColor(R.color.colorTextGray))
            isClickable = true
            isFocusable = true
            background = ripple(Color.TRANSPARENT, 24f)
            setOnClickListener { handleBack() }
            motionHost.registerNavigationBack(this)
        }, LinearLayout.LayoutParams(dp(48), dp(48)))

        addView(TextView(this@PluginManagerActivity).apply {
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

        addView(toolbarPillButton(
            label = PluginManagementDialogController.refreshActionLabel(this@PluginManagerActivity),
            filled = false
        ) {
            queryLiveDiagnosticsAsync()
            PluginManagementDialogController.refreshEmbedded(pluginModalHost, forceCatalogRefresh = true)
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            dp(36)
        ).apply {
            marginEnd = dp(6)
        })

        addView(toolbarPillButton(
            label = PluginManagementDialogController.importActionLabel(this@PluginManagerActivity),
            filled = true
        ) {
            pluginModalHost.launchImportPluginPicker()
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            dp(36)
        ))
    }

    private fun toolbarPillButton(
        label: String,
        filled: Boolean,
        onClick: () -> Unit
    ): TextView = TextView(this).apply {
        text = label
        textSize = 12.5f
        gravity = Gravity.CENTER
        setTextColor(if (filled) monetColors.onPrimary else getColor(R.color.colorTextGray))
        if (filled) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setPadding(dp(12), 0, dp(12), 0)
        background = ripple(if (filled) monetColors.primary else monetColors.surfaceVariant, 14f)
        skinActionButton(this, filled = filled, radiusDp = 14f)
        minHeight = dp(36)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    private fun applyPendingScrollRestore() {
        val targetScroll = scrollView ?: return
        val restoreY = pendingRestoreScrollY
        if (restoreY <= 0) return
        pendingRestoreScrollY = 0
        targetScroll.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int
            ) {
                targetScroll.removeOnLayoutChangeListener(this)
                targetScroll.post { targetScroll.scrollTo(0, restoreY) }
            }
        })
    }

    private fun resolveMotionGeometry(
        preferLiveOrigin: Boolean = false
    ): SettingsBackupMotionGeometry? {
        val origin = morphDelegate.selectOrigin(
            motionHost = motionHost,
            preferLiveOrigin = preferLiveOrigin,
            allowLaunchOriginForExit = allowLaunchOriginForExit,
            launchOrigin = launchOrigin,
            liveSnapshot = { PluginManagerTransitionOriginRegistry.snapshot(allowHidden = it) },
            matchesDisplay = { candidate, display, _, _, _ ->
                candidate.displayId == display.displayId &&
                    candidate.displayRotation == display.rotation
            }
        ) ?: return null

        val hostLocation = IntArray(2)
        motionHost.getLocationOnScreen(hostLocation)
        val mappedOrigin = PluginManagerTransitionCoordinateMapper.map(
            origin = origin,
            destinationWindowWidth = motionHost.width,
            destinationWindowHeight = motionHost.height,
            destinationWindowLeftOnScreen = hostLocation[0].toFloat(),
            destinationWindowTopOnScreen = hostLocation[1].toFloat(),
            tolerancePx = dp(4).toFloat()
        ) ?: return null
        val destinationTitle = toolbarTitleView ?: return null
        if (destinationTitle.width <= 0 || destinationTitle.height <= 0) return null
        val expandedTitleBounds = destinationTitle.boundsWithin(motionHost) ?: return null
        return morphDelegate.buildGeometry(
            motionHost = motionHost,
            collapsedBounds = mappedOrigin.entryBounds,
            collapsedTitleBounds = mappedOrigin.titleBounds,
            expandedTitleBounds = expandedTitleBounds,
            collapsedTitleTextSizePx = origin.titleTextSizePx,
            destinationTitle = destinationTitle,
            collapsedLineCount = origin.titleLineCount,
            collapsedLayoutDirection = origin.titleLayoutDirection,
            collapsedCornerRadiusDp = 15f,
            contentTravelDp = CONTENT_TRAVEL_DP
        )
    }

    private fun ripple(color: Int, radiusDp: Float): RippleDrawable {
        val mask = rounded(Color.WHITE, radiusDp)
        return RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(monetColors.primary, 0x33)),
            rounded(color, radiusDp),
            mask
        )
    }

    private fun rounded(color: Int, radiusDp: Float) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusDp * resources.displayMetrics.density
        setColor(color)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
