// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

@file:Suppress("SetTextI18n")

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui

import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.isEmpty
import androidx.core.view.isNotEmpty
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.OFFICIAL_RIFE_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.SectionExpansionController
import com.Bilibili_Innocent_Lab.xposedmodule.ui.view.ExpandingSkinCard
import com.lumen.coacervation.engine.widget.LumenSlider
import com.lumen.coacervation.engine.widget.LumenSliderOptions
import com.lumen.coacervation.engine.widget.LumenSliderRange
import com.lumen.coacervation.engine.widget.LumenSliderShape
import com.lumen.coacervation.engine.widget.LumenSliderSlideListener
import com.lumen.coacervation.engine.widget.LumenSliderValueFormatter
import com.lumen.coacervation.engine.widget.LumenSliderValueListener
import com.lumen.coacervation.engine.widget.LumenSlidingSelection
import kotlin.math.roundToInt
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.backup.BackupRestorePluginStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.backup.PluginBackupInspection
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.backup.PluginBackupManager
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.backup.PluginBackupManifest
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.backup.PluginBackupRestoreReport
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageBudgets
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpVerifyException
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginRepository
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginDiagnosticEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeDiagnosticsSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.BundledLibraryAuditReport
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.FileBootLedgerStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginBootLedger
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginBundledLibraryDetector
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.settings.PluginSettingsStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.settings.SharedPreferencesPluginPreferenceBackend
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiChangeBus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginGenerationState
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallAction
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallOutcome
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallPreview
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallPreviewCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallUserDecision
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginRevocationSource
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginTrustOrigin
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.CatalogFetchResult
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.OfficialPluginCatalogClient
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.OfficialPluginCatalogConfig
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.OfficialPluginCatalogEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.OfficialPluginCatalogSnapshotStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.PluginDownloadControl
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.PluginDownloadFailure
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.PluginPackageDownloader
import com.Bilibili_Innocent_Lab.xposedmodule.provider.PluginPayloadProvider
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostRuntimeDiagnosticsQueryContract
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ModuleNativeLoader
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.ArchiveVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.SecurePayloadStore
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.payload.ZipLimits
import com.Bilibili_Innocent_Lab.xposedmodule.settings.modulePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.RemoteHookConfigContract
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.AdaptiveWindowLayout
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.BoundedModalContainer
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.DiagnosticStatusPalette
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.DiagnosticStatusTone
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.ModalPresenter
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.SettingsBackupMotionRect
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.usableWindowSizePx
import com.Bilibili_Innocent_Lab.xposedmodule.ui.skin.activity.SkinnedActivity
import com.Bilibili_Innocent_Lab.xposedmodule.ui.theme.MonetColors
import com.Bilibili_Innocent_Lab.xposedmodule.ui.view.MaterialSwitch
import com.Bilibili_Innocent_Lab.xposedmodule.ui.widget.MaxHeightScrollView
import com.bilab.plugin.api.model.PluginApiVersion
import com.bilab.plugin.api.model.PluginQuarantineReason
import com.bilab.plugin.api.model.PluginSettingField
import com.bilab.plugin.api.model.PluginSettingSchema
import com.bilab.plugin.api.model.PluginTier
import io.github.jichuo1.meguviz.android.extensions.isUiInNightMode
import io.github.jichuo1.meguviz.android.extensions.versionCodeCompat
import io.github.jichuo1.meguviz.drawable.android.RecipeDrawable
import io.github.jichuo1.meguviz.drawable.model.DrawingRecipe
import io.github.jichuo1.meguviz.drawable.model.FillSpec
import io.github.jichuo1.meguviz.drawable.model.Length
import io.github.jichuo1.meguviz.drawable.model.ShapeSpec
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipFile
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.group.PluginGroup
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.group.PluginGroupStore

internal interface PluginModalHost {
    val activity: SkinnedActivity
    val monetColors: MonetColors
    val isLiquidSkinEffective: Boolean
    val isMaterialYouSkinEffective: Boolean
    val supportsFullPluginManagerShortcut: Boolean
        get() = false
    fun skinCardBackground(color: Int, radiusDp: Float = 15f): Drawable
    fun skinModalBackground(color: Int, radiusDp: Float = 28f): Drawable
    fun skinActionButton(view: TextView, filled: Boolean, radiusDp: Float = 20f)
    fun skinStatusChip(view: TextView, accent: Int, radiusDp: Float = 9f)
    fun stylePreparedSkinControls(root: View)
    fun notifyPreparedSkinPositionChanged()
    fun notifyPreparedSkinSurfaceTransformChanged(changedView: View) =
        activity.notifyPreparedSkinSurfaceTransformChanged(changedView)
    fun notifyPreparedSkinScrollPositionChanged(scrollHost: View) =
        activity.notifyPreparedSkinScrollPositionChangedFromHost(scrollHost)
    fun skinSelectionControl(view: View, radiusDp: Float, selected: Boolean) =
        activity.skinSelectionControl(view, radiusDp, selected)
    fun currentActiveDialog(): Dialog?
    fun onActiveDialogChanged(dialog: Dialog?)
    fun launchImportPluginPicker()
    fun openFullPluginManager(highlightPluginId: String? = null) {}
    fun openPluginPermissionCenter(anchor: View) {}
    fun openPluginGroupManagement(anchor: View) {}
    fun installModalScrollStretch(scrollTarget: View, isStretchAllowed: () -> Boolean): View? = null
    fun createSkinSlidingSelection(radiusDp: Float = 14f): LumenSlidingSelection =
        activity.createPreparedSlidingSelection(radiusDp)
    fun configureSkinSlider(
        slider: LumenSlider,
        range: LumenSliderRange,
        value: Float,
        options: LumenSliderOptions = LumenSliderOptions(
            shape = LumenSliderShape.CAPSULE,
            showTicks = false
        )
    ) = activity.configurePreparedSkinSlider(slider, range, value, options)

    fun presentModal(
        dialog: Dialog,
        container: BoundedModalContainer,
        onDismissCleanup: () -> Unit,
        onRequestDismiss: () -> Unit,
        anchor: View? = null,
        morphAnchorBounds: SettingsBackupMotionRect? = null,
        coverBounds: SettingsBackupMotionRect? = null,
        recoilAnchor: View? = null
    ) {
        ModalPresenter.presentCenteredDialog(
            activity = activity,
            dialog = dialog,
            container = container,
            isMaterialYouSkin = isMaterialYouSkinEffective,
            styleControls = ::stylePreparedSkinControls,
            notifyPositionChanged = ::notifyPreparedSkinPositionChanged,
            onDismissCleanup = onDismissCleanup,
            onRequestDismiss = { onRequestDismiss() },
            morphAnchor = anchor,
            morphAnchorBounds = morphAnchorBounds,
            coverBounds = coverBounds,
            recoilAnchor = recoilAnchor,
            installScrollStretch = { target ->
                installModalScrollStretch(target) {
                    dialog.isShowing && !activity.isFinishing && !activity.isDestroyed
                }
            }
        )
    }

    fun dismissModal(
        dialog: Dialog,
        container: View,
        afterDismiss: () -> Unit = {}
    ) {
        if (ModalPresenter.tryDismissAnchored(dialog, afterDismiss = afterDismiss)) return
        ModalPresenter.dismissCentered(
            dialog = dialog,
            container = container,
            notifyPositionChanged = ::notifyPreparedSkinPositionChanged,
            guardState = true,
            afterDismiss = afterDismiss
        )
    }
}

internal data class PluginOverviewSummary(
    val installedCount: Int,
    val enabledCount: Int,
    val activeCount: Int,
    val quarantinedCount: Int,
    val totalFaults: Int,
    val totalHooks: Int,
    val liveConnected: Boolean,
    val dedupedLibraryCount: Int = 0,
    val dedupSavedBytes: Long = 0L,
    val nativeConflictCount: Int = 0
)

internal data class PluginPermissionItem(
    val state: PluginRepository.PermissionState,
    val displayName: String,
    val isQuarantined: Boolean
)

internal object PluginManagementDialogController {

    private const val MODULE_BOOT_LEDGER_REL = "bilab_plugins/boot_ledger.json"
    private const val LOADING_SPINNER_DELAY_MS = 140L

    private val SAFE_JSON_INSPECT_LIMITS = ZipLimits(
        maxEntries = BilpPackageBudgets.MAX_ENTRIES_V2,
        maxEntryBytes = BilpPackageBudgets.MAX_NATIVE_ENTRY_BYTES,
        maxTotalBytes = BilpPackageBudgets.MAX_V2_PACKAGE_BYTES,
        maxCompressionRatio = BilpPackageBudgets.MAX_COMPRESSION_RATIO,
        forbiddenExtensions = emptySet()
    )

    private val ioWorker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "bil-plugin-ui").apply { isDaemon = true }
    }
    private val catalogWorker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "bil-plugin-catalog").apply { isDaemon = true }
    }
    private val downloadWorker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "bil-plugin-download").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val sessionGeneration = AtomicLong(0L)
    private val settingsDialogGeneration = AtomicLong(0L)
    private val prewarmInFlight = AtomicBoolean(false)
    private val catalogPrewarmInFlight = AtomicBoolean(false)
    @Volatile
    private var activeDownloadControl: PluginDownloadControl? = null

    private var cachedFilledBtnColor: Int? = null
    private var cachedFilledBtnRecipe: DrawingRecipe? = null
    private val transparent14Recipe = DrawingRecipe.of(
        ShapeSpec.roundRect(Length.dp(14f)),
        FillSpec.solid(Color.TRANSPARENT)
    )
    private val mask14Recipe = DrawingRecipe.of(
        ShapeSpec.roundRect(Length.dp(14f)),
        FillSpec.solid(Color.WHITE)
    )
    private val transparent20Recipe = DrawingRecipe.of(
        ShapeSpec.roundRect(Length.dp(20f)),
        FillSpec.solid(Color.TRANSPARENT)
    )
    private val mask20Recipe = DrawingRecipe.of(
        ShapeSpec.roundRect(Length.dp(20f)),
        FillSpec.solid(Color.WHITE)
    )

    private sealed interface CatalogUiState {
        data object Idle : CatalogUiState
        data object Loading : CatalogUiState
        data class Loaded(val result: CatalogFetchResult) : CatalogUiState
        data class Failed(val detail: String) : CatalogUiState
    }

    private class ActiveListSession(
        val generation: Long,
        val hostRef: WeakReference<PluginModalHost>,
        val isEmbedded: Boolean,
        val dialogRef: WeakReference<Dialog>?,
        val containerRef: WeakReference<View>?,
        val bodyContainerRef: WeakReference<LinearLayout>,
        var latestDiagnostics: PluginRuntimeDiagnosticsSnapshot?,
        var pendingRestartNotice: Boolean = false,
        val highlightPluginId: String? = null,
        val anchorRef: WeakReference<View>? = null,
        val recoilAnchorRef: WeakReference<View>? = null,
        val morphAnchorBounds: SettingsBackupMotionRect? = null,
        val coverBounds: SettingsBackupMotionRect? = null,
        val onDismissed: (() -> Unit)? = null,
        var quarantineExpanded: Boolean? = null,
        val expandedGroupIds: MutableSet<String> = mutableSetOf(),
        val expandedPluginIds: MutableSet<String> = mutableSetOf(),
        val catalogCardRefs: MutableMap<String, WeakReference<View>> = mutableMapOf(),
        var installedDisclosuresInitialized: Boolean = false,
        val requestedQuarantineResets: MutableMap<String, PluginIndexEntry> = mutableMapOf(),
        var transitioningToChild: Boolean = false,
        var catalogState: CatalogUiState = CatalogUiState.Idle,
        var lastCatalogLoadedState: LoadedPluginCatalogState? = null,
        var renderedCatalogState: LoadedPluginCatalogState? = null,
        var renderedPendingRestartNotice: Boolean? = null,
        var deferRenderUntilExpanded: (() -> Boolean)? = null,
        var pendingRenderState: LoadedPluginCatalogState? = null,
        var pendingRenderRestartNotice: Boolean = false,
        var pendingCatalogRerender: Boolean = false,
        var pendingLoadingRunnable: Runnable? = null,
        var catalogBackgroundRefreshInFlight: Boolean = false,
        var catalogSpinnerRunnable: Runnable? = null,
        var catalogContainerRef: WeakReference<LinearLayout>? = null,
        var downloadingPluginId: String? = null,
        var downloadReceivedBytes: Long = 0L,
        var downloadTotalBytes: Long = 0L
    )

    @Volatile
    private var activeListSession: ActiveListSession? = null

    @Volatile
    private var latestRuntimeDiagnostics: PluginRuntimeDiagnosticsSnapshot? = null

    private val PluginDiagnosticEntry.isQuarantined: Boolean
        get() = quarantineReason != null || status == PluginRuntimeStatus.QUARANTINED

    fun entryCardTitle(context: Context): String = uiLang(context).managerTitle

    fun entryCardButtonLabel(context: Context): String = uiLang(context).managePluginsAction

    fun formatOverviewSummary(context: Context, summary: PluginOverviewSummary?): String =
        uiLang(context).formatSummary(summary)

    fun importPickerFailedMessage(context: Context): String = uiLang(context).importPickerFailed

    fun importActionLabel(context: Context): String = uiLang(context).importPackageAction

    fun refreshActionLabel(context: Context): String = uiLang(context).refreshCatalogAction

    fun peekRuntimeDiagnostics(): PluginRuntimeDiagnosticsSnapshot? =
        currentRuntimeDiagnostics()

    fun hasWarmEmbeddedSnapshot(): Boolean =
        PluginManagerSnapshotCache.peekCatalogState(
            requireGroups = true,
            diagnosticsSnapshot = currentRuntimeDiagnostics()
        ) != null

    fun peekGroupManagementState(): PluginGroupManagementState? =
        PluginManagerSnapshotCache.peekGroupManagementState(currentRuntimeDiagnostics())

    fun peekPermissionCenterItems(): List<PluginPermissionItem>? =
        PluginManagerSnapshotCache.peekPermissionItems(currentRuntimeDiagnostics())

    fun invalidateSnapshots(
        clearPackageInspection: Boolean = false,
        clearHostVersion: Boolean = false,
        notifyChanged: Boolean = true,
        changedPluginId: String? = null
    ) {
        PluginManagerSnapshotCache.invalidateUiSnapshots(
            clearPackageInspection = clearPackageInspection,
            clearHostVersion = clearHostVersion
        )
        if (notifyChanged) {
            MediaPluginUiChangeBus.notifyChanged(changedPluginId)
        }
    }

    /**
     * 后台静默预热插件管理快照：
     * - 本地仓储、`.bilp` 摘要/配置解析、分组、附带库审计、权限表与盘上官方目录快照全在后台线程完成；
     * - 默认不触发联网请求也不唤起宿主；仅在用户显式点击进入插件管理前 (`includeCatalogNetworkRefresh = true`)
     *   才在后台并行预拉过期/缺失的官方目录，从而让冷热进入都避免转圈等待。
     */
    fun prewarmAsync(
        context: Context,
        diagnosticsSnapshot: PluginRuntimeDiagnosticsSnapshot? = null,
        includeCatalogNetworkRefresh: Boolean = false
    ) {
        val appContext = context.applicationContext ?: context
        if (diagnosticsSnapshot != null) {
            latestRuntimeDiagnostics = diagnosticsSnapshot
        }
        if (prewarmInFlight.compareAndSet(false, true)) {
            val submitted = runCatching {
                ioWorker.execute {
                    try {
                        com.Bilibili_Innocent_Lab.xposedmodule.plugin.settings.ensureLegacyPluginSettingsMigrated(appContext)
                        val effectiveDiagnostics = diagnosticsSnapshot ?: currentRuntimeDiagnostics()
                        val loaded = loadCatalogSync(appContext, effectiveDiagnostics, includeGroups = true)
                        warmPermissionCacheSync(appContext, loaded, effectiveDiagnostics)
                    } catch (_: Throwable) {
                    } finally {
                        prewarmInFlight.set(false)
                    }
                }
            }.isSuccess
            if (!submitted) {
                prewarmInFlight.set(false)
            }
        }
        prewarmOfficialCatalogAsync(appContext, allowNetworkRefresh = includeCatalogNetworkRefresh)
    }

    private fun prewarmOfficialCatalogAsync(
        appContext: Context,
        allowNetworkRefresh: Boolean
    ) {
        val nowElapsed = SystemClock.elapsedRealtime()
        val cached = OfficialPluginCatalogSnapshotStore.peekMemory()
        if (cached != null && (!allowNetworkRefresh || OfficialPluginCatalogSnapshotStore.isMemoryFresh(cached, nowElapsed))) {
            return
        }
        if (!catalogPrewarmInFlight.compareAndSet(false, true)) return
        val submitted = runCatching {
            catalogWorker.execute {
                try {
                    val cacheFile = OfficialPluginCatalogSnapshotStore.snapshotFile(appContext.cacheDir)
                    var current = OfficialPluginCatalogSnapshotStore.peekMemory()
                    if (current == null) {
                        current = OfficialPluginCatalogSnapshotStore.readDiskSnapshot(
                            cacheFile = cacheFile,
                            nowElapsedMs = SystemClock.elapsedRealtime(),
                            nowEpochMs = System.currentTimeMillis()
                        )
                    }
                    if (allowNetworkRefresh &&
                        !OfficialPluginCatalogSnapshotStore.isMemoryFresh(current, SystemClock.elapsedRealtime())
                    ) {
                        val fetched = runCatching { OfficialPluginCatalogClient().fetchCatalog() }.getOrNull()
                        if (fetched != null) {
                            OfficialPluginCatalogSnapshotStore.recordNetworkResult(
                                cacheFile = cacheFile,
                                result = fetched,
                                nowElapsedMs = SystemClock.elapsedRealtime(),
                                nowEpochMs = System.currentTimeMillis()
                            )
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    catalogPrewarmInFlight.set(false)
                }
            }
        }.isSuccess
        if (!submitted) {
            catalogPrewarmInFlight.set(false)
        }
    }

    private fun warmPermissionCacheSync(
        appContext: Context,
        loaded: LoadedPluginCatalogState,
        diagnosticsSnapshot: PluginRuntimeDiagnosticsSnapshot?
    ) {
        runCatching {
            val repo = PluginRepository.fromContext(appContext, allowExternalSelfSigned = true)
            val bootLedger = createModuleBootLedger(appContext)
            val hostVersionCode = resolveHostVersionCode(appContext)
            val cachedNames = loaded.items.associate { it.entry.pluginId to (it.entry.packageSha256 to it.displayName) }
            val runtimeQuarantined = diagnosticsSnapshot?.plugins.orEmpty()
                .filter { it.isQuarantined }
                .mapTo(HashSet()) { it.pluginId }
            val localBootQuarantined = HashSet<String>()
            val items = repo.permissionStates().map { state ->
                val pluginId = state.entry.pluginId
                val localQuarantine = bootLedger.quarantineReason(pluginId) != null
                if (localQuarantine) localBootQuarantined.add(pluginId)
                PluginPermissionItem(
                    state = state,
                    displayName = resolveDisplayName(repo, state.entry, hostVersionCode, cachedNames),
                    isQuarantined = state.entry.quarantineReason != null ||
                        localQuarantine ||
                        pluginId in runtimeQuarantined
                )
            }
            PluginManagerSnapshotCache.updatePermissionItems(items, localBootQuarantined)
        }
    }

    fun loadSummaryAsync(
        context: Context,
        diagnosticsSnapshot: PluginRuntimeDiagnosticsSnapshot?,
        callback: (PluginOverviewSummary) -> Unit
    ) {
        val appContext = context.applicationContext ?: context
        if (diagnosticsSnapshot != null) {
            latestRuntimeDiagnostics = diagnosticsSnapshot
        }
        runCatching {
            ioWorker.execute {
                com.Bilibili_Innocent_Lab.xposedmodule.plugin.settings.ensureLegacyPluginSettingsMigrated(appContext)
                val repo = PluginRepository.fromContext(appContext, allowExternalSelfSigned = true)
                val entries = runCatching { repo.exportIndexDocument().entries }.getOrDefault(emptyList())
                val bootLedger = createModuleBootLedger(appContext)
                val runtimeById = diagnosticsSnapshot?.plugins?.associateBy { it.pluginId }.orEmpty()
                val quarantinedIds = HashSet<String>()
                for (entry in entries) {
                    val runtime = runtimeById[entry.pluginId]
                    val reason = runtime?.quarantineReason
                        ?: entry.quarantineReason
                        ?: bootLedger.quarantineReason(entry.pluginId)
                    if (reason != null || runtime?.status == PluginRuntimeStatus.QUARANTINED) {
                        quarantinedIds.add(entry.pluginId)
                    }
                }
                for (runtime in diagnosticsSnapshot?.plugins.orEmpty()) {
                    if (runtime.isQuarantined) {
                        quarantinedIds.add(runtime.pluginId)
                    }
                }
                val runtimeAbi = ModuleNativeLoader.runtimeAbi()
                    ?.takeIf { it == "arm64-v8a" || it == "armeabi-v7a" }
                val libraryAudit = runCatching {
                    auditRepositoryCached(appContext, repo, entries, runtimeAbi, includeDisabled = false)
                }.getOrNull()
                val summary = PluginOverviewSummary(
                    installedCount = entries.size,
                    enabledCount = entries.count { it.enabled && it.quarantineReason == null },
                    activeCount = diagnosticsSnapshot?.plugins?.count { it.status == PluginRuntimeStatus.ACTIVE } ?: 0,
                    quarantinedCount = quarantinedIds.size,
                    totalFaults = diagnosticsSnapshot?.plugins?.sumOf { it.faultCount } ?: 0,
                    totalHooks = diagnosticsSnapshot?.plugins?.sumOf { it.hookCount } ?: 0,
                    liveConnected = diagnosticsSnapshot != null,
                    dedupedLibraryCount = libraryAudit?.deduplicableGroups?.size ?: 0,
                    dedupSavedBytes = libraryAudit?.totalEstimatedSavedBytes ?: 0L,
                    nativeConflictCount = libraryAudit?.conflictGroups?.size ?: 0
                )
                mainHandler.post { callback(summary) }
            }
        }
    }

    private fun isSessionLive(generation: Long, host: PluginModalHost): Boolean {
        val session = activeListSession ?: return false
        if (sessionGeneration.get() != generation || session.generation != generation) return false
        if (session.hostRef.get() !== host) return false
        val activity = host.activity
        if (activity.isFinishing || activity.isDestroyed) return false
        return session.isEmbedded || session.dialogRef?.get()?.isShowing == true
    }

    private fun isHostLive(host: PluginModalHost): Boolean =
        !host.activity.isFinishing && !host.activity.isDestroyed

    fun recordDiagnostics(snapshot: PluginRuntimeDiagnosticsSnapshot?) {
        if (snapshot != null) latestRuntimeDiagnostics = snapshot
    }

    fun notifyEmbeddedChanged(
        pendingRestartNotice: Boolean? = null,
        clearPackageInspection: Boolean = false,
        notifyChanged: Boolean = true,
        changedPluginId: String? = null
    ) {
        invalidateSnapshots(
            clearPackageInspection = clearPackageInspection,
            notifyChanged = notifyChanged,
            changedPluginId = changedPluginId
        )
        val session = activeListSession?.takeIf { it.isEmbedded } ?: return
        val host = session.hostRef.get() ?: return
        refreshEmbedded(host, pendingRestartNotice = pendingRestartNotice)
    }

    fun updateDiagnostics(snapshot: PluginRuntimeDiagnosticsSnapshot?) {
        val previousGlobal = latestRuntimeDiagnostics
        latestRuntimeDiagnostics = snapshot
        val session = activeListSession ?: return
        val previousSessionDiag = session.latestDiagnostics ?: previousGlobal
        session.latestDiagnostics = snapshot
        var clearedResetTracker = false
        if (snapshot != null && session.requestedQuarantineResets.isNotEmpty()) {
            val quarantinedIds = snapshot.plugins.filter { it.isQuarantined }.mapTo(HashSet()) { it.pluginId }
            clearedResetTracker = session.requestedQuarantineResets.keys.retainAll(quarantinedIds)
        }
        val host = session.hostRef.get() ?: return
        val dialog = session.dialogRef?.get()
        val outerContainer = session.containerRef?.get()
        val bodyContainer = session.bodyContainerRef.get() ?: return
        if (!isSessionLive(session.generation, host)) return
        // 若宿主回报的进程名与插件状态完全未变且页面已渲染，直接跳过冗余整树重载。
        if (!clearedResetTracker &&
            session.renderedCatalogState != null &&
            PluginManagerSnapshotCache.areDiagnosticsVisuallyEquivalent(previousSessionDiag, snapshot)
        ) {
            return
        }
        reloadListInto(
            host = host,
            dialog = dialog,
            outerContainer = outerContainer,
            bodyContainer = bodyContainer,
            generation = session.generation,
            diagnosticsSnapshot = snapshot,
            pendingRestartNotice = session.pendingRestartNotice
        )
    }

    fun attachEmbedded(
        host: PluginModalHost,
        bodyContainer: LinearLayout,
        diagnosticsSnapshot: PluginRuntimeDiagnosticsSnapshot?,
        pendingRestartNotice: Boolean = false,
        highlightPluginId: String? = null,
        deferRenderUntilExpanded: (() -> Boolean)? = null
    ) {
        val activity = host.activity
        if (activity.isFinishing || activity.isDestroyed) return
        val effectiveDiagnostics = diagnosticsSnapshot ?: latestRuntimeDiagnostics
        if (diagnosticsSnapshot != null) latestRuntimeDiagnostics = diagnosticsSnapshot
        cancelActiveDownload()
        cancelSessionTimers(activeListSession)

        val generation = sessionGeneration.incrementAndGet()
        val initialCatalog = OfficialPluginCatalogSnapshotStore.peekMemory()?.let {
            CatalogUiState.Loaded(it.result)
        } ?: CatalogUiState.Idle

        val session = ActiveListSession(
            generation = generation,
            hostRef = WeakReference(host),
            isEmbedded = true,
            dialogRef = null,
            containerRef = null,
            bodyContainerRef = WeakReference(bodyContainer),
            latestDiagnostics = effectiveDiagnostics,
            pendingRestartNotice = pendingRestartNotice,
            highlightPluginId = highlightPluginId,
            catalogState = initialCatalog,
            deferRenderUntilExpanded = deferRenderUntilExpanded
        )
        activeListSession = session

        val warmState = PluginManagerSnapshotCache.peekCatalogState(
            requireGroups = true,
            diagnosticsSnapshot = effectiveDiagnostics
        )
        if (warmState != null) {
            // 命中进程级快照：在形变开始前的首帧直接画出真实列表与官方目录，零转圈、零白屏。
            renderLoadedList(
                host = host,
                dialog = null,
                outerContainer = null,
                bodyContainer = bodyContainer,
                generation = generation,
                state = warmState,
                pendingRestartNotice = pendingRestartNotice,
                allowDuringMorph = true
            )
        } else {
            // 冷进入：不立刻贴转圈；若未在形变中，延迟 140ms 后仍在加载才展示提示，
            // 并立即在后台与入场形变并行拉取本地索引及 L2 盘目录快照。
            if (deferRenderUntilExpanded?.invoke() != true) {
                scheduleDelayedLoadingBody(host, bodyContainer, generation)
            }
            prewarmOfficialCatalogAsync(activity.applicationContext ?: activity, allowNetworkRefresh = false)
        }

        reloadListInto(
            host = host,
            dialog = null,
            outerContainer = null,
            bodyContainer = bodyContainer,
            generation = generation,
            diagnosticsSnapshot = effectiveDiagnostics,
            pendingRestartNotice = pendingRestartNotice
        )
    }

    /** 容器形变展开落定后调用：解除动画期视图变更门控，冲刷暂存的新鲜数据，仅在慢冷加载时补显等待态。 */
    fun onEmbeddedMotionExpanded(host: PluginModalHost) {
        val session = activeListSession?.takeIf { it.isEmbedded && it.hostRef.get() === host } ?: return
        val bodyContainer = session.bodyContainerRef.get() ?: return
        if (!isSessionLive(session.generation, host)) return
        session.deferRenderUntilExpanded = null

        val pending = session.pendingRenderState
        if (pending != null) {
            val pendingRestart = session.pendingRenderRestartNotice
            session.pendingRenderState = null
            session.pendingCatalogRerender = false
            renderLoadedList(
                host = host,
                dialog = null,
                outerContainer = null,
                bodyContainer = bodyContainer,
                generation = session.generation,
                state = pending,
                pendingRestartNotice = pendingRestart
            )
            return
        }

        if (session.pendingCatalogRerender) {
            session.pendingCatalogRerender = false
            val catalogContainer = session.catalogContainerRef?.get()
            val loaded = session.lastCatalogLoadedState ?: session.renderedCatalogState
            if (catalogContainer != null && loaded != null) {
                renderCatalogSection(
                    host = host,
                    dialog = null,
                    outerContainer = null,
                    catalogContainer = catalogContainer,
                    generation = session.generation,
                    loadedState = loaded,
                    forceRefresh = false
                )
            }
        }

        if (session.renderedCatalogState == null) {
            scheduleDelayedLoadingBody(host, bodyContainer, session.generation)
        }
    }

    fun refreshEmbedded(
        host: PluginModalHost,
        forceCatalogRefresh: Boolean = false,
        pendingRestartNotice: Boolean? = null
    ) {
        val session = activeListSession?.takeIf { it.isEmbedded && it.hostRef.get() === host } ?: return
        val bodyContainer = session.bodyContainerRef.get() ?: return
        if (!isSessionLive(session.generation, host)) return
        if (forceCatalogRefresh) {
            invalidateSnapshots(clearPackageInspection = true, clearHostVersion = true)
            if (activeDownloadControl == null) {
                OfficialPluginCatalogSnapshotStore.markMemoryStale()
                if (session.catalogState is CatalogUiState.Failed) {
                    session.catalogState = CatalogUiState.Idle
                }
            }
        }
        if (pendingRestartNotice != null) {
            session.pendingRestartNotice = pendingRestartNotice
        }
        reloadListInto(
            host = host,
            dialog = null,
            outerContainer = null,
            bodyContainer = bodyContainer,
            generation = session.generation,
            diagnosticsSnapshot = session.latestDiagnostics,
            pendingRestartNotice = session.pendingRestartNotice,
            forceCatalogRefresh = forceCatalogRefresh && activeDownloadControl == null
        )
    }

    fun detachEmbedded(activity: SkinnedActivity) {
        clearIfHostDestroyed(activity)
    }

    private fun resolveDisplayName(
        repo: PluginRepository,
        entry: PluginIndexEntry,
        hostVersionCode: Long,
        cachedNames: Map<String, Pair<String, String>>
    ): String {
        val cached = cachedNames[entry.pluginId]
        if (cached != null && cached.first == entry.packageSha256) return cached.second
        val packageFile = runCatching { repo.installedPackageFile(entry.pluginId) }.getOrNull()
        return inspectInstalledPackage(packageFile, entry, hostVersionCode).displayName
    }

    private fun cachedDisplayNames(): Map<String, Pair<String, String>> {
        val fromSession = activeListSession?.lastCatalogLoadedState?.items.orEmpty()
        if (fromSession.isNotEmpty()) {
            return fromSession.associate { it.entry.pluginId to (it.entry.packageSha256 to it.displayName) }
        }
        return PluginManagerSnapshotCache.cachedDisplayNames()
    }

    private fun currentRuntimeDiagnostics(): PluginRuntimeDiagnosticsSnapshot? =
        activeListSession?.latestDiagnostics ?: latestRuntimeDiagnostics

    private fun cancelSessionTimers(session: ActiveListSession?) {
        if (session == null) return
        session.pendingLoadingRunnable?.let(mainHandler::removeCallbacks)
        session.pendingLoadingRunnable = null
        session.catalogSpinnerRunnable?.let(mainHandler::removeCallbacks)
        session.catalogSpinnerRunnable = null
    }

    private fun scheduleDelayedLoadingBody(
        host: PluginModalHost,
        bodyContainer: LinearLayout,
        generation: Long
    ) {
        val session = activeListSession?.takeIf { it.generation == generation } ?: return
        if (session.renderedCatalogState != null || session.pendingLoadingRunnable != null) return
        val showLoading = Runnable {
            val active = activeListSession?.takeIf { it.generation == generation } ?: return@Runnable
            active.pendingLoadingRunnable = null
            if (!isSessionLive(generation, host)) return@Runnable
            if (active.renderedCatalogState != null || active.deferRenderUntilExpanded?.invoke() == true) return@Runnable
            val activity = host.activity
            renderLoadingBody(activity, bodyContainer, uiLang(activity), activity.resources.displayMetrics.density)
            host.stylePreparedSkinControls(bodyContainer)
            host.notifyPreparedSkinPositionChanged()
        }
        session.pendingLoadingRunnable = showLoading
        mainHandler.postDelayed(showLoading, LOADING_SPINNER_DELAY_MS)
    }

    fun loadGroupManagement(
        host: PluginModalHost,
        onLoaded: (Result<PluginGroupManagementState>) -> Unit
    ) {
        if (!isHostLive(host)) {
            onLoaded(Result.failure(IllegalStateException("Plugin manager host unavailable")))
            return
        }
        val context = host.activity.applicationContext
        val cachedNames = cachedDisplayNames()
        ioWorker.execute {
            val loaded = runCatching {
                val repo = PluginRepository.fromContext(context, allowExternalSelfSigned = true)
                val entries = repo.exportIndexDocument().entries
                val ledger = createModuleBootLedger(context)
                val hostVersionCode = resolveHostVersionCode(context)
                PluginGroupStore.fromContext(context).readGroups() to entries.map { entry ->
                    Triple(
                        entry,
                        resolveDisplayName(repo, entry, hostVersionCode, cachedNames),
                        ledger.quarantineReason(entry.pluginId) != null
                    )
                }
            }
            mainHandler.post {
                if (!isHostLive(host)) return@post
                val quarantined = currentRuntimeDiagnostics()?.plugins.orEmpty()
                    .filter { it.isQuarantined }
                    .mapTo(HashSet()) { it.pluginId }
                onLoaded(loaded.map { (groups, entries) ->
                    PluginGroupManagementState(groups, entries.map { (entry, displayName, localQuarantine) ->
                        PluginGroupMember(
                            entry,
                            displayName,
                            entry.quarantineReason != null || localQuarantine || entry.pluginId in quarantined
                        )
                    })
                })
            }
        }
    }

    fun editPluginGroups(host: PluginModalHost, edit: PluginGroupEdit, onFinished: (Boolean) -> Unit) {
        if (!isHostLive(host)) {
            onFinished(false)
            return
        }
        val context = host.activity.applicationContext
        ioWorker.execute {
            val success = runCatching {
                val store = PluginGroupStore.fromContext(context)
                when (edit) {
                    is PluginGroupEdit.Create -> { store.importGroup(edit.name, listOfNotNull(edit.firstMemberId)); true }
                    is PluginGroupEdit.Rename -> { store.rename(edit.id, edit.name); true }
                    is PluginGroupEdit.Dissolve -> store.remove(edit.id)
                    is PluginGroupEdit.ReorderGroup -> store.moveGroup(edit.id, edit.delta)
                    is PluginGroupEdit.ReorderMember -> store.moveMember(edit.id, edit.pluginId, edit.delta)
                    is PluginGroupEdit.MovePlugin -> store.movePlugin(
                        edit.pluginId, edit.groupId, edit.anchorPluginId, edit.placeAfterAnchor
                    )
                }
            }.getOrDefault(false)
            mainHandler.post {
                if (success) notifyEmbeddedChanged(notifyChanged = false)
                if (!isHostLive(host)) return@post
                onFinished(success)
            }
        }
    }

    private data class GroupBatchResult(
        val applied: Int,
        val skipped: Int,
        val digestSynced: Boolean,
        val membershipSaved: Boolean,
        val appliedPluginId: String? = null
    )

    fun confirmPluginGroupAction(
        host: PluginModalHost,
        group: PluginGroup,
        members: List<PluginGroupMember>,
        action: PluginGroupBulkAction,
        anchor: View? = null,
        parentDialog: Dialog? = null,
        coverBounds: SettingsBackupMotionRect? = null,
        beforeApply: () -> Boolean = { true },
        onFinished: () -> Unit = {}
    ) {
        val activity = host.activity
        val label = activity.getString(action.label)
        PluginInstallPreviewDialog.showConfirmAction(
            host = host,
            title = label,
            message = activity.getString(action.message, group.name, members.size),
            anchor = anchor,
            parentDialog = parentDialog,
            coverBounds = coverBounds,
            confirmLabel = label,
            cancelLabel = activity.getString(android.R.string.cancel),
            onConfirm = {
                if (beforeApply()) {
                    applyPluginGroupAction(host, group, members, action) { result ->
                        val text = if (result == null) activity.getString(R.string.plugin_groups_batch_stale) else {
                            val message = when {
                                !result.digestSynced -> R.string.plugin_groups_batch_sync_failed
                                !result.membershipSaved -> R.string.plugin_groups_members_cleanup_failed
                                else -> R.string.plugin_groups_batch_result
                            }
                            activity.getString(message, result.applied, result.skipped)
                        }
                        Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
                        onFinished()
                    }
                }
            },
            onCancel = {}
        )
    }

    private fun applyPluginGroupAction(
        host: PluginModalHost,
        group: PluginGroup,
        confirmedMembers: List<PluginGroupMember>,
        action: PluginGroupBulkAction,
        onFinished: (GroupBatchResult?) -> Unit
    ) {
        if (!isHostLive(host)) {
            onFinished(null)
            return
        }
        val context = host.activity.applicationContext
        val runtimeQuarantine = currentRuntimeDiagnostics()?.plugins.orEmpty()
            .filter { it.isQuarantined }
            .mapTo(HashSet()) { it.pluginId }
        ioWorker.execute {
            val result = runCatching {
                val groupStore = PluginGroupStore.fromContext(context)
                val currentGroup = groupStore.readGroups().firstOrNull { it.id == group.id }
                if (currentGroup == null || currentGroup != group) return@runCatching null
                val repo = PluginRepository.fromContext(context, allowExternalSelfSigned = true)
                val current = repo.exportIndexDocument().entries.filter { it.pluginId in currentGroup.pluginIds }
                    .associate { it.pluginId to it.packageSha256 }
                val approved = confirmedMembers.associate { it.entry.pluginId to it.entry.packageSha256 }
                if (current != approved) return@runCatching null
                val ledger = createModuleBootLedger(context)
                val appliedIds = confirmedMembers.mapNotNull { member ->
                    val entry = member.entry
                    val applied = runCatching {
                        when (action) {
                            PluginGroupBulkAction.ENABLE ->
                                !entry.enabled && !member.quarantined && entry.pluginId !in runtimeQuarantine &&
                                    ledger.quarantineReason(entry.pluginId) == null &&
                                    repo.setEnabledWithResult(entry.pluginId, true, entry.packageSha256) == PluginRepository.ToggleResult.APPLIED
                            PluginGroupBulkAction.DISABLE ->
                                entry.enabled && repo.setEnabledWithResult(
                                    entry.pluginId, false, entry.packageSha256
                                ).also {
                                    if (it == PluginRepository.ToggleResult.APPLIED) {
                                        MediaPluginUiStatus.clearLocalFramePluginBridge(entry.pluginId)
                                    }
                                } == PluginRepository.ToggleResult.APPLIED
                            PluginGroupBulkAction.UNINSTALL ->
                                uninstallConfirmedPackage(repo, entry.pluginId, entry.packageSha256).also { removed ->
                                    if (removed) {
                                        MediaPluginUiStatus.clearLocalFramePluginBridge(entry.pluginId)
                                        runCatching { ledger.clear(entry.pluginId) }
                                    }
                                }
                        }
                    }.getOrDefault(false)
                    entry.pluginId.takeIf { applied }
                }
                val membershipSaved = action != PluginGroupBulkAction.UNINSTALL || appliedIds.isEmpty() ||
                    runCatching { groupStore.removeMembers(appliedIds.toSet()) }.isSuccess
                val synced = appliedIds.isEmpty() || runCatching { syncRemotePluginDigest(context, repo) }.getOrDefault(false)
                GroupBatchResult(
                    appliedIds.size,
                    confirmedMembers.size - appliedIds.size,
                    synced,
                    membershipSaved,
                    appliedIds.singleOrNull()
                )
            }.getOrNull()
            mainHandler.post {
                if (result != null && result.applied > 0) {
                    notifyEmbeddedChanged(
                        pendingRestartNotice = true,
                        clearPackageInspection = action == PluginGroupBulkAction.UNINSTALL,
                        changedPluginId = result.appliedPluginId
                    )
                }
                if (!isHostLive(host)) return@post
                onFinished(result)
            }
        }
    }

    fun loadPermissionCenter(
        host: PluginModalHost,
        onLoaded: (Result<List<PluginPermissionItem>>) -> Unit
    ) {
        if (!isHostLive(host)) {
            onLoaded(Result.failure(IllegalStateException("Plugin manager host unavailable")))
            return
        }
        val appContext = host.activity.applicationContext
        val cachedNames = cachedDisplayNames()
        ioWorker.execute {
            val loaded = runCatching {
                val repo = PluginRepository.fromContext(appContext, allowExternalSelfSigned = true)
                val ledger = createModuleBootLedger(appContext)
                val hostVersionCode = resolveHostVersionCode(appContext)
                repo.permissionStates().map { state ->
                    Triple(
                        state,
                        resolveDisplayName(repo, state.entry, hostVersionCode, cachedNames),
                        ledger.quarantineReason(state.entry.pluginId) != null
                    )
                }
            }
            mainHandler.post {
                if (!isHostLive(host)) return@post
                val runtimeQuarantined = currentRuntimeDiagnostics()?.plugins.orEmpty()
                    .filter { it.isQuarantined }
                    .mapTo(HashSet()) { it.pluginId }
                val mapped = loaded.map { states ->
                    val localBootQuarantined = HashSet<String>()
                    val items = states.map { (state, displayName, localQuarantine) ->
                        val entry = state.entry
                        if (localQuarantine) localBootQuarantined.add(entry.pluginId)
                        PluginPermissionItem(
                            state = state,
                            displayName = displayName,
                            isQuarantined = entry.quarantineReason != null || localQuarantine || entry.pluginId in runtimeQuarantined
                        )
                    }
                    PluginManagerSnapshotCache.updatePermissionItems(items, localBootQuarantined)
                    items
                }
                onLoaded(mapped)
            }
        }
    }

    fun changePluginPermission(
        host: PluginModalHost,
        entry: PluginIndexEntry,
        authorize: Boolean,
        onFinished: (Boolean) -> Unit
    ) {
        if (!isHostLive(host) || (authorize && currentRuntimeDiagnostics()?.plugins.orEmpty()
                .any { it.pluginId == entry.pluginId && it.isQuarantined }
        )) {
            onFinished(false)
            return
        }
        val appContext = host.activity.applicationContext
        ioWorker.execute {
            val (changed, restartPending) = runCatching {
                val repo = PluginRepository.fromContext(appContext, allowExternalSelfSigned = true)
                val previousDigest = if (authorize) null else repo.currentRemoteDigest()
                val saved = runCatching {
                    if (authorize) {
                        val ledger = createModuleBootLedger(appContext)
                        check(ledger.quarantineReason(entry.pluginId) == null)
                        repo.authorizeInstalledPermissions(
                            pluginId = entry.pluginId,
                            hostVersionCode = resolveHostVersionCode(appContext),
                            expectedPackageSha256 = entry.packageSha256
                        ).getOrThrow()
                    } else {
                        repo.revokeAuthorization(entry.pluginId, entry.packageSha256).getOrThrow()
                        MediaPluginUiStatus.clearLocalFramePluginBridge(entry.pluginId)
                    }
                }.isSuccess
                // Revocation can persist a safe disable before grant storage fails. Publish that index too.
                val digest = repo.currentRemoteDigest()
                val synced = runCatching { syncRemotePluginDigest(appContext, repo, digest) }.getOrDefault(false)
                (saved && synced) to (!authorize && (saved || previousDigest != digest))
            }.getOrDefault(false to false)
            mainHandler.post {
                if (changed || restartPending) {
                    notifyEmbeddedChanged(
                        pendingRestartNotice = if (restartPending) true else null,
                        changedPluginId = entry.pluginId
                    )
                }
                if (!isHostLive(host)) return@post
                onFinished(changed)
            }
        }
    }

    fun clearIfHostDestroyed(activity: SkinnedActivity) {
        val session = activeListSession
        if (session?.hostRef?.get()?.activity === activity) {
            cancelActiveDownload()
            cancelSessionTimers(session)
            sessionGeneration.incrementAndGet()
            activeListSession = null
        }
    }

    private fun cancelActiveDownload() {
        activeDownloadControl?.cancel()
        activeDownloadControl = null
        activeListSession?.downloadingPluginId = null
        activeListSession?.downloadReceivedBytes = 0L
        activeListSession?.downloadTotalBytes = 0L
    }

    fun show(
        host: PluginModalHost,
        diagnosticsSnapshot: PluginRuntimeDiagnosticsSnapshot?,
        pendingRestartNotice: Boolean = false,
        highlightPluginId: String? = null,
        anchor: View? = null,
        morphAnchorBounds: SettingsBackupMotionRect? = null,
        coverBounds: SettingsBackupMotionRect? = null,
        onDismissed: (() -> Unit)? = null,
        recoilAnchor: View? = null
    ) {
        val activity = host.activity
        if (activity.isFinishing || activity.isDestroyed) return
        val activeCover = coverBounds?.takeIf { it.isValid }
        if (activeCover == null) {
            host.currentActiveDialog()?.dismiss()
        }
        cancelActiveDownload()

        val generation = sessionGeneration.incrementAndGet()
        val lang = uiLang(activity)
        val density = activity.resources.displayMetrics.density
        val darkTheme = activity.resources.configuration.isUiInNightMode
        val dialog = Dialog(activity)
        val container = createModalContainer(host, density)

        lateinit var session: ActiveListSession

        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        val titleView = TextView(activity).apply {
            text = lang.managerTitle
            setTextColor(activity.getColor(R.color.colorTextGray))
            textSize = 19f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        headerRow.addView(
            titleView,
            LinearLayout.LayoutParams(0, wrapContent, 1f).apply {
                if (host.supportsFullPluginManagerShortcut) {
                    marginEnd = (10 * density).toInt()
                }
            }
        )
        if (host.supportsFullPluginManagerShortcut) {
            headerRow.addView(
                inlineActionButton(
                    host = host,
                    label = "${lang.openFullManagerAction} ›",
                    tone = DiagnosticStatusTone.INFO,
                    darkTheme = darkTheme,
                    density = density
                ) {
                    activeListSession?.takeIf { it.dialogRef?.get() === dialog }?.transitioningToChild = true
                    dismissModal(host, dialog, container) {
                        host.openFullPluginManager(highlightPluginId)
                    }
                },
                wrapWrap()
            )
        }
        container.addView(headerRow, matchWrap())

        val bodyContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        val scrollMaxH = AdaptiveWindowLayout.modalScrollMaxHeightPx(
            activity.usableWindowSizePx().second,
            density,
            capDp = 460,
            windowFraction = 0.60f,
            minFloorDp = 160
        )
        // Keep the destination bounds stable while the loading row is replaced by the plugin list.
        if (activeCover == null && (anchor != null || morphAnchorBounds != null)) {
            bodyContainer.minimumHeight = scrollMaxH
        }
        val scroll = MaxHeightScrollView(activity, scrollMaxH).apply {
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            clipToPadding = false
            addView(bodyContainer, ViewGroup.LayoutParams(matchParent, wrapContent))
        }
        container.addView(scroll, matchWrap().apply { topMargin = (12 * density).toInt() })

        if (activeCover != null) {
            container.addView(View(activity), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }

        val buttonRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        buttonRow.addView(
            modalButton(host, lang.importPackageAction, filled = false) {
                host.launchImportPluginPicker()
            }
        )
        buttonRow.addView(
            modalButton(host, lang.closeAction, filled = true) {
                dismissModal(host, dialog, container)
            },
            wrapWrap().apply { marginStart = (8 * density).toInt() }
        )
        container.addView(buttonRow, matchWrap().apply { topMargin = (16 * density).toInt() })

        val effectiveDiagnostics = diagnosticsSnapshot ?: latestRuntimeDiagnostics
        if (diagnosticsSnapshot != null) latestRuntimeDiagnostics = diagnosticsSnapshot
        cancelSessionTimers(activeListSession)
        val initialCatalog = OfficialPluginCatalogSnapshotStore.peekMemory()?.let {
            CatalogUiState.Loaded(it.result)
        } ?: CatalogUiState.Idle

        session = ActiveListSession(
            generation = generation,
            hostRef = WeakReference(host),
            isEmbedded = false,
            dialogRef = WeakReference(dialog),
            containerRef = WeakReference(container),
            bodyContainerRef = WeakReference(bodyContainer),
            latestDiagnostics = effectiveDiagnostics,
            pendingRestartNotice = pendingRestartNotice,
            highlightPluginId = highlightPluginId,
            anchorRef = anchor?.let(::WeakReference),
            recoilAnchorRef = recoilAnchor?.let(::WeakReference),
            morphAnchorBounds = morphAnchorBounds,
            coverBounds = activeCover,
            onDismissed = onDismissed,
            catalogState = initialCatalog
        )
        activeListSession = session
        host.onActiveDialogChanged(dialog)

        val warmState = PluginManagerSnapshotCache.peekCatalogState(
            requireGroups = false,
            diagnosticsSnapshot = effectiveDiagnostics
        )
        if (warmState != null) {
            renderLoadedList(
                host = host,
                dialog = dialog,
                outerContainer = container,
                bodyContainer = bodyContainer,
                generation = generation,
                state = warmState,
                pendingRestartNotice = pendingRestartNotice,
                allowDuringMorph = true
            )
        } else {
            prewarmOfficialCatalogAsync(activity.applicationContext ?: activity, allowNetworkRefresh = false)
        }

        host.presentModal(
            dialog = dialog,
            container = container,
            anchor = anchor,
            morphAnchorBounds = morphAnchorBounds,
            coverBounds = activeCover,
            recoilAnchor = recoilAnchor,
            onDismissCleanup = {
                if (activeListSession === session) {
                    cancelActiveDownload()
                    cancelSessionTimers(session)
                    activeListSession = null
                }
                if (host.currentActiveDialog() === dialog) {
                    host.onActiveDialogChanged(null)
                }
                if (!session.transitioningToChild) {
                    session.onDismissed?.invoke()
                }
            },
            onRequestDismiss = {
                dismissModal(host, dialog, container)
            }
        )

        if (warmState == null) {
            scheduleDelayedLoadingBody(host, bodyContainer, generation)
        }
        reloadListInto(host, dialog, container, bodyContainer, generation, effectiveDiagnostics, pendingRestartNotice)
    }

    private fun reloadListInto(
        host: PluginModalHost,
        dialog: Dialog?,
        outerContainer: View?,
        bodyContainer: LinearLayout,
        generation: Long,
        diagnosticsSnapshot: PluginRuntimeDiagnosticsSnapshot?,
        pendingRestartNotice: Boolean,
        forceCatalogRefresh: Boolean = false
    ) {
        val appContext = host.activity.applicationContext ?: host.activity
        val includeGroups = activeListSession?.let { it.generation == generation && it.isEmbedded } == true
        runCatching {
            ioWorker.execute {
                val loaded = loadCatalogSync(appContext, diagnosticsSnapshot, includeGroups)
                mainHandler.post {
                    if (!isSessionLive(generation, host)) {
                        return@post
                    }
                    renderLoadedList(
                        host = host,
                        dialog = dialog,
                        outerContainer = outerContainer,
                        bodyContainer = bodyContainer,
                        generation = generation,
                        state = loaded,
                        pendingRestartNotice = pendingRestartNotice,
                        forceCatalogRefresh = forceCatalogRefresh
                    )
                }
            }
        }
    }

    private fun auditRepositoryCached(
        appContext: Context,
        repo: PluginRepository,
        entries: List<PluginIndexEntry>,
        abiFilter: String?,
        includeDisabled: Boolean,
        preResolvedFiles: Map<String, File?>? = null
    ): BundledLibraryAuditReport {
        val eligible = entries.filter { entry ->
            entry.quarantineReason == null && (includeDisabled || entry.enabled)
        }
        val eligibleWithFiles = eligible.map { entry ->
            val file = if (preResolvedFiles != null) {
                preResolvedFiles[entry.pluginId]
            } else {
                runCatching { repo.installedPackageFile(entry.pluginId) }.getOrNull()
            }
            entry to file
        }
        val base = appContext.noBackupFilesDir ?: appContext.filesDir
        val repoRootPath = File(base, "bilab_plugins").absolutePath
        val cacheKey = PluginManagerSnapshotCache.buildLibraryAuditKey(
            repoRootPath = repoRootPath,
            abiFilter = abiFilter,
            includeDisabled = includeDisabled,
            eligibleEntriesWithFiles = eligibleWithFiles
        )
        return PluginManagerSnapshotCache.getOrAuditLibraries(cacheKey) {
            val collected = ArrayList<com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.BundledNativeLibrarySpec>()
            for ((entry, file) in eligibleWithFiles) {
                if (file == null) continue
                collected += PluginBundledLibraryDetector.inspectPackageFile(
                    entry.pluginId,
                    entry.versionCode,
                    file,
                    abiFilter
                )
            }
            PluginBundledLibraryDetector.analyze(
                entries = collected,
                abiFilter = abiFilter,
                scannedPluginCount = eligible.size
            )
        }
    }

    private fun loadCatalogSync(
        appContext: Context,
        diagnosticsSnapshot: PluginRuntimeDiagnosticsSnapshot?,
        includeGroups: Boolean
    ): LoadedPluginCatalogState {
        val repo = PluginRepository.fromContext(appContext, allowExternalSelfSigned = true)
        val entries = runCatching { repo.exportIndexDocument().entries }.getOrDefault(emptyList())
        val generationSlots = runCatching { repo.exportGenerationsDocument().slots }.getOrDefault(emptyMap())
        val bootLedger = createModuleBootLedger(appContext)
        val hostVersionCode = resolveHostVersionCode(appContext)
        val runtimeById = diagnosticsSnapshot?.plugins?.associateBy { it.pluginId }.orEmpty()
        val resolvedFiles = HashMap<String, File?>(entries.size)

        val items = entries.map { entry ->
            val packageFile = runCatching { repo.installedPackageFile(entry.pluginId) }.getOrNull()
            resolvedFiles[entry.pluginId] = packageFile
            val inspected = inspectInstalledPackage(packageFile, entry, hostVersionCode)
            val hasPrev = generationSlots[entry.pluginId]?.history?.any {
                it.state == PluginGenerationState.PREVIOUS_GOOD
            } == true
            PluginDisplayItem(
                entry = entry,
                displayName = inspected.displayName,
                settingsSchema = inspected.settingsSchema,
                schemaRejected = inspected.schemaRejected,
                runtimeEntry = runtimeById[entry.pluginId],
                localBootQuarantineReason = bootLedger.quarantineReason(entry.pluginId),
                localBootFailureCount = bootLedger.consecutiveFailureCount(entry.pluginId),
                hasPreviousGood = hasPrev
            )
        }

        val knownIds = entries.mapTo(HashSet()) { it.pluginId }
        val orphans = diagnosticsSnapshot?.plugins?.filterNot { it.pluginId in knownIds }.orEmpty()
        val groups = if (includeGroups) runCatching { PluginGroupStore.fromContext(appContext).readGroups() }
            .getOrDefault(emptyList()) else emptyList()
        val runtimeAbi = ModuleNativeLoader.runtimeAbi()
            ?.takeIf { it == "arm64-v8a" || it == "armeabi-v7a" }
        val libraryAudit = runCatching {
            auditRepositoryCached(
                appContext = appContext,
                repo = repo,
                entries = entries,
                abiFilter = runtimeAbi,
                includeDisabled = false,
                preResolvedFiles = resolvedFiles
            )
        }.getOrNull()
        val loaded = LoadedPluginCatalogState(
            items = items,
            orphanRuntimeEntries = orphans,
            snapshot = diagnosticsSnapshot,
            groups = groups,
            libraryAudit = libraryAudit,
            includesGroups = includeGroups
        )
        PluginManagerSnapshotCache.updateCatalogState(loaded)
        return loaded
    }

    private fun renderLoadedList(
        host: PluginModalHost,
        dialog: Dialog?,
        outerContainer: View?,
        bodyContainer: LinearLayout,
        generation: Long,
        state: LoadedPluginCatalogState,
        pendingRestartNotice: Boolean,
        allowDuringMorph: Boolean = false,
        forceCatalogRefresh: Boolean = false
    ) {
        val activity = host.activity
        val lang = uiLang(activity)
        val density = activity.resources.displayMetrics.density
        val darkTheme = activity.resources.configuration.isUiInNightMode
        val session = activeListSession
        if (session != null && session.generation == generation) {
            session.pendingLoadingRunnable?.let(mainHandler::removeCallbacks)
            session.pendingLoadingRunnable = null
            if (!allowDuringMorph && session.deferRenderUntilExpanded?.invoke() == true) {
                session.pendingRenderState = state
                session.pendingRenderRestartNotice = pendingRestartNotice
                session.lastCatalogLoadedState = state
                return
            }
            if (bodyContainer.isNotEmpty() &&
                session.renderedPendingRestartNotice == pendingRestartNotice &&
                state.isVisuallyEquivalentTo(session.renderedCatalogState)
            ) {
                session.lastCatalogLoadedState = state
                if (forceCatalogRefresh) {
                    session.catalogContainerRef?.get()?.let { container ->
                        renderCatalogSection(host, dialog, outerContainer, container, generation, state, forceRefresh = true)
                    }
                }
                return
            }
            session.lastCatalogLoadedState = state
            session.renderedCatalogState = state
            session.renderedPendingRestartNotice = pendingRestartNotice
        }
        bodyContainer.removeAllViews()

        bodyContainer.addView(
            buildNoticeBanner(
                activity = activity,
                text = if (pendingRestartNotice) lang.restartPendingNotice else lang.restartPolicyNotice,
                tone = if (pendingRestartNotice) DiagnosticStatusTone.ATTENTION else DiagnosticStatusTone.INFO,
                darkTheme = darkTheme,
                density = density
            ),
            matchWrap()
        )

        val liveText = if (state.snapshot != null) {
            lang.liveConnected(state.snapshot.processName, state.snapshot.plugins.size)
        } else {
            lang.liveDisconnected
        }
        bodyContainer.addView(
            buildNoticeBanner(
                activity = activity,
                text = liveText,
                tone = if (state.snapshot != null) DiagnosticStatusTone.OK else DiagnosticStatusTone.UNKNOWN,
                darkTheme = darkTheme,
                density = density
            ),
            matchWrap().apply { topMargin = (8 * density).toInt() }
        )

        val audit = state.libraryAudit
        if (audit != null && (audit.deduplicableGroups.isNotEmpty() || audit.conflictGroups.isNotEmpty())) {
            val auditBannerText = lang.formatSharedLibraryAuditBanner(audit)
            val auditTone = if (audit.conflictGroups.isNotEmpty()) {
                DiagnosticStatusTone.ATTENTION
            } else {
                DiagnosticStatusTone.INFO
            }
            bodyContainer.addView(
                buildNoticeBanner(
                    activity = activity,
                    text = auditBannerText,
                    tone = auditTone,
                    darkTheme = darkTheme,
                    density = density
                ),
                matchWrap().apply { topMargin = (8 * density).toInt() }
            )
        }

        val quarantineRows = session?.takeIf { it.isEmbedded && it.generation == generation }?.let {
            bodyContainer.addView(
                PluginPermissionCenter.entry(host, host::openPluginPermissionCenter),
                matchWrap().apply { topMargin = (12 * density).toInt() }
            )
            bodyContainer.addView(
                PluginGroupManagerRows.entry(host, host::openPluginGroupManagement),
                matchWrap().apply { topMargin = (8 * density).toInt() }
            )
            buildQuarantineSection(host, bodyContainer, it, state, lang, density, darkTheme)
        }
        if (state.items.isEmpty() && state.orphanRuntimeEntries.isEmpty() && (quarantineRows == null || state.groups.isEmpty())) {
            val emptyCard = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                clipToPadding = false
                val p = (16 * density).toInt()
                setPadding(p, p, p, p)
                background = host.skinCardBackground(host.monetColors.surfaceVariant, 15f)
                activity.enablePassiveElasticCard(this, 15f)
                addView(TextView(activity).apply {
                    text = lang.emptyTitle
                    setTextColor(activity.getColor(R.color.colorTextGray))
                    textSize = 15f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                }, matchWrap())
                addView(TextView(activity).apply {
                    text = lang.emptyBody
                    setTextColor(activity.getColor(R.color.colorTextDark))
                    textSize = 13f
                    alpha = 0.8f
                    setLineSpacing(2 * density, 1f)
                }, matchWrap().apply { topMargin = (6 * density).toInt() })
            }
            bodyContainer.addView(emptyCard, matchWrap().apply { topMargin = (10 * density).toInt() })
        } else {
            val highlightId = session?.highlightPluginId
            val sortedItems = state.items.sortedWith(
                compareByDescending<PluginDisplayItem> { it.entry.pluginId == highlightId }
                    .thenByDescending { quarantineRows != null && it.canClearFault }
            )
            fun pluginCard(
                item: PluginDisplayItem,
                nameInHeader: Boolean = false,
                cardSurfaceColor: Int = host.monetColors.surfaceVariant,
                cardRadiusDp: Float = 15f,
                embeddedInAccordion: Boolean = false
            ): View =
                buildPluginCard(
                    host = host,
                    dialog = dialog,
                    outerContainer = outerContainer,
                    bodyContainer = bodyContainer,
                    generation = generation,
                    item = item,
                    snapshot = state.snapshot,
                    lang = lang,
                    density = density,
                    darkTheme = darkTheme,
                    nameInHeader = nameInHeader,
                    cardSurfaceColor = cardSurfaceColor,
                    cardRadiusDp = cardRadiusDp,
                    embeddedInAccordion = embeddedInAccordion
                )
            if (quarantineRows != null) {
                renderGroupedInstalled(host, bodyContainer, requireNotNull(session), state.groups, sortedItems) { item, inHeader ->
                    pluginCard(
                        item = item,
                        nameInHeader = inHeader,
                        embeddedInAccordion = inHeader
                    )
                }
                sortedItems.filter { it.isQuarantined }.forEach { item ->
                    val top = if (quarantineRows.isEmpty()) 0 else (8 * density).toInt()
                    quarantineRows.addView(
                        pluginCard(
                            item = item,
                            cardSurfaceColor = host.monetColors.surface,
                            cardRadiusDp = 12f
                        ),
                        matchWrap().apply { topMargin = top }
                    )
                }
            } else {
                sortedItems.forEach { item ->
                    bodyContainer.addView(pluginCard(item), matchWrap().apply { topMargin = (10 * density).toInt() })
                }
            }
            state.orphanRuntimeEntries.forEach { runtime ->
                val inQuarantine = quarantineRows != null && runtime.isQuarantined
                val destination = if (inQuarantine) requireNotNull(quarantineRows) else bodyContainer
                val top = if (inQuarantine && destination.isEmpty()) 0 else (if (inQuarantine) 8 else 10).let { (it * density).toInt() }
                destination.addView(
                    buildOrphanRuntimeCard(
                        host = host,
                        runtime = runtime,
                        lang = lang,
                        density = density,
                        darkTheme = darkTheme,
                        cardSurfaceColor = if (inQuarantine) host.monetColors.surface else host.monetColors.surfaceVariant,
                        cardRadiusDp = if (inQuarantine) 12f else 15f
                    ),
                    matchWrap().apply { topMargin = top }
                )
            }
        }

        val catalogContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        if (session != null && session.generation == generation) {
            session.catalogContainerRef = WeakReference(catalogContainer)
        }
        bodyContainer.addView(catalogContainer, matchWrap().apply { topMargin = (14 * density).toInt() })
        renderCatalogSection(
            host = host,
            dialog = dialog,
            outerContainer = outerContainer,
            catalogContainer = catalogContainer,
            generation = generation,
            loadedState = state,
            forceRefresh = forceCatalogRefresh
        )
        bodyContainer.addView(
            buildDeveloperStandardsEntryCard(
                host = host,
                lang = lang,
                density = density
            ),
            matchWrap().apply { topMargin = (12 * density).toInt() }
        )

        host.stylePreparedSkinControls(bodyContainer)
        host.notifyPreparedSkinPositionChanged()
    }

    private fun buildDeveloperStandardsEntryCard(
        host: PluginModalHost,
        lang: PluginUiStrings,
        density: Float
    ): View {
        val activity = host.activity
        fun dp(value: Int) = (value * density).toInt()
        val title = lang.developerStandardsTitle
        val subtitle = lang.developerStandardsSubtitle
        return LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(60)
            clipChildren = false
            clipToPadding = false
            setPaddingRelative(dp(15), dp(12), dp(14), dp(12))
            background = host.skinCardBackground(host.monetColors.surfaceVariant, 15f)
            foreground = activity.skinSelfRippleBackground(15f)
            isClickable = true
            isFocusable = true
            contentDescription = "$title · $subtitle"
            ViewCompat.setScreenReaderFocusable(this, true)
            addView(ImageView(activity).apply {
                setImageResource(R.mipmap.ic_github)
                imageTintList = ColorStateList.valueOf(activity.getColor(R.color.colorTextGray))
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(12) })
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                clipToPadding = false
                addView(TextView(activity).apply {
                    text = title
                    textSize = 15f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(activity.getColor(R.color.colorTextGray))
                }, matchWrap())
                addView(TextView(activity).apply {
                    text = subtitle
                    textSize = 12.5f
                    alpha = 0.74f
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(activity.getColor(R.color.colorTextDark))
                }, matchWrap().apply { topMargin = dp(3) })
            }, LinearLayout.LayoutParams(0, wrapContent, 1f))
            addView(ImageView(activity).apply {
                setImageResource(R.drawable.ic_plugin_permission_forward)
                imageTintList = ColorStateList.valueOf(activity.getColor(R.color.colorTextDark))
                alpha = 0.72f
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(10) })
            setOnClickListener {
                openExternalHttpsUrl(activity, OfficialPluginCatalogConfig.THIRD_PARTY_STANDARDS_REPOSITORY_URL)
            }
        }
    }

    private fun openExternalHttpsUrl(activity: SkinnedActivity, rawUrl: String) {
        val trimmed = rawUrl.trim()
        if (!OfficialPluginCatalogConfig.isAllowedExternalHttpsUrl(trimmed)) {
            Toast.makeText(activity, R.string.open_link_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val uri = Uri.parse(trimmed)
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank()) {
            Toast.makeText(activity, R.string.open_link_failed, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            activity.startActivity(
                Intent(Intent.ACTION_VIEW, uri).apply {
                    addCategory(Intent.CATEGORY_BROWSABLE)
                }
            )
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, R.string.open_link_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun renderGroupedInstalled(
        host: PluginModalHost,
        container: LinearLayout,
        session: ActiveListSession,
        groups: List<PluginGroup>,
        items: List<PluginDisplayItem>,
        createDetails: (PluginDisplayItem, Boolean) -> View
    ) {
        val activity = host.activity
        val density = activity.resources.displayMetrics.density
        val spacing = (8 * density).toInt()
        val darkTheme = activity.resources.configuration.isUiInNightMode
        val byId = items.associateBy { it.entry.pluginId }
        val assigned = groups.flatMapTo(HashSet()) { it.pluginIds }
        val ungrouped = items.filter { !it.isQuarantined && it.entry.pluginId !in assigned }
        val ungroupedKey = ""
        session.expandedGroupIds.retainAll(groups.mapTo(HashSet()) { it.id }.apply { add(ungroupedKey) })
        if (!session.installedDisclosuresInitialized) {
            session.installedDisclosuresInitialized = true
            val highlighted = session.highlightPluginId
            if (highlighted != null && highlighted in byId) {
                session.expandedPluginIds.add(highlighted)
                session.expandedGroupIds.add(groups.firstOrNull { highlighted in it.pluginIds }?.id ?: ungroupedKey)
            }
        }
        fun pluginRow(item: PluginDisplayItem): View {
            val id = item.entry.pluginId
            val summary = activity.getString(when {
                item.isQuarantined -> R.string.plugin_groups_member_quarantined
                item.entry.enabled -> R.string.plugin_permission_plugin_enabled
                else -> R.string.plugin_permission_plugin_disabled
            })
            return PluginGroupManagerRows.accordion(
                host = host,
                title = item.displayName,
                subtitle = summary,
                initiallyExpanded = id in session.expandedPluginIds,
                rememberExpanded = { if (it) session.expandedPluginIds.add(id) else session.expandedPluginIds.remove(id) },
                surfaceColor = host.monetColors.surface,
                cornerRadiusDp = 12f
            ) { createDetails(item, true) }
        }
        fun addFolder(id: String, name: String, members: List<PluginDisplayItem>, group: PluginGroup? = null) {
            val count = activity.resources.getQuantityString(R.plurals.plugin_groups_count, members.size, members.size)
            container.addView(PluginGroupManagerRows.accordion(
                host = host,
                title = name,
                subtitle = count,
                initiallyExpanded = id in session.expandedGroupIds,
                rememberExpanded = { if (it) session.expandedGroupIds.add(id) else session.expandedGroupIds.remove(id) },
                iconRes = R.drawable.ic_plugin_group_folder,
                surfaceColor = host.monetColors.surfaceVariant,
                cornerRadiusDp = 15f
            ) {
                LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    clipChildren = false
                    clipToPadding = false
                    if (members.isEmpty()) {
                        addView(TextView(activity).apply {
                            text = activity.getString(R.string.plugin_groups_empty)
                            textSize = 13f
                            alpha = 0.72f
                            setTextColor(activity.getColor(R.color.colorTextDark))
                            setPadding(spacing, spacing, spacing, spacing)
                        }, matchWrap())
                    }
                    members.forEachIndexed { index, item ->
                        addView(pluginRow(item), matchWrap().apply { if (index > 0) topMargin = spacing })
                    }
                    if (group != null && members.isNotEmpty()) {
                        val batch = members.map { PluginGroupMember(it.entry, it.displayName, it.isQuarantined) }
                        val footer = LinearLayout(activity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.END
                            clipChildren = false
                            clipToPadding = false
                            addView(inlineActionButton(
                                host, activity.getString(R.string.plugin_groups_uninstall_folder),
                                DiagnosticStatusTone.ACTION_REQUIRED, darkTheme, density
                            ) { button ->
                                confirmPluginGroupAction(
                                    host, group, batch, PluginGroupBulkAction.UNINSTALL, anchor = button,
                                    beforeApply = {
                                        button.isEnabled = false
                                        true
                                    },
                                    onFinished = { button.isEnabled = true }
                                )
                            }.apply { this.id = R.id.plugin_groups_folder_uninstall }, wrapWrap())
                        }
                        addView(footer, matchWrap().apply { topMargin = (10 * density).toInt() })
                    }
                }
            }, matchWrap().apply { topMargin = spacing })
        }
        groups.forEach { addFolder(it.id, it.name, it.pluginIds.mapNotNull(byId::get), it) }
        if (groups.isEmpty()) {
            ungrouped.forEach { container.addView(createDetails(it, false), matchWrap().apply { topMargin = spacing }) }
        } else if (ungrouped.isNotEmpty()) {
            addFolder(ungroupedKey, activity.getString(R.string.plugin_groups_ungrouped), ungrouped)
        }
    }

    private fun buildQuarantineSection(
        host: PluginModalHost,
        body: LinearLayout,
        session: ActiveListSession,
        state: LoadedPluginCatalogState,
        lang: PluginUiStrings,
        density: Float,
        darkTheme: Boolean
    ): LinearLayout {
        val activity = host.activity
        fun dp(value: Int) = (value * density).toInt()
        val count = state.items.count { it.isQuarantined } + state.orphanRuntimeEntries.count { it.isQuarantined }
        val tone = if (count > 0) DiagnosticStatusTone.ATTENTION else DiagnosticStatusTone.INFO
        val accent = DiagnosticStatusPalette.color(tone, darkTheme)
        val rows = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            visibility = View.GONE
            setPaddingRelative(dp(12), dp(2), dp(12), dp(12))
            if (count == 0) {
                addView(buildNoticeBanner(activity, lang.quarantineEmpty, DiagnosticStatusTone.INFO, darkTheme, density), matchWrap())
            }
        }
        if (session.quarantineExpanded == null) {
            session.quarantineExpanded = state.items.any {
                it.entry.pluginId == session.highlightPluginId && it.isQuarantined
            }
        }
        val title = lang.quarantineManagement(count)
        val expanded = session.quarantineExpanded == true
        val section = ExpandingSkinCard(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setCardSurface(activity, host.monetColors.surfaceVariant, 15f)
            activity.enablePassiveElasticCard(this, 15f)
        }
        lateinit var expansion: SectionExpansionController
        val chevron = ImageView(activity).apply {
            setImageResource(R.drawable.ic_chevron_down)
            imageTintList = ColorStateList.valueOf(
                if (count > 0) accent else activity.getColor(R.color.colorTextGray)
            )
            alpha = 0.84f
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(54)
            clipChildren = false
            clipToPadding = false
            setPaddingRelative(dp(16), dp(12), dp(16), dp(12))
            foreground = activity.skinSelfRippleBackground(15f)
            isClickable = true
            isFocusable = true
            isActivated = expanded
            contentDescription = title
            ViewCompat.setScreenReaderFocusable(this, true)
            ViewCompat.setStateDescription(this, if (expanded) lang.quarantineExpanded else lang.quarantineCollapsed)
            addView(View(activity).apply {
                background = RecipeDrawable.forView(
                    this,
                    DrawingRecipe.of(ShapeSpec.ellipse(), FillSpec.solid(accent))
                )
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(10) })
            addView(TextView(activity).apply {
                text = title
                textSize = 15f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setTextColor(if (count > 0) accent else activity.getColor(R.color.colorTextGray))
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, wrapContent, 1f))
            if (count > 0) {
                addView(
                    statusChip(host, count.toString(), DiagnosticStatusTone.ATTENTION, darkTheme, density),
                    wrapWrap().apply { marginStart = dp(8) }
                )
            }
            addView(chevron, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(10) })
            setOnClickListener { view ->
                val next = session.quarantineExpanded != true
                session.quarantineExpanded = next
                view.isActivated = next
                ViewCompat.setStateDescription(view, if (next) lang.quarantineExpanded else lang.quarantineCollapsed)
                expansion.setExpanded(next, true)
                host.notifyPreparedSkinPositionChanged()
            }
        }
        section.addView(header, matchWrap())
        section.addView(rows, matchWrap())
        body.addView(section, matchWrap().apply { topMargin = dp(10) })
        expansion = SectionExpansionController(
            card = section,
            content = rows,
            chevron = chevron,
            density = density,
            cornerRadiusDp = 15f,
            notifyPositionChanged = host::notifyPreparedSkinPositionChanged,
            recoil = true
        )
        expansion.setExpanded(expanded, false)
        section.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) = expansion.cancel()
        })
        return rows
    }

    private fun buildPluginCard(
        host: PluginModalHost,
        dialog: Dialog?,
        outerContainer: View?,
        bodyContainer: LinearLayout,
        generation: Long,
        item: PluginDisplayItem,
        snapshot: PluginRuntimeDiagnosticsSnapshot?,
        lang: PluginUiStrings,
        density: Float,
        darkTheme: Boolean,
        nameInHeader: Boolean = false,
        cardSurfaceColor: Int = host.monetColors.surfaceVariant,
        cardRadiusDp: Float = 15f,
        embeddedInAccordion: Boolean = false
    ): View {
        val activity = host.activity
        val entry = item.entry
        val runtime = item.runtimeEntry
        val quarantineReason = item.effectiveQuarantineReason
        val quarantined = item.isQuarantined
        val resetRequestedForArtifact = activeListSession?.requestedQuarantineResets?.get(entry.pluginId)?.let {
            it.packageSha256 == entry.packageSha256 && it.quarantineResetEpoch == entry.quarantineResetEpoch
        } == true
        val awaitingQuarantineRestart = item.canClearFault && entry.quarantineReason == null &&
            item.localBootQuarantineReason == null && resetRequestedForArtifact
        val blockedByQuarantine = quarantined && !awaitingQuarantineRestart

        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            if (embeddedInAccordion) {
                val h = (4 * density).toInt()
                setPadding(h, (4 * density).toInt(), h, (2 * density).toInt())
            } else {
                val p = (14 * density).toInt()
                setPadding(p, p, p, p)
                background = host.skinCardBackground(cardSurfaceColor, cardRadiusDp)
                activity.enablePassiveElasticCard(this, cardRadiusDp)
            }

            val headerRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                clipChildren = false
                clipToPadding = false
            }
            val titleCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                clipToPadding = false
            }
            if (!nameInHeader) titleCol.addView(TextView(activity).apply {
                text = item.displayName
                setTextColor(activity.getColor(R.color.colorTextGray))
                textSize = 15.5f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }, matchWrap())
            titleCol.addView(TextView(activity).apply {
                text = "${entry.pluginId} · v${entry.versionName} (${entry.versionCode})"
                setTextColor(activity.getColor(R.color.colorTextDark))
                textSize = 12f
                alpha = 0.78f
            }, matchWrap().apply { topMargin = (2 * density).toInt() })
            headerRow.addView(titleCol, LinearLayout.LayoutParams(0, wrapContent, 1f).apply {
                marginEnd = (10 * density).toInt()
            })

            var updatingToggle = false
            val toggle = MaterialSwitch(activity, null).apply {
                isChecked = entry.enabled && !blockedByQuarantine
                isEnabled = !blockedByQuarantine
                contentDescription = "${item.displayName} ${lang.toggleDesc}"
                setOnCheckedChangeListener { buttonView, isChecked ->
                    if (updatingToggle) return@setOnCheckedChangeListener
                    buttonView.isEnabled = false
                    performTogglePlugin(
                        host = host,
                        dialog = dialog,
                        outerContainer = outerContainer,
                        bodyContainer = bodyContainer,
                        generation = generation,
                        item = item,
                        desiredEnabled = isChecked,
                        anchor = buttonView,
                        diagnosticsSnapshot = snapshot,
                        onRollback = {
                            updatingToggle = true
                            buttonView.isChecked = !isChecked
                            updatingToggle = false
                            buttonView.isEnabled = !blockedByQuarantine
                        }
                    )
                }
            }
            headerRow.addView(toggle, wrapWrap())
            addView(headerRow, matchWrap())

            val badgesRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                clipChildren = false
                clipToPadding = false
            }
            badgesRow.addView(
                statusChip(
                    host = host,
                    text = lang.tierLabel(entry.tier),
                    tone = if (entry.tier == PluginTier.SIGNED_CODE) DiagnosticStatusTone.INFO else DiagnosticStatusTone.OK,
                    darkTheme = darkTheme,
                    density = density
                ),
                wrapWrap()
            )
            val (statusLabel, statusTone) = resolveStatusLabelAndTone(
                entry, runtime.takeUnless { awaitingQuarantineRestart }, blockedByQuarantine, lang
            )
            badgesRow.addView(
                statusChip(
                    host = host,
                    text = statusLabel,
                    tone = statusTone,
                    darkTheme = darkTheme,
                    density = density
                ),
                wrapWrap().apply { marginStart = (6 * density).toInt() }
            )
            addView(badgesRow, matchWrap().apply { topMargin = (8 * density).toInt() })

            val hooks = runtime?.hookCount ?: 0
            val faults = runtime?.faultCount ?: 0
            val metricsLine = buildString {
                if (runtime != null) {
                    append(lang.runtimeMetrics(hooks, faults))
                } else {
                    append(lang.runtimeOfflineMetrics)
                }
                if (item.localBootFailureCount > 0) {
                    append(" · ")
                    append(lang.bootFailures(item.localBootFailureCount))
                }
            }
            addView(TextView(activity).apply {
                text = metricsLine
                setTextColor(activity.getColor(R.color.colorTextDark))
                textSize = 12.5f
                alpha = 0.82f
            }, matchWrap().apply { topMargin = (6 * density).toInt() })

            if (quarantined) {
                val reasonDesc = quarantineReason?.let { lang.quarantineReason(it) } ?: lang.quarantineGeneric
                addView(
                    buildNoticeBanner(
                        activity = activity,
                        text = if (awaitingQuarantineRestart) lang.quarantineRestartPending
                        else "${lang.quarantinePrefix}$reasonDesc",
                        tone = DiagnosticStatusTone.ACTION_REQUIRED,
                        darkTheme = darkTheme,
                        density = density
                    ),
                    matchWrap().apply { topMargin = (8 * density).toInt() }
                )
            }

            val schema = item.settingsSchema
            val hasSettings = schema != null && schema.fields.isNotEmpty()
            val actionRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                clipChildren = false
                clipToPadding = false
            }
            if (item.schemaRejected && !hasSettings) {
                actionRow.addView(TextView(activity).apply {
                    text = lang.settingsUnavailableUntrusted
                    setTextColor(DiagnosticStatusPalette.color(DiagnosticStatusTone.ATTENTION, darkTheme))
                    textSize = 12f
                }, LinearLayout.LayoutParams(0, wrapContent, 1f))
            }
            var hasPrecedingAction = false
            if (blockedByQuarantine && item.canClearFault) {
                actionRow.addView(
                    inlineActionButton(host, lang.clearQuarantineAction, DiagnosticStatusTone.ATTENTION, darkTheme, density) { btn ->
                        btn.isEnabled = false
                        performClearQuarantine(
                            host = host,
                            dialog = dialog,
                            outerContainer = outerContainer,
                            bodyContainer = bodyContainer,
                            generation = generation,
                            entry = entry,
                            diagnosticsSnapshot = snapshot,
                            onFailed = { btn.isEnabled = true }
                        )
                    },
                    wrapWrap()
                )
                hasPrecedingAction = true
            }
            if (hasSettings) {
                actionRow.addView(
                    inlineActionButton(
                        host = host,
                        label = lang.settingsButton(schema.fields.size),
                        tone = DiagnosticStatusTone.INFO,
                        darkTheme = darkTheme,
                        density = density
                    ) { button ->
                        openSettingsDialog(host, item, schema, generation, button, dialog, outerContainer)
                    },
                    wrapWrap().apply { if (hasPrecedingAction) marginStart = (8 * density).toInt() }
                )
                hasPrecedingAction = true
            }
            if (item.hasPreviousGood) {
                actionRow.addView(
                    inlineActionButton(
                        host = host,
                        label = lang.rollbackAction,
                        tone = DiagnosticStatusTone.ATTENTION,
                        darkTheme = darkTheme,
                        density = density
                    ) {
                        confirmAndRollbackPlugin(
                            host = host,
                            dialog = dialog,
                            outerContainer = outerContainer,
                            item = item,
                            anchor = it,
                            snapshot = snapshot
                        )
                    },
                    wrapWrap().apply { if (hasPrecedingAction) marginStart = (8 * density).toInt() }
                )
                hasPrecedingAction = true
            }
            actionRow.addView(
                inlineActionButton(
                    host = host,
                    label = lang.uninstallAction,
                    tone = DiagnosticStatusTone.ACTION_REQUIRED,
                    darkTheme = darkTheme,
                    density = density
                ) {
                    confirmAndUninstallPlugin(
                        host = host,
                        dialog = dialog,
                        outerContainer = outerContainer,
                        item = item,
                        anchor = it,
                        snapshot = snapshot
                    )
                },
                wrapWrap().apply { if (hasPrecedingAction) marginStart = (8 * density).toInt() }
            )
            addView(actionRow, matchWrap().apply { topMargin = (10 * density).toInt() })
        }
    }

    private fun buildOrphanRuntimeCard(
        host: PluginModalHost,
        runtime: PluginDiagnosticEntry,
        lang: PluginUiStrings,
        density: Float,
        darkTheme: Boolean,
        cardSurfaceColor: Int = host.monetColors.surfaceVariant,
        cardRadiusDp: Float = 15f
    ): View {
        val activity = host.activity
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            val p = (14 * density).toInt()
            setPadding(p, p, p, p)
            background = host.skinCardBackground(cardSurfaceColor, cardRadiusDp)
            activity.enablePassiveElasticCard(this, cardRadiusDp)
            addView(TextView(activity).apply {
                text = runtime.pluginId
                setTextColor(activity.getColor(R.color.colorTextGray))
                textSize = 15f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }, matchWrap())
            addView(
                statusChip(
                    host = host,
                    text = "${lang.tierLabel(runtime.tier)} · ${if (runtime.isQuarantined) lang.statusQuarantined else lang.runtimeStatus(runtime.status)}",
                    tone = if (runtime.isQuarantined) DiagnosticStatusTone.ACTION_REQUIRED else DiagnosticStatusTone.INFO,
                    darkTheme = darkTheme,
                    density = density
                ),
                wrapWrap().apply { topMargin = (6 * density).toInt() }
            )
            addView(TextView(activity).apply {
                text = lang.runtimeMetrics(runtime.hookCount, runtime.faultCount)
                setTextColor(activity.getColor(R.color.colorTextDark))
                textSize = 12.5f
                alpha = 0.82f
            }, matchWrap().apply { topMargin = (6 * density).toInt() })
            if (runtime.isQuarantined) {
                addView(
                    buildNoticeBanner(
                        activity = activity,
                        text = "${lang.quarantinePrefix}${runtime.quarantineReason?.let(lang::quarantineReason) ?: lang.quarantineGeneric}",
                        tone = DiagnosticStatusTone.ACTION_REQUIRED,
                        darkTheme = darkTheme,
                        density = density
                    ),
                    matchWrap().apply { topMargin = (8 * density).toInt() }
                )
            }
        }
    }

    private fun performTogglePlugin(
        host: PluginModalHost,
        dialog: Dialog?,
        outerContainer: View?,
        bodyContainer: LinearLayout,
        generation: Long,
        item: PluginDisplayItem,
        desiredEnabled: Boolean,
        anchor: View,
        diagnosticsSnapshot: PluginRuntimeDiagnosticsSnapshot?,
        onRollback: () -> Unit
    ) {
        val activity = host.activity
        val appContext = activity.applicationContext ?: activity
        val lang = uiLang(activity)
        val entry = item.entry

        fun showToggleResult(result: PluginRepository.ToggleResult, rejection: String?) {
            val message = when (result) {
                PluginRepository.ToggleResult.APPLIED -> lang.toggleSavedToast
                PluginRepository.ToggleResult.QUARANTINED -> lang.toggleQuarantinedToast
                else -> rejection ?: lang.toggleRejectedToast
            }
            val duration = if (result == PluginRepository.ToggleResult.APPLIED) Toast.LENGTH_SHORT else Toast.LENGTH_LONG
            Toast.makeText(activity, message, duration).show()
        }

        fun finishInline(result: PluginRepository.ToggleResult, rejection: String? = null) {
            if (!isSessionLive(generation, host)) return
            if (result != PluginRepository.ToggleResult.APPLIED) {
                onRollback()
                showToggleResult(result, rejection)
                return
            }
            activeListSession?.pendingRestartNotice = true
            invalidateSnapshots(clearPackageInspection = false, changedPluginId = entry.pluginId)
            showToggleResult(result, rejection)
            reloadListInto(
                host = host,
                dialog = dialog,
                outerContainer = outerContainer,
                bodyContainer = bodyContainer,
                generation = generation,
                diagnosticsSnapshot = activeListSession?.latestDiagnostics ?: diagnosticsSnapshot,
                pendingRestartNotice = true
            )
        }

        fun promptAuthorization() {
            val currentSession = activeListSession
            val isEmbedded = currentSession?.isEmbedded == true || dialog == null
            val pendingRestart = currentSession?.pendingRestartNotice == true
            val highlight = currentSession?.highlightPluginId
            val returnAnchor = currentSession?.anchorRef?.get()
            val returnRecoilAnchor = currentSession?.recoilAnchorRef?.get()
            val returnMorphBounds = currentSession?.morphAnchorBounds
            val returnCoverBounds = currentSession?.coverBounds
            val returnOnDismissed = currentSession?.onDismissed

            fun reopenModal(restart: Boolean) {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    show(
                        host = host,
                        diagnosticsSnapshot = currentSession?.latestDiagnostics ?: diagnosticsSnapshot,
                        pendingRestartNotice = restart,
                        highlightPluginId = highlight,
                        anchor = returnAnchor,
                        morphAnchorBounds = returnMorphBounds,
                        coverBounds = returnCoverBounds,
                        onDismissed = returnOnDismissed,
                        recoilAnchor = returnRecoilAnchor
                    )
                }
            }

            fun runAuthorize(onComplete: (PluginRepository.ToggleResult, String?) -> Unit) {
                runCatching {
                    ioWorker.execute {
                        val authorized = runCatching {
                            val repo = PluginRepository.fromContext(appContext, allowExternalSelfSigned = true)
                            repo.authorizeAndEnable(
                                pluginId = entry.pluginId,
                                hostVersionCode = resolveHostVersionCode(appContext),
                                expectedPackageSha256 = entry.packageSha256
                            ).getOrThrow()
                            syncRemotePluginDigest(appContext, repo)
                            invalidateSnapshots(clearPackageInspection = false, changedPluginId = entry.pluginId)
                        }
                        mainHandler.post {
                            val rejection = (authorized.exceptionOrNull() as? BilpVerifyException)
                                ?.reason?.let(lang::quarantineReason)
                            val result = if (authorized.isSuccess) PluginRepository.ToggleResult.APPLIED
                                else PluginRepository.ToggleResult.REJECTED
                            onComplete(result, rejection)
                        }
                    }
                }.onFailure {
                    mainHandler.post { onComplete(PluginRepository.ToggleResult.REJECTED, null) }
                }
            }

            val showConfirm = {
                PluginInstallPreviewDialog.confirmInstalledPermissions(
                    host = host,
                    displayName = item.displayName,
                    entry = entry,
                    anchor = anchor.takeIf { isEmbedded },
                    onCancel = {
                        if (isEmbedded) {
                            if (isSessionLive(generation, host)) onRollback()
                        } else {
                            reopenModal(pendingRestart)
                        }
                    },
                    onConfirm = {
                        runAuthorize { result, rejection ->
                            if (isEmbedded) {
                                finishInline(result, rejection)
                            } else if (!activity.isFinishing && !activity.isDestroyed) {
                                showToggleResult(result, rejection)
                                reopenModal(result == PluginRepository.ToggleResult.APPLIED || pendingRestart)
                            }
                        }
                    },
                    coverBounds = if (isEmbedded) null else returnCoverBounds
                )
            }

            if (isEmbedded) {
                showConfirm()
            } else {
                val containerView = outerContainer ?: dialog.window?.decorView
                currentSession?.transitioningToChild = true
                if (containerView != null) {
                    dismissModal(host, dialog, containerView) { showConfirm() }
                } else {
                    dialog.dismiss()
                    showConfirm()
                }
            }
        }

        runCatching {
            ioWorker.execute {
                val result = runCatching {
                    val repo = PluginRepository.fromContext(appContext, allowExternalSelfSigned = true)
                    repo.setEnabledWithResult(entry.pluginId, desiredEnabled, entry.packageSha256).also {
                        if (it == PluginRepository.ToggleResult.APPLIED) {
                            if (!desiredEnabled) {
                                MediaPluginUiStatus.clearLocalFramePluginBridge(entry.pluginId)
                            }
                            syncRemotePluginDigest(appContext, repo)
                        }
                    }
                }.getOrDefault(PluginRepository.ToggleResult.REJECTED)
                mainHandler.post {
                    if (!isSessionLive(generation, host)) {
                        if (result == PluginRepository.ToggleResult.APPLIED) {
                            invalidateSnapshots(clearPackageInspection = false, changedPluginId = entry.pluginId)
                        }
                        return@post
                    }
                    if (result == PluginRepository.ToggleResult.AUTHORIZATION_REQUIRED) {
                        promptAuthorization()
                    } else {
                        finishInline(result)
                    }
                }
            }
        }.onFailure {
            mainHandler.post { finishInline(PluginRepository.ToggleResult.REJECTED) }
        }
    }

    private fun performClearQuarantine(
        host: PluginModalHost,
        dialog: Dialog?,
        outerContainer: View?,
        bodyContainer: LinearLayout,
        generation: Long,
        entry: PluginIndexEntry,
        diagnosticsSnapshot: PluginRuntimeDiagnosticsSnapshot?,
        onFailed: () -> Unit
    ) {
        val appContext = host.activity.applicationContext ?: host.activity
        val lang = uiLang(host.activity)
        runCatching {
            ioWorker.execute {
                val clearResult = runCatching {
                    com.Bilibili_Innocent_Lab.xposedmodule.plugin.settings.ensureLegacyPluginSettingsMigrated(appContext)
                    val repo = PluginRepository.fromContext(appContext, allowExternalSelfSigned = true)
                    val cleared = repo.clearFaultQuarantine(
                        pluginId = entry.pluginId,
                        hostVersionCode = resolveHostVersionCode(appContext),
                        expectedPackageSha256 = entry.packageSha256
                    ).getOrThrow()
                    createModuleBootLedger(appContext).clear(entry.pluginId)
                    val synced = runCatching { syncRemotePluginDigest(appContext, repo) }.getOrDefault(false)
                    cleared to synced
                }

                mainHandler.post {
                    val activity = host.activity
                    if (!isSessionLive(generation, host)) {
                        if (clearResult.isSuccess) {
                            invalidateSnapshots(clearPackageInspection = false, changedPluginId = entry.pluginId)
                        }
                        return@post
                    }
                    val result = clearResult.getOrNull()
                    if (result != null) {
                        val (cleared, synced) = result
                        invalidateSnapshots(clearPackageInspection = false, changedPluginId = entry.pluginId)
                        val session = activeListSession
                        if (synced) {
                            session?.pendingRestartNotice = true
                            session?.requestedQuarantineResets?.put(entry.pluginId, cleared)
                        }
                        val message = when {
                            !synced -> activity.getString(R.string.plugin_permission_quarantine_sync_failed)
                            cleared.enabled -> lang.quarantineClearedToast
                            else -> lang.quarantineClearedDisabledToast
                        }
                        Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
                        reloadListInto(
                            host, dialog, outerContainer, bodyContainer, generation,
                            session?.latestDiagnostics ?: diagnosticsSnapshot,
                            pendingRestartNotice = session?.pendingRestartNotice ?: synced
                        )
                    } else {
                        onFailed()
                        val failure = (clearResult.exceptionOrNull() as? BilpVerifyException)?.reason?.let(lang::quarantineReason)
                        Toast.makeText(activity, failure ?: lang.clearQuarantineVerifyFailed, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }.onFailure {
            mainHandler.post { onFailed() }
        }
    }

    internal fun inspectPackagePreviewAsync(
        context: Context,
        packageFile: File,
        allowExternalSelfSigned: Boolean = true,
        callback: (Result<PluginInstallPreview>) -> Unit
    ) {
        val appContext = context.applicationContext ?: context
        runCatching {
            ioWorker.execute {
                com.Bilibili_Innocent_Lab.xposedmodule.plugin.settings.ensureLegacyPluginSettingsMigrated(appContext)
                val base = appContext.noBackupFilesDir ?: appContext.filesDir
                val repo = PluginRepository(
                    rootDir = File(base, "bilab_plugins"),
                    allowExternalSelfSigned = allowExternalSelfSigned
                )
                val hostVersionCode = resolveHostVersionCode(appContext)
                val res = PluginInstallPreviewCoordinator.inspectPackageFile(
                    packageFile = packageFile,
                    hostVersionCode = hostVersionCode,
                    repo = repo,
                    allowExternalSelfSigned = allowExternalSelfSigned
                )
                mainHandler.post { callback(res) }
            }
        }.onFailure { err ->
            mainHandler.post { callback(Result.failure(err)) }
        }
    }

    internal fun commitReviewedInstallAsync(
        context: Context,
        packageFile: File,
        decision: PluginInstallUserDecision,
        allowIdentityMigration: Boolean = false,
        allowExternalSelfSigned: Boolean = true,
        callback: (Result<PluginInstallOutcome?>) -> Unit
    ) {
        val appContext = context.applicationContext ?: context
        runCatching {
            ioWorker.execute {
                com.Bilibili_Innocent_Lab.xposedmodule.plugin.settings.ensureLegacyPluginSettingsMigrated(appContext)
                val base = appContext.noBackupFilesDir ?: appContext.filesDir
                val repo = PluginRepository(
                    rootDir = File(base, "bilab_plugins"),
                    allowExternalSelfSigned = allowExternalSelfSigned
                )
                val hostVersionCode = resolveHostVersionCode(appContext)
                val res = PluginInstallPreviewCoordinator.commitReviewedInstall(
                    packageFile = packageFile,
                    hostVersionCode = hostVersionCode,
                    decision = decision,
                    allowIdentityMigration = allowIdentityMigration,
                    repo = repo
                )
                val outcome = res.getOrNull()
                if (outcome != null) {
                    MediaPluginUiStatus.clearLocalFramePluginBridge(outcome.pluginId)
                    syncRemotePluginDigest(appContext, repo)
                    invalidateSnapshots(clearPackageInspection = true, changedPluginId = outcome.pluginId)
                }
                mainHandler.post { callback(res) }
            }
        }.onFailure { err ->
            mainHandler.post { callback(Result.failure(err)) }
        }
    }

    internal fun revokePluginAsync(
        context: Context,
        pluginId: String,
        callback: (Boolean) -> Unit
    ) {
        val appContext = context.applicationContext ?: context
        runCatching {
            ioWorker.execute {
                val repo = PluginRepository.fromContext(appContext)
                val ok = runCatching {
                    repo.revokePlugin(pluginId, PluginRevocationSource.USER_LOCAL)
                    MediaPluginUiStatus.clearLocalFramePluginBridge(pluginId)
                    syncRemotePluginDigest(appContext, repo)
                    invalidateSnapshots(clearPackageInspection = true, changedPluginId = pluginId)
                }.isSuccess
                mainHandler.post { callback(ok) }
            }
        }.onFailure {
            mainHandler.post { callback(false) }
        }
    }

    internal fun rollbackPluginAsync(
        context: Context,
        pluginId: String,
        callback: (Result<PluginInstallOutcome>) -> Unit
    ) {
        val appContext = context.applicationContext ?: context
        runCatching {
            ioWorker.execute {
                com.Bilibili_Innocent_Lab.xposedmodule.plugin.settings.ensureLegacyPluginSettingsMigrated(appContext)
                val repo = PluginRepository.fromContext(appContext, allowExternalSelfSigned = true)
                val res = repo.rollbackToPreviousGood(
                    pluginId = pluginId,
                    hostVersionCode = resolveHostVersionCode(appContext)
                )
                if (res.isSuccess) {
                    createModuleBootLedger(appContext).clear(pluginId)
                    MediaPluginUiStatus.clearLocalFramePluginBridge(pluginId)
                    syncRemotePluginDigest(appContext, repo)
                    invalidateSnapshots(clearPackageInspection = true, changedPluginId = pluginId)
                }
                mainHandler.post { callback(res) }
            }
        }.onFailure { err ->
            mainHandler.post { callback(Result.failure(err)) }
        }
    }

    private fun uninstallConfirmedPackage(repo: PluginRepository, pluginId: String, expectedPackageSha256: String): Boolean =
        runCatching { repo.uninstall(pluginId, expectedPackageSha256) }.getOrElse { failure ->
            // Index removal is the uninstall point; ancillary state cleanup can fail afterward.
            if (runCatching { repo.exportIndexDocument().entries.none { it.pluginId == pluginId } }.getOrDefault(false)) true
            else throw failure
        }

    internal fun uninstallPluginAsync(
        context: Context,
        pluginId: String,
        expectedPackageSha256: String,
        callback: (Result<Boolean>) -> Unit
    ) {
        val appContext = context.applicationContext ?: context
        runCatching {
            ioWorker.execute {
                com.Bilibili_Innocent_Lab.xposedmodule.plugin.settings.ensureLegacyPluginSettingsMigrated(appContext)
                val repo = PluginRepository.fromContext(appContext, allowExternalSelfSigned = true)
                val res = runCatching {
                    val removed = uninstallConfirmedPackage(repo, pluginId, expectedPackageSha256)
                    if (removed) {
                        MediaPluginUiStatus.clearLocalFramePluginBridge(pluginId)
                        runCatching { createModuleBootLedger(appContext).clear(pluginId) }
                        val membershipSaved = runCatching {
                            PluginGroupStore.fromContext(appContext).removeMembers(setOf(pluginId))
                        }.isSuccess
                        syncRemotePluginDigest(appContext, repo)
                        invalidateSnapshots(clearPackageInspection = true, changedPluginId = pluginId)
                        if (!membershipSaved) mainHandler.post {
                            Toast.makeText(appContext, R.string.plugin_groups_single_cleanup_failed, Toast.LENGTH_LONG).show()
                        }
                    }
                    removed
                }
                mainHandler.post { callback(res) }
            }
        }.onFailure { err ->
            mainHandler.post { callback(Result.failure(err)) }
        }
    }

    internal fun handlePickedPackageUri(
        host: PluginModalHost,
        uri: Uri,
        diagnosticsSnapshot: PluginRuntimeDiagnosticsSnapshot?,
        anchor: View? = null
    ) {
        val activity = host.activity
        val appContext = activity.applicationContext ?: activity
        val lang = uiLang(activity)
        Toast.makeText(activity, lang.inspectingImportToast, Toast.LENGTH_SHORT).show()
        runCatching {
            ioWorker.execute {
                val importDir = File(appContext.cacheDir, "bilp_import")
                var tempFile: File? = null
                try {
                    if (Files.isSymbolicLink(importDir.toPath())) error("unsafe_import_dir")
                    if (!importDir.exists() && !importDir.mkdirs()) error("mkdir_failed")
                    val candidate = File(importDir, "import-${System.nanoTime()}.bilp")
                    tempFile = candidate
                    val stream = appContext.contentResolver.openInputStream(uri) ?: error("open_stream_failed")
                    stream.use { input ->
                        FileOutputStream(candidate).use { out ->
                            SecurePayloadStore.digestStream(
                                input = input,
                                maxBytes = BilpPackageBudgets.MAX_V2_PACKAGE_BYTES,
                                output = out
                            )
                        }
                    }
                    val repo = PluginRepository.fromContext(appContext, allowExternalSelfSigned = true)
                    val hostVersionCode = resolveHostVersionCode(appContext)
                    val previewResult = PluginInstallPreviewCoordinator.inspectPackageFile(
                        packageFile = candidate,
                        hostVersionCode = hostVersionCode,
                        repo = repo,
                        allowExternalSelfSigned = true
                    )
                    mainHandler.post {
                        if (activity.isFinishing || activity.isDestroyed) {
                            cleanupTempFile(candidate)
                            return@post
                        }
                        val preview = previewResult.getOrNull()
                        if (preview == null) {
                            cleanupTempFile(candidate)
                            val errMsg = formatVerifyError(lang, previewResult.exceptionOrNull())
                            Toast.makeText(activity, errMsg, Toast.LENGTH_LONG).show()
                            return@post
                        }
                        presentPreviewAndCommit(
                            host = host,
                            packageFile = candidate,
                            preview = preview,
                            sourceLabel = lang.sourceLocalImport,
                            allowExternalSelfSigned = true,
                            diagnosticsSnapshot = diagnosticsSnapshot,
                            anchor = anchor
                        )
                    }
                } catch (err: Throwable) {
                    cleanupTempFile(tempFile)
                    mainHandler.post {
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            Toast.makeText(activity, formatVerifyError(lang, err), Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }.onFailure { err ->
            mainHandler.post {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    Toast.makeText(activity, formatVerifyError(lang, err), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun presentPreviewAndCommit(
        host: PluginModalHost,
        packageFile: File,
        preview: PluginInstallPreview,
        sourceLabel: String,
        allowExternalSelfSigned: Boolean,
        diagnosticsSnapshot: PluginRuntimeDiagnosticsSnapshot?,
        anchor: View? = null
    ) {
        val activity = host.activity
        val appContext = activity.applicationContext ?: activity
        val lang = uiLang(activity)
        val currentSession = activeListSession
        val isEmbedded = currentSession?.isEmbedded == true
        val previousPendingRestart = currentSession?.pendingRestartNotice == true
        val previousHighlight = currentSession?.highlightPluginId
        val returnAnchor = currentSession?.anchorRef?.get()
        val returnRecoilAnchor = currentSession?.recoilAnchorRef?.get()
        val returnMorphBounds = currentSession?.morphAnchorBounds
        val returnCoverBounds = currentSession?.coverBounds
        val returnOnDismissed = currentSession?.onDismissed

        val reopenList = { pendingRestart: Boolean, reloadEmbeddedOnCancel: Boolean ->
            if (!activity.isFinishing && !activity.isDestroyed) {
                if (isEmbedded) {
                    if (reloadEmbeddedOnCancel || pendingRestart) {
                        refreshEmbedded(host, pendingRestartNotice = pendingRestart)
                    }
                } else {
                    show(
                        host = host,
                        diagnosticsSnapshot = currentSession?.latestDiagnostics ?: diagnosticsSnapshot,
                        pendingRestartNotice = pendingRestart,
                        highlightPluginId = previousHighlight,
                        anchor = returnAnchor,
                        morphAnchorBounds = returnMorphBounds,
                        coverBounds = returnCoverBounds,
                        onDismissed = returnOnDismissed,
                        recoilAnchor = returnRecoilAnchor
                    )
                }
            }
        }

        val showPreview = {
            PluginInstallPreviewDialog.showInstallPreview(
                host = host,
                preview = preview,
                sourceLabel = sourceLabel,
                anchor = anchor?.takeIf { isEmbedded && it.isAttachedToWindow && it.isShown },
                onDecision = { decision, allowMigration ->
                    commitReviewedInstallAsync(
                        context = appContext,
                        packageFile = packageFile,
                        decision = decision,
                        allowIdentityMigration = allowMigration,
                        allowExternalSelfSigned = allowExternalSelfSigned
                    ) { commitResult ->
                        cleanupTempFile(packageFile)
                        if (activity.isFinishing || activity.isDestroyed) return@commitReviewedInstallAsync
                        val outcome = commitResult.getOrNull()
                        if (commitResult.isSuccess && outcome != null) {
                            val toastText = if (outcome.enabledAfterAction) {
                                lang.installSuccessEnabledToast(preview.displayName)
                            } else {
                                lang.installSuccessDisabledToast(preview.displayName)
                            }
                            Toast.makeText(activity, toastText, Toast.LENGTH_LONG).show()
                            reopenList(true, true)
                        } else {
                            Toast.makeText(
                                activity,
                                formatVerifyError(lang, commitResult.exceptionOrNull()),
                                Toast.LENGTH_LONG
                            ).show()
                            reopenList(previousPendingRestart, false)
                        }
                    }
                },
                onCancel = {
                    cleanupTempFile(packageFile)
                    reopenList(previousPendingRestart, false)
                },
                coverBounds = if (isEmbedded) null else returnCoverBounds
            )
        }

        if (isEmbedded) {
            showPreview()
        } else {
            val currentDialog = currentSession?.dialogRef?.get()
            val currentContainer = currentSession?.containerRef?.get() ?: currentDialog?.window?.decorView
            if (currentDialog != null && currentDialog.isShowing && currentContainer != null) {
                currentSession.transitioningToChild = true
                dismissModal(host, currentDialog, currentContainer) { showPreview() }
            } else {
                currentSession?.transitioningToChild = true
                currentDialog?.dismiss()
                showPreview()
            }
        }
    }

    private fun confirmAndUninstallPlugin(
        host: PluginModalHost,
        dialog: Dialog?,
        outerContainer: View?,
        item: PluginDisplayItem,
        anchor: View,
        snapshot: PluginRuntimeDiagnosticsSnapshot?
    ) {
        val activity = host.activity
        val appContext = activity.applicationContext ?: activity
        val lang = uiLang(activity)
        val currentSession = activeListSession
        val isEmbedded = currentSession?.isEmbedded == true
        val pendingRestart = currentSession?.pendingRestartNotice == true
        val highlight = currentSession?.highlightPluginId
        val returnAnchor = currentSession?.anchorRef?.get()
        val returnRecoilAnchor = currentSession?.recoilAnchorRef?.get()
        val returnMorphBounds = currentSession?.morphAnchorBounds
        val returnCoverBounds = currentSession?.coverBounds
        val returnOnDismissed = currentSession?.onDismissed
        val reopen = { restart: Boolean, mutated: Boolean ->
            if (!activity.isFinishing && !activity.isDestroyed) {
                if (isEmbedded) {
                    if (mutated) refreshEmbedded(host, pendingRestartNotice = restart)
                } else {
                    show(
                        host = host,
                        diagnosticsSnapshot = currentSession?.latestDiagnostics ?: snapshot,
                        pendingRestartNotice = restart,
                        highlightPluginId = highlight,
                        anchor = returnAnchor,
                        morphAnchorBounds = returnMorphBounds,
                        coverBounds = returnCoverBounds,
                        onDismissed = returnOnDismissed,
                        recoilAnchor = returnRecoilAnchor
                    )
                }
            }
        }
        val showConfirm = {
            PluginInstallPreviewDialog.showConfirmAction(
                host = host,
                title = lang.uninstallConfirmTitle,
                message = lang.uninstallConfirmMessage(item.displayName, item.entry.pluginId),
                anchor = anchor.takeIf { isEmbedded },
                confirmLabel = lang.uninstallAction,
                cancelLabel = lang.cancelAction,
                onConfirm = {
                    uninstallPluginAsync(appContext, item.entry.pluginId, item.entry.packageSha256) { res ->
                        if (activity.isFinishing || activity.isDestroyed) return@uninstallPluginAsync
                        if (res.getOrDefault(false)) {
                            Toast.makeText(activity, lang.uninstallDoneToast(item.displayName), Toast.LENGTH_LONG).show()
                            reopen(true, true)
                        } else {
                            Toast.makeText(activity, lang.uninstallFailedToast, Toast.LENGTH_LONG).show()
                            reopen(pendingRestart, false)
                        }
                    }
                },
                onCancel = { reopen(pendingRestart, false) },
                coverBounds = if (isEmbedded) null else returnCoverBounds
            )
        }
        if (isEmbedded || dialog == null) {
            showConfirm()
        } else {
            val containerView = outerContainer ?: dialog.window?.decorView
            currentSession?.transitioningToChild = true
            if (containerView != null) {
                dismissModal(host, dialog, containerView) { showConfirm() }
            } else {
                dialog.dismiss()
                showConfirm()
            }
        }
    }

    private fun confirmAndRollbackPlugin(
        host: PluginModalHost,
        dialog: Dialog?,
        outerContainer: View?,
        item: PluginDisplayItem,
        anchor: View,
        snapshot: PluginRuntimeDiagnosticsSnapshot?
    ) {
        val activity = host.activity
        val appContext = activity.applicationContext ?: activity
        val lang = uiLang(activity)
        val currentSession = activeListSession
        val isEmbedded = currentSession?.isEmbedded == true
        val pendingRestart = currentSession?.pendingRestartNotice == true
        val highlight = currentSession?.highlightPluginId
        val returnAnchor = currentSession?.anchorRef?.get()
        val returnRecoilAnchor = currentSession?.recoilAnchorRef?.get()
        val returnMorphBounds = currentSession?.morphAnchorBounds
        val returnCoverBounds = currentSession?.coverBounds
        val returnOnDismissed = currentSession?.onDismissed
        val reopen = { restart: Boolean, mutated: Boolean ->
            if (!activity.isFinishing && !activity.isDestroyed) {
                if (isEmbedded) {
                    if (mutated) refreshEmbedded(host, pendingRestartNotice = restart)
                } else {
                    show(
                        host = host,
                        diagnosticsSnapshot = currentSession?.latestDiagnostics ?: snapshot,
                        pendingRestartNotice = restart,
                        highlightPluginId = highlight,
                        anchor = returnAnchor,
                        morphAnchorBounds = returnMorphBounds,
                        coverBounds = returnCoverBounds,
                        onDismissed = returnOnDismissed,
                        recoilAnchor = returnRecoilAnchor
                    )
                }
            }
        }
        val showConfirm = {
            PluginInstallPreviewDialog.showConfirmAction(
                host = host,
                title = lang.rollbackConfirmTitle,
                message = lang.rollbackConfirmMessage(item.displayName, item.entry.pluginId),
                anchor = anchor.takeIf { isEmbedded },
                confirmLabel = lang.rollbackAction,
                cancelLabel = lang.cancelAction,
                onConfirm = {
                    rollbackPluginAsync(appContext, item.entry.pluginId) { res ->
                        if (activity.isFinishing || activity.isDestroyed) return@rollbackPluginAsync
                        if (res.isSuccess) {
                            val outcome = res.getOrNull()
                            val msg = if (outcome != null) {
                                lang.rollbackDoneToast(item.displayName, outcome.manifest.versionName)
                            } else {
                                lang.rollbackFailedToast
                            }
                            Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                            reopen(true, true)
                        } else {
                            Toast.makeText(activity, lang.rollbackFailedToast, Toast.LENGTH_LONG).show()
                            reopen(pendingRestart, false)
                        }
                    }
                },
                onCancel = { reopen(pendingRestart, false) },
                coverBounds = if (isEmbedded) null else returnCoverBounds
            )
        }
        if (isEmbedded || dialog == null) {
            showConfirm()
        } else {
            val containerView = outerContainer ?: dialog.window?.decorView
            currentSession?.transitioningToChild = true
            if (containerView != null) {
                dismissModal(host, dialog, containerView) { showConfirm() }
            } else {
                dialog.dismiss()
                showConfirm()
            }
        }
    }

    private fun renderCatalogSection(
        host: PluginModalHost,
        dialog: Dialog?,
        outerContainer: View?,
        catalogContainer: LinearLayout,
        generation: Long,
        loadedState: LoadedPluginCatalogState,
        forceRefresh: Boolean
    ) {
        val activity = host.activity
        val appContext = activity.applicationContext ?: activity
        val lang = uiLang(activity)
        val density = activity.resources.displayMetrics.density
        val darkTheme = activity.resources.configuration.isUiInNightMode
        val session = activeListSession
        if (session == null || !isSessionLive(generation, host)) return
        session.catalogSpinnerRunnable?.let(mainHandler::removeCallbacks)
        session.catalogSpinnerRunnable = null

        if (forceRefresh) {
            OfficialPluginCatalogSnapshotStore.markMemoryStale()
            if (session.catalogState is CatalogUiState.Failed) {
                session.catalogState = CatalogUiState.Idle
            }
        } else if (session.catalogState is CatalogUiState.Idle) {
            OfficialPluginCatalogSnapshotStore.peekMemory()?.let { cached ->
                session.catalogState = CatalogUiState.Loaded(cached.result)
            }
        }

        catalogContainer.removeAllViews()

        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        val headerTitleCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        headerTitleCol.addView(TextView(activity).apply {
            text = lang.catalogSectionTitle
            setTextColor(activity.getColor(R.color.colorTextGray))
            textSize = 15.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }, matchWrap())
        headerTitleCol.addView(TextView(activity).apply {
            text = OfficialPluginCatalogConfig.DEFAULT_REPOSITORY
            setTextColor(activity.getColor(R.color.colorTextDark))
            textSize = 11.5f
            alpha = 0.72f
        }, matchWrap().apply { topMargin = (2 * density).toInt() })
        headerRow.addView(headerTitleCol, LinearLayout.LayoutParams(0, wrapContent, 1f))
        headerRow.addView(
            inlineActionButton(host, lang.refreshCatalogAction, DiagnosticStatusTone.INFO, darkTheme, density) {
                if (activeDownloadControl == null) {
                    renderCatalogSection(host, dialog, outerContainer, catalogContainer, generation, loadedState, forceRefresh = true)
                }
            },
            wrapWrap()
        )
        catalogContainer.addView(headerRow, matchWrap())

        fun applyCatalogUpdate(nextState: CatalogUiState, previousCatalog: com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.OfficialPluginCatalog? = null) {
            if (!isSessionLive(generation, host)) return
            session.catalogSpinnerRunnable?.let(mainHandler::removeCallbacks)
            session.catalogSpinnerRunnable = null
            if (previousCatalog != null && nextState is CatalogUiState.Loaded && nextState.result.catalog == previousCatalog) {
                session.catalogState = nextState
                return
            }
            session.catalogState = nextState
            if (session.deferRenderUntilExpanded?.invoke() == true) {
                session.pendingCatalogRerender = true
                return
            }
            val latestLoaded = session.lastCatalogLoadedState ?: loadedState
            val targetContainer = session.catalogContainerRef?.get() ?: catalogContainer
            renderCatalogSection(host, dialog, outerContainer, targetContainer, generation, latestLoaded, forceRefresh = false)
        }

        when (val cState = session.catalogState) {
            CatalogUiState.Idle -> {
                session.catalogState = CatalogUiState.Loading
                val delayedSpinner = Runnable {
                    val active = activeListSession?.takeIf { it.generation == generation } ?: return@Runnable
                    active.catalogSpinnerRunnable = null
                    if (!isSessionLive(generation, host) || active.catalogState !is CatalogUiState.Loading) return@Runnable
                    val targetContainer = active.catalogContainerRef?.get() ?: catalogContainer
                    if (targetContainer.childCount <= 1) {
                        renderCatalogLoadingCard(host, targetContainer, lang, density)
                        host.stylePreparedSkinControls(targetContainer)
                        host.notifyPreparedSkinPositionChanged()
                    }
                }
                session.catalogSpinnerRunnable = delayedSpinner
                mainHandler.postDelayed(delayedSpinner, LOADING_SPINNER_DELAY_MS)
                loadOfficialCatalogWithSnapshotAsync(
                    appContext = appContext,
                    generation = generation,
                    onDiskSnapshot = { diskResult ->
                        applyCatalogUpdate(CatalogUiState.Loaded(diskResult))
                    },
                    onNetworkComplete = { result, diskBaseline ->
                        if (!isSessionLive(generation, host)) return@loadOfficialCatalogWithSnapshotAsync
                        result.fold(
                            onSuccess = { fetched ->
                                applyCatalogUpdate(CatalogUiState.Loaded(fetched), previousCatalog = diskBaseline?.catalog)
                            },
                            onFailure = { err ->
                                // 已有盘快照时离线/联网失败保持静默降级，不覆盖已展示目录。
                                if (diskBaseline == null && session.catalogState !is CatalogUiState.Loaded) {
                                    applyCatalogUpdate(CatalogUiState.Failed(err.message ?: err.javaClass.simpleName))
                                }
                            }
                        )
                    }
                )
            }
            CatalogUiState.Loading -> {
                renderCatalogLoadingCard(host, catalogContainer, lang, density)
            }
            is CatalogUiState.Failed -> {
                val errCard = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    clipChildren = false
                    clipToPadding = false
                    val p = (14 * density).toInt()
                    setPadding(p, p, p, p)
                    background = host.skinCardBackground(host.monetColors.surfaceVariant, 15f)
                    activity.enablePassiveElasticCard(this, 15f)
                    addView(TextView(activity).apply {
                        text = lang.catalogFetchFailedBody
                        setTextColor(activity.getColor(R.color.colorTextDark))
                        textSize = 12.5f
                        alpha = 0.85f
                        setLineSpacing(2 * density, 1f)
                    }, matchWrap())
                    val retryRow = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.END
                        clipChildren = false
                        clipToPadding = false
                    }
                    retryRow.addView(
                        inlineActionButton(host, lang.retryAction, DiagnosticStatusTone.INFO, darkTheme, density) {
                            renderCatalogSection(host, dialog, outerContainer, catalogContainer, generation, loadedState, forceRefresh = true)
                        },
                        wrapWrap()
                    )
                    addView(retryRow, matchWrap().apply { topMargin = (8 * density).toInt() })
                }
                catalogContainer.addView(errCard, matchWrap().apply { topMargin = (8 * density).toInt() })
            }
            is CatalogUiState.Loaded -> {
                val catalog = cState.result.catalog
                if (catalog.plugins.isEmpty()) {
                    catalogContainer.addView(
                        buildNoticeBanner(activity, lang.catalogEmpty, DiagnosticStatusTone.INFO, darkTheme, density),
                        matchWrap().apply { topMargin = (8 * density).toInt() }
                    )
                } else {
                    val installedById = loadedState.items.associateBy { it.entry.pluginId }
                    val runtimeAbi = ModuleNativeLoader.runtimeAbi()
                    val hostVersionCode = resolveHostVersionCode(appContext)
                    val locales = activity.resources.configuration.locales
                    val locale = if (locales.isEmpty) Locale.getDefault() else locales[0]
                    val highlightId = session.highlightPluginId
                    val entries = if (highlightId != null) {
                        catalog.plugins.sortedByDescending { it.pluginId == highlightId }
                    } else {
                        catalog.plugins
                    }
                    entries.forEach { entry ->
                        catalogContainer.addView(
                            buildRemoteCatalogCard(
                                host = host,
                                dialog = dialog,
                                outerContainer = outerContainer,
                                catalogContainer = catalogContainer,
                                generation = generation,
                                loadedState = loadedState,
                                session = session,
                                entry = entry,
                                installedItem = installedById[entry.pluginId],
                                runtimeAbi = runtimeAbi,
                                hostVersionCode = hostVersionCode,
                                locale = locale,
                                lang = lang,
                                density = density,
                                darkTheme = darkTheme
                            ),
                            matchWrap().apply { topMargin = (8 * density).toInt() }
                        )
                    }
                }
                val memSnapshot = OfficialPluginCatalogSnapshotStore.peekMemory()
                val needsBackgroundRefresh = forceRefresh ||
                    !OfficialPluginCatalogSnapshotStore.isMemoryFresh(memSnapshot, SystemClock.elapsedRealtime())
                if (needsBackgroundRefresh && !session.catalogBackgroundRefreshInFlight) {
                    session.catalogBackgroundRefreshInFlight = true
                    fetchOfficialCatalogAsync(appContext, generation) { result ->
                        session.catalogBackgroundRefreshInFlight = false
                        val fetched = result.getOrNull() ?: return@fetchOfficialCatalogAsync
                        applyCatalogUpdate(CatalogUiState.Loaded(fetched), previousCatalog = catalog)
                    }
                }
            }
        }
        host.stylePreparedSkinControls(catalogContainer)
        host.notifyPreparedSkinPositionChanged()
    }

    private fun renderCatalogLoadingCard(
        host: PluginModalHost,
        catalogContainer: LinearLayout,
        lang: PluginUiStrings,
        density: Float
    ) {
        val activity = host.activity
        catalogContainer.addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            val p = (14 * density).toInt()
            setPadding(p, p, p, p)
            background = host.skinCardBackground(host.monetColors.surfaceVariant, 15f)
            activity.enablePassiveElasticCard(this, 15f)
            addView(ProgressBar(activity), LinearLayout.LayoutParams((22 * density).toInt(), (22 * density).toInt()))
            addView(TextView(activity).apply {
                text = lang.catalogLoading
                setTextColor(activity.getColor(R.color.colorTextDark))
                textSize = 13f
                alpha = 0.82f
            }, LinearLayout.LayoutParams(0, wrapContent, 1f).apply { marginStart = (10 * density).toInt() })
        }, matchWrap().apply { topMargin = (8 * density).toInt() })
    }

    private fun buildRemoteCatalogCard(
        host: PluginModalHost,
        dialog: Dialog?,
        outerContainer: View?,
        catalogContainer: LinearLayout,
        generation: Long,
        loadedState: LoadedPluginCatalogState,
        session: ActiveListSession,
        entry: OfficialPluginCatalogEntry,
        installedItem: PluginDisplayItem?,
        runtimeAbi: String?,
        hostVersionCode: Long,
        locale: Locale,
        lang: PluginUiStrings,
        density: Float,
        darkTheme: Boolean
    ): View {
        val activity = host.activity
        val installedVer = installedItem?.entry?.versionCode
        val abiSupported = entry.supportsAbi(runtimeAbi)
        val hostCompatible = entry.isHostCompatible(hostVersionCode, PluginApiVersion.CURRENT_API_LEVEL)
        val isDownloadingThis = session.downloadingPluginId == entry.pluginId
        val isAnyDownloading = session.downloadingPluginId != null

        return LinearLayout(activity).apply {
            session.catalogCardRefs[entry.pluginId] = WeakReference(this)
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            val p = (14 * density).toInt()
            setPadding(p, p, p, p)
            background = host.skinCardBackground(host.monetColors.surfaceVariant, 15f)
            activity.enablePassiveElasticCard(this, 15f)

            addView(TextView(activity).apply {
                text = entry.localizedDisplayName(locale)
                setTextColor(activity.getColor(R.color.colorTextGray))
                textSize = 15f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }, matchWrap())

            addView(TextView(activity).apply {
                text = "${entry.pluginId} · v${entry.versionName} (${entry.versionCode}) · ${formatBytes(entry.sizeBytes)}"
                setTextColor(activity.getColor(R.color.colorTextDark))
                textSize = 12f
                alpha = 0.78f
            }, matchWrap().apply { topMargin = (2 * density).toInt() })

            val summary = entry.localizedSummary(locale)
            if (summary.isNotEmpty()) {
                addView(TextView(activity).apply {
                    text = summary
                    setTextColor(activity.getColor(R.color.colorTextDark))
                    textSize = 12.5f
                    alpha = 0.85f
                    setLineSpacing(2 * density, 1f)
                }, matchWrap().apply { topMargin = (6 * density).toInt() })
            }

            val badges = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                clipChildren = false
                clipToPadding = false
            }
            val abiLabel = if (entry.supportedAbis.isEmpty()) "Universal" else entry.supportedAbis.joinToString("/")
            badges.addView(
                statusChip(
                    host = host,
                    text = abiLabel,
                    tone = if (abiSupported) DiagnosticStatusTone.INFO else DiagnosticStatusTone.ACTION_REQUIRED,
                    darkTheme = darkTheme,
                    density = density
                ),
                wrapWrap()
            )
            val (stateChipText, stateChipTone) = when {
                !abiSupported -> lang.catalogAbiMismatch(runtimeAbi ?: "-") to DiagnosticStatusTone.ACTION_REQUIRED
                !hostCompatible -> lang.catalogIncompatibleHost to DiagnosticStatusTone.ACTION_REQUIRED
                installedVer != null && installedVer >= entry.versionCode -> lang.catalogUpToDateChip to DiagnosticStatusTone.OK
                installedVer != null -> lang.catalogUpdateChip(installedItem.entry.versionName, entry.versionName) to DiagnosticStatusTone.ATTENTION
                else -> lang.catalogAvailableChip to DiagnosticStatusTone.INFO
            }
            badges.addView(
                statusChip(host, stateChipText, stateChipTone, darkTheme, density),
                wrapWrap().apply { marginStart = (6 * density).toInt() }
            )
            addView(badges, matchWrap().apply { topMargin = (8 * density).toInt() })

            if (isDownloadingThis) {
                val total = session.downloadTotalBytes.coerceAtLeast(entry.sizeBytes)
                val received = session.downloadReceivedBytes.coerceIn(0L, total)
                val pct = ((received * 100L) / total).toInt().coerceIn(0, 100)
                addView(
                    ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
                        max = 100
                        progress = pct
                    },
                    matchWrap().apply { topMargin = (8 * density).toInt() }
                )
                val progRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    clipChildren = false
                    clipToPadding = false
                }
                progRow.addView(TextView(activity).apply {
                    text = "${formatBytes(received)} / ${formatBytes(total)} ($pct%)"
                    setTextColor(activity.getColor(R.color.colorTextDark))
                    textSize = 12f
                    alpha = 0.82f
                }, LinearLayout.LayoutParams(0, wrapContent, 1f))
                progRow.addView(
                    inlineActionButton(host, lang.cancelDownloadAction, DiagnosticStatusTone.ACTION_REQUIRED, darkTheme, density) {
                        cancelActiveDownload()
                        renderCatalogSection(host, dialog, outerContainer, catalogContainer, generation, loadedState, forceRefresh = false)
                    },
                    wrapWrap()
                )
                addView(progRow, matchWrap().apply { topMargin = (4 * density).toInt() })
            } else if (abiSupported && hostCompatible && (installedVer == null || installedVer < entry.versionCode)) {
                val actionLabel = if (installedVer == null) {
                    lang.catalogDownloadInstallAction
                } else {
                    lang.catalogUpdateInstallAction(entry.versionName)
                }
                val actionRow = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.END
                    clipChildren = false
                    clipToPadding = false
                }
                actionRow.addView(
                    inlineActionButton(host, actionLabel, DiagnosticStatusTone.INFO, darkTheme, density) { btn ->
                        if (isAnyDownloading) {
                            Toast.makeText(activity, lang.downloadBusyToast, Toast.LENGTH_SHORT).show()
                        } else {
                            btn.isEnabled = false
                            startCatalogDownload(
                                host = host,
                                dialog = dialog,
                                outerContainer = outerContainer,
                                catalogContainer = catalogContainer,
                                generation = generation,
                                loadedState = loadedState,
                                session = session,
                                entry = entry
                            )
                        }
                    },
                    wrapWrap()
                )
                addView(actionRow, matchWrap().apply { topMargin = (8 * density).toInt() })
            }
        }
    }

    private fun loadOfficialCatalogWithSnapshotAsync(
        appContext: Context,
        generation: Long,
        onDiskSnapshot: (CatalogFetchResult) -> Unit,
        onNetworkComplete: (Result<CatalogFetchResult>, CatalogFetchResult?) -> Unit
    ) {
        runCatching {
            catalogWorker.execute {
                val cacheFile = OfficialPluginCatalogSnapshotStore.snapshotFile(appContext.cacheDir)
                val cached = OfficialPluginCatalogSnapshotStore.peekMemory()
                    ?: OfficialPluginCatalogSnapshotStore.readDiskSnapshot(
                        cacheFile = cacheFile,
                        nowElapsedMs = SystemClock.elapsedRealtime(),
                        nowEpochMs = System.currentTimeMillis()
                    )
                val baseline = cached?.result
                if (baseline != null) {
                    mainHandler.post {
                        if (sessionGeneration.get() == generation) {
                            onDiskSnapshot(baseline)
                        }
                    }
                }
                if (cached != null && OfficialPluginCatalogSnapshotStore.isMemoryFresh(cached, SystemClock.elapsedRealtime())) {
                    return@execute
                }
                val result = runCatching {
                    val fetched = OfficialPluginCatalogClient().fetchCatalog()
                    OfficialPluginCatalogSnapshotStore.recordNetworkResult(
                        cacheFile = cacheFile,
                        result = fetched,
                        nowElapsedMs = SystemClock.elapsedRealtime(),
                        nowEpochMs = System.currentTimeMillis()
                    )
                    fetched
                }
                mainHandler.post {
                    if (sessionGeneration.get() == generation) {
                        onNetworkComplete(result, baseline)
                    }
                }
            }
        }.onFailure { err ->
            mainHandler.post {
                if (sessionGeneration.get() == generation) {
                    onNetworkComplete(Result.failure(err), null)
                }
            }
        }
    }

    private fun fetchOfficialCatalogAsync(
        appContext: Context,
        generation: Long,
        callback: (Result<CatalogFetchResult>) -> Unit
    ) {
        runCatching {
            catalogWorker.execute {
                val cacheFile = OfficialPluginCatalogSnapshotStore.snapshotFile(appContext.cacheDir)
                val result = runCatching {
                    val fetched = OfficialPluginCatalogClient().fetchCatalog()
                    OfficialPluginCatalogSnapshotStore.recordNetworkResult(
                        cacheFile = cacheFile,
                        result = fetched,
                        nowElapsedMs = SystemClock.elapsedRealtime(),
                        nowEpochMs = System.currentTimeMillis()
                    )
                    fetched
                }
                mainHandler.post {
                    if (sessionGeneration.get() == generation) {
                        callback(result)
                    }
                }
            }
        }.onFailure { err ->
            mainHandler.post { callback(Result.failure(err)) }
        }
    }

    private fun startCatalogDownload(
        host: PluginModalHost,
        dialog: Dialog?,
        outerContainer: View?,
        catalogContainer: LinearLayout,
        generation: Long,
        loadedState: LoadedPluginCatalogState,
        session: ActiveListSession,
        entry: OfficialPluginCatalogEntry
    ) {
        val activity = host.activity
        val appContext = activity.applicationContext ?: activity
        val lang = uiLang(activity)
        val control = PluginDownloadControl()
        activeDownloadControl = control
        session.downloadingPluginId = entry.pluginId
        session.downloadReceivedBytes = 0L
        session.downloadTotalBytes = entry.sizeBytes
        renderCatalogSection(host, dialog, outerContainer, catalogContainer, generation, loadedState, forceRefresh = false)

        runCatching {
            downloadWorker.execute {
                var downloadedFile: File? = null
                try {
                    val stagingDir = File(appContext.cacheDir, "bilp_download")
                    var lastReportBytes = 0L
                    var lastReportTimeMs = 0L
                    downloadedFile = PluginPackageDownloader().download(
                        entry = entry,
                        stagingDir = stagingDir,
                        control = control
                    ) { received, total ->
                        val nowMs = System.currentTimeMillis()
                        if (received == total ||
                            received - lastReportBytes >= 256L * 1024L ||
                            nowMs - lastReportTimeMs >= 250L
                        ) {
                            lastReportBytes = received
                            lastReportTimeMs = nowMs
                            mainHandler.post {
                                if (isSessionLive(generation, host) &&
                                    session.downloadingPluginId == entry.pluginId
                                ) {
                                    session.downloadReceivedBytes = received
                                    session.downloadTotalBytes = total
                                    renderCatalogSection(host, dialog, outerContainer, catalogContainer, generation, loadedState, forceRefresh = false)
                                }
                            }
                        }
                    }

                    val officialRepo = PluginRepository.fromContext(appContext, allowExternalSelfSigned = false)
                    val hostVersionCode = resolveHostVersionCode(appContext)
                    val preview = PluginInstallPreviewCoordinator.inspectPackageFile(
                        packageFile = downloadedFile,
                        hostVersionCode = hostVersionCode,
                        repo = officialRepo,
                        allowExternalSelfSigned = false
                    ).getOrThrow()

                    check(preview.trustOrigin == PluginTrustOrigin.OFFICIAL_SIGNED) {
                        "official_signature_required"
                    }
                    check(preview.pluginId == entry.pluginId && preview.versionCode == entry.versionCode) {
                        "catalog_manifest_mismatch"
                    }
                    check(preview.packageSha256.equals(entry.sha256, ignoreCase = true)) {
                        "catalog_digest_mismatch"
                    }

                    val verifiedFile = downloadedFile
                    downloadedFile = null
                    mainHandler.post {
                        if (activeDownloadControl === control) activeDownloadControl = null
                        session.downloadingPluginId = null
                        if (!isSessionLive(generation, host)) {
                            cleanupTempFile(verifiedFile)
                            return@post
                        }
                        presentPreviewAndCommit(
                            host = host,
                            packageFile = verifiedFile,
                            preview = preview,
                            sourceLabel = lang.sourceOfficialRepo,
                            allowExternalSelfSigned = false,
                            diagnosticsSnapshot = session.latestDiagnostics,
                            anchor = session.catalogCardRefs[entry.pluginId]?.get()
                        )
                    }
                } catch (err: Throwable) {
                    cleanupTempFile(downloadedFile)
                    val wasCancelled = control.isCancelled() || (err as? PluginDownloadFailure)?.code == "cancelled"
                    mainHandler.post {
                        if (activeDownloadControl === control) activeDownloadControl = null
                        session.downloadingPluginId = null
                        session.downloadReceivedBytes = 0L
                        session.downloadTotalBytes = 0L
                        if (sessionGeneration.get() == generation && !activity.isFinishing && !activity.isDestroyed) {
                            if (isSessionLive(generation, host)) {
                                renderCatalogSection(host, dialog, outerContainer, catalogContainer, generation, loadedState, forceRefresh = false)
                            }
                            val msg = if (wasCancelled) lang.downloadCancelledToast else formatVerifyError(lang, err)
                            Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }.onFailure { err ->
            if (activeDownloadControl === control) activeDownloadControl = null
            session.downloadingPluginId = null
            Toast.makeText(activity, formatVerifyError(lang, err), Toast.LENGTH_LONG).show()
            renderCatalogSection(host, dialog, outerContainer, catalogContainer, generation, loadedState, forceRefresh = false)
        }
    }

    private fun cleanupTempFile(file: File?) {
        if (file == null) return
        runCatching { Files.deleteIfExists(file.toPath()) }
    }

    private fun formatVerifyError(lang: PluginUiStrings, err: Throwable?): String = when (err) {
        is BilpVerifyException -> "${lang.importVerifyFailedPrefix}${lang.quarantineReason(err.reason)}"
        is PluginDownloadFailure -> "${lang.downloadFailedPrefix}${err.code}"
        else -> "${lang.importVerifyFailedPrefix}${err?.message ?: err?.javaClass?.simpleName ?: "unknown"}"
    }

    private fun formatBytes(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 0.1) String.format(Locale.US, "%.1f MB", mb)
        else String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    }

    internal fun exportOriginalPackageAsync(
        context: Context,
        pluginId: String,
        destFile: File,
        callback: (Result<File>) -> Unit
    ) {
        val appContext = context.applicationContext ?: context
        runCatching {
            ioWorker.execute {
                val repo = PluginRepository.fromContext(appContext)
                val res = PluginBackupManager.exportOriginalBilp(repo, pluginId, destFile)
                mainHandler.post { callback(res) }
            }
        }.onFailure { err ->
            mainHandler.post { callback(Result.failure(err)) }
        }
    }

    internal fun exportBackupArchiveAsync(
        context: Context,
        destFile: File,
        pluginIds: Set<String>? = null,
        callback: (Result<PluginBackupManifest>) -> Unit
    ) {
        val appContext = context.applicationContext ?: context
        runCatching {
            ioWorker.execute {
                com.Bilibili_Innocent_Lab.xposedmodule.plugin.settings.ensureLegacyPluginSettingsMigrated(appContext)
                val repo = PluginRepository.fromContext(appContext, allowExternalSelfSigned = true)
                val store = PluginSettingsStore(
                    SharedPreferencesPluginPreferenceBackend(
                        appContext.getSharedPreferences(PluginPayloadProvider.SETTINGS_PREFS_NAME, Context.MODE_PRIVATE)
                    )
                )
                val res = PluginBackupManager.exportBackupArchive(
                    repo = repo,
                    settingsStore = store,
                    destFile = destFile,
                    pluginIds = pluginIds,
                    hostVersionCode = resolveHostVersionCode(appContext)
                )
                mainHandler.post { callback(res) }
            }
        }.onFailure { err ->
            mainHandler.post { callback(Result.failure(err)) }
        }
    }

    internal fun inspectBackupArchiveAsync(
        archiveFile: File,
        callback: (Result<PluginBackupInspection>) -> Unit
    ) {
        runCatching {
            ioWorker.execute {
                val res = PluginBackupManager.inspectBackupArchive(archiveFile)
                mainHandler.post { callback(res) }
            }
        }.onFailure { err ->
            mainHandler.post { callback(Result.failure(err)) }
        }
    }

    internal fun restoreBackupArchiveAsync(
        context: Context,
        archiveFile: File,
        allowExternalSelfSigned: Boolean = true,
        callback: (Result<PluginBackupRestoreReport>) -> Unit
    ) {
        val appContext = context.applicationContext ?: context
        runCatching {
            ioWorker.execute {
                com.Bilibili_Innocent_Lab.xposedmodule.plugin.settings.ensureLegacyPluginSettingsMigrated(appContext)
                val base = appContext.noBackupFilesDir ?: appContext.filesDir
                val repo = PluginRepository(
                    rootDir = File(base, "bilab_plugins"),
                    allowExternalSelfSigned = allowExternalSelfSigned
                )
                val store = PluginSettingsStore(
                    SharedPreferencesPluginPreferenceBackend(
                        appContext.getSharedPreferences(PluginPayloadProvider.SETTINGS_PREFS_NAME, Context.MODE_PRIVATE)
                    )
                )
                val res = PluginBackupManager.restoreBackupArchive(
                    archiveFile = archiveFile,
                    repo = repo,
                    settingsStore = store,
                    hostVersionCode = resolveHostVersionCode(appContext)
                )
                if (res.isSuccess) {
                    val restoredRife = res.getOrNull()?.items?.any {
                        it.pluginId == OFFICIAL_RIFE_PLUGIN_ID &&
                            (it.status == BackupRestorePluginStatus.RESTORED_DISABLED ||
                                it.status == BackupRestorePluginStatus.KEPT_EXISTING_SETTINGS_RESTORED)
                    } == true
                    if (restoredRife) {
                        MediaPluginUiStatus.clearLocalFramePluginBridge(OFFICIAL_RIFE_PLUGIN_ID)
                    }
                    syncRemotePluginDigest(appContext, repo)
                    invalidateSnapshots(clearPackageInspection = true, changedPluginId = null)
                }
                mainHandler.post { callback(res) }
            }
        }.onFailure { err ->
            mainHandler.post { callback(Result.failure(err)) }
        }
    }

    private fun openSettingsDialog(
        host: PluginModalHost,
        item: PluginDisplayItem,
        schema: PluginSettingSchema,
        listGeneration: Long,
        anchor: View,
        parentDialog: Dialog?,
        parentContainer: View?
    ) {
        if (!isSessionLive(listGeneration, host) || host.currentActiveDialog() !== parentDialog) return
        val request = settingsDialogGeneration.incrementAndGet()
        val activity = host.activity
        val appContext = activity.applicationContext ?: activity
        ioWorker.execute {
            val controls = runCatching {
                com.Bilibili_Innocent_Lab.xposedmodule.plugin.settings.ensureLegacyPluginSettingsMigrated(appContext)
                val store = PluginSettingsStore(
                    SharedPreferencesPluginPreferenceBackend(
                        appContext.getSharedPreferences(PluginPayloadProvider.SETTINGS_PREFS_NAME, Context.MODE_PRIVATE)
                    )
                )
                DeclarativePluginSettingsRenderer.render(schema, store)
            }
            mainHandler.post {
                if (settingsDialogGeneration.get() != request || !isSessionLive(listGeneration, host) ||
                    host.currentActiveDialog() !== parentDialog || !anchor.isAttachedToWindow || !anchor.isShown
                ) return@post
                val fields = controls.getOrElse {
                    Toast.makeText(activity, uiLang(activity).settingsLoadFailed, Toast.LENGTH_SHORT).show()
                    return@post
                }
                val cover = if (parentDialog == null) null else {
                    ModalPresenter.surfaceBounds(parentDialog, parentContainer ?: return@post) ?: return@post
                }
                showSettingsDialog(host, item, fields, anchor, parentDialog, cover)
            }
        }
    }

    private fun showSettingsDialog(
        host: PluginModalHost,
        item: PluginDisplayItem,
        controls: List<DeclarativeSettingControl>,
        anchor: View,
        parentDialog: Dialog?,
        coverBounds: SettingsBackupMotionRect?
    ) {
        val activity = host.activity
        val lang = uiLang(activity)
        val density = activity.resources.displayMetrics.density
        val darkTheme = activity.resources.configuration.isUiInNightMode
        val dialog = Dialog(activity)
        val container = createModalContainer(host, density)

        container.addView(TextView(activity).apply {
            text = "${item.displayName} · ${lang.settingsTitleSuffix}"
            setTextColor(activity.getColor(R.color.colorTextGray))
            textSize = 18.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }, matchWrap())

        container.addView(TextView(activity).apply {
            text = item.entry.pluginId
            setTextColor(activity.getColor(R.color.colorTextDark))
            textSize = 12f
            alpha = 0.72f
        }, matchWrap().apply { topMargin = (2 * density).toInt() })

        val fieldsContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        val sliders = mutableListOf<LumenSlider>()
        if (controls.isEmpty()) {
            fieldsContainer.addView(TextView(activity).apply {
                text = lang.noSettingsFields
                setTextColor(activity.getColor(R.color.colorTextDark))
                textSize = 14f
            }, matchWrap())
        } else {
            controls.forEachIndexed { index, control ->
                fieldsContainer.addView(
                    renderDeclarativeControl(host, control, lang, density, darkTheme, sliders::add),
                    matchWrap().apply { if (index > 0) topMargin = (10 * density).toInt() }
                )
            }
        }
        val scrollMaxH = AdaptiveWindowLayout.modalScrollMaxHeightPx(
            activity.usableWindowSizePx().second,
            density,
            capDp = 450,
            windowFraction = 0.56f,
            minFloorDp = 150
        )
        // The decorated inline page owns the four corners. Lumen clips this surface around the scroll host.
        val scrollSurface = FrameLayout(activity).apply {
            background = RecipeDrawable.forView(this, transparent14Recipe)
            val inset = (4 * density).toInt()
            setPadding(inset, inset, inset, inset)
            clipChildren = false
            clipToPadding = false
            addView(MaxHeightScrollView(activity, scrollMaxH).apply {
                overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                clipChildren = false
                clipToPadding = false
                addView(fieldsContainer, ViewGroup.LayoutParams(matchParent, wrapContent))
            }, FrameLayout.LayoutParams(matchParent, wrapContent))
        }
        container.addView(scrollSurface, matchWrap().apply { topMargin = (12 * density).toInt() })
        if (coverBounds != null) {
            container.addView(View(activity), LinearLayout.LayoutParams(matchParent, 0, 1f))
        }

        val closeSettings = { dismissModal(host, dialog, container) }
        val buttonRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            addView(modalButton(host, lang.doneAction, filled = true, onClick = closeSettings), wrapWrap())
        }
        container.addView(buttonRow, matchWrap().apply { topMargin = (16 * density).toInt() })

        host.onActiveDialogChanged(dialog)
        host.presentModal(
            dialog = dialog,
            container = container,
            anchor = anchor,
            coverBounds = coverBounds,
            onDismissCleanup = {
                sliders.forEach(LumenSlider::dispose)
                sliders.clear()
                val active = host.currentActiveDialog()
                if (active === dialog || active === parentDialog) {
                    host.onActiveDialogChanged(parentDialog?.takeIf(Dialog::isShowing))
                }
            },
            onRequestDismiss = closeSettings
        )
    }

    private fun renderDeclarativeControl(
        host: PluginModalHost,
        control: DeclarativeSettingControl,
        lang: PluginUiStrings,
        density: Float,
        darkTheme: Boolean,
        onSliderCreated: (LumenSlider) -> Unit = {}
    ): View {
        val activity = host.activity
        val errorColor = DiagnosticStatusPalette.color(DiagnosticStatusTone.ACTION_REQUIRED, darkTheme)
        val savedColor = DiagnosticStatusPalette.color(DiagnosticStatusTone.OK, darkTheme)

        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            val p = (14 * density).toInt()
            setPadding(p, p, p, p)
            background = host.skinCardBackground(host.monetColors.surfaceVariant, 14f)
            activity.enablePassiveElasticCard(this, 14f)

            val errorView = TextView(activity).apply {
                setTextColor(errorColor)
                textSize = 12f
                visibility = View.GONE
            }
            val savedView = TextView(activity).apply {
                setTextColor(savedColor)
                textSize = 11.5f
                visibility = View.GONE
            }

            fun showSaved() {
                errorView.visibility = View.GONE
                savedView.text = lang.settingApplied
                savedView.visibility = View.VISIBLE
            }

            fun showRejected(reason: String) {
                savedView.visibility = View.GONE
                errorView.text = reason
                errorView.visibility = View.VISIBLE
            }

            when (control) {
                is DeclarativeSettingControl.SwitchControl -> {
                    val row = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        clipChildren = false
                        clipToPadding = false
                    }
                    val labelCol = LinearLayout(activity).apply {
                        orientation = LinearLayout.VERTICAL
                        clipChildren = false
                        clipToPadding = false
                    }
                    addFieldHeader(activity, labelCol, control.title, control.description, density)
                    row.addView(labelCol, LinearLayout.LayoutParams(0, wrapContent, 1f).apply {
                        marginEnd = (10 * density).toInt()
                    })
                    var programmatic = false
                    var lastAccepted = control.checked
                    val sw = MaterialSwitch(activity, null).apply {
                        isChecked = control.checked
                        contentDescription = control.title
                        setOnCheckedChangeListener { btn, checked ->
                            if (programmatic) return@setOnCheckedChangeListener
                            when (val result = control.onChange(checked)) {
                                is SettingUpdateResult.Accepted -> {
                                    lastAccepted = checked
                                    showSaved()
                                }
                                is SettingUpdateResult.Rejected -> {
                                    programmatic = true
                                    btn.isChecked = lastAccepted
                                    programmatic = false
                                    showRejected(result.reason)
                                }
                            }
                        }
                    }
                    row.addView(sw, wrapWrap())
                    addView(row, matchWrap())
                }

                is DeclarativeSettingControl.SliderOrIntControl -> {
                    var currentValue = control.value
                    var programmatic = false

                    val headerRow = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        clipChildren = false
                        clipToPadding = false
                    }
                    val labelCol = LinearLayout(activity).apply {
                        orientation = LinearLayout.VERTICAL
                        clipChildren = false
                        clipToPadding = false
                    }
                    val rangeHint = if (control.min != Int.MIN_VALUE || control.max != Int.MAX_VALUE) {
                        val low = if (control.min == Int.MIN_VALUE) "−∞" else control.min.toString()
                        val high = if (control.max == Int.MAX_VALUE) "+∞" else control.max.toString()
                        " ($low..$high)"
                    } else ""
                    addFieldHeader(
                        activity,
                        labelCol,
                        control.title,
                        "${control.description}$rangeHint".trim(),
                        density
                    )
                    headerRow.addView(labelCol, LinearLayout.LayoutParams(0, wrapContent, 1f).apply {
                        marginEnd = (8 * density).toInt()
                    })
                    val valueBadge = TextView(activity).apply {
                        text = currentValue.toString()
                        setTextColor(host.monetColors.primary)
                        textSize = 14f
                        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    }
                    headerRow.addView(valueBadge, wrapWrap())
                    addView(headerRow, matchWrap())

                    val span = control.max.toLong() - control.min.toLong()
                    val useSlider = span in 1L..1000L
                    var sliderRef: LumenSlider? = null

                    val editText = EditText(activity).apply {
                        setText(currentValue.toString())
                        hint = control.defaultValue.toString()
                        contentDescription = control.title
                        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
                        imeOptions = EditorInfo.IME_ACTION_DONE
                        textSize = 14f
                        setTextColor(activity.getColor(R.color.colorTextGray))
                        setPadding((12 * density).toInt(), (8 * density).toInt(), (12 * density).toInt(), (8 * density).toInt())
                    }

                    fun submitInt(candidate: Int, syncInput: Boolean) {
                        when (val result = control.onChange(candidate)) {
                            is SettingUpdateResult.Accepted -> {
                                currentValue = candidate
                                valueBadge.text = candidate.toString()
                                programmatic = true
                                sliderRef?.setValue(candidate.toFloat(), animate = false)
                                if (syncInput) editText.setText(candidate.toString())
                                programmatic = false
                                showSaved()
                            }
                            is SettingUpdateResult.Rejected -> {
                                programmatic = true
                                sliderRef?.setValue(currentValue.toFloat(), animate = false)
                                programmatic = false
                                valueBadge.text = currentValue.toString()
                                showRejected(result.reason)
                            }
                        }
                    }

                    if (useSlider) {
                        clipChildren = false
                        clipToPadding = false
                        val bar = LumenSlider(activity).apply {
                            contentDescription = control.title
                            valueFormatter = LumenSliderValueFormatter {
                                it.roundToInt().coerceIn(control.min, control.max).toString()
                            }
                            host.configureSkinSlider(
                                slider = this,
                                range = LumenSliderRange(
                                    from = control.min.toFloat(),
                                    to = control.max.toFloat(),
                                    step = 0f
                                ),
                                value = currentValue.toFloat(),
                                options = LumenSliderOptions(
                                    shape = LumenSliderShape.CAPSULE,
                                    showTicks = false
                                )
                            )
                            setOnValueChangeListener(LumenSliderValueListener { slider, value, fromUser ->
                                if (!fromUser || programmatic) return@LumenSliderValueListener
                                val candidate = value.roundToInt().coerceIn(control.min, control.max)
                                valueBadge.text = candidate.toString()
                                programmatic = true
                                editText.setText(candidate.toString())
                                programmatic = false
                                if (!slider.isDragging) {
                                    submitInt(candidate, syncInput = true)
                                }
                            })
                            setOnSlideListener(object : LumenSliderSlideListener {
                                override fun onSlideFinished(slider: LumenSlider, value: Float) {
                                    val candidate = value.roundToInt().coerceIn(control.min, control.max)
                                    submitInt(candidate, syncInput = true)
                                }
                            })
                        }
                        sliderRef = bar
                        onSliderCreated(bar)
                        addView(bar, matchWrap().apply { topMargin = (10 * density).toInt() })
                    }

                    val inputRow = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        clipChildren = false
                        clipToPadding = false
                    }
                    fun commitEditText() {
                        val parsed = editText.text?.toString()?.trim()?.toIntOrNull()
                        if (parsed == null) {
                            showRejected(lang.invalidIntegerInput)
                        } else {
                            submitInt(parsed, syncInput = false)
                        }
                    }
                    editText.setOnEditorActionListener { _, actionId, _ ->
                        if (actionId == EditorInfo.IME_ACTION_DONE) {
                            commitEditText()
                            true
                        } else {
                            false
                        }
                    }
                    inputRow.addView(editText, LinearLayout.LayoutParams(0, wrapContent, 1f).apply {
                        marginEnd = (8 * density).toInt()
                    })
                    inputRow.addView(
                        inlineActionButton(host, lang.applyAction, DiagnosticStatusTone.INFO, darkTheme, density) {
                            commitEditText()
                        },
                        wrapWrap()
                    )
                    addView(inputRow, matchWrap().apply { topMargin = (8 * density).toInt() })
                }

                is DeclarativeSettingControl.TextInputControl -> {
                    addFieldHeader(activity, this, control.title, control.description, density)

                    val counterView = TextView(activity).apply {
                        text = "${control.text.length}/${control.maxLength}"
                        setTextColor(activity.getColor(R.color.colorTextDark))
                        textSize = 11.5f
                        alpha = 0.72f
                    }
                    addView(counterView, wrapWrap().apply { topMargin = (4 * density).toInt() })

                    val editText = EditText(activity).apply {
                        setText(control.text)
                        hint = control.defaultValue.ifBlank { control.title }
                        contentDescription = control.title
                        imeOptions = EditorInfo.IME_ACTION_DONE
                        maxLines = 4
                        textSize = 14f
                        setTextColor(activity.getColor(R.color.colorTextGray))
                        setPadding((12 * density).toInt(), (10 * density).toInt(), (12 * density).toInt(), (10 * density).toInt())
                    }
                    editText.addTextChangedListener(object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                        override fun afterTextChanged(s: Editable?) {
                            val len = s?.length ?: 0
                            counterView.text = "$len/${control.maxLength}"
                            counterView.setTextColor(
                                if (len > control.maxLength) errorColor else activity.getColor(R.color.colorTextDark)
                            )
                        }
                    })

                    fun commitText() {
                        val value = editText.text?.toString().orEmpty()
                        when (val result = control.onChange(value)) {
                            is SettingUpdateResult.Accepted -> showSaved()
                            is SettingUpdateResult.Rejected -> showRejected(result.reason)
                        }
                    }
                    editText.setOnEditorActionListener { _, actionId, _ ->
                        if (actionId == EditorInfo.IME_ACTION_DONE) {
                            commitText()
                            true
                        } else {
                            false
                        }
                    }

                    addView(editText, matchWrap().apply { topMargin = (6 * density).toInt() })
                    val btnRow = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.END
                        clipChildren = false
                        clipToPadding = false
                    }
                    btnRow.addView(
                        inlineActionButton(host, lang.applyAction, DiagnosticStatusTone.INFO, darkTheme, density) {
                            commitText()
                        },
                        wrapWrap()
                    )
                    addView(btnRow, matchWrap().apply { topMargin = (8 * density).toInt() })
                }

                is DeclarativeSettingControl.EnumSelectorControl -> {
                    addFieldHeader(activity, this, control.title, control.description, density)

                    var currentOption = control.selectedOption
                    var programmatic = false
                    val idToOption = LinkedHashMap<Int, String>(control.options.size)
                    val optionToId = LinkedHashMap<String, Int>(control.options.size)

                    val radioGroup = RadioGroup(activity).apply {
                        orientation = RadioGroup.VERTICAL
                        clipChildren = false
                        clipToPadding = false
                    }
                    control.options.forEach { option ->
                        val id = View.generateViewId()
                        idToOption[id] = option
                        optionToId[option] = id
                        val radio = RadioButton(activity).apply {
                            this.id = id
                            text = option
                            textSize = 14f
                            setTextColor(activity.getColor(R.color.colorTextGray))
                            buttonTintList = ColorStateList.valueOf(host.monetColors.primary)
                            setPadding((6 * density).toInt(), (6 * density).toInt(), (6 * density).toInt(), (6 * density).toInt())
                        }
                        radioGroup.addView(radio, matchWrap())
                    }
                    optionToId[currentOption]?.let { radioGroup.check(it) }
                    radioGroup.setOnCheckedChangeListener { group, checkedId ->
                        if (programmatic) return@setOnCheckedChangeListener
                        val chosen = idToOption[checkedId] ?: return@setOnCheckedChangeListener
                        when (val result = control.onChange(chosen)) {
                            is SettingUpdateResult.Accepted -> {
                                currentOption = chosen
                                showSaved()
                            }
                            is SettingUpdateResult.Rejected -> {
                                programmatic = true
                                optionToId[currentOption]?.let { group.check(it) }
                                programmatic = false
                                showRejected(result.reason)
                            }
                        }
                    }
                    addView(radioGroup, matchWrap().apply { topMargin = (6 * density).toInt() })
                }
            }

            addView(errorView, matchWrap().apply { topMargin = (6 * density).toInt() })
            addView(savedView, matchWrap().apply { topMargin = (6 * density).toInt() })
        }
    }

    private fun addFieldHeader(
        context: Context,
        target: LinearLayout,
        title: String,
        description: String,
        density: Float
    ) {
        target.addView(TextView(context).apply {
            text = title
            setTextColor(context.getColor(R.color.colorTextGray))
            textSize = 14.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }, matchWrap())
        if (description.isNotBlank()) {
            target.addView(TextView(context).apply {
                text = description
                setTextColor(context.getColor(R.color.colorTextDark))
                textSize = 12.5f
                alpha = 0.78f
                setLineSpacing(2 * density, 1f)
            }, matchWrap().apply { topMargin = (3 * density).toInt() })
        }
    }

    private fun resolveStatusLabelAndTone(
        entry: PluginIndexEntry,
        runtime: PluginDiagnosticEntry?,
        quarantined: Boolean,
        lang: PluginUiStrings
    ): Pair<String, DiagnosticStatusTone> {
        if (quarantined) {
            return lang.statusQuarantined to DiagnosticStatusTone.ACTION_REQUIRED
        }
        return when (runtime?.status) {
            PluginRuntimeStatus.ACTIVE -> lang.statusActive to DiagnosticStatusTone.OK
            PluginRuntimeStatus.UNLOADED -> lang.statusUnloaded to DiagnosticStatusTone.ATTENTION
            PluginRuntimeStatus.DISABLED -> lang.statusDisabled to DiagnosticStatusTone.UNKNOWN
            PluginRuntimeStatus.QUARANTINED -> lang.statusQuarantined to DiagnosticStatusTone.ACTION_REQUIRED
            null -> if (entry.enabled) {
                lang.statusEnabledOffline to DiagnosticStatusTone.INFO
            } else {
                lang.statusDisabled to DiagnosticStatusTone.UNKNOWN
            }
        }
    }

    private fun inspectInstalledPackage(
        packageFile: File?,
        entry: PluginIndexEntry,
        hostVersionCode: Long
    ): InspectedPluginPackage {
        if (packageFile == null || !SecurePayloadStore.isSafeRegularFile(packageFile)) {
            return InspectedPluginPackage(entry.pluginId, settingsSchema = null, schemaRejected = false)
        }
        return PluginManagerSnapshotCache.getOrInspectPackage(
            packageFile = packageFile,
            packageSha256 = entry.packageSha256,
            hostVersionCode = hostVersionCode
        ) {
            val digestOk = runCatching {
                Files.newInputStream(packageFile.toPath(), NOFOLLOW_LINKS).use { input ->
                    SecurePayloadStore.digestStream(input, maxBytes = BilpPackageBudgets.MAX_V2_PACKAGE_BYTES)
                        .sha256 == entry.packageSha256
                }
            }.getOrDefault(false)
            if (!digestOk) {
                return@getOrInspectPackage InspectedPluginPackage(entry.pluginId, settingsSchema = null, schemaRejected = true)
            }

            try {
                val verified = BilpPackageVerifier.verify(
                    packageFile = packageFile,
                    hostVersionCode = hostVersionCode,
                    allowExternalSelfSigned = true
                )
                InspectedPluginPackage(
                    displayName = verified.manifest.displayName,
                    settingsSchema = verified.settingsSchema,
                    schemaRejected = false
                )
            } catch (err: BilpVerifyException) {
                val compatMismatch = err.reason == PluginQuarantineReason.HOST_VERSION_INCOMPATIBLE ||
                    err.reason == PluginQuarantineReason.API_LEVEL_INCOMPATIBLE
                if (!compatMismatch) {
                    InspectedPluginPackage(entry.pluginId, settingsSchema = null, schemaRejected = true)
                } else {
                    inspectJsonEntriesSafely(packageFile, entry.pluginId)
                }
            } catch (_: RuntimeException) {
                InspectedPluginPackage(entry.pluginId, settingsSchema = null, schemaRejected = true)
            }
        }
    }

    private fun inspectJsonEntriesSafely(packageFile: File, expectedPluginId: String): InspectedPluginPackage {
        val verifiedEntries = ArchiveVerifier.verifyZip(packageFile, SAFE_JSON_INSPECT_LIMITS).getOrNull()
            ?: return InspectedPluginPackage(expectedPluginId, settingsSchema = null, schemaRejected = true)
        val byName = verifiedEntries.associateBy { it.name }
        if (BilpPackageVerifier.ENTRY_MANIFEST !in byName) {
            return InspectedPluginPackage(expectedPluginId, settingsSchema = null, schemaRejected = true)
        }
        return runCatching {
            ZipFile(packageFile).use { zip ->
                val manifestMeta = byName.getValue(BilpPackageVerifier.ENTRY_MANIFEST)
                val manifestJson = readBoundedZipText(zip, manifestMeta.name)
                val manifestObj = JSONObject(manifestJson)
                val displayName = manifestObj.optString("displayName").takeIf { it.isNotBlank() }
                    ?: expectedPluginId

                val schemaMeta = byName[BilpPackageVerifier.ENTRY_SETTINGS_SCHEMA]
                val schema = if (schemaMeta != null) {
                    val schemaJson = readBoundedZipText(zip, schemaMeta.name)
                    parseSettingsSchema(schemaJson, expectedPluginId)
                } else {
                    null
                }
                InspectedPluginPackage(displayName = displayName, settingsSchema = schema, schemaRejected = false)
            }
        }.getOrElse {
            InspectedPluginPackage(expectedPluginId, settingsSchema = null, schemaRejected = true)
        }
    }

    private fun readBoundedZipText(zip: ZipFile, entryName: String): String {
        val entry = zip.getEntry(entryName) ?: error("Missing $entryName")
        val max = BilpPackageVerifier.MAX_JSON_ENTRY_BYTES
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        zip.getInputStream(entry).use { input ->
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                if (out.size() + read > max) error("$entryName exceeds max size")
                out.write(buf, 0, read)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun parseSettingsSchema(json: String, expectedPluginId: String): PluginSettingSchema {
        val obj = JSONObject(json)
        val pluginId = obj.getString("pluginId")
        require(pluginId == expectedPluginId) { "pluginId mismatch" }
        val fieldsArr = obj.getJSONArray("fields")
        val fields = ArrayList<PluginSettingField>(fieldsArr.length())
        for (i in 0 until fieldsArr.length()) {
            val f = fieldsArr.getJSONObject(i)
            val type = f.getString("type").lowercase(Locale.ROOT)
            val key = f.getString("key")
            val title = f.getString("title")
            val description = f.optString("description", "")
            fields += when (type) {
                "bool", "boolean" -> PluginSettingField.BoolField(
                    key = key,
                    title = title,
                    defaultValue = f.optBoolean("defaultValue", false),
                    description = description
                )
                "int", "integer" -> PluginSettingField.IntField(
                    key = key,
                    title = title,
                    defaultValue = f.getInt("defaultValue"),
                    min = if (f.has("min") && !f.isNull("min")) f.getInt("min") else Int.MIN_VALUE,
                    max = if (f.has("max") && !f.isNull("max")) f.getInt("max") else Int.MAX_VALUE,
                    description = description
                )
                "text", "string" -> PluginSettingField.TextField(
                    key = key,
                    title = title,
                    defaultValue = f.optString("defaultValue", ""),
                    maxLength = if (f.has("maxLength") && !f.isNull("maxLength")) {
                        f.getInt("maxLength")
                    } else {
                        PluginSettingField.TextField.DEFAULT_MAX_LENGTH
                    },
                    description = description
                )
                "enum" -> {
                    val optsArr: JSONArray = f.getJSONArray("options")
                    val options = (0 until optsArr.length()).map { idx -> optsArr.getString(idx) }
                    val defaultValue = if (f.has("defaultValue") && !f.isNull("defaultValue")) {
                        f.getString("defaultValue")
                    } else {
                        options.firstOrNull().orEmpty()
                    }
                    PluginSettingField.EnumField(
                        key = key,
                        title = title,
                        options = options,
                        defaultValue = defaultValue,
                        description = description
                    )
                }
                else -> error("Unsupported field type '$type'")
            }
        }
        return PluginSettingSchema(pluginId = pluginId, fields = fields).also { it.requireValid() }
    }

    private fun resolveHostVersionCode(context: Context): Long =
        PluginManagerSnapshotCache.getOrResolveHostVersionCode(SystemClock.elapsedRealtime()) {
            runCatching {
                context.packageManager.getPackageInfo(
                    HostRuntimeDiagnosticsQueryContract.TARGET_PACKAGE,
                    0
                ).versionCodeCompat
            }.getOrDefault(0L)
        }

    private fun createModuleBootLedger(context: Context): PluginBootLedger =
        PluginBootLedger(FileBootLedgerStore(File(context.noBackupFilesDir, MODULE_BOOT_LEDGER_REL)))

    private fun syncRemotePluginDigest(
        context: Context,
        repo: PluginRepository,
        digest: String = repo.currentRemoteDigest()
    ): Boolean =
        context.modulePreferences().edit()
            .putString(RemoteHookConfigContract.KEY_PLUGIN_INDEX_DIGEST, digest)
            .commit()

    private fun createModalContainer(host: PluginModalHost, density: Float): BoundedModalContainer {
        val activity = host.activity
        return BoundedModalContainer(
            activity,
            AdaptiveWindowLayout.modalMaxWidthPx(activity.usableWindowSizePx().first, density)
        ).apply {
            orientation = LinearLayout.VERTICAL
            minimumWidth = (300 * density).toInt()
            clipChildren = false
            clipToPadding = false
            setPadding(
                (22 * density).toInt(),
                (24 * density).toInt(),
                (22 * density).toInt(),
                (18 * density).toInt()
            )
            background = host.skinModalBackground(host.monetColors.surface)
            elevation = if (host.isLiquidSkinEffective || host.isMaterialYouSkinEffective) 0f else 12 * density
            scaleX = 0.85f
            scaleY = 0.85f
            alpha = 0f
        }
    }

    private fun renderLoadingBody(
        context: Context,
        container: LinearLayout,
        lang: PluginUiStrings,
        density: Float
    ) {
        container.removeAllViews()
        container.addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            val p = (24 * density).toInt()
            setPadding(0, p, 0, p)
            addView(ProgressBar(context), wrapWrap())
            addView(TextView(context).apply {
                text = lang.loadingPlugins
                setTextColor(context.getColor(R.color.colorTextDark))
                textSize = 13.5f
                gravity = Gravity.CENTER
            }, matchWrap().apply { topMargin = (12 * density).toInt() })
        }, matchWrap())
    }

    private fun buildNoticeBanner(
        activity: SkinnedActivity,
        text: String,
        tone: DiagnosticStatusTone,
        darkTheme: Boolean,
        density: Float
    ): View {
        val accent = DiagnosticStatusPalette.color(tone, darkTheme)
        return TextView(activity).apply {
            this.text = text
            setTextColor(accent)
            textSize = 12.5f
            setLineSpacing(2 * density, 1f)
            setPadding((12 * density).toInt(), (9 * density).toInt(), (12 * density).toInt(), (9 * density).toInt())
            val recipe = DrawingRecipe.of(
                ShapeSpec.roundRect(Length.dp(12f)),
                FillSpec.solid(ColorUtils.setAlphaComponent(accent, 0x1E))
            )
            background = RecipeDrawable.forView(this, recipe)
            activity.enablePassiveElasticCard(this, 12f)
        }
    }

    private fun statusChip(
        host: PluginModalHost,
        text: String,
        tone: DiagnosticStatusTone,
        darkTheme: Boolean,
        density: Float
    ): TextView {
        val activity = host.activity
        val accent = DiagnosticStatusPalette.color(tone, darkTheme)
        return TextView(activity).apply {
            this.text = text
            textSize = 10.5f
            setTextColor(activity.getColor(R.color.colorTextGray))
            setPadding((7 * density).toInt(), (3 * density).toInt(), (7 * density).toInt(), (3 * density).toInt())
            val recipe = DrawingRecipe.of(
                ShapeSpec.roundRect(Length.dp(9f)),
                FillSpec.solid(ColorUtils.setAlphaComponent(accent, 0x28))
            )
            background = RecipeDrawable.forView(this, recipe)
            host.skinStatusChip(this, accent)
        }
    }

    private fun inlineActionButton(
        host: PluginModalHost,
        label: String,
        tone: DiagnosticStatusTone,
        darkTheme: Boolean,
        density: Float,
        onClick: (TextView) -> Unit
    ): TextView {
        val accent = DiagnosticStatusPalette.color(tone, darkTheme)
        return TextView(host.activity).apply {
            text = label
            textSize = 13f
            setTextColor(accent)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding((12 * density).toInt(), (7 * density).toInt(), (12 * density).toInt(), (7 * density).toInt())
            val radiusPx = 14f * density
            val mask = RecipeDrawable.forView(this, mask14Recipe)
            val content = RecipeDrawable.forView(this, transparent14Recipe)
            background = object : RippleDrawable(
                ColorStateList.valueOf(ColorUtils.setAlphaComponent(accent, 0x28)),
                content,
                mask
            ) {
                override fun getOutline(outline: Outline) {
                    if (bounds.isEmpty) outline.setEmpty()
                    else outline.setRoundRect(bounds, radiusPx)
                }
            }
            host.skinActionButton(this, filled = false, radiusDp = 14f)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick(this) }
        }
    }

    private fun modalButton(
        host: PluginModalHost,
        label: String,
        filled: Boolean,
        onClick: () -> Unit
    ): TextView {
        val activity = host.activity
        val density = activity.resources.displayMetrics.density
        return TextView(activity).apply {
            text = label
            setTextColor(if (filled) host.monetColors.onPrimary else activity.getColor(R.color.colorTextGray))
            textSize = 14f
            if (filled) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding((18 * density).toInt(), (10 * density).toInt(), (18 * density).toInt(), (10 * density).toInt())
            val radiusPx = 20f * density
            val mask = RecipeDrawable.forView(this, mask20Recipe)
            val recipe = if (filled) filledModalButtonRecipe(host.monetColors.primary) else transparent20Recipe
            background = object : RippleDrawable(
                ColorStateList.valueOf(
                    ColorUtils.setAlphaComponent(
                        if (filled) host.monetColors.onPrimary else activity.getColor(R.color.colorTextGray),
                        0x33
                    )
                ),
                RecipeDrawable.forView(this, recipe),
                mask
            ) {
                override fun getOutline(outline: Outline) {
                    if (bounds.isEmpty) outline.setEmpty()
                    else outline.setRoundRect(bounds, radiusPx)
                }
            }
            host.skinActionButton(this, filled)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    private fun filledModalButtonRecipe(color: Int): DrawingRecipe {
        cachedFilledBtnRecipe?.takeIf { cachedFilledBtnColor == color }?.let { return it }
        return DrawingRecipe.of(ShapeSpec.roundRect(Length.dp(20f)), FillSpec.solid(color)).also {
            cachedFilledBtnColor = color
            cachedFilledBtnRecipe = it
        }
    }

    private fun dismissModal(
        host: PluginModalHost,
        dialog: Dialog,
        container: View,
        afterDismiss: () -> Unit = {}
    ) = host.dismissModal(
        dialog = dialog,
        container = container,
        afterDismiss = afterDismiss
    )

    private fun matchWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )

    private fun wrapWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )

    private val matchParent = ViewGroup.LayoutParams.MATCH_PARENT
    private val wrapContent = ViewGroup.LayoutParams.WRAP_CONTENT

    private fun formatByteSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    private fun uiLang(context: Context): PluginUiStrings {
        val locales = context.resources.configuration.locales
        val locale = if (locales.isEmpty) Locale.getDefault() else locales[0]
        if (!locale.language.equals("zh", ignoreCase = true)) return PluginUiStrings.EN
        val script = locale.script
        val country = locale.country
        return if (script.equals("Hant", ignoreCase = true) ||
            country.equals("TW", ignoreCase = true) ||
            country.equals("HK", ignoreCase = true) ||
            country.equals("MO", ignoreCase = true)
        ) {
            PluginUiStrings.ZH_HANT
        } else {
            PluginUiStrings.ZH_CN
        }
    }

    private sealed interface PluginUiStrings {
        val managerTitle: String
        val managePluginsAction: String
        val loadingPlugins: String
        val restartPolicyNotice: String
        val restartPendingNotice: String
        val liveDisconnected: String
        val emptyTitle: String
        val emptyBody: String
        val closeAction: String
        val openFullManagerAction: String
        val backAction: String
        val doneAction: String
        val applyAction: String
        val toggleDesc: String
        val runtimeOfflineMetrics: String
        val quarantinePrefix: String
        val quarantineGeneric: String
        val quarantineEmpty: String
        val quarantineExpanded: String
        val quarantineCollapsed: String
        val quarantineRestartPending: String
        val clearQuarantineAction: String
        val clearQuarantineVerifyFailed: String
        val settingsTitleSuffix: String
        val noSettingsFields: String
        val settingApplied: String
        val invalidIntegerInput: String
        val settingsUnavailableUntrusted: String
        val settingsLoadFailed: String
        val toggleSavedToast: String
        val toggleRejectedToast: String
        val toggleQuarantinedToast: String
        val quarantineClearedToast: String
        val quarantineClearedDisabledToast: String
        val statusActive: String
        val statusQuarantined: String
        val statusUnloaded: String
        val statusDisabled: String
        val statusEnabledOffline: String
        val importPackageAction: String
        val importPickerFailed: String
        val inspectingImportToast: String
        val importVerifyFailedPrefix: String
        val downloadFailedPrefix: String
        val sourceLocalImport: String
        val sourceOfficialRepo: String
        val rollbackAction: String
        val uninstallAction: String
        val cancelAction: String
        val uninstallConfirmTitle: String
        val uninstallFailedToast: String
        val rollbackConfirmTitle: String
        val rollbackFailedToast: String
        val catalogSectionTitle: String
        val refreshCatalogAction: String
        val catalogLoading: String
        val catalogFetchFailedBody: String
        val retryAction: String
        val catalogEmpty: String
        val catalogIncompatibleHost: String
        val catalogUpToDateChip: String
        val catalogAvailableChip: String
        val catalogDownloadInstallAction: String
        val cancelDownloadAction: String
        val downloadBusyToast: String
        val downloadCancelledToast: String
        val developerStandardsTitle: String
        val developerStandardsSubtitle: String

        fun liveConnected(processName: String, count: Int): String
        fun tierLabel(tier: PluginTier): String
        fun runtimeMetrics(hooks: Int, faults: Int): String
        fun bootFailures(count: Int): String
        fun settingsButton(count: Int): String
        fun runtimeStatus(status: PluginRuntimeStatus): String
        fun quarantineReason(reason: PluginQuarantineReason): String
        fun quarantineManagement(count: Int): String
        fun formatSummary(summary: PluginOverviewSummary?): String
        fun formatSharedLibraryAuditBanner(audit: BundledLibraryAuditReport): String
        fun installSuccessEnabledToast(name: String): String
        fun installSuccessDisabledToast(name: String): String
        fun uninstallConfirmMessage(name: String, pluginId: String): String
        fun uninstallDoneToast(name: String): String
        fun rollbackConfirmMessage(name: String, pluginId: String): String
        fun rollbackDoneToast(name: String, versionName: String): String
        fun catalogAbiMismatch(abi: String): String
        fun catalogUpdateChip(currentVer: String, targetVer: String): String
        fun catalogUpdateInstallAction(targetVer: String): String

        data object ZH_CN : PluginUiStrings {
            override val managerTitle = "插件管理"
            override val managePluginsAction = "管理插件"
            override val loadingPlugins = "正在读取已安装插件与沙盒状态…"
            override val restartPolicyNotice = "启用、停用或解除隔离后，完全退出并重新打开哔哩哔哩即可生效。插件设置会立即保存。"
            override val restartPendingNotice = "插件启用或隔离状态已保存。完全退出并重新打开哔哩哔哩后生效。"
            override val liveDisconnected = "实时宿主未连接，当前展示本地已安装索引与模块侧记录。"
            override val emptyTitle = "暂无已安装插件"
            override val emptyBody = "尚未安装插件。可从官方插件仓库安装，或通过「导入 .bilp」安装本地插件。"
            override val closeAction = "关闭"
            override val openFullManagerAction = "完整界面"
            override val backAction = "返回"
            override val doneAction = "完成"
            override val applyAction = "应用"
            override val toggleDesc = "开关"
            override val runtimeOfflineMetrics = "实时运行统计需宿主进程在线时上报"
            override val quarantinePrefix = "隔离原因："
            override val quarantineGeneric = "插件处于安全隔离状态"
            override val quarantineEmpty = "当前没有隔离中的插件"
            override val quarantineExpanded = "已展开"
            override val quarantineCollapsed = "已折叠"
            override val quarantineRestartPending = "已解除隔离，待哔哩哔哩重启后更新宿主状态"
            override val clearQuarantineAction = "解除隔离"
            override val clearQuarantineVerifyFailed = "包校验或签名未通过，无法解除隔离"
            override val settingsTitleSuffix = "插件设置"
            override val noSettingsFields = "该插件未声明可配置字段"
            override val settingApplied = "已保存"
            override val invalidIntegerInput = "请输入有效的整数"
            override val settingsUnavailableUntrusted = "包未通过完整性校验，已禁止读取配置表单"
            override val settingsLoadFailed = "读取插件设置失败"
            override val toggleSavedToast = "插件状态已更新，请重启宿主应用使其生效"
            override val toggleRejectedToast = "未能更改插件状态，请刷新后重试"
            override val toggleQuarantinedToast = "该插件已隔离，请在隔离管理中查看原因"
            override val quarantineClearedToast = "已解除隔离并启用插件，请重启哔哩哔哩生效"
            override val quarantineClearedDisabledToast = "已解除隔离，请通过插件开关确认权限并启用"
            override val statusActive = "运行中"
            override val statusQuarantined = "已隔离"
            override val statusUnloaded = "待加载（需重启）"
            override val statusDisabled = "已停用"
            override val statusEnabledOffline = "已启用"
            override val importPackageAction = "导入 .bilp"
            override val importPickerFailed = "无法打开系统文件选择器"
            override val inspectingImportToast = "正在校验 .bilp 插件包…"
            override val importVerifyFailedPrefix = "校验失败："
            override val downloadFailedPrefix = "下载失败："
            override val sourceLocalImport = "本地 .bilp 导入"
            override val sourceOfficialRepo = "官方插件仓库"
            override val rollbackAction = "回滚"
            override val uninstallAction = "卸载"
            override val cancelAction = "取消"
            override val uninstallConfirmTitle = "确认卸载插件"
            override val uninstallFailedToast = "卸载失败"
            override val rollbackConfirmTitle = "确认回滚插件"
            override val rollbackFailedToast = "回滚失败，无法恢复上一版本"
            override val catalogSectionTitle = "官方插件仓库"
            override val refreshCatalogAction = "刷新"
            override val catalogLoading = "正在获取官方插件目录…"
            override val catalogFetchFailedBody = "暂时无法读取官方插件列表。请检查网络后重试，也可以通过「导入 .bilp」安装本地插件。"
            override val retryAction = "重试"
            override val catalogEmpty = "官方插件目录暂无可用条目"
            override val catalogIncompatibleHost = "宿主版本不兼容"
            override val catalogUpToDateChip = "已是最新"
            override val catalogAvailableChip = "可安装"
            override val catalogDownloadInstallAction = "下载并安装"
            override val cancelDownloadAction = "取消下载"
            override val downloadBusyToast = "已有正在进行的下载任务"
            override val downloadCancelledToast = "已取消下载"
            override val developerStandardsTitle = "第三方插件开发标准"
            override val developerStandardsSubtitle = "开发规范、架构说明、.bilp 与插件组格式"

            override fun liveConnected(processName: String, count: Int) =
                "实时宿主已连接（$processName），上报 $count 项运行时记录"

            override fun tierLabel(tier: PluginTier) = when (tier) {
                PluginTier.DECLARATIVE_BUNDLE -> "Tier B · 声明式"
                PluginTier.SIGNED_CODE -> "Tier C · 签名代码"
            }

            override fun runtimeMetrics(hooks: Int, faults: Int) =
                "活跃 Hook: $hooks · 运行故障: $faults"

            override fun bootFailures(count: Int) = "本地启动失败计数: $count"

            override fun settingsButton(count: Int) = "设置 ($count)"

            override fun runtimeStatus(status: PluginRuntimeStatus) = when (status) {
                PluginRuntimeStatus.ACTIVE -> statusActive
                PluginRuntimeStatus.QUARANTINED -> statusQuarantined
                PluginRuntimeStatus.UNLOADED -> statusUnloaded
                PluginRuntimeStatus.DISABLED -> statusDisabled
            }

            override fun quarantineManagement(count: Int) = "隔离管理（$count）"

            override fun quarantineReason(reason: PluginQuarantineReason) = when (reason) {
                PluginQuarantineReason.INVALID_PACKAGE -> "插件归档格式损坏或不符合 .bilp 安全规范"
                PluginQuarantineReason.SIGNATURE_MISMATCH -> "签名校验失败或签名密钥不受信任"
                PluginQuarantineReason.PERMISSION_DENIED -> "插件声明了超出其分级允许的权限"
                PluginQuarantineReason.HOST_VERSION_INCOMPATIBLE -> "与当前安装的哔哩哔哩版本范围不兼容"
                PluginQuarantineReason.API_LEVEL_INCOMPATIBLE -> "与当前插件 API 代次不兼容"
                PluginQuarantineReason.ELF_ALIGNMENT_INVALID -> "原生库未满足 16KB 页对齐要求"
                PluginQuarantineReason.BOOT_CRASH_LOOP -> "宿主启动期间连续触发崩溃循环保护"
                PluginQuarantineReason.CALLBACK_FAULT_STORM -> "运行时 Hook 回调异常过于频繁，已触发熔断隔离"
            }

            override fun formatSummary(summary: PluginOverviewSummary?): String {
                if (summary == null) return "正在读取已安装插件与实时沙盒状态…"
                val hostPart = if (summary.liveConnected) {
                    "运行中 ${summary.activeCount} · Hook ${summary.totalHooks} · 故障 ${summary.totalFaults}"
                } else {
                    "实时宿主未连接"
                }
                val quarantinePart = if (summary.quarantinedCount > 0) " · 已隔离 ${summary.quarantinedCount}" else ""
                val dedupPart = if (summary.dedupedLibraryCount > 0) {
                    " · 共享去重 ${summary.dedupedLibraryCount} 项（省 ${formatByteSize(summary.dedupSavedBytes)}）"
                } else {
                    ""
                }
                val conflictPart = if (summary.nativeConflictCount > 0) {
                    " · 原生冲突 ${summary.nativeConflictCount} 项"
                } else {
                    ""
                }
                return "已安装 ${summary.installedCount}（已启用 ${summary.enabledCount}）· $hostPart$quarantinePart$dedupPart$conflictPart"
            }

            override fun formatSharedLibraryAuditBanner(audit: BundledLibraryAuditReport): String = buildString {
                if (audit.deduplicableGroups.isNotEmpty()) {
                    val libs = audit.deduplicableGroups.joinToString("、") { it.soName }
                    append("已检测到共享附带库并自动去重归并调用路径：$libs（共节省 ${formatByteSize(audit.totalEstimatedSavedBytes)}）")
                }
                if (audit.conflictGroups.isNotEmpty()) {
                    if (isNotEmpty()) append('\n')
                    val conflicts = audit.conflictGroups.joinToString("、") { "${it.soName}(${it.abi})" }
                    append("原生库版本冲突警告：$conflicts（同进程无法同时加载不同哈希版本）")
                }
            }

            override fun installSuccessEnabledToast(name: String) =
                "已安装并启用「$name」，请重启哔哩哔哩生效"

            override fun installSuccessDisabledToast(name: String) =
                "已安装「$name」（当前未启用）"

            override fun uninstallConfirmMessage(name: String, pluginId: String) =
                "确认从模块存储中卸载「$name」（$pluginId）？卸载后将在下次重启哔哩哔哩生效。"

            override fun uninstallDoneToast(name: String) =
                "已卸载「$name」，请重启哔哩哔哩生效"

            override fun rollbackConfirmMessage(name: String, pluginId: String) =
                "确认将「$name」（$pluginId）回滚到上一个可用版本？"

            override fun rollbackDoneToast(name: String, versionName: String) =
                "已回滚「$name」至 v$versionName，请重启哔哩哔哩生效"

            override fun catalogAbiMismatch(abi: String) = "ABI 不支持 ($abi)"

            override fun catalogUpdateChip(currentVer: String, targetVer: String) =
                "可更新 v$currentVer -> v$targetVer"

            override fun catalogUpdateInstallAction(targetVer: String) = "更新至 v$targetVer"
        }

        data object ZH_HANT : PluginUiStrings {
            override val managerTitle = "外掛程式管理"
            override val managePluginsAction = "管理外掛程式"
            override val loadingPlugins = "正在讀取已安裝外掛程式與沙盒狀態…"
            override val restartPolicyNotice = "啟用、停用或解除隔離後，完全結束並重新開啟嗶哩嗶哩即可生效。外掛程式設定會立即儲存。"
            override val restartPendingNotice = "外掛程式啟用或隔離狀態已儲存。完全結束並重新開啟嗶哩嗶哩後生效。"
            override val liveDisconnected = "即時宿主未連線，目前僅顯示本機已安裝清單與模組記錄。"
            override val emptyTitle = "尚無已安裝外掛程式"
            override val emptyBody = "尚未安裝外掛程式。可從官方外掛程式倉庫安裝，或透過「匯入 .bilp」安裝本機外掛程式。"
            override val closeAction = "關閉"
            override val openFullManagerAction = "完整介面"
            override val backAction = "返回"
            override val doneAction = "完成"
            override val applyAction = "套用"
            override val toggleDesc = "開關"
            override val runtimeOfflineMetrics = "即時執行統計需宿主處理程序連線後上報"
            override val quarantinePrefix = "隔離原因："
            override val quarantineGeneric = "外掛程式處於安全隔離狀態"
            override val quarantineEmpty = "目前沒有隔離中的外掛程式"
            override val quarantineExpanded = "已展開"
            override val quarantineCollapsed = "已摺疊"
            override val quarantineRestartPending = "已解除隔離，待嗶哩嗶哩重啟後更新宿主狀態"
            override val clearQuarantineAction = "解除隔離"
            override val clearQuarantineVerifyFailed = "套件校驗或簽章未通過，無法解除隔離"
            override val settingsTitleSuffix = "外掛程式設定"
            override val noSettingsFields = "此插件未宣告可設定欄位"
            override val settingApplied = "已儲存"
            override val invalidIntegerInput = "請輸入有效的整數"
            override val settingsUnavailableUntrusted = "套件未通過完整性驗證，已禁止讀取設定表單"
            override val settingsLoadFailed = "讀取外掛程式設定失敗"
            override val toggleSavedToast = "外掛程式狀態已更新，請重啟宿主應用程式生效"
            override val toggleRejectedToast = "無法變更外掛程式狀態，請重新整理後再試一次"
            override val toggleQuarantinedToast = "此外掛程式已隔離，請在隔離管理中查看原因"
            override val quarantineClearedToast = "已解除隔離並啟用外掛程式，請重啟嗶哩嗶哩生效"
            override val quarantineClearedDisabledToast = "已解除隔離，請透過外掛程式開關確認權限並啟用"
            override val statusActive = "運作中"
            override val statusQuarantined = "已隔離"
            override val statusUnloaded = "待載入（需重啟）"
            override val statusDisabled = "已停用"
            override val statusEnabledOffline = "已啟用"
            override val importPackageAction = "匯入 .bilp"
            override val importPickerFailed = "無法開啟系統檔案選擇器"
            override val inspectingImportToast = "正在校驗 .bilp 外掛程式封裝…"
            override val importVerifyFailedPrefix = "校驗失敗："
            override val downloadFailedPrefix = "下載失敗："
            override val sourceLocalImport = "本機 .bilp 匯入"
            override val sourceOfficialRepo = "官方外掛程式倉庫"
            override val rollbackAction = "回復"
            override val uninstallAction = "解除安裝"
            override val cancelAction = "取消"
            override val uninstallConfirmTitle = "確認解除安裝"
            override val uninstallFailedToast = "解除安裝失敗"
            override val rollbackConfirmTitle = "確認回復版本"
            override val rollbackFailedToast = "回復失敗，無法還原至上一版本"
            override val catalogSectionTitle = "官方外掛程式倉庫"
            override val refreshCatalogAction = "重新整理"
            override val catalogLoading = "正在取得官方外掛程式目錄…"
            override val catalogFetchFailedBody = "暫時無法讀取官方外掛程式清單。請檢查網路後重試，也可透過「匯入 .bilp」安裝本機外掛程式。"
            override val retryAction = "重試"
            override val catalogEmpty = "官方目錄尚無可用外掛程式"
            override val catalogIncompatibleHost = "宿主版本不相容"
            override val catalogUpToDateChip = "已是最新"
            override val catalogAvailableChip = "可安裝"
            override val catalogDownloadInstallAction = "下載並安裝"
            override val cancelDownloadAction = "取消下載"
            override val downloadBusyToast = "目前已有下載任務進行中"
            override val downloadCancelledToast = "已取消下載"
            override val developerStandardsTitle = "第三方外掛程式開發標準"
            override val developerStandardsSubtitle = "開發規範、架構說明、.bilp 與外掛程式組格式"

            override fun liveConnected(processName: String, count: Int) =
                "即時宿主已連線（$processName），上報 $count 筆執行階段記錄"

            override fun tierLabel(tier: PluginTier) = when (tier) {
                PluginTier.DECLARATIVE_BUNDLE -> "Tier B · 宣告式"
                PluginTier.SIGNED_CODE -> "Tier C · 簽章程式碼"
            }

            override fun runtimeMetrics(hooks: Int, faults: Int) =
                "活躍 Hook: $hooks · 執行故障: $faults"

            override fun bootFailures(count: Int) = "本機啟動失敗計數: $count"

            override fun settingsButton(count: Int) = "設定 ($count)"

            override fun runtimeStatus(status: PluginRuntimeStatus) = when (status) {
                PluginRuntimeStatus.ACTIVE -> statusActive
                PluginRuntimeStatus.QUARANTINED -> statusQuarantined
                PluginRuntimeStatus.UNLOADED -> statusUnloaded
                PluginRuntimeStatus.DISABLED -> statusDisabled
            }

            override fun quarantineManagement(count: Int) = "隔離管理（$count）"

            override fun quarantineReason(reason: PluginQuarantineReason) = when (reason) {
                PluginQuarantineReason.INVALID_PACKAGE -> "外掛程式封存檔損毀或不符合 .bilp 安全規範"
                PluginQuarantineReason.SIGNATURE_MISMATCH -> "簽章驗證失敗或簽章金鑰不受信任"
                PluginQuarantineReason.PERMISSION_DENIED -> "外掛程式宣告了超出該分級允許的權限"
                PluginQuarantineReason.HOST_VERSION_INCOMPATIBLE -> "與目前安裝的嗶哩嗶哩版本範圍不相容"
                PluginQuarantineReason.API_LEVEL_INCOMPATIBLE -> "與目前外掛程式 API 代次不相容"
                PluginQuarantineReason.ELF_ALIGNMENT_INVALID -> "原生程式庫未符合 16KB 頁面校準要求"
                PluginQuarantineReason.BOOT_CRASH_LOOP -> "宿主啟動期間連續觸發當機迴圈保護"
                PluginQuarantineReason.CALLBACK_FAULT_STORM -> "執行階段 Hook 回呼異常過於頻繁，已觸發熔斷隔離"
            }

            override fun formatSummary(summary: PluginOverviewSummary?): String {
                if (summary == null) return "正在讀取已安裝外掛程式與即時沙盒狀態…"
                val hostPart = if (summary.liveConnected) {
                    "運作中 ${summary.activeCount} · Hook ${summary.totalHooks} · 故障 ${summary.totalFaults}"
                } else {
                    "即時宿主未連線"
                }
                val quarantinePart = if (summary.quarantinedCount > 0) " · 已隔離 ${summary.quarantinedCount}" else ""
                val dedupPart = if (summary.dedupedLibraryCount > 0) {
                    " · 共用去重 ${summary.dedupedLibraryCount} 項（省 ${formatByteSize(summary.dedupSavedBytes)}）"
                } else {
                    ""
                }
                val conflictPart = if (summary.nativeConflictCount > 0) {
                    " · 原生衝突 ${summary.nativeConflictCount} 項"
                } else {
                    ""
                }
                return "已安裝 ${summary.installedCount}（已啟用 ${summary.enabledCount}）· $hostPart$quarantinePart$dedupPart$conflictPart"
            }

            override fun formatSharedLibraryAuditBanner(audit: BundledLibraryAuditReport): String = buildString {
                if (audit.deduplicableGroups.isNotEmpty()) {
                    val libs = audit.deduplicableGroups.joinToString("、") { it.soName }
                    append("已偵測到共用附帶程式庫並自動去重歸併呼叫路徑：$libs（共節省 ${formatByteSize(audit.totalEstimatedSavedBytes)}）")
                }
                if (audit.conflictGroups.isNotEmpty()) {
                    if (isNotEmpty()) append('\n')
                    val conflicts = audit.conflictGroups.joinToString("、") { "${it.soName}(${it.abi})" }
                    append("原生程式庫版本衝突警告：$conflicts（同處理程序無法同時載入不同雜湊版本）")
                }
            }

            override fun installSuccessEnabledToast(name: String) =
                "已安裝並啟用「$name」，請重啟嗶哩嗶哩生效"

            override fun installSuccessDisabledToast(name: String) =
                "已安裝「$name」（目前尚未啟用）"

            override fun uninstallConfirmMessage(name: String, pluginId: String) =
                "確認解除安裝「$name」（$pluginId）？將在下次重啟嗶哩嗶哩生效。"

            override fun uninstallDoneToast(name: String) =
                "已解除安裝「$name」，請重啟嗶哩嗶哩生效"

            override fun rollbackConfirmMessage(name: String, pluginId: String) =
                "確認將「$name」（$pluginId）回復至上一個可用版本？"

            override fun rollbackDoneToast(name: String, versionName: String) =
                "已回復「$name」至 v$versionName，請重啟嗶哩嗶哩生效"

            override fun catalogAbiMismatch(abi: String) = "不支援的 ABI ($abi)"

            override fun catalogUpdateChip(currentVer: String, targetVer: String) =
                "可更新 v$currentVer -> v$targetVer"

            override fun catalogUpdateInstallAction(targetVer: String) = "更新至 v$targetVer"
        }

        data object EN : PluginUiStrings {
            override val managerTitle = "Plugin Manager"
            override val managePluginsAction = "Manage Plugins"
            override val loadingPlugins = "Loading installed plugins and sandbox status..."
            override val restartPolicyNotice = "Fully close and reopen Bilibili after enabling, disabling or clearing quarantine for a plugin. Plugin settings are saved immediately."
            override val restartPendingNotice = "Plugin activation or quarantine changes saved. Fully close and reopen Bilibili to apply."
            override val liveDisconnected = "Live host is offline. Showing locally installed manifests and module records."
            override val emptyTitle = "No plugins installed"
            override val emptyBody = "No plugins are installed. Install one from the official catalog or use \"Import .bilp\" to install a local package."
            override val closeAction = "Close"
            override val openFullManagerAction = "Full view"
            override val backAction = "Back"
            override val doneAction = "Done"
            override val applyAction = "Apply"
            override val toggleDesc = "toggle"
            override val runtimeOfflineMetrics = "Live hook/fault counts require an active host connection"
            override val quarantinePrefix = "Quarantine: "
            override val quarantineGeneric = "Plugin is quarantined"
            override val quarantineEmpty = "No plugins are currently quarantined"
            override val quarantineExpanded = "Expanded"
            override val quarantineCollapsed = "Collapsed"
            override val quarantineRestartPending = "Quarantine cleared. Restart Bilibili to update the host status"
            override val clearQuarantineAction = "Clear Quarantine"
            override val clearQuarantineVerifyFailed = "Package verification or signature check failed; cannot clear quarantine"
            override val settingsTitleSuffix = "Settings"
            override val noSettingsFields = "This plugin declares no configurable fields"
            override val settingApplied = "Saved"
            override val invalidIntegerInput = "Enter a valid integer"
            override val settingsUnavailableUntrusted = "Settings unavailable: package failed integrity verification"
            override val settingsLoadFailed = "Unable to load plugin settings"
            override val toggleSavedToast = "Updated. Restart Bilibili to apply plugin state"
            override val toggleRejectedToast = "Couldn't change the plugin state. Refresh and try again"
            override val toggleQuarantinedToast = "Plugin is quarantined. Open Quarantine Management for details"
            override val quarantineClearedToast = "Quarantine cleared and plugin enabled. Restart Bilibili to apply"
            override val quarantineClearedDisabledToast = "Quarantine cleared. Use the plugin switch to review permissions and enable it"
            override val statusActive = "Active"
            override val statusQuarantined = "Quarantined"
            override val statusUnloaded = "Pending Restart"
            override val statusDisabled = "Disabled"
            override val statusEnabledOffline = "Enabled"
            override val importPackageAction = "Import .bilp"
            override val importPickerFailed = "Failed to open system file picker"
            override val inspectingImportToast = "Inspecting .bilp package..."
            override val importVerifyFailedPrefix = "Verification failed: "
            override val downloadFailedPrefix = "Download failed: "
            override val sourceLocalImport = "Local .bilp import"
            override val sourceOfficialRepo = "Official Plugin Repository"
            override val rollbackAction = "Rollback"
            override val uninstallAction = "Uninstall"
            override val cancelAction = "Cancel"
            override val uninstallConfirmTitle = "Uninstall Plugin"
            override val uninstallFailedToast = "Failed to uninstall plugin"
            override val rollbackConfirmTitle = "Rollback Plugin"
            override val rollbackFailedToast = "Rollback failed; previous version unavailable"
            override val catalogSectionTitle = "Official Plugin Repository"
            override val refreshCatalogAction = "Refresh"
            override val catalogLoading = "Fetching official plugin catalog..."
            override val catalogFetchFailedBody = "Unable to load the official plugin catalog. Check your connection and try again, or use \"Import .bilp\" to install a local package."
            override val retryAction = "Retry"
            override val catalogEmpty = "No plugins available in official catalog yet"
            override val catalogIncompatibleHost = "Host version incompatible"
            override val catalogUpToDateChip = "Up to date"
            override val catalogAvailableChip = "Available"
            override val catalogDownloadInstallAction = "Download & Install"
            override val cancelDownloadAction = "Cancel"
            override val downloadBusyToast = "Another plugin download is already in progress"
            override val downloadCancelledToast = "Download cancelled"
            override val developerStandardsTitle = "Third-Party Plugin Standards"
            override val developerStandardsSubtitle = "Developer guide, architecture, .bilp & plugin group specs"

            override fun liveConnected(processName: String, count: Int) =
                "Live host ($processName): $count runtime record(s)"

            override fun tierLabel(tier: PluginTier) = when (tier) {
                PluginTier.DECLARATIVE_BUNDLE -> "Tier B · Declarative"
                PluginTier.SIGNED_CODE -> "Tier C · Signed Code"
            }

            override fun runtimeMetrics(hooks: Int, faults: Int) =
                "Active hooks: $hooks · Faults: $faults"

            override fun bootFailures(count: Int) = "Local boot failures: $count"

            override fun settingsButton(count: Int) = "Settings ($count)"

            override fun runtimeStatus(status: PluginRuntimeStatus) = when (status) {
                PluginRuntimeStatus.ACTIVE -> statusActive
                PluginRuntimeStatus.QUARANTINED -> statusQuarantined
                PluginRuntimeStatus.UNLOADED -> statusUnloaded
                PluginRuntimeStatus.DISABLED -> statusDisabled
            }

            override fun quarantineManagement(count: Int) = "Quarantine Management ($count)"

            override fun quarantineReason(reason: PluginQuarantineReason) = when (reason) {
                PluginQuarantineReason.INVALID_PACKAGE -> "Corrupted archive or invalid .bilp manifest"
                PluginQuarantineReason.SIGNATURE_MISMATCH -> "Package signature verification failed or untrusted key"
                PluginQuarantineReason.PERMISSION_DENIED -> "Requested permissions exceed tier allowance"
                PluginQuarantineReason.HOST_VERSION_INCOMPATIBLE -> "Incompatible with installed Bilibili version"
                PluginQuarantineReason.API_LEVEL_INCOMPATIBLE -> "Incompatible plugin API level"
                PluginQuarantineReason.ELF_ALIGNMENT_INVALID -> "Native libraries fail 16KB ELF alignment"
                PluginQuarantineReason.BOOT_CRASH_LOOP -> "Host detected consecutive boot crash loop"
                PluginQuarantineReason.CALLBACK_FAULT_STORM -> "Runtime hook callback faults exceeded threshold"
            }

            override fun formatSummary(summary: PluginOverviewSummary?): String {
                if (summary == null) return "Checking installed plugins and live sandbox status..."
                val hostPart = if (summary.liveConnected) {
                    "Active ${summary.activeCount} · Hooks ${summary.totalHooks} · Faults ${summary.totalFaults}"
                } else {
                    "Live host offline"
                }
                val quarantinePart = if (summary.quarantinedCount > 0) " · Quarantined ${summary.quarantinedCount}" else ""
                val dedupPart = if (summary.dedupedLibraryCount > 0) {
                    " · Deduped ${summary.dedupedLibraryCount} lib(s) (${formatByteSize(summary.dedupSavedBytes)} saved)"
                } else {
                    ""
                }
                val conflictPart = if (summary.nativeConflictCount > 0) {
                    " · Native conflicts ${summary.nativeConflictCount}"
                } else {
                    ""
                }
                return "Installed ${summary.installedCount} (Enabled ${summary.enabledCount}) · $hostPart$quarantinePart$dedupPart$conflictPart"
            }

            override fun formatSharedLibraryAuditBanner(audit: BundledLibraryAuditReport): String = buildString {
                if (audit.deduplicableGroups.isNotEmpty()) {
                    val libs = audit.deduplicableGroups.joinToString(", ") { it.soName }
                    append("Detected shared bundled libraries with auto-dedup & merged runtime call paths: $libs (${formatByteSize(audit.totalEstimatedSavedBytes)} saved)")
                }
                if (audit.conflictGroups.isNotEmpty()) {
                    if (isNotEmpty()) append('\n')
                    val conflicts = audit.conflictGroups.joinToString(", ") { "${it.soName} (${it.abi})" }
                    append("Native library version conflict warning: $conflicts (different hashes cannot coexist in one process)")
                }
            }

            override fun installSuccessEnabledToast(name: String) =
                "Installed and enabled \"$name\". Restart Bilibili to apply"

            override fun installSuccessDisabledToast(name: String) =
                "Installed \"$name\" (currently disabled)"

            override fun uninstallConfirmMessage(name: String, pluginId: String) =
                "Uninstall \"$name\" ($pluginId)? Takes effect on the next Bilibili restart."

            override fun uninstallDoneToast(name: String) =
                "Uninstalled \"$name\". Restart Bilibili to apply"

            override fun rollbackConfirmMessage(name: String, pluginId: String) =
                "Rollback \"$name\" ($pluginId) to the previous working version?"

            override fun rollbackDoneToast(name: String, versionName: String) =
                "Rolled back \"$name\" to v$versionName. Restart Bilibili to apply"

            override fun catalogAbiMismatch(abi: String) = "Unsupported ABI ($abi)"

            override fun catalogUpdateChip(currentVer: String, targetVer: String) =
                "Update v$currentVer -> v$targetVer"

            override fun catalogUpdateInstallAction(targetVer: String) = "Update to v$targetVer"
        }
    }
}
