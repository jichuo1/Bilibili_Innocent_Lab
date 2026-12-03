@file:Suppress("SetTextI18n")

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.group.PluginGroup
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.group.PluginGroupArchive
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui.PluginGroupManagementPage
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui.PluginGroupTransfers
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui.PluginManagementDialogController
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui.PluginManagerSnapshotCache
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui.PluginModalHost
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostReceiptClient
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.settings.prefs
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsConsentStore
import com.Bilibili_Innocent_Lab.xposedmodule.ui.PredictiveBack
import com.Bilibili_Innocent_Lab.xposedmodule.ui.skin.activity.SkinnedActivity
import com.Bilibili_Innocent_Lab.xposedmodule.ui.theme.MonetColors
import com.lumen.coacervation.engine.liquid.LiquidStaticBackdropHost
import com.lumen.coacervation.engine.motion.morph.ContainerMorphController
import com.lumen.coacervation.engine.motion.morph.toTextBounds
import io.github.jichuo1.meguviz.android.runtime.core.Registration

/** 独立「插件组管理」三级页面：经容器形变展开与回落，承接分组排序、跨组拖拽与导入导出。 */
class PluginGroupManagementActivity : SkinnedActivity(),
    LiquidStaticBackdropHost {

    companion object {
        private const val KEY_GROUP_QUERY = "plugin_group_query"
        private const val KEY_GROUP_EXPORT_ID = "plugin_group_export_id"
        private const val CONTENT_TRAVEL_DP = 24f

        internal fun openIntent(
            context: Context,
            origin: PluginManagerTransitionOrigin? = null
        ): Intent = Intent(context, classOf<PluginGroupManagementActivity>()).apply {
            origin?.putInto(this)
        }
    }

    private val morphDelegate by lazy(LazyThreadSafetyMode.NONE) {
        ContainerMorphActivityDelegate(this)
    }
    private val mainHandler get() = morphDelegate.mainHandler

    private lateinit var motionHost: SettingsBackupMotionHost
    private lateinit var motionController: ContainerMorphController
    private lateinit var groupContent: LinearLayout
    private var groupPage: PluginGroupManagementPage? = null
    private var toolbarTitleView: TextView? = null
    private var insetsRegistration: Registration? = null

    private var launchOrigin: PluginManagerTransitionOrigin? = null
    private var allowLaunchOriginForExit = true
    private var pickerOpen = false
    private var activeDialog: Dialog? = null
    private var pendingQuery = ""
    private var pendingGroupExportId: String? = null
    private var diagnosticsQueryGen = 0L
    private var initialRefreshDispatched = false

    private val openPluginGroupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        pickerOpen = false
        if (uri != null) handleGroupImport(uri)
    }

    private val createPluginGroupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        pickerOpen = false
        val id = pendingGroupExportId
        pendingGroupExportId = null
        if (uri != null && id != null && !isFinishing && !isDestroyed) {
            PluginGroupTransfers.exportGroup(pluginModalHost, id, uri)
        }
    }

    private val pluginModalHost: PluginModalHost = object : PluginModalHost {
        override val activity: SkinnedActivity
            get() = this@PluginGroupManagementActivity
        override val monetColors: MonetColors
            get() = this@PluginGroupManagementActivity.monetColors
        override val isLiquidSkinEffective: Boolean
            get() = this@PluginGroupManagementActivity.isLiquidSkinEffective
        override val isMaterialYouSkinEffective: Boolean
            get() = this@PluginGroupManagementActivity.isMaterialYouSkinEffective

        override fun skinCardBackground(color: Int, radiusDp: Float): Drawable =
            this@PluginGroupManagementActivity.skinCardBackground(color, radiusDp)

        override fun skinModalBackground(color: Int, radiusDp: Float): Drawable =
            this@PluginGroupManagementActivity.skinModalBackground(color, radiusDp)

        override fun skinActionButton(view: TextView, filled: Boolean, radiusDp: Float) =
            this@PluginGroupManagementActivity.skinActionButton(view, filled, radiusDp)

        override fun skinStatusChip(view: TextView, accent: Int, radiusDp: Float) =
            this@PluginGroupManagementActivity.skinStatusChip(view, accent, radiusDp)

        override fun stylePreparedSkinControls(root: View) =
            this@PluginGroupManagementActivity.stylePreparedSkinControls(root)

        override fun notifyPreparedSkinPositionChanged() =
            this@PluginGroupManagementActivity.notifyPreparedSkinPositionChanged()

        override fun currentActiveDialog(): Dialog? = activeDialog

        override fun onActiveDialogChanged(dialog: Dialog?) {
            activeDialog = dialog
        }

        override fun installModalScrollStretch(scrollTarget: View, isStretchAllowed: () -> Boolean): View? =
            this@PluginGroupManagementActivity.installPreparedLiquidStretch(scrollTarget, isStretchAllowed)

        override fun launchImportPluginPicker() = launchGroupImport()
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
        pendingQuery = savedInstanceState?.getString(KEY_GROUP_QUERY).orEmpty()
        pendingGroupExportId = savedInstanceState?.getString(KEY_GROUP_EXPORT_ID)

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
            sourceTitle = getString(R.string.plugin_groups_title)
        )
        motionHost.followScreenCorners = true
        motionHost.setMotionSurfaceBackground(skinMotionSurfaceBackground(monetColors.surfaceVariant, 15f))
        motionController = ContainerMorphController(
            activity = this,
            host = motionHost,
            notifyPositionChanged = ::notifyPreparedSkinPositionChanged,
            destination = PluginGroupManagementActivity::class.java,
            launchOrigin = null,
            allowLaunchOriginForExit = allowLaunchOriginForExit,
            destinationTitle = { toolbarTitleView },
            isBusinessBlocked = { pickerOpen || activeDialog != null },
            onMotionStarted = ::onMotionStarted,
            onExpanded = ::onMotionExpanded,
            resolveGeometry = { resolveMotionGeometry(it) },
            hasLaunchOrigin = {
                launchOrigin != null || PluginGroupTransitionOriginRegistry.snapshot() != null
            }
        )

        val root = buildRoot()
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
        initialRefreshDispatched = true
        groupPage?.refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_GROUP_QUERY, groupPage?.searchQuery ?: pendingQuery)
        outState.putString(KEY_GROUP_EXPORT_ID, pendingGroupExportId)
    }

    override fun onDestroy() {
        diagnosticsQueryGen++
        insetsRegistration?.close()
        insetsRegistration = null
        groupPage?.close()
        groupPage = null
        activeDialog?.dismiss()
        activeDialog = null
        toolbarTitleView = null
        if (::motionController.isInitialized) motionController.onDestroy()
        morphDelegate.onDestroy(null, ::finishPreparedLiquidStretch)
        super.onDestroy()
    }

    private fun handleBack() = motionController.commitBack()

    internal fun handleGroupImport(uri: Uri) {
        if (isFinishing || isDestroyed) return
        PluginGroupTransfers.importGroup(pluginModalHost, uri, groupPage?.importAnchor) { changed ->
            if (changed && !isFinishing && !isDestroyed) {
                PluginManagementDialogController.notifyEmbeddedChanged(
                    pendingRestartNotice = true,
                    clearPackageInspection = true
                )
                groupPage?.refresh()
            }
        }
    }

    private fun launchGroupImport() {
        if (pickerOpen || isFinishing || isDestroyed) return
        pickerOpen = true
        runCatching { openPluginGroupLauncher.launch(arrayOf("*/*")) }.onFailure {
            pickerOpen = false
            Toast.makeText(this, R.string.plugin_groups_picker_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun launchGroupExport(group: PluginGroup) {
        if (pickerOpen || isFinishing || isDestroyed) return
        pickerOpen = true
        pendingGroupExportId = group.id
        val name = group.name.map { if (it in "\\/:*?\"<>|") '_' else it }.joinToString("").take(60)
        runCatching { createPluginGroupLauncher.launch("$name.${PluginGroupArchive.FILE_EXTENSION}") }.onFailure {
            pendingGroupExportId = null
            pickerOpen = false
            Toast.makeText(this, R.string.plugin_groups_picker_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun queryLiveDiagnosticsAsync() {
        val token = ++diagnosticsQueryGen
        val baseline = PluginManagementDialogController.peekRuntimeDiagnostics()
        HostReceiptClient.queryPluginDiagnostics(applicationContext, allowWake = false) { snapshot ->
            mainHandler.post {
                if (isFinishing || isDestroyed || token != diagnosticsQueryGen) return@post
                PluginManagementDialogController.recordDiagnostics(snapshot)
                if (!PluginManagerSnapshotCache.areDiagnosticsVisuallyEquivalent(baseline, snapshot)) {
                    groupPage?.refresh()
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
        if (!initialRefreshDispatched) {
            initialRefreshDispatched = true
            groupPage?.refresh()
        }
    }

    private fun installPageStretch() {
        val target = groupPage?.scrollTarget ?: return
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

    private fun buildRoot(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        val titleText = getString(R.string.plugin_groups_title)
        ViewCompat.setAccessibilityPaneTitle(root, titleText)
        root.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE

        val toolbar = buildToolbar(titleText)
        root.addView(
            toolbar,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        groupContent = LinearLayout(this).apply {
            id = R.id.plugin_groups_content
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPaddingRelative(dp(15), dp(10), dp(15), dp(18))
        }
        groupPage = PluginGroupManagementPage(
            host = pluginModalHost,
            root = groupContent,
            onImport = ::launchGroupImport,
            onExport = ::launchGroupExport,
            onScrollChanged = ::notifyPreparedSkinScrollPositionChanged,
            initialQuery = pendingQuery
        )
        root.addView(groupContent, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        root.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            val w = right - left
            val h = root.height
            if (w <= 0 || h <= 0) return@addOnLayoutChangeListener
            val density = resources.displayMetrics.density
            val metrics = AdaptiveWindowLayout.classifyPx(w, h, density)
            val maxW = AdaptiveWindowLayout.contentMaxWidthPx(metrics, density)
            val sidePad = AdaptiveWindowLayout.horizontalContentPaddingPx(w, maxW, dp(15))
            if (groupContent.paddingStart != sidePad || groupContent.paddingEnd != sidePad) {
                groupContent.setPaddingRelative(sidePad, dp(10), sidePad, dp(18))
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

        addView(TextView(this@PluginGroupManagementActivity).apply {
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

        addView(TextView(this@PluginGroupManagementActivity).apply {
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

    private fun resolveMotionGeometry(
        preferLiveOrigin: Boolean = false
    ): SettingsBackupMotionGeometry? {
        val origin = morphDelegate.selectOrigin(
            motionHost = motionHost,
            preferLiveOrigin = preferLiveOrigin,
            allowLaunchOriginForExit = allowLaunchOriginForExit,
            launchOrigin = launchOrigin,
            liveSnapshot = { PluginGroupTransitionOriginRegistry.snapshot(allowHidden = it) },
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
        val expandedTitleBounds = destinationTitle.boundsWithin(motionHost)?.toTextBounds(destinationTitle) ?: return null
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

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
