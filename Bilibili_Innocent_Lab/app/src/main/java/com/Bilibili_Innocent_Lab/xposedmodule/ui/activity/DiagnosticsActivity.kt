@file:Suppress("SetTextI18n")

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import com.lumen.coacervation.engine.motion.morph.ContainerMorphController

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.app.Activity
import android.content.ActivityNotFoundException
import android.app.Dialog
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.os.Build
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.DiagnosticActivationState
import com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.DiagnosticConfigDelivery
import com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.configDelivery
import com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.isIdleUnderStandardPublisherBypass
import com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.DiagnosticEvidence
import com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.DiagnosticFeatureInstallState
import com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.DiagnosticHostFeature
import com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.DiagnosticHostConfigState
import com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.DiagnosticHostInstallChainState
import com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.DiagnosticHostQueryState
import com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.DiagnosticItem
import com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.DiagnosticItemId
import com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.DiagnosticNoRootState
import com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.DiagnosticRemotePublishState
import com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.DiagnosticSeverity
import com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.ModuleDiagnosticInputs
import com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.ModuleDiagnosticSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeDiagnosticsSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui.PluginManagementDialogController
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui.PluginModalHost
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui.PluginOverviewSummary
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.AndroidUserSpace
import com.Bilibili_Innocent_Lab.xposedmodule.settings.prefs
import com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.ModernFrameworkStatusListener
import com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.RemoteHookConfigStore
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsConsentStore
import com.Bilibili_Innocent_Lab.xposedmodule.ui.skin.activity.SkinnedActivity
import com.Bilibili_Innocent_Lab.xposedmodule.ui.theme.MonetColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import io.github.jichuo1.meguviz.android.extensions.isUiInNightMode
import io.github.jichuo1.meguviz.android.runtime.core.Registration
import io.github.jichuo1.meguviz.drawable.android.RecipeDrawable
import io.github.jichuo1.meguviz.drawable.model.DrawingRecipe
import io.github.jichuo1.meguviz.drawable.model.FillSpec
import io.github.jichuo1.meguviz.drawable.model.Length
import io.github.jichuo1.meguviz.drawable.model.ShapeSpec
import io.github.jichuo1.meguviz.ui.scheduler.ChoreographerFrameDriver
import io.github.jichuo1.meguviz.ui.scheduler.ScheduledOperation
import io.github.jichuo1.meguviz.ui.scheduler.SchedulerState
import io.github.jichuo1.meguviz.ui.scheduler.SubmitResult
import io.github.jichuo1.meguviz.ui.scheduler.UiScheduler

/** 只读、本地优先的统一诊断中心。 */
class DiagnosticsActivity : SkinnedActivity(),
    com.lumen.coacervation.engine.liquid.LiquidStaticBackdropHost {
    companion object {
        const val EXTRA_OPEN_PLUGIN_MANAGER = "open_plugin_manager"
        const val EXTRA_PLUGIN_TARGET_ID = "plugin_target_id"

        fun openPluginManagerIntent(context: Context, targetPluginId: String? = null): Intent =
            Intent(context, DiagnosticsActivity::class.java)
                .putExtra(EXTRA_OPEN_PLUGIN_MANAGER, true)
                .apply {
                    if (!targetPluginId.isNullOrBlank()) {
                        putExtra(EXTRA_PLUGIN_TARGET_ID, targetPluginId)
                    }
                }

        private const val FRAMEWORK_STATUS_SETTLE_MS = 1_500L
        const val ENTER_DURATION_MS = 370L
        const val CLOSE_DURATION_MS = 320L
        const val BACK_COMMIT_DURATION_MS = 210L
        const val BACK_CANCEL_DURATION_MS = 210L
        const val MIN_CLOSE_DURATION_MS = 80L
        const val CONTENT_TRAVEL_DP = 12f
        const val KEY_SCROLL_Y = "diagnostics_scroll_y"
        const val SNAPSHOT_SLICE_ITEMS = 2
        const val SNAPSHOT_FRAME_BUDGET_NANOS = 4_000_000L

        val lightSeverityDotRecipes = severityDotRecipes(darkTheme = false)
        val darkSeverityDotRecipes = severityDotRecipes(darkTheme = true)
        val lightSeverityChipRecipes = severityChipRecipes(darkTheme = false)
        val darkSeverityChipRecipes = severityChipRecipes(darkTheme = true)
        val transparent14Recipe: DrawingRecipe = DrawingRecipe.of(
            ShapeSpec.roundRect(Length.dp(14f)),
            FillSpec.solid(Color.TRANSPARENT)
        )
        val mask14Recipe: DrawingRecipe = DrawingRecipe.of(
            ShapeSpec.roundRect(Length.dp(14f)),
            FillSpec.solid(Color.WHITE)
        )
        val transparent20Recipe: DrawingRecipe = DrawingRecipe.of(
            ShapeSpec.roundRect(Length.dp(20f)),
            FillSpec.solid(Color.TRANSPARENT)
        )
        val mask20Recipe: DrawingRecipe = DrawingRecipe.of(
            ShapeSpec.roundRect(Length.dp(20f)),
            FillSpec.solid(Color.WHITE)
        )

        private fun severityDotRecipes(darkTheme: Boolean) = DiagnosticStatusTone.entries.map { tone ->
            DrawingRecipe.of(ShapeSpec.ellipse(), FillSpec.solid(DiagnosticStatusPalette.color(tone, darkTheme)))
        }

        private fun severityChipRecipes(darkTheme: Boolean) = DiagnosticStatusTone.entries.map { tone ->
            DrawingRecipe.of(
                ShapeSpec.roundRect(Length.dp(9f)),
                FillSpec.solid(ColorUtils.setAlphaComponent(DiagnosticStatusPalette.color(tone, darkTheme), 0x28))
            )
        }
    }



    private val viewModel by lazy {
        ViewModelProvider(this)[DiagnosticsViewModel::class.java]
    }
    private val morphDelegate by lazy(LazyThreadSafetyMode.NONE) {
        ContainerMorphActivityDelegate(this)
    }
    private val mainHandler get() = morphDelegate.mainHandler
    private val snapshotScheduler by lazy(LazyThreadSafetyMode.NONE) {
        UiScheduler(
            driver = ChoreographerFrameDriver(),
            assertOwner = { check(Looper.myLooper() === Looper.getMainLooper()) { "Diagnostics scheduler requires main thread" } },
            stateCapacity = 32,
            commandCapacity = 64,
            maxOperationsPerFrame = 3,
            maxFrameWorkNanos = SNAPSHOT_FRAME_BUDGET_NANOS
        )
    }
    private var renderGeneration = 0L
    private var cachedModalButtonColor = 0
    private var cachedModalButtonRecipe: DrawingRecipe? = null
    private var frameworkCheckPending = true
    private var frameworkServiceObserved = false
    private var pendingOpenPluginManager = false
    private var pendingPluginTargetId: String? = null
    private var currentSnapshot: ModuleDiagnosticSnapshot? = null
    internal var activeDialog: Dialog? = null
        private set
    private var stretchScrollTarget: View? = null
    private var scrollView: ScrollView? = null
    private var pendingRestoreScrollY = 0
    private lateinit var motionHost: SettingsBackupMotionHost
    private var insetsRegistration: Registration? = null
    private var toolbarTitleView: TextView? = null
    private var launchOrigin: DiagnosticsTransitionOrigin? = null
    private var allowLaunchOriginForExit = true
    private lateinit var motionController: ContainerMorphController
    private var pickerOpen = false
    private var exportRunning = false
    private var pendingScreenState: DiagnosticsScreenState? = null
    private lateinit var content: LinearLayout
    private lateinit var refreshButton: TextView
    private lateinit var exportButton: TextView
    private var supportExportButton: TextView? = null
    private var latestPluginDiagnostics: PluginRuntimeDiagnosticsSnapshot? = null
    private var latestPluginSummary: PluginOverviewSummary? = null
    private var pluginSummaryView: TextView? = null
    private val pluginModalHost: PluginModalHost = object : PluginModalHost {
        override val activity: SkinnedActivity
            get() = this@DiagnosticsActivity
        override val monetColors: MonetColors
            get() = this@DiagnosticsActivity.monetColors
        override val isLiquidSkinEffective: Boolean
            get() = this@DiagnosticsActivity.isLiquidSkinEffective
        override val isMaterialYouSkinEffective: Boolean
            get() = this@DiagnosticsActivity.isMaterialYouSkinEffective
        override val supportsFullPluginManagerShortcut: Boolean
            get() = true

        override fun skinCardBackground(color: Int, radiusDp: Float): Drawable =
            this@DiagnosticsActivity.skinCardBackground(color, radiusDp)

        override fun skinModalBackground(color: Int, radiusDp: Float): Drawable =
            this@DiagnosticsActivity.skinModalBackground(color, radiusDp)

        override fun skinActionButton(view: TextView, filled: Boolean, radiusDp: Float) =
            this@DiagnosticsActivity.skinActionButton(view, filled, radiusDp)

        override fun skinStatusChip(view: TextView, accent: Int, radiusDp: Float) =
            this@DiagnosticsActivity.skinStatusChip(view, accent, radiusDp)

        override fun stylePreparedSkinControls(root: View) =
            this@DiagnosticsActivity.stylePreparedSkinControls(root)

        override fun notifyPreparedSkinPositionChanged() =
            this@DiagnosticsActivity.notifyPreparedSkinPositionChanged()

        override fun currentActiveDialog(): Dialog? = activeDialog

        override fun onActiveDialogChanged(dialog: Dialog?) {
            val closed = activeDialog != null && dialog == null
            activeDialog = dialog
            if (closed && !isFinishing && !isDestroyed) {
                refreshPluginOverviewSummary(latestPluginDiagnostics)
            }
        }

        override fun installModalScrollStretch(scrollTarget: View, isStretchAllowed: () -> Boolean): View? =
            this@DiagnosticsActivity.installPreparedLiquidStretch(scrollTarget, isStretchAllowed)

        override fun openFullPluginManager(highlightPluginId: String?) {
            if (isFinishing || isDestroyed) return
            PluginManagementDialogController.prewarmAsync(
                context = applicationContext,
                diagnosticsSnapshot = latestPluginDiagnostics,
                includeCatalogNetworkRefresh = true
            )
            startActivity(PluginManagerActivity.openIntent(this@DiagnosticsActivity, highlightPluginId))
        }

        override fun launchImportPluginPicker() {
            if (pickerOpen || exportRunning || isFinishing || isDestroyed) return
            pickerOpen = true
            runCatching {
                openPluginDocumentLauncher.launch(arrayOf("*/*"))
            }.onFailure {
                pickerOpen = false
                Toast.makeText(
                    this@DiagnosticsActivity,
                    PluginManagementDialogController.importPickerFailedMessage(this@DiagnosticsActivity),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private val frameworkTimeout = Runnable {
        frameworkCheckPending = false
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) refreshDiagnostics()
    }
    private val frameworkListener = ModernFrameworkStatusListener { status ->
        mainHandler.post {
            if (status.connected) {
                frameworkServiceObserved = true
                frameworkCheckPending = false
                mainHandler.removeCallbacks(frameworkTimeout)
            } else if (frameworkServiceObserved) {
                frameworkCheckPending = false
                mainHandler.removeCallbacks(frameworkTimeout)
            }
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                refreshDiagnostics()
            }
        }
    }

    private val createDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        pickerOpen = false
        val snapshot = currentSnapshot
        if (uri == null) return@registerForActivityResult
        // 后台刷新在用户停留文件选择器期间失败时快照会被清空：静默丢弃会让用户
        // 以为已导出。给一条明确提示，导出按钮此时本就已随失败态禁用。
        if (snapshot == null) {
            Toast.makeText(this, R.string.diagnostics_export_snapshot_stale, Toast.LENGTH_LONG).show()
            return@registerForActivityResult
        }
        viewModel.export(applicationContext, uri, snapshot)
    }

    private val createSupportDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        pickerOpen = false
        if (uri == null) return@registerForActivityResult
        val snapshot = currentSnapshot
        if (snapshot == null) {
            Toast.makeText(this, R.string.diagnostics_export_snapshot_stale, Toast.LENGTH_LONG).show()
            return@registerForActivityResult
        }
        viewModel.export(applicationContext, uri, snapshot, supportBundle = true)
    }

    private val openPluginDocumentLauncher: ActivityResultLauncher<Array<String>> = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        pickerOpen = false
        if (uri == null || isFinishing || isDestroyed) return@registerForActivityResult
        PluginManagementDialogController.handlePickedPackageUri(
            host = pluginModalHost,
            uri = uri,
            diagnosticsSnapshot = latestPluginDiagnostics
        )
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
        launchOrigin = DiagnosticsTransitionOrigin.from(intent)
        allowLaunchOriginForExit = savedInstanceState == null
        pendingRestoreScrollY = savedInstanceState?.getInt(KEY_SCROLL_Y, 0)?.coerceAtLeast(0) ?: 0
        if (intent?.getBooleanExtra(EXTRA_OPEN_PLUGIN_MANAGER, false) == true) {
            pendingOpenPluginManager = true
            pendingPluginTargetId = intent?.getStringExtra(EXTRA_PLUGIN_TARGET_ID)
            intent?.removeExtra(EXTRA_OPEN_PLUGIN_MANAGER)
            intent?.removeExtra(EXTRA_PLUGIN_TARGET_ID)
        }
        val transitionSurfaceColor = if (isLiquidSkinEffective) {
            ColorUtils.setAlphaComponent(monetColors.surface, 0x28)
        } else monetColors.background
        val sourceNeutralColor = getColor(R.color.colorTextGray)
        val darkTheme = (resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val collapsedSurfaceColor = DiagnosticsEntryVisualSpec.surfaceColor(
            darkTheme, sourceNeutralColor, monetColors.surface
        )
        motionHost = SettingsBackupMotionHost(
            context = this,
            collapsedSurfaceColor = collapsedSurfaceColor,
            expandedSurfaceColor = transitionSurfaceColor,
            titleColor = sourceNeutralColor,
            sourceTitle = getString(R.string.diagnostics_title),
            surfaceHandoffExpansion = DiagnosticsEntryVisualSpec.SURFACE_HANDOFF_EXPANSION,
            collapsedStrokeColor = ColorUtils.setAlphaComponent(
                sourceNeutralColor,
                DiagnosticsEntryVisualSpec.STROKE_ALPHA
            ),
            collapsedStrokeWidthPx = DiagnosticsEntryVisualSpec.STROKE_WIDTH_DP *
                resources.displayMetrics.density
        )
        motionHost.followScreenCorners = true
        motionHost.setMotionSurfaceBackground(
            skinMotionSurfaceBackground(
                collapsedSurfaceColor,
                DiagnosticsEntryVisualSpec.CORNER_RADIUS_DP
            )
        )
        motionController = ContainerMorphController(
            activity = this,
            host = motionHost,
            notifyPositionChanged = ::notifyPreparedSkinPositionChanged,
            destination = DiagnosticsActivity::class.java,
            launchOrigin = null,
            allowLaunchOriginForExit = allowLaunchOriginForExit,
            destinationTitle = { toolbarTitleView },
            isBusinessBlocked = { exportRunning || pickerOpen || activeDialog != null },
            onMotionStarted = ::onMotionStarted,
            onExpanded = ::onMotionExpanded,
            resolveGeometry = { resolveMotionGeometry(it) },
            hasLaunchOrigin = { launchOrigin != null || DiagnosticsTransitionOriginRegistry.snapshot() != null }
        )
        morphDelegate.applyPredictiveBack(
            prefs().getBoolean(HookEntry.PREF_PREDICTIVE_BACK_ENABLED, false)
        )
        val root = buildRoot()
        setContentView(motionHost)
        motionHost.replacePage(root, requireNotNull(toolbarTitleView))
        installMorphContentInsets(root)
        bindPreparedSkinRoot(motionHost.liquidBackdropRoot()) {
            if (!isFinishing && !isDestroyed) recreate()
        }
        morphDelegate.attachPredictiveBack(motionController)
        renderLoading()
        observeState()
        motionController.start(savedInstanceState == null)
    }

    override fun onStart() {
        super.onStart()
        val framework = RemoteHookConfigStore.status()
        frameworkServiceObserved = frameworkServiceObserved || framework.connected
        frameworkCheckPending = !framework.connected && !frameworkServiceObserved
        mainHandler.removeCallbacks(frameworkTimeout)
        if (frameworkCheckPending) {
            mainHandler.postDelayed(frameworkTimeout, FRAMEWORK_STATUS_SETTLE_MS)
        }
        RemoteHookConfigStore.addStatusListener(frameworkListener)
        refreshDiagnostics()
    }

    override fun onStop() {
        RemoteHookConfigStore.removeStatusListener(frameworkListener)
        mainHandler.removeCallbacks(frameworkTimeout)
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_SCROLL_Y, scrollView?.scrollY ?: pendingRestoreScrollY)
    }

    override fun onDestroy() {
        renderGeneration++
        runCatching { snapshotScheduler.close() }
        insetsRegistration?.close()
        insetsRegistration = null
        RemoteHookConfigStore.removeStatusListener(frameworkListener)
        PluginManagementDialogController.clearIfHostDestroyed(this)
        pluginSummaryView = null
        activeDialog?.dismiss()
        activeDialog = null
        stretchScrollTarget = null
        scrollView = null
        if (::motionController.isInitialized) motionController.onDestroy()
        morphDelegate.onDestroy(null, ::finishPreparedLiquidStretch)
        super.onDestroy()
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

    private fun onMotionStarted() {
        motionHost.followScreenCorners = true
        finishPageStretch()
    }

    private fun onMotionExpanded() {
        motionHost.followScreenCorners = false
        installPageStretch()
        pendingScreenState?.let { state ->
            pendingScreenState = null
            renderScreenState(state)
        }
        maybeHandlePendingPluginManagerRequest()
    }

    private fun resolveMotionGeometry(
        preferLiveOrigin: Boolean = false
    ): SettingsBackupMotionGeometry? {
        val origin = morphDelegate.selectOrigin(
            motionHost = motionHost,
            preferLiveOrigin = preferLiveOrigin,
            allowLaunchOriginForExit = allowLaunchOriginForExit,
            launchOrigin = launchOrigin,
            liveSnapshot = { DiagnosticsTransitionOriginRegistry.snapshot(allowHidden = it) },
            matchesDisplay = { candidate, display, _, _, _ ->
                candidate.displayId == display.displayId &&
                    candidate.displayRotation == display.rotation
            }
        ) ?: return null

        val hostLocation = IntArray(2)
        motionHost.getLocationOnScreen(hostLocation)
        val mappedOrigin = DiagnosticsTransitionCoordinateMapper.map(
            origin = origin,
            destinationWindowWidth = motionHost.width,
            destinationWindowHeight = motionHost.height,
            destinationWindowLeftOnScreen = hostLocation[0].toFloat(),
            destinationWindowTopOnScreen = hostLocation[1].toFloat(),
            tolerancePx = 4.dp.toFloat()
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
            collapsedCornerRadiusDp = DiagnosticsEntryVisualSpec.CORNER_RADIUS_DP,
            contentTravelDp = CONTENT_TRAVEL_DP
        )
    }

    private fun installPageStretch() {
        morphDelegate.installStretch(stretchScrollTarget) { target ->
            installPreparedLiquidStretch(target) {
                motionController.isSettledExpanded
            }
        }
    }

    private fun finishPageStretch() {
        morphDelegate.finishStretch(::finishPreparedLiquidStretch)
    }

    private fun renderOrDefer(state: DiagnosticsScreenState) {
        if (!motionController.isExpanded) {
            pendingScreenState = state
            return
        }
        renderScreenState(state)
    }

    private fun renderScreenState(state: DiagnosticsScreenState) {
        when (state) {
            DiagnosticsScreenState.Loading -> renderLoading()
            is DiagnosticsScreenState.Ready -> {
                currentSnapshot = state.snapshot
                exportButton.isEnabled = !exportRunning
                renderSnapshot(state.snapshot)
            }
            is DiagnosticsScreenState.Failed -> renderFailure()
        }
    }

    private fun buildRoot(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val toolbar = buildToolbar()
        root.addView(toolbar, linearMatch(height = 60.dp))
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalFadingEdgeEnabled = false
            clipToPadding = false
            setPadding(15.dp, 8.dp, 15.dp, 28.dp)
        }
        scrollView = scroll
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(content, ViewGroup.LayoutParams(matchParent, wrapContent))
        root.addView(scroll, LinearLayout.LayoutParams(matchParent, 0, 1f))
        root.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            val w = right - left
            val h = root.height
            if (w <= 0 || h <= 0) return@addOnLayoutChangeListener
            val density = resources.displayMetrics.density
            val metrics = AdaptiveWindowLayout.classifyPx(w, h, density)
            val maxW = AdaptiveWindowLayout.contentMaxWidthPx(metrics, density)
            val sidePad = AdaptiveWindowLayout.horizontalContentPaddingPx(w, maxW, 15.dp)
            if (scroll.paddingStart != sidePad || scroll.paddingEnd != sidePad) {
                scroll.setPaddingRelative(sidePad, 8.dp, sidePad, 28.dp)
            }
            val toolbarStart = maxOf(10.dp, sidePad - 5.dp)
            val toolbarEnd = maxOf(8.dp, sidePad - 7.dp)
            if (toolbar.paddingStart != toolbarStart || toolbar.paddingEnd != toolbarEnd) {
                toolbar.setPaddingRelative(toolbarStart, 0, toolbarEnd, 0)
            }
        }
        bindPreparedSkinScrollHost(scroll)
        stretchScrollTarget = scroll
        return root
    }

    private fun buildToolbar(): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(10.dp, 0, 8.dp, 0)
        addView(actionButton("‹", getString(R.string.diagnostics_title)) {
            onBackPressedDispatcher.onBackPressed()
        }.also(motionHost::registerNavigationBack), LinearLayout.LayoutParams(48.dp, 48.dp))
        addView(TextView(this@DiagnosticsActivity).apply {
            toolbarTitleView = this
            text = getString(R.string.diagnostics_title)
            textSize = 17f
            setTextColor(getColor(R.color.colorTextGray))
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }, linearWeight())
        refreshButton = actionButton(getString(R.string.diagnostics_refresh), getString(R.string.diagnostics_refresh)) {
            beginManualRefresh()
        }
        addView(refreshButton, LinearLayout.LayoutParams(wrapContent, 44.dp))
        exportButton = actionButton(getString(R.string.diagnostics_export), getString(R.string.diagnostics_export)) {
            showExportPreview()
        }.apply { isEnabled = false }
        addView(exportButton, LinearLayout.LayoutParams(wrapContent, 44.dp))
    }

    private fun actionButton(label: String, description: String, action: (View) -> Unit) =
        TextView(this).apply {
            text = label
            textSize = if (label == "‹") 34f else 14f
            setTextColor(getColor(R.color.colorTextGray))
            gravity = Gravity.CENTER
            setPadding(12.dp, 0, 12.dp, 0)
            contentDescription = description
            background = rippleBackground(14f)
            outlineProvider = roundedButtonOutlineProvider(14f)
            setOnClickListener { action(it) }
        }

    private fun observeState() {
        viewModel.screenState.observe(this) { state ->
            renderOrDefer(state)
        }
        viewModel.pluginDiagnosticsState.observe(this) { pluginSnapshot ->
            latestPluginDiagnostics = pluginSnapshot
            PluginManagementDialogController.updateDiagnostics(pluginSnapshot)
            refreshPluginOverviewSummary(pluginSnapshot)
        }
        viewModel.exportState.observe(this) { state ->
            val running = state is DiagnosticsExportState.Running
            exportRunning = running
            refreshButton.isEnabled = !running
            exportButton.isEnabled = !running && currentSnapshot != null
            supportExportButton?.isEnabled = !running && currentSnapshot != null
            when (state) {
                DiagnosticsExportState.Running -> Toast.makeText(
                    this,
                    R.string.diagnostics_export_running,
                    Toast.LENGTH_SHORT
                ).show()
                is DiagnosticsExportState.Finished -> {
                    Toast.makeText(
                        this,
                        R.string.diagnostics_export_success,
                        Toast.LENGTH_LONG
                    ).show()
                    viewModel.consumeExportResult()
                }
                is DiagnosticsExportState.Failed -> {
                    Toast.makeText(
                        this,
                        R.string.diagnostics_export_failed,
                        Toast.LENGTH_LONG
                    ).show()
                    viewModel.consumeExportResult()
                }
                DiagnosticsExportState.Idle -> Unit
            }
        }
    }

    private fun beginManualRefresh() {
        val framework = RemoteHookConfigStore.status()
        frameworkCheckPending = !framework.connected && !frameworkServiceObserved
        mainHandler.removeCallbacks(frameworkTimeout)
        if (frameworkCheckPending) {
            mainHandler.postDelayed(frameworkTimeout, FRAMEWORK_STATUS_SETTLE_MS)
        }
        refreshDiagnostics()
    }

    private fun refreshDiagnostics() {
        viewModel.refresh(
            context = applicationContext,
            skin = currentSkinDiagnostics(),
            frameworkCheckPending = frameworkCheckPending
        )
    }

    private fun renderLoading() {
        if (currentSnapshot != null) return
        renderGeneration++
        exportButton.isEnabled = false
        pluginSummaryView = null
        content.removeAllViews()
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(20.dp, 72.dp, 20.dp, 40.dp)
            addView(ProgressBar(this@DiagnosticsActivity), linearWrap())
            addView(bodyText(getString(R.string.diagnostics_loading)).apply {
                gravity = Gravity.CENTER
                setPadding(0, 18.dp, 0, 0)
            }, linearMatch())
        }, linearMatch())
    }

    private fun renderFailure() {
        renderGeneration++
        currentSnapshot = null
        exportButton.isEnabled = false
        pluginSummaryView = null
        content.removeAllViews()
        content.addView(card().apply {
            addView(titleText(getString(R.string.diagnostics_collection_failed)), linearMatch())
            addView(actionButtonRow(actionButton(
                getString(R.string.diagnostics_refresh),
                getString(R.string.diagnostics_refresh),
                { beginManualRefresh() }
            )), linearMatch().apply { topMargin = 12.dp })
        }, cardParams())
        content.addView(pluginManagementCard(), cardParams())
        refreshPluginOverviewSummary(latestPluginDiagnostics)
        maybeHandlePendingPluginManagerRequest()
    }

    private fun pluginManagementCard(): View = card().apply {
        addView(titleText(PluginManagementDialogController.entryCardTitle(this@DiagnosticsActivity)), linearMatch())
        val summaryView = bodyText(
            PluginManagementDialogController.formatOverviewSummary(this@DiagnosticsActivity, latestPluginSummary)
        )
        pluginSummaryView = summaryView
        addView(summaryView, linearMatch().apply { topMargin = 6.dp })
        val buttonLabel = PluginManagementDialogController.entryCardButtonLabel(this@DiagnosticsActivity)
        addView(actionButtonRow(actionButton(buttonLabel, buttonLabel) { button ->
            openPluginManager(anchor = button)
        }), linearMatch().apply { topMargin = 10.dp })
    }

    private fun refreshPluginOverviewSummary(pluginSnapshot: PluginRuntimeDiagnosticsSnapshot?) {
        PluginManagementDialogController.loadSummaryAsync(applicationContext, pluginSnapshot) { summary ->
            if (isFinishing || isDestroyed) return@loadSummaryAsync
            latestPluginSummary = summary
            pluginSummaryView?.text = PluginManagementDialogController.formatOverviewSummary(this, summary)
        }
    }

    private fun openPluginManager(targetPluginId: String? = null, anchor: View? = null) {
        if (pickerOpen || exportRunning || isFinishing || isDestroyed) return
        PluginManagementDialogController.show(
            host = pluginModalHost,
            diagnosticsSnapshot = latestPluginDiagnostics,
            highlightPluginId = targetPluginId,
            anchor = anchor,
            morphAnchorBounds = anchor?.let(::modalViewBounds)
        )
    }

    private fun maybeHandlePendingPluginManagerRequest() {
        if (!pendingOpenPluginManager || !motionController.isExpanded || isFinishing || isDestroyed) return
        val targetId = pendingPluginTargetId
        pendingOpenPluginManager = false
        pendingPluginTargetId = null
        mainHandler.post { openPluginManager(targetId) }
    }

    private fun renderSnapshot(snapshot: ModuleDiagnosticSnapshot) {
        val generation = ++renderGeneration
        pluginSummaryView = null
        content.removeAllViews()
        content.addView(overallCard(snapshot), cardParams())
        content.addView(pluginManagementCard(), cardParams())
        refreshPluginOverviewSummary(latestPluginDiagnostics)
        maybeHandlePendingPluginManagerRequest()
        supportExportButton = null
        if (snapshot.inputs.nPatchEnvironment?.patch?.markerPresent == true) {
            content.addView(card().apply {
                addView(titleText(getString(R.string.npatch_support_title)), linearMatch())
                addView(bodyText(getString(R.string.npatch_support_description)), linearMatch())
                addView(actionButtonRow(actionButton(getString(R.string.npatch_support_export), getString(R.string.npatch_support_export)) {
                    if (!exportRunning && !pickerOpen) showExportPreview(supportBundle = true)
                }.apply {
                    supportExportButton = this
                    isEnabled = !exportRunning
                }), linearMatch())
            }, cardParams())
        }

        val isSliceValid = {
            !isFinishing && !isDestroyed && renderGeneration == generation
        }
        val operations = ArrayList<ScheduledOperation>()

        fun enqueueSection(titleRes: Int, ids: List<DiagnosticItemId>) {
            var sectionCard: LinearLayout? = null
            var rowIndexOffset = 0
            val chunks = ids.chunked(SNAPSHOT_SLICE_ITEMS)
            chunks.forEachIndexed { chunkIndex, chunk ->
                operations += ScheduledOperation("diag:section:$titleRes:$chunkIndex", isSliceValid) {
                    val container = if (chunkIndex == 0) {
                        content.addView(titleText(getString(titleRes)).apply {
                            textSize = 16f
                            setPadding(5.dp, 18.dp, 5.dp, 8.dp)
                        }, linearMatch())
                        card(padding = 0).also { created ->
                            content.addView(created, cardParams(top = 0))
                            sectionCard = created
                        }
                    } else {
                        requireNotNull(sectionCard)
                    }
                    chunk.forEach { id ->
                        val item = requireNotNull(snapshot.items.firstOrNull { it.id == id })
                        if (rowIndexOffset > 0) container.addView(divider(), linearMatch(height = 1.dp))
                        container.addView(itemRow(item, snapshot), linearMatch())
                        rowIndexOffset++
                    }
                }
            }
        }

        enqueueSection(
            R.string.diagnostics_section_environment,
            listOf(DiagnosticItemId.MODULE_BUILD, DiagnosticItemId.TARGET_APP)
        )
        enqueueSection(
            R.string.diagnostics_section_runtime,
            listOf(
                DiagnosticItemId.ACTIVATION,
                DiagnosticItemId.FRAMEWORK_SERVICE,
                DiagnosticItemId.REMOTE_CONFIG,
                DiagnosticItemId.NO_ROOT,
                DiagnosticItemId.HOST_BOOTSTRAP,
                DiagnosticItemId.FEATURE_COVERAGE,
                DiagnosticItemId.HOST_ADAPTATION
            )
        )
        enqueueSection(
            R.string.diagnostics_section_interface,
            listOf(
                DiagnosticItemId.INTERFACE_SKIN,
                DiagnosticItemId.SETTINGS_CATALOG,
                DiagnosticItemId.LOGGING
            )
        )

        operations += ScheduledOperation("diag:tail", isSliceValid) {
            if (snapshot.inputs.nPatchEnvironment?.patch?.mode == com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.NPatchMode.MANAGER) {
                content.addView(card().apply {
                    addView(bodyText(getString(R.string.npatch_module_recover_manager)), linearMatch())
                    addView(actionButtonRow(actionButton(getString(R.string.npatch_open_manager), getString(R.string.npatch_open_manager)) {
                        val intent = FrameworkManagerLauncher.resolvePackage(this@DiagnosticsActivity, "top.nkbe.npatch")
                        if (intent == null || runCatching { startActivity(intent) }.isFailure) {
                            Toast.makeText(this@DiagnosticsActivity, R.string.npatch_manager_launch_failed, Toast.LENGTH_LONG).show()
                        }
                    }), linearMatch())
                }, cardParams())
            }
            if (com.Bilibili_Innocent_Lab.xposedmodule.BuildConfig.DEBUG && snapshot.inputs.nPatchEnvironment?.patch?.markerPresent == true) {
                content.addView(card().apply {
                    addView(bodyText(getString(R.string.npatch_test_crash_explanation)), linearMatch())
                    addView(actionButtonRow(actionButton(getString(R.string.npatch_test_crash), getString(R.string.npatch_test_crash)) {
                        runCatching {
                            com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.NPatchProcessDiagnostics.requestTestCrash(applicationContext)
                        }
                    }), linearMatch())
                }, cardParams())
            }
            val restoreY = pendingRestoreScrollY
            if (restoreY > 0) {
                pendingRestoreScrollY = 0
                scrollView?.let { target ->
                    target.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                        override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                            target.removeOnLayoutChangeListener(this)
                            target.scrollTo(0, restoreY)
                        }
                    })
                    target.requestLayout()
                }
            }
        }

        if (snapshotScheduler.state != SchedulerState.ACTIVE ||
            snapshotScheduler.submitBatch(operations) is SubmitResult.Rejected
        ) {
            operations.forEach { if (it.isValid()) it.action() }
        }
    }

    private fun overallCard(snapshot: ModuleDiagnosticSnapshot) = card().apply {
        val severity = snapshot.overallSeverity
        addView(LinearLayout(this@DiagnosticsActivity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(View(this@DiagnosticsActivity).apply {
                background = severityDot(severity)
            }, LinearLayout.LayoutParams(12.dp, 12.dp).apply { marginEnd = 12.dp })
            addView(titleText(overallText(severity)).apply { textSize = 19f }, linearWeight())
        }, linearMatch())
        addView(bodyText(getString(R.string.diagnostics_overall_tip)).apply {
            setPadding(24.dp, 8.dp, 0, 0)
        }, linearMatch())
    }

    private fun addSection(
        titleRes: Int,
        ids: List<DiagnosticItemId>,
        snapshot: ModuleDiagnosticSnapshot
    ) {
        content.addView(titleText(getString(titleRes)).apply {
            textSize = 16f
            setPadding(5.dp, 18.dp, 5.dp, 8.dp)
        }, linearMatch())
        val section = card(padding = 0)
        ids.forEachIndexed { index, id ->
            val item = requireNotNull(snapshot.items.firstOrNull { it.id == id })
            if (index > 0) section.addView(divider(), linearMatch(height = 1.dp))
            section.addView(itemRow(item, snapshot), linearMatch())
        }
        content.addView(section, cardParams(top = 0))
    }

    private fun itemRow(item: DiagnosticItem, snapshot: ModuleDiagnosticSnapshot) =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(15.dp, 14.dp, 15.dp, 14.dp)
            enablePassiveElasticCard(this, 10f)
            addView(View(this@DiagnosticsActivity).apply {
                background = severityDot(item.severity)
            }, LinearLayout.LayoutParams(10.dp, 10.dp).apply {
                topMargin = 6.dp
                marginEnd = 12.dp
            })
            addView(LinearLayout(this@DiagnosticsActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(LinearLayout(this@DiagnosticsActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(titleText(itemTitle(item.id)).apply { textSize = 15f }, linearWeight())
                    addView(evidenceChip(item), linearWrap().apply { marginStart = 8.dp })
                }, linearMatch())
                addView(bodyText(itemDetail(item.id, snapshot)).apply {
                    setPadding(0, 5.dp, 0, 0)
                }, linearMatch())
            }, linearWeight())
            contentDescription = "${itemTitle(item.id)}. ${severityText(item.severity)}. " +
                "${evidenceText(item.evidence)}. ${itemDetail(item.id, snapshot)}"
        }

    private fun evidenceChip(item: DiagnosticItem) = TextView(this).apply {
        text = evidenceText(item.evidence)
        textSize = 10f
        setTextColor(getColor(R.color.colorTextGray))
        setPadding(7.dp, 3.dp, 7.dp, 3.dp)
        val recipes = if (resources.configuration.isUiInNightMode) darkSeverityChipRecipes else lightSeverityChipRecipes
        background = RecipeDrawable.forView(this, recipes[severityTone(item.severity).ordinal])
        skinStatusChip(this, severityColor(item.severity))
    }

    private fun itemTitle(id: DiagnosticItemId): String = getString(
        when (id) {
            DiagnosticItemId.MODULE_BUILD -> R.string.diagnostics_item_module
            DiagnosticItemId.TARGET_APP -> R.string.diagnostics_item_target
            DiagnosticItemId.FRAMEWORK_SERVICE -> R.string.diagnostics_item_framework
            DiagnosticItemId.REMOTE_CONFIG -> R.string.diagnostics_item_remote_config
            DiagnosticItemId.ACTIVATION -> R.string.diagnostics_item_activation
            DiagnosticItemId.NO_ROOT -> R.string.diagnostics_item_no_root
            DiagnosticItemId.HOST_BOOTSTRAP -> R.string.diagnostics_item_host_bootstrap
            DiagnosticItemId.FEATURE_COVERAGE -> R.string.diagnostics_item_feature_coverage
            DiagnosticItemId.HOST_ADAPTATION -> R.string.diagnostics_item_adaptation
            DiagnosticItemId.INTERFACE_SKIN -> R.string.diagnostics_item_skin
            DiagnosticItemId.SETTINGS_CATALOG -> R.string.diagnostics_item_catalog
            DiagnosticItemId.LOGGING -> R.string.diagnostics_item_logging
        }
    )

    /**
     * 多用户空间提示。只在真的可能影响服务投递时出现，主用户下恒为空列表，不给正常环境
     * 增加噪声。分身用户本身不是故障，因此这些提示不参与 severity，只解释"为什么收不到服务"。
     */
    private fun userSpaceHints(input: ModuleDiagnosticInputs): List<String> = buildList {
        if (!input.frameworkCapable &&
            AndroidUserSpace.isSecondaryOrCloneProfile(input.moduleUserId)
        ) {
            add(getString(R.string.diagnostics_framework_secondary_user, input.moduleUserId))
        }
        if (input.sameAndroidUser == false && input.targetUserId != null) {
            add(
                getString(
                    R.string.diagnostics_user_space_mismatch,
                    input.moduleUserId,
                    input.targetUserId
                )
            )
        }
    }

    private fun itemDetail(id: DiagnosticItemId, snapshot: ModuleDiagnosticSnapshot): String {
        val input = snapshot.inputs
        if ((id == DiagnosticItemId.ACTIVATION || id == DiagnosticItemId.NO_ROOT) &&
            com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.EmbeddedModePolicy.isSettingsBlocked(this)) {
            return getString(R.string.embedded_mode_unsupported)
        }
        return when (id) {
            DiagnosticItemId.MODULE_BUILD -> getString(
                R.string.diagnostics_module_detail,
                input.moduleVersionName,
                input.moduleVersionCode,
                getString(
                    if (input.debugBuild) R.string.diagnostics_build_debug
                    else R.string.diagnostics_build_release
                )
            )
            DiagnosticItemId.TARGET_APP -> if (input.targetInstalled) getString(
                R.string.diagnostics_target_installed,
                input.targetVersionName.orEmpty(),
                input.targetVersionCode
            ) else getString(R.string.diagnostics_target_missing)
            DiagnosticItemId.FRAMEWORK_SERVICE -> {
                val base = when {
                    input.frameworkCapable -> getString(
                        R.string.diagnostics_framework_ready,
                        input.frameworkName.ifBlank { "Xposed" },
                        input.frameworkApiVersion
                    )
                    input.frameworkConnected -> getString(
                        R.string.diagnostics_framework_unsupported,
                        input.frameworkName.ifBlank { "Xposed" },
                        input.frameworkApiVersion
                    )
                    else -> getString(R.string.diagnostics_framework_waiting)
                }
                (listOf(base) + frameworkDiagnosticsDetails(
                    this, input.frameworkName, input.frameworkVersion, input.frameworkVersionCode,
                    input.frameworkProperties, input.frameworkConnectionId, input.frameworkFailureCode
                ) + userSpaceHints(input)).joinToString(separator = "\n")
            }
            DiagnosticItemId.REMOTE_CONFIG -> {
                val base = when {
                    // 选中 NPatch 后标准发布器永远不会发布，不该再说“失败”或“等待服务后发布”。
                    input.isIdleUnderStandardPublisherBypass() ->
                        getString(R.string.diagnostics_remote_npatch_selected)
                    input.remotePublishPending &&
                        input.remotePublishState != DiagnosticRemotePublishState.FAILED ->
                        getString(R.string.diagnostics_remote_publishing)
                    input.remotePublishState == DiagnosticRemotePublishState.READY -> getString(
                        R.string.diagnostics_remote_ready,
                        input.remoteGeneration
                    )
                    input.remotePublishState == DiagnosticRemotePublishState.PUBLISHING ->
                        getString(R.string.diagnostics_remote_publishing)
                    input.remotePublishState == DiagnosticRemotePublishState.WAITING_FOR_SERVICE ->
                        getString(R.string.diagnostics_remote_waiting)
                    input.remotePublishState == DiagnosticRemotePublishState.FAILED -> getString(
                        R.string.diagnostics_remote_failed,
                        input.remoteFailureCode ?: "publish_failed"
                    )
                    else -> getString(R.string.diagnostics_remote_not_initialized)
                }
                val delivery = when (configDelivery(input)) {
                    DiagnosticConfigDelivery.DIRECT_MATCHED -> getString(R.string.communication_direct_matched)
                    DiagnosticConfigDelivery.DIRECT_STALE -> getString(R.string.communication_direct_stale)
                    DiagnosticConfigDelivery.MATCHED ->
                        getString(R.string.diagnostics_delivery_matched, input.hostConfigGeneration)
                    DiagnosticConfigDelivery.HOST_OLDER ->
                        getString(R.string.diagnostics_delivery_older, input.hostConfigGeneration, input.remoteGeneration)
                    DiagnosticConfigDelivery.HOST_NEWER ->
                        getString(R.string.diagnostics_delivery_newer)
                    DiagnosticConfigDelivery.HOST_REJECTED ->
                        getString(R.string.diagnostics_delivery_rejected)
                    DiagnosticConfigDelivery.HOST_NOT_CHECKED ->
                        getString(R.string.diagnostics_delivery_not_checked)
                    DiagnosticConfigDelivery.HOST_UNAVAILABLE ->
                        getString(R.string.diagnostics_delivery_unavailable)
                    else -> null
                }
                listOfNotNull(base, delivery).joinToString("\n")
            }
            DiagnosticItemId.ACTIVATION -> getString(
                when (input.activationState) {
                    DiagnosticActivationState.ACTIVE_LSPOSED ->
                        if (input.frameworkCapable) R.string.diagnostics_activation_lsposed
                        else R.string.diagnostics_activation_host_confirmed
                    DiagnosticActivationState.ACTIVE_NPATCH ->
                        R.string.diagnostics_activation_npatch
                    DiagnosticActivationState.CHECKING ->
                        R.string.diagnostics_activation_checking
                    DiagnosticActivationState.UNAVAILABLE ->
                        R.string.diagnostics_activation_unavailable
                }
            )
            DiagnosticItemId.NO_ROOT -> listOf(getString(noRootText(input.noRootState)),
                nPatchDiagnosticsDetails(this, input)).filter { it.isNotBlank() }.joinToString("\n")
            DiagnosticItemId.HOST_BOOTSTRAP -> hostBootstrapDetail(snapshot)
            DiagnosticItemId.FEATURE_COVERAGE -> featureCoverageDetail(snapshot)
            DiagnosticItemId.HOST_ADAPTATION -> if (input.hostRuntimeReceiptAvailable) {
                val summary = getString(
                    R.string.diagnostics_adaptation_receipt,
                    input.hostAdaptedFeatureCount,
                    input.hostObservedFeatureCount,
                    input.hostAppliedFeatureCount
                )
                val features = input.hostFeatures
                    .filterNot { com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.DiagnosticFeatureRegistry.isAggregate(it.featureId) }
                    .filter {
                        it.evidence != DiagnosticEvidence.NOT_AVAILABLE ||
                            it.runtimeEvidenceExpected &&
                            it.installState == DiagnosticFeatureInstallState.INSTALLED
                    }
                    .joinToString(separator = "\n") { feature ->
                    "${hostFeatureTitle(feature.featureId)}：${evidenceText(feature.evidence)}"
                }
                if (features.isBlank()) summary else "$summary\n$features"
            } else {
                getString(R.string.diagnostics_adaptation_unknown)
            }
            DiagnosticItemId.INTERFACE_SKIN -> if (input.skinFallbackCode != null) {
                getString(
                    R.string.diagnostics_skin_fallback,
                    input.skinFallbackCode,
                    input.effectiveSkin
                )
            } else {
                val backend = input.liquidBackendName?.let {
                    getString(R.string.diagnostics_skin_backend, it)
                }.orEmpty()
                // 降级原因直接展示在后端旁边：AGSL 被驱动拒绝时用户侧只会看到"效果变朴素"，
                // 没有这一行就无法把跨 GPU 的兼容问题反馈回来。
                val degrade = input.liquidBackendDegradeReason?.let {
                    getString(R.string.diagnostics_skin_backend_degraded, it)
                }.orEmpty()
                getString(
                    R.string.diagnostics_skin_ready,
                    input.requestedSkin,
                    input.effectiveSkin,
                    backend
                ) + degrade
            }
            DiagnosticItemId.SETTINGS_CATALOG -> getString(
                R.string.diagnostics_catalog_detail,
                input.settingsCatalogVersion,
                input.settingsTotalCount,
                input.settingsAutomaticCount,
                input.settingsManualCount
            )
            DiagnosticItemId.LOGGING -> getString(
                when {
                    !input.loggingEnabled -> R.string.diagnostics_logging_off
                    input.verboseLogging -> R.string.diagnostics_logging_complete
                    else -> R.string.diagnostics_logging_minimal
                }
            )
        }
    }

    private fun hostBootstrapDetail(snapshot: ModuleDiagnosticSnapshot): String {
        val input = snapshot.inputs
        if (!input.hostRuntimeReceiptAvailable) {
            return getString(
                if (input.hostQueryState == DiagnosticHostQueryState.INVALID_RESPONSE) {
                    R.string.diagnostics_bootstrap_invalid
                } else {
                    R.string.diagnostics_bootstrap_unavailable
                }
            )
        }
        return when {
            input.hostConfigState == DiagnosticHostConfigState.REJECTED -> getString(
                R.string.diagnostics_bootstrap_config_rejected,
                input.hostConfigReasonCode ?: "unknown"
            )
            input.hostConfigState == DiagnosticHostConfigState.NOT_AUTHORIZED ->
                getString(R.string.diagnostics_bootstrap_not_authorized)
            input.hostInstallChainState == DiagnosticHostInstallChainState.FAILED ->
                getString(R.string.diagnostics_bootstrap_install_failed)
            input.hostConfigState == DiagnosticHostConfigState.ACCEPTED &&
                input.hostInstallChainState == DiagnosticHostInstallChainState.COMPLETED ->
                getString(
                    R.string.diagnostics_bootstrap_ready,
                    input.hostConfigGeneration,
                    input.hostHookPointInstalledCount,
                    input.hostHookPointResolvedCount,
                    input.hostHookPointMissingCount,
                    input.hostHookPointFailedCount
                )
            else -> getString(
                R.string.diagnostics_bootstrap_waiting,
                input.hostConfigState.name,
                input.hostInstallChainState.name
            )
        }
    }

    private fun featureCoverageDetail(snapshot: ModuleDiagnosticSnapshot): String {
        val input = snapshot.inputs
        if (!input.hostRuntimeReceiptAvailable) {
            return getString(R.string.diagnostics_feature_coverage_unavailable)
        }
        val summary = getString(
            R.string.diagnostics_feature_coverage_summary,
            input.hostInstalledFeatureCount,
            input.hostFailedFeatureCount,
            input.hostFeatures.count { !com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.DiagnosticFeatureRegistry.isAggregate(it.featureId) }
        )
        val lines = input.hostFeatures
            .filterNot { com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.DiagnosticFeatureRegistry.isAggregate(it.featureId) }
            .sortedWith(
                compareBy<DiagnosticHostFeature> {
                    featureInstallPriority(it.installState)
                }.thenBy { it.featureId }
            )
            .joinToString(separator = "\n") { feature ->
                val runtime = if (feature.runtimeEvidenceExpected ||
                    feature.evidence != DiagnosticEvidence.NOT_AVAILABLE
                ) {
                    " · ${evidenceText(feature.evidence)}"
                } else {
                    ""
                }
                "${hostFeatureTitle(feature.featureId)}：${featureInstallText(feature)}$runtime" +
                    if (feature.runtimeError) " · " + getString(R.string.diagnostics_capability_runtime_error) else ""
            }
        return if (lines.isBlank()) summary else "$summary\n$lines"
    }

    private fun featureInstallPriority(state: DiagnosticFeatureInstallState): Int = when (state) {
        DiagnosticFeatureInstallState.FAILED,
        DiagnosticFeatureInstallState.PARTIAL,
        DiagnosticFeatureInstallState.SKIPPED -> 0
        DiagnosticFeatureInstallState.NOT_REPORTED,
        DiagnosticFeatureInstallState.UNKNOWN -> 1
        DiagnosticFeatureInstallState.INSTALLED -> 2
        DiagnosticFeatureInstallState.DISABLED,
        DiagnosticFeatureInstallState.NOT_APPLICABLE -> 3
    }

    private fun featureInstallText(
        feature: DiagnosticHostFeature
    ): String = when (feature.installState) {
        DiagnosticFeatureInstallState.PARTIAL -> getString(R.string.diagnostics_feature_install_partial)
        DiagnosticFeatureInstallState.UNKNOWN -> getString(R.string.diagnostics_feature_install_unknown)
        DiagnosticFeatureInstallState.INSTALLED -> getString(
            R.string.diagnostics_feature_install_installed,
            feature.installedHookCount
        )
        DiagnosticFeatureInstallState.DISABLED ->
            getString(R.string.diagnostics_feature_install_disabled)
        DiagnosticFeatureInstallState.NOT_APPLICABLE ->
            getString(R.string.diagnostics_feature_install_not_applicable)
        DiagnosticFeatureInstallState.NOT_REPORTED ->
            getString(R.string.diagnostics_feature_install_not_reported)
        DiagnosticFeatureInstallState.SKIPPED -> getString(
            R.string.diagnostics_feature_install_skipped,
            feature.installReasonCode ?: "OTHER"
        )
        DiagnosticFeatureInstallState.FAILED -> getString(
            R.string.diagnostics_feature_install_failed,
            feature.installReasonCode ?: "INSTALLER_EXCEPTION"
        )
    }

    private fun noRootText(state: DiagnosticNoRootState): Int = when (state) {
        DiagnosticNoRootState.UNSUPPORTED_OS -> R.string.no_root_status_unsupported_os
        DiagnosticNoRootState.DISABLED -> R.string.no_root_status_disabled
        DiagnosticNoRootState.CHECKING -> R.string.no_root_status_checking
        DiagnosticNoRootState.MANAGER_MISSING -> R.string.no_root_status_manager_missing
        DiagnosticNoRootState.MODULE_NOT_REGISTERED -> R.string.no_root_status_module_not_registered
        DiagnosticNoRootState.SCOPE_MISSING -> R.string.no_root_status_scope_missing
        DiagnosticNoRootState.CONFIRMING -> R.string.no_root_status_confirming
        DiagnosticNoRootState.UNCONFIRMED -> R.string.no_root_status_unconfirmed
        DiagnosticNoRootState.NOT_RUNNING -> R.string.no_root_status_not_running
        DiagnosticNoRootState.SYNCING -> R.string.no_root_status_syncing
        DiagnosticNoRootState.RESTART_REQUIRED -> R.string.no_root_status_restart_required
        DiagnosticNoRootState.DISABLE_RESTART_REQUIRED,
        DiagnosticNoRootState.DISABLE_RESTART_REQUIRED_ACTIVE ->
            R.string.no_root_status_disable_restart_required
        DiagnosticNoRootState.ACTIVE -> R.string.no_root_status_active
        DiagnosticNoRootState.CONNECTION_TIMEOUT -> R.string.no_root_status_connection_timeout
        DiagnosticNoRootState.ERROR -> R.string.no_root_status_error
    }

    private fun hostFeatureTitle(featureId: String): String = getString(
        com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.DiagnosticFeatureRegistry.titleResId(featureId)
            ?: R.string.diagnostics_host_feature_unknown
    )

    // Dialog Window 自己消费返回并播放统一退场；底层 Activity 的 predictive back 仍保持 BLOCKED。
    @SuppressLint("GestureBackNavigation")
    private fun showExportPreview(supportBundle: Boolean = false) {
        if (currentSnapshot == null || viewModel.exportState.value is DiagnosticsExportState.Running) return
        activeDialog?.dismiss()
        val density = resources.displayMetrics.density
        val dialog = Dialog(this)
        val container = BoundedModalContainer(
            this,
            AdaptiveWindowLayout.modalMaxWidthPx(usableWindowSizePx().first, density)
        ).apply {
            orientation = LinearLayout.VERTICAL
            minimumWidth = (292 * density).toInt()
            setPadding(
                (24 * density).toInt(),
                (26 * density).toInt(),
                (24 * density).toInt(),
                (18 * density).toInt()
            )
            background = skinModalBackground(monetColors.surface)
            // 与 MainActivity.createModalContainer 一致：玻璃皮肤下半透明卡片不带系统投影。
            elevation = if (isLiquidSkinEffective || isMaterialYouSkinEffective) 0f else 12 * density
            scaleX = 0.85f
            scaleY = 0.85f
            alpha = 0f
        }
        container.addView(
            TextView(this).apply {
                setText(if (supportBundle) R.string.npatch_support_title else R.string.diagnostics_report_preview_title)
                setTextColor(getColor(R.color.colorTextGray))
                textSize = 19f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        container.addView(
            TextView(this).apply {
                setText(if (supportBundle) R.string.npatch_support_preview else R.string.diagnostics_report_preview_body)
                setTextColor(getColor(R.color.colorTextDark))
                textSize = 14f
                setLineSpacing(4 * density, 1f)
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (12 * density).toInt() }
        )
        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        buttonRow.addView(
            modalButton(
                textRes = R.string.diagnostics_report_cancel,
                filled = false
            ) {
                dismissExportPreviewDialog(dialog, container)
            }
        )
        buttonRow.addView(
            modalButton(
                textRes = R.string.diagnostics_report_choose_location,
                filled = true
            ) {
                dismissExportPreviewDialog(dialog, container) { launchDiagnosticsExportPicker(supportBundle) }
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = (12 * density).toInt() }
        )
        container.addView(
            buttonRow,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (22 * density).toInt() }
        )
        activeDialog = dialog
        ModalPresenter.presentCenteredDialog(
            activity = this,
            dialog = dialog,
            container = container,
            isMaterialYouSkin = isMaterialYouSkinEffective,
            styleControls = ::stylePreparedSkinControls,
            notifyPositionChanged = ::notifyPreparedSkinPositionChanged,
            onDismissCleanup = {
                if (activeDialog === dialog) activeDialog = null
            },
            onRequestDismiss = {
                dismissExportPreviewDialog(dialog, container)
            },
            installScrollStretch = { target ->
                installPreparedLiquidStretch(target) {
                    dialog.isShowing && !isFinishing && !isDestroyed
                }
            }
        )
    }

    private fun modalButton(
        textRes: Int,
        filled: Boolean,
        onClick: () -> Unit
    ): TextView {
        val density = resources.displayMetrics.density
        val radius = 20 * density
        return TextView(this).apply {
            setText(textRes)
            setTextColor(if (filled) monetColors.onPrimary else getColor(R.color.colorTextGray))
            textSize = 14f
            if (filled) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(
                (18 * density).toInt(),
                (10 * density).toInt(),
                (18 * density).toInt(),
                (10 * density).toInt()
            )
            val radiusPx = 20 * density
            val mask = RecipeDrawable.forView(this, mask20Recipe)
            val content = RecipeDrawable.forView(
                this,
                if (filled) filledModalButtonRecipe(monetColors.primary) else transparent20Recipe
            )
            background = object : RippleDrawable(
                ColorStateList.valueOf(
                    ColorUtils.setAlphaComponent(
                        if (filled) monetColors.onPrimary else getColor(R.color.colorTextGray),
                        0x33
                    )
                ),
                content,
                mask
            ) {
                override fun getOutline(outline: Outline) {
                    if (bounds.isEmpty) outline.setEmpty()
                    else outline.setRoundRect(bounds, radiusPx)
                }
            }
            skinActionButton(this, filled)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    private fun dismissExportPreviewDialog(
        dialog: Dialog,
        container: View,
        afterDismiss: () -> Unit = {}
    ) = ModalPresenter.dismissCentered(
        dialog = dialog,
        container = container,
        notifyPositionChanged = ::notifyPreparedSkinPositionChanged,
        guardState = true,
        afterDismiss = afterDismiss
    )

    private fun launchDiagnosticsExportPicker(supportBundle: Boolean = false) {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        pickerOpen = true
        try {
            if (supportBundle) createSupportDocumentLauncher.launch("BILab_NPatch_Support_$timestamp.zip")
            else createDocumentLauncher.launch("BILab_Diagnostics_$timestamp.json")
        } catch (_: ActivityNotFoundException) {
            pickerOpen = false
            Toast.makeText(this, R.string.diagnostics_export_failed, Toast.LENGTH_LONG).show()
        } catch (_: RuntimeException) {
            pickerOpen = false
            Toast.makeText(this, R.string.diagnostics_export_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun overallText(severity: DiagnosticSeverity): String = getString(
        when (severity) {
            DiagnosticSeverity.ATTENTION -> R.string.diagnostics_overall_attention
            DiagnosticSeverity.ACTION_REQUIRED -> R.string.diagnostics_overall_action_required
            else -> R.string.diagnostics_overall_ok
        }
    )

    private fun severityText(severity: DiagnosticSeverity): String = getString(
        when (severity) {
            DiagnosticSeverity.OK -> R.string.diagnostics_state_ok
            DiagnosticSeverity.INFO -> R.string.diagnostics_state_info
            DiagnosticSeverity.ATTENTION -> R.string.diagnostics_state_attention
            DiagnosticSeverity.ACTION_REQUIRED -> R.string.diagnostics_state_action_required
            DiagnosticSeverity.UNKNOWN -> R.string.diagnostics_state_unknown
        }
    )

    private fun evidenceText(evidence: DiagnosticEvidence): String = getString(
        when (evidence) {
            DiagnosticEvidence.CONFIGURED -> R.string.diagnostics_evidence_configured
            DiagnosticEvidence.PUBLISHED -> R.string.diagnostics_evidence_published
            DiagnosticEvidence.ADAPTED -> R.string.diagnostics_evidence_adapted
            DiagnosticEvidence.OBSERVED -> R.string.diagnostics_evidence_observed
            DiagnosticEvidence.APPLIED -> R.string.diagnostics_evidence_applied
            DiagnosticEvidence.NOT_AVAILABLE -> R.string.diagnostics_evidence_unavailable
        }
    )

    private fun severityTone(severity: DiagnosticSeverity): DiagnosticStatusTone = when (severity) {
        DiagnosticSeverity.OK -> DiagnosticStatusTone.OK
        DiagnosticSeverity.INFO -> DiagnosticStatusTone.INFO
        DiagnosticSeverity.ATTENTION -> DiagnosticStatusTone.ATTENTION
        DiagnosticSeverity.ACTION_REQUIRED -> DiagnosticStatusTone.ACTION_REQUIRED
        DiagnosticSeverity.UNKNOWN -> DiagnosticStatusTone.UNKNOWN
    }

    private fun severityColor(severity: DiagnosticSeverity): Int =
        DiagnosticStatusPalette.color(severityTone(severity), resources.configuration.isUiInNightMode)

    private fun View.severityDot(severity: DiagnosticSeverity): RecipeDrawable {
        val recipes = if (resources.configuration.isUiInNightMode) darkSeverityDotRecipes else lightSeverityDotRecipes
        return RecipeDrawable.forView(this, recipes[severityTone(severity).ordinal])
    }

    private fun actionButtonRow(button: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(button, linearWrap())
    }

    private fun card(padding: Int = 16.dp) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(padding, padding, padding, padding)
        background = skinCardBackground(monetColors.surfaceVariant)
        if (padding > 0) enablePassiveElasticCard(this, 15f)
    }

    private fun titleText(value: String) = TextView(this).apply {
        text = value
        textSize = 16f
        setTextColor(getColor(R.color.colorTextGray))
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private fun bodyText(value: String) = TextView(this).apply {
        text = value
        textSize = 13f
        setTextColor(getColor(R.color.colorTextGray))
        alpha = 0.78f
        setLineSpacing(0f, 1.12f)
    }

    private fun divider() = View(this).apply {
        setBackgroundColor(ColorUtils.setAlphaComponent(getColor(R.color.colorTextGray), 0x18))
    }

    private fun filledModalButtonRecipe(color: Int): DrawingRecipe {
        cachedModalButtonRecipe?.takeIf { cachedModalButtonColor == color }?.let { return it }
        return DrawingRecipe.of(ShapeSpec.roundRect(Length.dp(20f)), FillSpec.solid(color)).also {
            cachedModalButtonColor = color
            cachedModalButtonRecipe = it
        }
    }

    private fun roundedButtonOutlineProvider(radiusDp: Float) = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, radiusDp * view.resources.displayMetrics.density)
        }
    }

    private fun TextView.rippleBackground(radiusDp: Float): RippleDrawable {
        val (contentRecipe, maskRecipe) = if (radiusDp >= 18f) {
            transparent20Recipe to mask20Recipe
        } else {
            transparent14Recipe to mask14Recipe
        }
        val radiusPx = radiusDp * resources.displayMetrics.density
        return object : RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(monetColors.primary, 0x28)),
            RecipeDrawable.forView(this, contentRecipe),
            RecipeDrawable.forView(this, maskRecipe)
        ) {
            override fun getOutline(outline: Outline) {
                if (bounds.isEmpty) outline.setEmpty()
                else outline.setRoundRect(bounds, radiusPx)
            }
        }
    }

    private fun cardParams(top: Int = 8.dp) = LinearLayout.LayoutParams(matchParent, wrapContent).apply {
        topMargin = top
    }

    private fun linearMatch(height: Int = wrapContent) =
        LinearLayout.LayoutParams(matchParent, height)

    private fun linearWeight() = LinearLayout.LayoutParams(0, wrapContent, 1f)

    private fun linearWrap() = LinearLayout.LayoutParams(wrapContent, wrapContent)

    private val Int.dp: Int
        get() = (this * resources.displayMetrics.density + 0.5f).toInt()

    private val matchParent = ViewGroup.LayoutParams.MATCH_PARENT
    private val wrapContent = ViewGroup.LayoutParams.WRAP_CONTENT
}
