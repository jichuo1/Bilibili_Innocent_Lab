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
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnNextLayout
import androidx.core.view.doOnPreDraw
import androidx.core.widget.NestedScrollView
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeDiagnosticsSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.group.PluginGroup
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.group.PluginGroupArchive
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui.PluginGroupManagementPage
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui.PluginGroupTransfers
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui.PluginManagementDialogController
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
import com.lumen.coacervation.engine.motion.modal.IconAnchoredMotionController
import com.lumen.coacervation.engine.motion.modal.IconAnchoredMotionLayer
import com.lumen.coacervation.engine.motion.modal.IconAnchoredMotionSpec
import io.github.jichuo1.meguviz.android.runtime.core.Registration

/** 独立「插件管理」全屏二级页面：承接容器形变、滚动视口拉伸、折叠屏自适应布局与离线/联机双态目录。 */
class PluginManagerActivity : SkinnedActivity(),
    LiquidStaticBackdropHost {

    companion object {
        const val EXTRA_HIGHLIGHT_PLUGIN_ID = "highlight_plugin_id"
        private const val KEY_SCROLL_Y = "plugin_manager_scroll_y"
        private const val KEY_PERMISSION_CENTER = "plugin_permission_center"
        private const val KEY_GROUP_PAGE = "plugin_group_page"
        private const val KEY_GROUP_QUERY = "plugin_group_query"
        private const val KEY_GROUP_EXPORT_ID = "plugin_group_export_id"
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
    private lateinit var permissionContent: LinearLayout
    private lateinit var managerViewport: FrameLayout
    private lateinit var sectionLayer: IconAnchoredMotionLayer
    private var sectionMotion: IconAnchoredMotionController? = null
    private var stretchTarget: View? = null
    private lateinit var groupContent: LinearLayout

    private var launchOrigin: PluginManagerTransitionOrigin? = null
    private var allowLaunchOriginForExit = true
    private var pickerOpen = false
    private var activeDialog: Dialog? = null
    private var embeddedAttached = false
    private var latestDiagnostics: PluginRuntimeDiagnosticsSnapshot? = null
    private var diagnosticsQueryGen = 0L
    private var scrollView: NestedScrollView? = null
    private var toolbarTitleView: TextView? = null
    private var toolbarActions: List<View> = emptyList()
    private var toolbarRefreshView: TextView? = null
    private var compactToolbar = false
    private var insetsRegistration: Registration? = null
    private var pendingRestoreScrollY = 0
    private var highlightPluginId: String? = null
    private var permissionCenter: PluginPermissionCenter? = null
    private var pendingPermissionCenter: Bundle? = null
    private var groupPage: PluginGroupManagementPage? = null
    private var pendingGroupQuery: String? = null
    private var pendingGroupExportId: String? = null
    private var managerScrollY = 0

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

    private val openPluginGroupLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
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

        override fun openPluginPermissionCenter(anchor: View) {
            showPermissionCenter(anchor = anchor)
        }

        override fun openPluginGroupManagement(anchor: View) {
            showGroupManagement(anchor = anchor)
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
        pendingPermissionCenter = savedInstanceState?.getBundle(KEY_PERMISSION_CENTER)
        if (savedInstanceState?.getBoolean(KEY_GROUP_PAGE) == true) {
            pendingGroupQuery = savedInstanceState.getString(KEY_GROUP_QUERY).orEmpty()
        }
        pendingGroupExportId = savedInstanceState?.getString(KEY_GROUP_EXPORT_ID)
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
            shouldFinishOnBack = { permissionCenter == null && groupPage == null },
            onInternalBack = ::popInternalPage,
            hasLaunchOrigin = { launchOrigin != null || PluginManagerTransitionOriginRegistry.snapshot() != null }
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
        if (embeddedAttached && motionController.isExpanded) {
            PluginManagementDialogController.refreshEmbedded(pluginModalHost)
        }
        permissionCenter?.refresh()
        groupPage?.refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val currentPermission = permissionCenter
        outState.putInt(KEY_SCROLL_Y, if (currentPermission != null || groupPage != null) managerScrollY
            else scrollView?.scrollY ?: pendingRestoreScrollY)
        if (sectionMotion?.isClosing != true) {
            (currentPermission?.saveState() ?: pendingPermissionCenter)?.let { outState.putBundle(KEY_PERMISSION_CENTER, it) }
            (groupPage?.searchQuery ?: pendingGroupQuery)?.let {
                outState.putBoolean(KEY_GROUP_PAGE, true)
                outState.putString(KEY_GROUP_QUERY, it)
            }
        }
        outState.putString(KEY_GROUP_EXPORT_ID, pendingGroupExportId)
    }

    override fun onDestroy() {
        diagnosticsQueryGen++
        insetsRegistration?.close()
        insetsRegistration = null
        sectionMotion?.cancelMotion()
        sectionMotion = null
        permissionCenter?.close()
        permissionCenter = null
        groupPage?.close()
        groupPage = null
        PluginManagementDialogController.detachEmbedded(this)
        activeDialog?.dismiss()
        activeDialog = null
        scrollView = null
        toolbarTitleView = null
        toolbarActions = emptyList()
        toolbarRefreshView = null
        if (::motionController.isInitialized) motionController.onDestroy()
        morphDelegate.onDestroy(null, ::finishPreparedLiquidStretch)
        super.onDestroy()
    }

    private fun handleBack() = motionController.commitBack()

    private fun popInternalPage() {
        if (groupPage != null) hideGroupManagement() else permissionCenter?.back()
    }

    internal fun handleGroupImport(uri: Uri) {
        if (isFinishing || isDestroyed) return
        PluginGroupTransfers.importGroup(pluginModalHost, uri, groupPage?.importAnchor) { changed ->
            if (changed && !isFinishing && !isDestroyed) {
                PluginManagementDialogController.refreshEmbedded(pluginModalHost, pendingRestartNotice = true)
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

    private fun showGroupManagement(restoredQuery: String? = null, anchor: View? = null) {
        if (groupPage != null || permissionCenter != null || activeDialog != null || !motionController.isSettledExpanded) return
        managerScrollY = if (restoredQuery != null) pendingRestoreScrollY else scrollView?.scrollY ?: 0
        pendingRestoreScrollY = 0
        clearPreparedElasticInteractions()
        finishPageStretch()
        groupContent.visibility = View.VISIBLE
        toolbarActions.forEach { it.visibility = View.GONE }
        toolbarTitleView?.setText(R.string.plugin_groups_title)
        groupPage = PluginGroupManagementPage(
            pluginModalHost, groupContent, ::launchGroupImport, ::launchGroupExport,
            ::notifyPreparedSkinScrollPositionChanged, initialQuery = restoredQuery.orEmpty()
        )
        installPageStretch()
        groupPage?.refresh()
        openSection(groupContent, R.id.plugin_groups_entry, anchor)
    }

    private fun hideGroupManagement() {
        if (groupPage != null) closeSection()
    }

    private fun showPermissionCenter(savedState: Bundle? = null, anchor: View? = null) {
        if (permissionCenter != null || groupPage != null || activeDialog != null || !motionController.isSettledExpanded) return
        managerScrollY = if (savedState == null) scrollView?.scrollY ?: 0 else pendingRestoreScrollY
        pendingRestoreScrollY = 0
        clearPreparedElasticInteractions()
        finishPageStretch()
        permissionContent.visibility = View.VISIBLE
        toolbarActions.forEach { it.visibility = View.GONE }
        permissionCenter = PluginPermissionCenter(
            host = pluginModalHost,
            content = permissionContent,
            onPage = { title, scroll ->
                if (toolbarTitleView?.text != title) clearPreparedElasticInteractions()
                toolbarTitleView?.text = title
                bindPreparedSkinScrollHost(scroll)
                installPageStretch()
            },
            onClose = ::closeSection,
            savedState = savedState
        )
        permissionCenter?.refresh()
        openSection(permissionContent, R.id.plugin_permission_center_entry, anchor)
    }

    private fun openSection(page: View, entryId: Int, anchor: View?) {
        val density = resources.displayMetrics.density
        val sourceBounds = anchor?.let(::modalViewBounds)
        managerViewport.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        sectionLayer.visibility = View.VISIBLE
        sectionLayer.blockInteraction = true
        val controller = IconAnchoredMotionController(
            layer = sectionLayer,
            content = page,
            surfaceDrawable = skinMotionSurfaceBackground(monetColors.surfaceVariant, 15f),
            resolveGeometry = {
                val bounds = content.findViewById<View>(entryId)?.let(::modalViewBounds) ?: sourceBounds
                bounds?.let { resolveIconAnchoredGeometry(sectionLayer, page, it, density) }
                    ?.copy(collapsedRadiusPx = dp(15).toFloat(), expandedRadiusPx = 0f)
            },
            onFrame = { managerViewport.alpha = IconAnchoredMotionSpec.coveredParentAlpha(it) },
            onContentMoved = ::notifyPreparedSkinPositionChanged,
            onExpanded = { managerViewport.visibility = View.INVISIBLE },
            onClosed = ::finishSection
        )
        sectionMotion = controller
        if (anchor == null) scrollView?.scrollTo(0, managerScrollY)
        sectionLayer.doOnPreDraw {
            if (sectionMotion === controller && !controller.isClosing) {
                if (anchor != null && controller.prepareFirstFrame()) controller.startEntry()
                else controller.snapToExpanded()
            }
        }
    }

    private fun closeSection() {
        val controller = sectionMotion ?: return
        if (controller.isClosing) return
        clearPreparedElasticInteractions()
        managerViewport.visibility = View.VISIBLE
        scrollView?.scrollTo(0, managerScrollY)
        if (!controller.requestClose(interactiveCommit = false)) finishSection()
    }

    private fun finishSection() {
        sectionMotion?.cancelMotion()
        sectionMotion = null
        finishPageStretch()
        groupPage?.close()
        groupPage = null
        permissionCenter?.close()
        permissionCenter = null
        permissionContent.removeAllViews()
        groupContent.removeAllViews()
        groupContent.visibility = View.GONE
        permissionContent.visibility = View.GONE
        sectionLayer.visibility = View.GONE
        managerViewport.alpha = 1f
        managerViewport.visibility = View.VISIBLE
        managerViewport.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        toolbarActions.forEach { it.visibility = View.VISIBLE }
        toolbarTitleView?.setText(R.string.plugin_manager_title)
        scrollView?.scrollTo(0, managerScrollY)
        installPageStretch()
        notifyPreparedSkinPositionChanged()
    }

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
            val permissionState = pendingPermissionCenter
            pendingPermissionCenter = null
            val groupQuery = pendingGroupQuery
            pendingGroupQuery = null
            when {
                groupQuery != null -> showGroupManagement(restoredQuery = groupQuery)
                permissionState != null -> showPermissionCenter(permissionState)
                else -> applyPendingScrollRestore()
            }
        } else {
            PluginManagementDialogController.updateDiagnostics(latestDiagnostics)
        }
    }

    private fun installPageStretch() {
        val next = groupPage?.scrollTarget ?: permissionCenter?.scrollTarget ?: scrollView
        if (next !== stretchTarget) finishPageStretch()
        stretchTarget = next
        morphDelegate.installStretch(next) { target ->
            installPreparedLiquidStretch(target) {
                motionController.isSettledExpanded
            }
        }
    }

    private fun finishPageStretch() {
        stretchTarget = null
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
                    permissionCenter?.refresh()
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
        root.addView(toolbar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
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
        permissionContent = LinearLayout(this).apply {
            id = R.id.plugin_permission_center_content
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        val scrollBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPaddingRelative(dp(15), dp(12), dp(15), dp(28))
            addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val scroll = NestedScrollView(this).apply {
            isFillViewport = true
            isVerticalFadingEdgeEnabled = false
            clipToPadding = false
            addView(
                scrollBody,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        scrollView = scroll
        bindPreparedSkinScrollHost(scroll)
        permissionContent.visibility = View.GONE
        groupContent = LinearLayout(this).apply {
            id = R.id.plugin_groups_content
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            visibility = View.GONE
        }

        root.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            val w = right - left
            val h = root.height
            if (w <= 0 || h <= 0) return@addOnLayoutChangeListener
            val density = resources.displayMetrics.density
            val metrics = AdaptiveWindowLayout.classifyPx(w, h, density)
            val maxW = AdaptiveWindowLayout.contentMaxWidthPx(metrics, density)
            val sidePad = AdaptiveWindowLayout.horizontalContentPaddingPx(w, maxW, dp(15))
            if (scrollBody.paddingStart != sidePad || scrollBody.paddingEnd != sidePad) {
                scrollBody.setPaddingRelative(sidePad, dp(12), sidePad, dp(28))
            }
            if (permissionContent.paddingStart != sidePad || permissionContent.paddingEnd != sidePad) {
                permissionContent.setPaddingRelative(sidePad, dp(12), sidePad, dp(28))
            }
            if (groupContent.paddingStart != sidePad || groupContent.paddingEnd != sidePad) {
                groupContent.setPaddingRelative(sidePad, dp(12), sidePad, dp(18))
            }
            val toolbarStart = maxOf(dp(4), sidePad - dp(11))
            val toolbarEnd = maxOf(dp(12), sidePad)
            if (toolbar.paddingStart != toolbarStart || toolbar.paddingEnd != toolbarEnd) {
                toolbar.setPaddingRelative(toolbarStart, dp(4), toolbarEnd, dp(4))
            }
        }

        val viewport = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            val matchParent = ViewGroup.LayoutParams.MATCH_PARENT
            managerViewport = FrameLayout(this@PluginManagerActivity).apply {
                clipChildren = false
                clipToPadding = false
                addView(scroll, FrameLayout.LayoutParams(matchParent, matchParent))
            }
            addView(managerViewport, FrameLayout.LayoutParams(matchParent, matchParent))
            sectionLayer = IconAnchoredMotionLayer(this@PluginManagerActivity).apply {
                visibility = View.GONE
                addView(permissionContent, FrameLayout.LayoutParams(matchParent, matchParent))
                addView(groupContent, FrameLayout.LayoutParams(matchParent, matchParent))
                addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
                    if (or > ol && ob > ot && (r - l != or - ol || b - t != ob - ot)) {
                        sectionMotion?.takeUnless { it.isExpanded }?.handleWindowSizeChange()
                    }
                }
            }
            addView(sectionLayer, FrameLayout.LayoutParams(matchParent, matchParent))
        }
        root.addView(viewport, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    private fun buildToolbar(titleText: String): View = object : LinearLayout(this) {
        private var regularContentWidth = 0

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // Measure the unabridged title and action labels once, before either can be ellipsized.
            if (regularContentWidth == 0) {
                val unconstrained = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                for (index in 0 until childCount) {
                    val child = getChildAt(index)
                    val params = child.layoutParams as LinearLayout.LayoutParams
                    child.measure(unconstrained, unconstrained)
                    val width = if (params.width > 0) params.width else child.measuredWidth
                    regularContentWidth += width + params.marginStart + params.marginEnd
                }
            }
            val width = MeasureSpec.getSize(widthMeasureSpec)
            updateToolbarWidth(width < dp(360) || width - paddingLeft - paddingRight < regularContentWidth)
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }.apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(60)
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

        val refresh = toolbarPillButton(
            label = PluginManagementDialogController.refreshActionLabel(this@PluginManagerActivity),
            filled = false
        ) {
            queryLiveDiagnosticsAsync()
            PluginManagementDialogController.refreshEmbedded(pluginModalHost, forceCatalogRefresh = true)
        }
        toolbarRefreshView = refresh
        refresh.contentDescription = refresh.text
        addView(refresh, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            marginEnd = dp(6)
        })

        val importButton = toolbarPillButton(
            label = PluginManagementDialogController.importActionLabel(this@PluginManagerActivity),
            filled = true
        ) {
            pluginModalHost.launchImportPluginPicker()
        }
        addView(importButton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        toolbarActions = listOf(refresh, importButton)
    }

    private fun updateToolbarWidth(compact: Boolean) {
        if (compactToolbar == compact) return
        val refresh = toolbarRefreshView ?: return
        compactToolbar = compact
        toolbarTitleView?.apply {
            isSingleLine = !compact
            maxLines = if (compact) 3 else 1
            textSize = if (compact) 16f else 17f
        }
        val refreshIcon = if (compact) getDrawable(R.drawable.ic_cached)?.mutate()?.apply {
            setTint(getColor(R.color.colorTextGray))
        } else null
        refresh.setCompoundDrawablesRelativeWithIntrinsicBounds(refreshIcon, null, null, null)
        refresh.text = if (compact) null else refresh.contentDescription
        refresh.setPaddingRelative(dp(12), 0, dp(12), 0)
        refresh.layoutParams = refresh.layoutParams.apply {
            width = if (compact) dp(48) else ViewGroup.LayoutParams.WRAP_CONTENT
            height = if (compact) dp(48) else ViewGroup.LayoutParams.WRAP_CONTENT
        }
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
