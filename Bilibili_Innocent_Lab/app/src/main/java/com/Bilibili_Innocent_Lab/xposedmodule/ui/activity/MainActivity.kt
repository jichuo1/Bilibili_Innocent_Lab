@file:Suppress("SetTextI18n")

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import com.Bilibili_Innocent_Lab.xposedmodule.ui.meguviz.settingsComponent
import com.Bilibili_Innocent_Lab.xposedmodule.ui.meguviz.setMeguvizContentView

import com.lumen.coacervation.engine.motion.LumenAnimator
import com.lumen.coacervation.engine.motion.morph.ContainerMorphLauncher

import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.cards.HostVideoCardStyleSpec

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.compat.CommunicationCompatibilityStore
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.format.DateUtils
import android.text.InputFilter
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.util.Log
import android.text.TextUtils
import android.text.TextWatcher
import android.text.method.LinkMovementMethod
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.util.Linkify
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import com.lumen.coacervation.engine.motion.LumenEasing
import android.widget.CompoundButton
import android.widget.LinearLayout
import android.transition.ChangeBounds
import android.transition.Fade
import android.transition.TransitionManager
import android.transition.TransitionSet
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.os.LocaleListCompat
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.core.view.setPadding
import androidx.core.view.updateMargins
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import com.Bilibili_Innocent_Lab.xposedmodule.BuildConfig
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.settings.audio.AudioAssetCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.SettingsCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.ui.release.ReleaseHighlightsCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.ui.release.ReleaseHighlightsPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.ui.release.ReleaseHighlightsStore
import com.Bilibili_Innocent_Lab.xposedmodule.ui.release.HighlightKind
import com.Bilibili_Innocent_Lab.xposedmodule.ui.release.ReleaseHighlightsLayout
import io.github.jichuo1.meguviz.android.extensions.disableComponent
import io.github.jichuo1.meguviz.android.extensions.enableComponent
import io.github.jichuo1.meguviz.android.extensions.isActivityComponentEnabled
import io.github.jichuo1.meguviz.android.extensions.versionCodeCompat
import io.github.jichuo1.meguviz.android.extensions.AndroidVersion
import io.github.jichuo1.meguviz.android.extensions.firstChildOrNull
import io.github.jichuo1.meguviz.android.extensions.parentOrNull
import io.github.jichuo1.meguviz.android.extensions.textColor
import io.github.jichuo1.meguviz.android.extensions.textToString
import io.github.jichuo1.meguviz.android.extensions.toast
import io.github.jichuo1.meguviz.android.extensions.updateMargins
import io.github.jichuo1.meguviz.android.extensions.updatePadding
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.startActivityOrElse
import com.Bilibili_Innocent_Lab.xposedmodule.settings.ModuleUiSettings
import com.Bilibili_Innocent_Lab.xposedmodule.settings.prefs
import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookEntry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.DetailModulePurifyPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.ComponentLibraryPoolMatcher
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.LiveRoomElement
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerLandscapeElement
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.BuiltInCommentRule
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FishScorePolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.CommentFilterFeatureInstaller
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.DanmakuPurifyPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.MineComponentScanEntry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.MineComponentSelectionCodec
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.MineComponentSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.MineComponentSnapshotCodec
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.RuleSetCodec
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerQualityConfig
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerCodecPreference
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerBufferConfig
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerBufferMode
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerDecodeMode
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerSpeedConfig
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.AndroidUserSpace
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.AndroidUserSpaceSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.GitHubReleaseChecker
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.FreeCopyConfigStore
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostRuntimeDiagnosticsQueryClient
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.InjectedUiLocale
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.MineComponentSnapshotQueryClient
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ShellCommandRunner
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.UpdateCheckCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ColdStartUpdateSession
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.UpdateChannelStore
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.ActivationDisplayState
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.HostRuntimeProbeClient
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.NoRootDisplayState
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.NoRootSupportController
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.NoRootSupportState
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.NoRootSupportStore
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.NPatchRemoteGateway
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.NPatchScopeProbe
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.SettingsImportApplier
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.ModuleSettingsStore
import com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.ModernFrameworkStatus
import com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.ModernFrameworkStatusListener
import com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.RemoteHookConfigPublishState
import com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.RemoteHookConfigStore
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.HostConfigChannel
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.HostConfigChannels
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsAuthorizationCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsAuthorizationListener
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsAuthorizationSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsConsentStore
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsConsentState
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsDecision
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsGateDiagnostics
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsSyncState
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.didUserTermsAuthorizationComplete
import com.Bilibili_Innocent_Lab.xposedmodule.telemetry.TelemetryActionResult
import com.Bilibili_Innocent_Lab.xposedmodule.telemetry.TelemetryActionStatus
import com.Bilibili_Innocent_Lab.xposedmodule.telemetry.TelemetryCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.telemetry.TelemetryStore
import com.Bilibili_Innocent_Lab.xposedmodule.ui.PredictiveBack
import com.Bilibili_Innocent_Lab.xposedmodule.ui.widget.MaxHeightScrollView
import com.Bilibili_Innocent_Lab.xposedmodule.ui.release.ReleaseNotesMarkdownRenderer
import com.Bilibili_Innocent_Lab.xposedmodule.ui.release.ReleaseNotesScrollView
import com.Bilibili_Innocent_Lab.xposedmodule.ui.skin.activity.SkinnedActivity
import com.lumen.coacervation.engine.LumenEngine
import com.lumen.coacervation.engine.background.LiquidBackgroundImportResult
import com.lumen.coacervation.engine.background.LiquidBackgroundStore
import com.lumen.coacervation.engine.model.SkinId
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import android.view.ViewGroup
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeDiagnosticsSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui.PluginManagementDialogController
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui.PluginModalHost
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostReceiptClient
import com.Bilibili_Innocent_Lab.xposedmodule.ui.theme.MonetColors
import com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.MaterialColorSource
import com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.MaterialColorSourceStore
import com.Bilibili_Innocent_Lab.xposedmodule.ui.theme.ModuleBackgroundSeed
import android.widget.FrameLayout as NativeFrameLayout
import android.widget.EditText as NativeEditText
import android.widget.LinearLayout as NativeLinearLayout
import android.widget.ScrollView as NativeScrollView
import android.widget.TextView as NativeTextView
import androidx.core.graphics.ColorUtils
import androidx.core.content.edit
import android.R as Android_R
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import java.util.concurrent.Future

class MainActivity : SkinnedActivity() {
    private var meguvizSession: io.github.jichuo1.meguviz.ui.UiSession? = null


    // internal：只放常量与无状态帮助函数；外移的弹窗文件需要按名导入其中几个
    // （扩展函数里 companion 成员不在作用域内）。这里没有可变状态，放宽不引入共享风险。
    internal companion object {
        /** 旧版本共用的成功检查时间（升级后作为稳定版渠道的历史时间迁移读取）。 */
        const val PREF_LAST_SUCCESSFUL_UPDATE_CHECK = "last_successful_check_ms"
        /** 各渠道独立的成功检查时间，避免切换渠道后 24 小时节流误跳过新渠道检查。 */
        const val PREF_LAST_CHECK_STABLE = "last_successful_check_ms_stable"
        const val PREF_LAST_CHECK_PREVIEW = "last_successful_check_ms_preview"
        const val PREF_LAST_CHECK_CANARY = "last_successful_check_ms_canary"
        const val FRAMEWORK_STATUS_SETTLE_MS = 1_500L
        const val MINE_COMPONENT_SNAPSHOT_STALE_MS = 7L * 24L * 60L * 60L * 1_000L
        const val SETTINGS_SEARCH_HIGHLIGHT_DELAY_MS = 240L
        const val SETTINGS_SEARCH_HIGHLIGHT_DURATION_MS = 560L
        /** B12 修复引导的固定目标；框架名不可用时也要能打开 Manager。 */
        const val NPATCH_MANAGER_PACKAGE = "top.nkbe.npatch"

        /** 赞助页；与仓库地址一样经 [openExternalUrl] 的 https 白名单跳转。 */
        const val SPONSOR_URL = "https://ifdian.net/a/jichuo1"

        /** 仅允许仍处于前台的设置 Activity 完成用户已确认的系统页跳转。 */
        fun openBilibiliAppDetails(activity: MainActivity): Boolean {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                "package:${HookEntry.TARGET_PACKAGE}".toUri()
            ) // Activity Result 必须保留当前任务，不能加 NEW_TASK 提前收到取消回调。
            return runCatching {
                activity.noRootDetailsLauncher.launch(intent)
                true
            }.getOrElse { throwable ->
                Log.e("BilibiliInnocentLab", "open Bilibili app details failed", throwable)
                activity.toast(activity.getString(R.string.no_root_restart_open_failed))
                false
            }
        }
    }

    // internal：外移的语言选择弹窗要遍历 entries 并读 labelRes、languageTag。
    internal enum class AppLanguage(
        val languageTag: String?,
        @param:StringRes val labelRes: Int
    ) {
        SYSTEM(null, R.string.app_language_follow_system),
        SIMPLIFIED_CHINESE("zh-CN", R.string.app_language_simplified_chinese),
        TRADITIONAL_CHINESE("zh-Hant", R.string.app_language_traditional_chinese),
        ENGLISH("en", R.string.app_language_english)
    }

    private val homeComponent by lazy { ComponentName(packageName, "${BuildConfig.MODULE_CLASS_PACKAGE}.Home") }

    private var pendingNoRootRelaunch = false
    private val noRootDetailsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        // 系统详情页没有“已强停”的可信返回值，返回后由用户确认继续。
        pendingNoRootRelaunch = true
        scheduleNoRootRelaunch()
    }

    private fun scheduleNoRootRelaunch() {
        if (!pendingNoRootRelaunch) return
        window.decorView.post {
            if (pendingNoRootRelaunch && userTermsDecision.isAuthorized &&
                !isFinishing && !isDestroyed && hasWindowFocus() &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                pendingNoRootRelaunch = false
                showRestartConfirmDialog(resumeNoRoot = true)
            }
        }
    }

    private fun scheduleStartupGuides() {
        window.decorView.post {
            if (!userTermsDecision.isAuthorized || isFinishing || isDestroyed || !hasWindowFocus() ||
                !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || pendingNoRootRelaunch ||
                activeConfirmDialog?.isShowing == true) return@post
            val requested = intent?.getBooleanExtra(
                com.Bilibili_Innocent_Lab.xposedmodule.runtime.RoamingSettingsLauncher.EXTRA_MODULE_SETUP, false) == true
            val first = prefs().getInt("npatch_setup_seen", 0) < 1 &&
                com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.NPatchRuntimeProfiles.read(this).markerPresent
            if (requested || first) {
                intent?.removeExtra(com.Bilibili_Innocent_Lab.xposedmodule.runtime.RoamingSettingsLauncher.EXTRA_MODULE_SETUP)
                prefs().edit { putInt("npatch_setup_seen", 1) }
                showNPatchSetupDialog()
            } else if (UserTermsConsentStore.shouldShowRoamingBackupGuide(applicationContext)) {
                showRoamingBackupGuide()
            }
        }
    }

    internal val audioAssetsPicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            AudioAssetCoordinator.initialize(applicationContext)
            AudioAssetCoordinator.importFiles(uris)
        }
    }

    private val settingsBackupLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val messageRes = when (result.data?.getStringExtra(
                SettingsBackupActivity.EXTRA_IMPORT_OUTCOME
            )) {
                SettingsBackupActivity.OUTCOME_VERIFIED ->
                    R.string.settings_backup_import_applied
                else -> R.string.settings_backup_import_needs_review
            }
            toast(getString(messageRes))
            recreate()
        }
    }

    private var activePluginQuickDialog: Dialog? = null
    private var pluginPickerOpen = false
    private var pluginDiagnosticsQueryGen = 0L
    private var onCommentClassifierModelPicked: ((android.net.Uri) -> Unit)? = null

    internal val commentClassifierModelPicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        val callback = onCommentClassifierModelPicked
        onCommentClassifierModelPicked = null
        if (uri != null && !isFinishing && !isDestroyed) {
            callback?.invoke(uri)
        }
    }

    internal fun launchCommentClassifierModelZipPicker(onPicked: (android.net.Uri) -> Unit) {
        onCommentClassifierModelPicked = onPicked
        val opened = tryLaunchPicker {
            commentClassifierModelPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*"))
        }
        if (!opened) {
            onCommentClassifierModelPicked = null
            toast(getString(R.string.plugin_groups_picker_failed))
        }
    }

    private val openPluginDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        pluginPickerOpen = false
        if (uri != null && !isFinishing && !isDestroyed) {
            PluginManagementDialogController.handlePickedPackageUri(
                host = pluginQuickPanelHost,
                uri = uri,
                diagnosticsSnapshot = null
            )
        }
    }

    private val pluginQuickPanelHost: PluginModalHost = object : PluginModalHost {
        override val activity: SkinnedActivity
            get() = this@MainActivity
        override val monetColors: MonetColors
            get() = this@MainActivity.monetColors
        override val isLiquidSkinEffective: Boolean
            get() = this@MainActivity.isModalLiquidSkinEffective
        override val isMaterialYouSkinEffective: Boolean
            get() = this@MainActivity.isModalMaterialYouSkinEffective
        override val supportsFullPluginManagerShortcut: Boolean
            get() = true

        override fun skinCardBackground(color: Int, radiusDp: Float): Drawable =
            this@MainActivity.skinCardBackground(color, radiusDp)

        override fun skinModalBackground(color: Int, radiusDp: Float): Drawable =
            this@MainActivity.modalSurfaceBackground(color, radiusDp)

        override fun skinActionButton(view: NativeTextView, filled: Boolean, radiusDp: Float) =
            this@MainActivity.skinActionButton(view, filled, radiusDp)

        override fun skinStatusChip(view: NativeTextView, accent: Int, radiusDp: Float) =
            this@MainActivity.skinStatusChip(view, accent, radiusDp)

        override fun stylePreparedSkinControls(root: View) =
            this@MainActivity.styleModalSkinControls(root)

        override fun notifyPreparedSkinPositionChanged() =
            this@MainActivity.notifyPreparedSkinPositionChanged()

        override fun currentActiveDialog(): Dialog? =
            activeConfirmDialog ?: activePluginQuickDialog

        override fun onActiveDialogChanged(dialog: Dialog?) {
            activePluginQuickDialog = dialog
        }

        override fun launchImportPluginPicker() {
            if (pluginPickerOpen || isFinishing || isDestroyed) return
            pluginPickerOpen = true
            runCatching {
                openPluginDocumentLauncher.launch(arrayOf("*/*"))
            }.onFailure {
                pluginPickerOpen = false
                toast(PluginManagementDialogController.importPickerFailedMessage(this@MainActivity))
            }
        }

        override fun openFullPluginManager(highlightPluginId: String?) {
            launchPluginManager(highlightPluginId)
        }

        override fun presentModal(
            dialog: Dialog,
            container: BoundedModalContainer,
            onDismissCleanup: () -> Unit,
            onRequestDismiss: () -> Unit,
            anchor: View?,
            morphAnchorBounds: SettingsBackupMotionRect?,
            coverBounds: SettingsBackupMotionRect?,
            recoilAnchor: View?
        ) {
            presentModalDialog(
                dialog = dialog,
                container = container,
                morphAnchor = anchor,
                anchorStyle = AnchorStyle.CONTAINER,
                morphAnchorBounds = morphAnchorBounds,
                coverBounds = coverBounds,
                onDismissed = onDismissCleanup,
                recoilAnchor = recoilAnchor
            )
        }

        override fun dismissModal(
            dialog: Dialog,
            container: View,
            afterDismiss: () -> Unit
        ) {
            dismissWithAnimation(dialog, container, afterDismiss)
        }
    }

    internal var hostBackgroundEditor: HostBackgroundEditor? = null
    internal val hostBackgroundPicker = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            // 系统选择器期间 Activity 可能重建，回到新的编辑器继续导入。
            val editor = hostBackgroundEditor ?: HostBackgroundEditor(this, window.decorView) {
                recreate()
            }.also { hostBackgroundEditor = it; it.show() }
            editor.importImage(uri)
        }
    }

    internal val liquidBackgroundPicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) importLiquidBackground(uri)
    }

    internal val liquidBackgroundPhotoPicker = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        uri?.let(::importLiquidBackground)
    }

    internal val liquidBackgroundGalleryPicker = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.data
        if (result.resultCode == RESULT_OK && uri != null) importLiquidBackground(uri)
    }

    internal val liquidBackgroundGalleryPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            launchLiquidBackgroundGallery(afterGrant = true)
        } else {
            toast(getString(R.string.liquid_background_gallery_permission_denied))
            launchLiquidBackgroundDocumentPicker()
        }
    }

    internal var adskipEnabled = true
    internal var gamecardAdEnabled = true
    internal var hideVideoDetailAppPromotion = false
    internal var hideFollowUpRecommend = false
    internal var bannerAdEnabled = true
    internal var merchAdEnabled = true
    internal var hideLiveHomePromotion = false
    internal var hideHomeGameMenu = false
    internal var hideHomeSearchDefaultWord = false
    internal var homeVerticalOpenDetail = false
    internal var removeHomeRecommendAds = false
    internal var removeHomeRecommendCmV2 = false
    internal var removeHomeRecommendPictures = false
    internal var removeHomeRecommendGamePromotions = false
    internal var homeRecommendTitleFilterEnabled = false
    internal var homeRecommendTitleKeywords = ""
    internal var homeRecommendBlockedTids = ""
    internal var homeRecommendBlockedAuthors = ""
    internal var noLoginEnabled = false
    internal var incognitoEnabled = false
    internal var skipGuestOnboarding = false
    internal var homeRecommendSectionPickEnabled = false
    internal var blockAiDeclaredVideos = false
    internal var blockAiDeclaredVideosStrongMode = false
    /** 强力模式 · 获取 access_key（推荐预检）的用户意图；实际生效还要通用授权。 */
    internal var blockAiDeclaredVideosPrecheck = false
    internal var aiStrongModeEntry: View? = null
    internal var aiStrongModeSummaryView: NativeTextView? = null
    internal fun isBlockAiDeclaredVideosEnabled(): Boolean = blockAiDeclaredVideos
    /** 实验性兼容「获取 access_key」授权；强力模式以它为前提。 */
    internal var biliAccessKeyAuthorized = false
    internal var biliAccessKeySwitch: com.Bilibili_Innocent_Lab.xposedmodule.ui.view.MaterialSwitch? = null
    internal var biliAccessKeyProgrammaticSwitch = false
    internal var videoRelateBlockedAuthors = ""
    internal var videoRelateBlockedTags = ""
    internal var removeHomeRecommendLive = false
    internal var removeHomeRecommendCourses = false
    internal var removeHomeRecommendVertical = false
    internal var removeHomeRecommendLarge = false
    internal var removeHomeRecommendPgc = false
    internal var removeHomeRecommendComic = false
    internal var removeHomeRecommendSpecialCards = false
    private var homeTabHiddenRules = ""
    private var homeComponentHiddenRules = ""
    private var componentPoolBlockedRules = ""
    private var bottomBarHiddenRules = ""
    internal var recommendVideoMinDurationSeconds = 0
    internal var recommendVideoMaxDurationSeconds = 0
    internal var recommendVideoMinPlayCount = 0
    internal var recommendVideoMaxPlayCount = 0
    internal var recommendVideoPublishTimeRule = ""
    internal var removeStoryAds = false
    internal var removeStoryLive = false
    internal var removeStoryGames = false
    internal var removeStoryBangumi = false
    internal var removeStoryCourses = false
    internal var removeStoryShortDrama = false
    internal var removeStoryShopping = false
    internal var removeStoryMovies = false
    internal var removeStoryDocumentaries = false
    internal var removeStoryTv = false
    internal var removeStoryVariety = false
    internal var removeStoryMusic = false
    internal var hideMineVip = false
    internal var keepMineVipSpace = false
    private var mineComponentHiddenRules = ""
    /** 每个面各自节流一次查询；四个面的面板可以互不阻塞地打开。仅在主线程读写。 */
    internal val componentSnapshotQueryInFlight = mutableSetOf<String>()
    /**
     * 「管理推荐屏蔽」要同时拉两个点选观测面，整体节流一次。
     *
     * internal：外移的 `showRecommendationBlocklistDialog` 要用它防重入。
     * 是 Activity 成员而不是文件顶层 `var`——顶层 var 是进程级单例，重建后会残留。
     * 仅在主线程读写（查询回调统一 post 回主线程）。
     */
    internal var recommendationPickQueryInFlight = false
    internal var blockAppUpdate = false
    internal var blockComponentLibraryDownload = false
    internal var hideDynamicCityTab = false
    internal var hideDynamicSchoolTab = false
    internal var preferDynamicVideoTab = false
    internal var showFullNumbers = false
    internal var hidePlayerPortraitControl = false
    internal var hidePlayerInteractiveOverlays = false
    internal var hidePlayerEndPageRecommend = false
    internal var hidePlayerEndPageRecommendAd = false
    internal var hidePlayerPopupPromotion = false
    internal var hidePgcAutoActivityPopup = false
    internal var transparentPlayerStatusBar = false
    // 详情页模块净化（UGC view.v1 顶层字段）；勾选面板保存后由 applyDetailModuleFilterValue 同步。
    internal var removeDetailHonor = false
    internal var removeDetailLiveOrder = false
    internal var removeDetailUgcSeason = false
    internal var removeDetailUpVipLabel = false
    internal var removeDetailTopicTags = false
    internal var removeDetailStaffFollow = false
    internal var removeDetailHotBanner = false
    internal var videoRelateUgcOnly = false
    internal var removeRelateCommercial = false
    internal var removeRelateGame = false
    internal var removeRelateLive = false
    internal var removeRelateCourse = false
    internal var removeRelateSpecial = false
    internal var videoRelateMatchingEnhancementEnabled = false
    internal var videoRelateStrongModeEnabled = false
    internal var videoRelateReasonFilterEnabled = false
    internal var videoRelateReasonFilterKeywords = ""
    internal var playerDefaultQualityQn = 0
    internal var playerCodecPreference = PlayerCodecPreference.FOLLOW_HOST.value
    internal var playerDecodeMode = PlayerDecodeMode.FOLLOW_HOST.value
    internal var playerBufferMode = PlayerBufferMode.FOLLOW_HOST.value
    internal var playerBufferSeconds = PlayerBufferConfig.DEFAULT_SECONDS
    internal var playerBufferMemoryMb = PlayerBufferConfig.DEFAULT_MEMORY_MB
    internal var playerBufferDiskMb = PlayerBufferConfig.DEFAULT_DISK_MB
    internal var playerBufferWifiOnly = PlayerBufferConfig.DEFAULT_WIFI_ONLY
    internal var playerDisableLongPress = false
    internal var playerLongPressSpeedPercent = 0
    internal var playerDefaultSpeedPercent = 0
    internal var playerSpeedMenuPercents: List<Int> = emptyList()
    internal var blockTeenagersModePrompt = false
    internal var removeCommentSearchLinks = false
    internal var removeCommentEmptyGuide = false
    internal var removeCommentVoteWidgets = false
    internal var removeCommentFollowButtons = false
    internal var removeCommentQoe = false
    internal var removeCommentOperations = false
    internal var removeCommentHotspot = false
    internal var removeCommentReplyButton = false
    internal var blockCommentQuickReply = false
    internal var hideCommentSection = false
    internal var replyTopologyEnabled = false
    internal var commentClassicStyle = false
    internal var commentKeywordFilterEnabled = false
    internal var commentFilterKeywords = ""
    internal var commentMinLevelFilterEnabled = false
    internal var commentMinLevel = CommentFilterFeatureInstaller.DEFAULT_MIN_LEVEL
    internal var dynamicKeywordFilterEnabled = false
    internal var semanticJevSummaryView: NativeTextView? = null
    internal var dynamicSemanticFilterEnabled = false
    internal var danmakuSemanticFilterEnabled = false
    internal var commentSemanticFilterEnabled = false
    internal var videoSemanticFilterEnabled = false
    internal var dynamicFilterKeywords = ""
    internal var dynamicAuthorFilterEnabled = false
    internal var dynamicAuthorFilterRules = ""
    internal var removeDynamicPromotions = false
    internal var removeDynamicChargeOnly = false
    internal var hideDynamicTopicList = false
    internal var hideDynamicFrequentVisits = false
    internal var removeDynamicLiveUpEntries = false
    internal var removeSearchCommercial = false
    internal var hideSearchHomeRecommend = false
    internal var searchKeywordFilterEnabled = false
    internal var searchFilterKeywords = ""
    internal var searchAuthorFilterEnabled = false
    internal var searchAuthorFilterRules = ""
    internal var removeAtOnlyComments = false
    internal var commentUserFilterEnabled = false
    internal var commentUserFilterRules = ""
    internal var commentFishFilterEnabled = false
    internal var commentFishSensitivity = FishScorePolicy.Sensitivity.DEFAULT.id
    internal var commentFishBuiltInRule = BuiltInCommentRule.LEGACY.id
    internal var commentFishEngineMode = com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.OjinjinEngineMode.DEFAULT.id
    internal var commentFishStrongMode = false
    internal var commentFishNicknameWords = ""
    internal var commentFishTextWords = ""
    internal var commentFishWhitelist = ""
    internal var commentFishProtectHighLevel = true
    internal var danmakuWeightFilterEnabled = false
    internal var danmakuWeightMinimum = DanmakuPurifyPolicy.DEFAULT_MINIMUM_WEIGHT
    internal var removeVipColorfulDanmaku = false
    internal var blockLiveRoomSwitch = false
    internal var liveRoomElementsEnabled = false
    internal var playerLandscapeElementsEnabled = false
    internal var liveRoomDoubleTapPause = false
    internal var purifyShareContent = false
    internal var shareMiniProgramDirectLink = false
    internal var weChatShareCompat = false
    internal var forceExternalBrowser = false
    internal var systemMediaNotification = false
    internal var homeFrameLegacyLock = false
    internal var homeRecommendEarlyLoad = false
    internal var feedPreventAutoRefresh = false
    internal var vipAutoClaimExperience = false
    internal var vipAutoClaimBcoin = false
    internal var vipAutoClaimAccountSummaryView: NativeTextView? = null
    internal var cloudKeyFreeze = false
    internal var cloudKeyFreezeRules = ""
    internal var cloudKeyFreezeObserve = false
    internal var cloudKeyFreezePicked = ""
    internal var splashAutoNight = false
    internal var brandSplashSkip = false
    internal var brandSplashCustom = false
    internal var showBvAsAv = false
    internal var purifySplashAds = false
    internal var freeCopyEnabled = true
    internal var freeCopyDescEnabled = true
    internal var freeCopyTitleEnabled = false
    internal var freeCopyLightMode = false
    internal var freeCopyAutoLight = false
    internal var refreshCopyAppearanceOptions: () -> Unit = {}
    internal var hostBottomBarLiquidGlass = false
    internal var hostBottomBarGlassAppearance = com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.HostChromeAppearance()
    internal var hostBottomBarTouchGlow = false
    internal var hostVideoCards = false
    internal var hostCardMaterial = com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.HostCardMaterial.ORIGINAL
    internal var hostVideoCardRadiusDp = -1
    internal var hostHomeCardHorizontalDp = -1
    internal var hostHomeCardVerticalDp = -1
    internal var hostBottomBarCompact = false
    internal var hostBottomBarIconOnly = false
    internal var hostMineGarbDim = true
    internal var hostBottomBarBadgeAccent = false
    internal var hostWindowBlur = false
    internal var hostUiPowerSaving = true
    internal var hostTopBarLiquidGlass = false
    internal var hostTopBarGlassAppearance = com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.HostChromeAppearance()
    internal var hostTopBarTouchGlow = false

    /** 亮色开关二次确认进行中标志（防 setOnCheckedChangeListener 重入递归） */
    internal var autoLightConfirmInProgress = false

    /** 程序化 setChecked（UI 同步）时抑制开关 listener 回触发 */
    internal var programmaticSwitch = false

    /** 手动亮色开关引用（自由复制区） */
    internal var manualLightSwitch: com.Bilibili_Innocent_Lab.xposedmodule.ui.view.MaterialSwitch? = null

    /** 自动跟随开关引用（美化栏的复制气泡外观） */
    internal var autoLightSwitch: com.Bilibili_Innocent_Lab.xposedmodule.ui.view.MaterialSwitch? = null

    /** 手动亮色开关下方 tip 引用（动态动画切换文本） */
    internal var lightModeTipView: NativeTextView? = null
    internal var playerQualitySummaryView: NativeTextView? = null
    internal var playerCodecPreferenceSummaryView: NativeTextView? = null
    internal var playerDecodeModeSummaryView: NativeTextView? = null
    internal var playerBufferSummaryView: NativeTextView? = null
    internal var playerLongPressSpeedSummary: NativeTextView? = null
    internal var playerDefaultSpeedSummary: NativeTextView? = null
    internal var playerSpeedMenuSummary: NativeTextView? = null
    internal var homeTabRulesSummaryView: NativeTextView? = null
    internal var homeRecommendTitleSummaryView: NativeTextView? = null
    internal var cloudKeyFreezeRulesSummaryView: NativeTextView? = null
    internal var cloudKeyFreezePickedSummaryView: NativeTextView? = null
    internal var homeRecommendBlockedTidsSummaryView: NativeTextView? = null
    internal var homeRecommendBlockedAuthorsSummaryView: NativeTextView? = null
    internal var videoRelateBlockedAuthorsSummaryView: NativeTextView? = null
    internal var videoRelateBlockedTagsSummaryView: NativeTextView? = null
    internal var homeRecommendFilterEntryView: View? = null
    internal var homeRecommendFilterSummaryView: NativeTextView? = null
    internal var homeComponentRulesSummaryView: NativeTextView? = null
    internal var componentPoolRulesSummaryView: NativeTextView? = null
    internal var mineComponentRulesSummaryView: NativeTextView? = null
    internal var bottomBarRulesSummaryView: NativeTextView? = null
    internal var recommendVideoDurationSummaryView: NativeTextView? = null
    internal var recommendVideoPlayCountSummaryView: NativeTextView? = null
    internal var recommendVideoPublishTimeSummaryView: NativeTextView? = null
    internal var commentKeywordSummaryView: NativeTextView? = null
    internal var commentLevelSummaryView: NativeTextView? = null
    internal var commentUserFilterSummaryView: NativeTextView? = null
    internal var dynamicKeywordSummaryView: NativeTextView? = null
    internal var dynamicAuthorSummaryView: NativeTextView? = null
    internal var searchKeywordSummaryView: NativeTextView? = null
    internal var searchAuthorSummaryView: NativeTextView? = null
    internal var danmakuWeightSummaryView: NativeTextView? = null
    internal var portraitContentFilterSummaryView: NativeTextView? = null
    internal var videoRelateFilterSummaryView: NativeTextView? = null
    internal var detailAppPromotionOverlapHintView: NativeTextView? = null
    internal var detailModuleFilterSummaryView: NativeTextView? = null
    internal var storyActionIconsSummaryView: NativeTextView? = null
    /** 设置备份入口及标题：用于跨 Activity 容器形变的来源坐标。 */
    internal var settingsBackupEntryView: View? = null
    internal var settingsBackupEntryTitleView: NativeTextView? = null
    /** 插件管理入口及标题：用于跨 Activity 容器形变的来源坐标。 */
    internal var pluginManagerEntryView: View? = null
    internal var pluginManagerEntryTitleView: NativeTextView? = null
    internal var roamingCompatEnabled = false
    internal var noRootDesiredEnabled = false
    internal var predictiveBackEnabled = false
    internal var logEnabled = true
    internal var logVerbose = true

    /** 实验性功能主栏下的两个独立二级菜单。 */
    internal var experimentalSettingsRoot: View? = null
    internal var appearanceContent: View? = null
    internal var appearanceChevron: View? = null
    private var appearanceExpanded = false
    internal var compatibilityContent: View? = null
    internal var compatibilityChevron: View? = null
    private var compatibilityExpanded = false

    /** 各可展开分节的形变驱动器，以内容 View 为键；视图树重建时随清场一并释放。 */
    private val sectionExpansionControllers =
        HashMap<View, SectionExpansionController>()

    /** 两个按用途拆分的进阶菜单，沿用同一属性动画。 */
    internal var purificationSettingsRoot: View? = null
    internal var enhancementSettingsRoot: View? = null
    internal var beautificationSettingsRoot: View? = null
    internal var purificationAdvancedContent: View? = null
    internal var purificationAdvancedChevron: View? = null
    private var purificationAdvancedExpanded = false
    internal var enhancementAdvancedContent: View? = null
    internal var enhancementAdvancedChevron: View? = null
    private var enhancementAdvancedExpanded = false

    /** 净化和增强都按区域独立折叠；只有跨页面共享过滤保留直接入口。 */
    internal enum class AdvancedSettingsCategory(
        val section: SettingsSearchSection,
        @StringRes val titleRes: Int
    ) {
        PURIFY_HOME(SettingsSearchSection.PURIFICATION_ADVANCED, R.string.advanced_purify_home),
        PURIFY_NAVIGATION(SettingsSearchSection.PURIFICATION_ADVANCED, R.string.advanced_purify_navigation),
        PURIFY_SEARCH(SettingsSearchSection.PURIFICATION_ADVANCED, R.string.advanced_purify_search),
        PURIFY_MINE(SettingsSearchSection.PURIFICATION_ADVANCED, R.string.advanced_purify_mine),
        PURIFY_PLAYBACK(SettingsSearchSection.PURIFICATION_ADVANCED, R.string.advanced_purify_playback),
        PURIFY_COMMENTS(SettingsSearchSection.PURIFICATION_ADVANCED, R.string.advanced_purify_comments),
        PURIFY_STARTUP(SettingsSearchSection.PURIFICATION_ADVANCED, R.string.advanced_purify_startup),
        PURIFY_SHARE(SettingsSearchSection.PURIFICATION_ADVANCED, R.string.advanced_purify_share),
        PURIFY_SHARED(SettingsSearchSection.PURIFICATION_ADVANCED, R.string.advanced_purify_shared),
        ENHANCE_BROWSING(SettingsSearchSection.ENHANCEMENT_ADVANCED, R.string.advanced_enhance_browsing),
        ENHANCE_PLAYBACK(SettingsSearchSection.ENHANCEMENT_ADVANCED, R.string.advanced_enhance_playback),
        ENHANCE_LIVE(SettingsSearchSection.ENHANCEMENT_ADVANCED, R.string.advanced_enhance_live),
        ENHANCE_COMMENTS(SettingsSearchSection.ENHANCEMENT_ADVANCED, R.string.advanced_enhance_comments),
        ENHANCE_DISPLAY(SettingsSearchSection.ENHANCEMENT_ADVANCED, R.string.number_display_settings),
        ENHANCE_SYSTEM(SettingsSearchSection.ENHANCEMENT_ADVANCED, R.string.advanced_enhance_system);

        val collapsible: Boolean
            get() = this != PURIFY_SHARED
    }

    private data class AdvancedCategorySection(
        val header: View,
        val content: View,
        val chevron: View?,
        var expanded: Boolean = false
    )

    internal val advancedCategoryMarkers =
        linkedMapOf<AdvancedSettingsCategory, NativeTextView>()
    private val advancedCategorySections =
        linkedMapOf<AdvancedSettingsCategory, AdvancedCategorySection>()

    private val expansionSecondarySections = setOf(
        SettingsSearchSection.PURIFICATION_ADVANCED,
        SettingsSearchSection.ENHANCEMENT_ADVANCED,
        SettingsSearchSection.APPEARANCE,
        SettingsSearchSection.COMPATIBILITY,
    )
    private var settingsExpansionState = createSettingsExpansionState()

    /** 免 Root 配置只在用户明确开启后同步；回调不得持有 Activity 或 View。 */
    internal var noRootPrefsBridge: SharedPreferences? = null
    internal var liveApplyStatusView: NativeTextView? = null
    internal var roamingCacheStatusView: NativeTextView? = null
    internal var roamingCacheRestartView: View? = null
    private var roamingCacheQueryPending = false

    internal fun checkRoamingCache() {
        if (roamingCacheQueryPending) return
        if (!roamingCompatEnabled || !NoRootSupportStore.isDesiredEnabled(applicationContext)) {
            roamingCacheStatusView?.setText(if (!roamingCompatEnabled) R.string.roaming_cache_disabled else R.string.roaming_cache_unavailable)
            roamingCacheRestartView?.visibility = View.GONE
            return
        }
        roamingCacheQueryPending = true
        roamingCacheStatusView?.setText(R.string.roaming_cache_waiting)
        roamingCacheRestartView?.visibility = View.GONE
        val ref = WeakReference(this)
        com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.NPatchRoamingStatus.query(applicationContext) { response ->
            ref.get()?.let { activity ->
                activity.roamingCacheQueryPending = false
                if (activity.isFinishing || activity.isDestroyed) return@let
                val status = when {
                    !activity.roamingCompatEnabled -> com.Bilibili_Innocent_Lab.xposedmodule.hook.roaming.RoamingCacheStatus.DISABLED
                    !NoRootSupportStore.isDesiredEnabled(activity.applicationContext) -> com.Bilibili_Innocent_Lab.xposedmodule.hook.roaming.RoamingCacheStatus.UNAVAILABLE
                    else -> response
                }
                activity.roamingCacheStatusView?.setText(when (status) {
                    com.Bilibili_Innocent_Lab.xposedmodule.hook.roaming.RoamingCacheStatus.DISABLED -> R.string.roaming_cache_disabled
                    com.Bilibili_Innocent_Lab.xposedmodule.hook.roaming.RoamingCacheStatus.WAITING,
                    com.Bilibili_Innocent_Lab.xposedmodule.hook.roaming.RoamingCacheStatus.REBUILDING -> R.string.roaming_cache_waiting
                    com.Bilibili_Innocent_Lab.xposedmodule.hook.roaming.RoamingCacheStatus.READY_NEXT_START -> R.string.roaming_cache_ready
                    com.Bilibili_Innocent_Lab.xposedmodule.hook.roaming.RoamingCacheStatus.REUSED -> R.string.roaming_cache_reused
                    else -> R.string.roaming_cache_unavailable
                })
                activity.roamingCacheRestartView?.visibility = if (status ==
                    com.Bilibili_Innocent_Lab.xposedmodule.hook.roaming.RoamingCacheStatus.READY_NEXT_START) View.VISIBLE else View.GONE
            }
        }
    }
    private var liveApplyPending = false

    internal fun applyNPatchValues() {
        if (liveApplyPending) return
        val bridge = noRootPrefsBridge
        val channel = HostConfigChannels.read(applicationContext)
        if (bridge == null || channel == HostConfigChannel.STANDARD ||
            com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.EmbeddedModePolicy.isSettingsBlocked(applicationContext) ||
            channel == HostConfigChannel.NPATCH && !NoRootSupportStore.isDesiredEnabled(applicationContext)) {
            liveApplyStatusView?.setText(R.string.npatch_live_failed)
            return
        }
        liveApplyPending = true
        liveApplyStatusView?.setText(R.string.npatch_live_working)
        val ref = WeakReference(this)
        val app = applicationContext
        com.Bilibili_Innocent_Lab.xposedmodule.runtime.restart.RestartConfigBarrier.flush(
            app, bridge, noRoot = channel == HostConfigChannel.NPATCH) { flushed ->
            if (!flushed || HostConfigChannels.read(app) != channel) {
                Handler(Looper.getMainLooper()).post {
                    ref.get()?.let { activity ->
                        activity.liveApplyPending = false
                        activity.liveApplyStatusView?.setText(R.string.npatch_live_failed)
                    }
                }
            } else com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.NPatchLiveConfig.applyFromSettings(app) { report ->
                ref.get()?.let { activity ->
                    activity.liveApplyPending = false
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        activity.liveApplyStatusView?.text = if (report.status in setOf("APPLIED", "UNCHANGED", "RESTART_REQUIRED"))
                            activity.getString(R.string.npatch_live_result, report.applied, report.deferred)
                        else activity.getString(R.string.npatch_live_failed)
                    }
                }
            }
        }
    }
    internal var noRootSwitch: com.Bilibili_Innocent_Lab.xposedmodule.ui.view.MaterialSwitch? = null
    internal var noRootStatusView: NativeTextView? = null
    /** B12：状态未确认/未生效时的唯一操作入口（验证或打开 NPatch Manager）。 */
    internal var noRootActionView: NativeTextView? = null
    internal var noRootProgrammaticSwitch = false

    /** 激活卡片需要同时聚合 LSPosed 状态与经过版本校验的免 Root heartbeat。 */
    private var activationCardView: View? = null
    /** 顶部工具栏：由 SettingsHomePresenter 提为悬浮层，盖在滚动内容之上。 */
    private var settingsFloatingToolbar: View? = null
    private var activationIconView: android.widget.ImageView? = null
    private var activationTitleView: NativeTextView? = null
    private var activationSourceView: NativeTextView? = null
    private var activationVersionView: NativeTextView? = null
    /** 诊断中心入口及标题：用于从点击区域连续形变到全屏页面。 */
    private var diagnosticsEntryView: View? = null
    private var diagnosticsEntryTitleView: NativeTextView? = null
    private var diagnosticsSummaryView: NativeTextView? = null
    private val activationMainHandler = Handler(Looper.getMainLooper())
    private var frameworkStatusCheckPending = true
    private var frameworkServiceObserved = false
    private val lspatchActivationReceiptTracker = LspatchActivationReceiptTracker()

    /**
     * 模块与宿主的 Android 用户空间关系。`renderActivationUi` 会被框架状态回调、皮肤刷新和
     * 免 Root 状态变化反复调用，因此这里缓存 `onStart` 采集的一次 PackageManager 结果，不在
     * 渲染路径里重复查询。未采集前按主用户处理，不产生任何提示。
     */
    private var moduleUserSpace = AndroidUserSpaceSnapshot.PRIMARY
    private val frameworkStatusTimeout = Runnable {
        frameworkStatusCheckPending = false
        if (userTermsDecision.isAuthorized &&
            lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        ) {
            renderActivationUi()
        }
    }
    private val frameworkStatusListener = ModernFrameworkStatusListener { status ->
        activationMainHandler.post {
            if (status.connected) {
                frameworkServiceObserved = true
                frameworkStatusCheckPending = false
                activationMainHandler.removeCallbacks(frameworkStatusTimeout)
            } else if (frameworkServiceObserved) {
                // 已连接服务死亡与首次等待不同：立即显示连接中断，不重新伪装成“确认中”。
                frameworkStatusCheckPending = false
                activationMainHandler.removeCallbacks(frameworkStatusTimeout)
            }
            if (com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.LspatchRuntimeProfiles.usesDirectConfig(applicationContext, status)) {
                requestLspatchHostReceipt(status)
            } else {
                lspatchActivationReceiptTracker.clearConnectionEvidence()
            }
            if (userTermsDecision.isAuthorized &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            ) {
                renderActivationUi(status)
            } else {
                termsAuthorizationSnapshot?.let(::renderPendingTermsUi)
                renderTermsGateDiagnostics()
            }
        }
    }
    private val userTermsAuthorizationListener = UserTermsAuthorizationListener { snapshot ->
        activationMainHandler.post {
            termsAuthorizationSnapshot = snapshot
            val decision = snapshot.consentState.decision
            if (decision.isAuthorized) {
                val authorizationJustCompleted = didUserTermsAuthorizationComplete(
                    previous = userTermsDecision,
                    current = decision
                )
                userTermsDecision = decision
                if (authorizationJustCompleted &&
                    !termsDecisionActionInProgress &&
                    lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                ) {
                    termsDecisionActionInProgress = true
                    recreate()
                }
            } else if (snapshot.consentState.isAcceptancePending) {
                renderPendingTermsUi(snapshot)
            } else {
                renderTermsGateDiagnostics()
            }
        }
    }

    /** 当前活动的确认弹窗：Activity 销毁时主动 dismiss，避免 WindowLeaked */
    internal var activeConfirmDialog: Dialog? = null
    internal val settingDependencies = SettingsDependencyBindings()
    internal val settingsDestinations = SettingsDestinationRegistry<View>()
    internal var pendingHighlightsFrom: Int? = null
    private var pendingHighlightsAutomatic = true
    internal var releaseHighlightsDialog: Dialog? = null
    internal var activeHighlightsFrom: Int? = null
    internal var activeHighlightsAutomatic = true
    private var pendingHighlightDestination: String? = null
    private var highlightNavigationInFlight = false
    private var highlightNavigationGeneration = 0L
    private var highlightsLayoutPending = false
    private var highlightsDisposed = false
    private val showHighlightsWhenIdle = Runnable {
        if (highlightsDisposed || isFinishing || isDestroyed) return@Runnable
        if (highlightNavigationInFlight || (pendingHighlightsFrom == null && pendingHighlightDestination == null)) return@Runnable
        val root = settingsSearchRoot
        val eligible = ReleaseHighlightsPolicy.canShow(updateUiResumed, userTermsDecision.isAuthorized,
            root != null && root.isLaidOut, hasWindowFocus(), activeConfirmDialog?.isShowing == true,
            !telemetryDisclosurePrompted && TelemetryStore.needsDisclosureReview(applicationContext),
            updateCheckCoordinator.isBusy())
        if (!eligible) return@Runnable
        val destination = pendingHighlightDestination
        if (destination != null) {
            pendingHighlightDestination = null
            revealHighlightDestination(destination)
        } else pendingHighlightsFrom?.let { showReleaseHighlights(it, pendingHighlightsAutomatic) }
    }

    private val prewarmPluginManagerWhenIdle = Runnable {
        if (isFinishing || isDestroyed || !updateUiResumed || !userTermsDecision.isAuthorized) return@Runnable
        if (!PluginManagementDialogController.hasWarmEmbeddedSnapshot()) {
            PluginManagementDialogController.prewarmAsync(
                context = applicationContext,
                includeCatalogNetworkRefresh = false
            )
        }
    }

    /** Liquid 专用共享回弹层；滚动内容和根背景切片在同一 RenderNode 中形变。 */
    private var liquidStretchScrollTarget: View? = null
    private var liquidStretchViewport: View? = null
    /** 设置搜索只持有当前 Activity 的控件树，销毁时与其他 View 引用一起释放。 */
    private var settingsSearchRoot: ViewGroup? = null
    private var settingsSearchScrollView: androidx.core.widget.NestedScrollView? = null
    internal var settingsHome: SettingsHomePresenter? = null
    internal var settingStore: SettingStore? = null
    internal val settingsState = SettingsStateHolder(preferencesProvider = { runCatching { prefs() }.getOrNull() })
    private var settingModelPreferences: SharedPreferences? = null
    private val settingModelListener = SharedPreferences.OnSharedPreferenceChangeListener { preferences, key ->
        runOnUiThread {
            val store = settingStore ?: return@runOnUiThread
            val snapshot = ModuleUiSettings.read(preferences)
            store.descriptors.filter { it.favoriteEligible && (key == null || it.storageKey == key) }.forEach {
                val confirmed = snapshot.bool(it.storageKey)
                synchronizeSettingField(it.storageKey, confirmed)
                store.checked(it.id, confirmed)
            }
            refreshSettingAvailability()
        }
    }
    private val settingsRevealRequest = SettingsRevealRequest()
    private var settingsSearchHighlightView: View? = null
    private var settingsSearchHighlightDrawable: GradientDrawable? = null
    private var settingsSearchHighlightAnimator: ValueAnimator? = null
    private var settingsSearchHighlightRunnable: Runnable? = null

    /** 用户条款决定与等待 API 102 同步状态；授权完成后随 recreate 进入主界面。 */
    internal var userTermsDecision = UserTermsDecision.UNDECIDED
    internal var termsConsentState = UserTermsConsentState(UserTermsDecision.UNDECIDED)
    internal var termsAuthorizationSnapshot: UserTermsAuthorizationSnapshot? = null
    internal var termsDecisionActionInProgress = false

    /** 条款弹窗/等待页的提示与框架管理器入口，只持有当前 Activity 的 View。 */
    internal var termsDialogHintView: NativeTextView? = null
    internal var termsManagerLauncher: NativeTextView? = null
    internal var compatibilityModeSwitch: androidx.appcompat.widget.SwitchCompat? = null
    internal var compatibilityProgrammaticSwitch = false
    internal var compatibilityRetryButton: View? = null
    internal var compatibilityRetryHint: View? = null
    internal val compatibilityRetryTracker = CompatibilityRetryTracker()
    internal var compatibilityPendingRetry: PendingCompatibilityRetry? = null
    internal var termsPendingStatusView: NativeTextView? = null
    internal var termsDiagnosticsValueView: NativeTextView? = null

    /** Liquid renderer 的同一 Activity 失败只处理一次，避免重复 toast/recreate。 */
    // internal：外移的 SkinSummaryPresenter 要用；扩展函数看不见 private 成员。
    internal var skinFailureHandled = false

    /** 高级材质开关回退时抑制监听器重入；与 SPEC 开关同一模式。 */
    internal var advancedMaterialProgrammaticSwitch = false
    internal var materialColorSpecProgrammaticSwitch = false

    /** 自定义背景导入只允许单飞；文件解码、哈希和原子替换全部离开主线程。 */
    internal val liquidBackgroundWorker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "liquid-background-import").apply { isDaemon = true }
    }
    internal var liquidBackgroundTask: Future<*>? = null
    internal var liquidBackgroundImportInProgress = false
    // internal：外移的 SkinSummaryPresenter 要用；扩展函数看不见 private 成员。
    internal var liquidBackgroundSummaryView: NativeTextView? = null
    internal var liquidBackgroundDialog: Dialog? = null
    internal var liquidBackgroundDialogContainer: NativeLinearLayout? = null

    /** GitHub 请求只允许单飞；切换渠道时保留最后一次手动请求并抑制过期结果。 */
    private val updateCheckCoordinator = UpdateCheckCoordinator()
    internal val updateUiHandler = Handler(Looper.getMainLooper())
    private val updateUiOwner = ColdStartUpdateSession.newOwner()
    internal var updateUiResumed = false
    private var githubUpdateBadge: NativeTextView? = null
    private val updateNoticeObserver: () -> Unit = { renderUpdateBadge() }
    private val coldStartUpdateCheck = Runnable {
        if (updateUiResumed && userTermsDecision.isAuthorized &&
            ColdStartUpdateSession.state.claimAutomatic(updateUiOwner, android.os.SystemClock.elapsedRealtime())) {
            checkForUpdates(manual = false)
        }
    }

    private fun scheduleColdStartUpdate() {
        if (!updateUiResumed || !userTermsDecision.isAuthorized || githubUpdateBadge == null) return
        val now = android.os.SystemClock.elapsedRealtime()
        ColdStartUpdateSession.state.resume(updateUiOwner, now)
        updateUiHandler.removeCallbacks(coldStartUpdateCheck)
        ColdStartUpdateSession.state.remainingMs(updateUiOwner, now)?.let {
            updateUiHandler.postDelayed(coldStartUpdateCheck, it)
        }
    }

    internal fun renderUpdateBadge() {
        val badge = githubUpdateBadge ?: return
        val notice = ColdStartUpdateSession.state.noticeFor(UpdateChannelStore.read(applicationContext))
        LumenAnimator.property(badge).setListener(null).cancel()
        if (notice == null) {
            if (!updateUiResumed || badge.visibility != View.VISIBLE) {
                badge.visibility = View.INVISIBLE
                return
            }
            LumenAnimator.property(badge).alpha(0f).scaleX(0.55f).scaleY(0.7f)
                .setDuration(180L).setInterpolator(emphasizedDecelerate)
                .setListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        badge.visibility = View.INVISIBLE
                        LumenAnimator.property(badge).setListener(null)
                    }
                }).start()
            return
        }
        badge.contentDescription = getString(R.string.github_new_update_description, notice.release.tagName)
        if (!updateUiResumed) return
        if (badge.visibility != View.VISIBLE) {
            badge.alpha = 0f
            badge.scaleX = 0.55f
            badge.scaleY = 0.7f
            badge.translationX = 4f * resources.displayMetrics.density
            badge.translationY = 3f * resources.displayMetrics.density
            badge.visibility = View.VISIBLE
        }
        badge.pivotX = 0f
        badge.pivotY = badge.height.toFloat()
        LumenAnimator.property(badge).alpha(1f).scaleX(1f).scaleY(1f).translationX(0f).translationY(0f)
            .setDuration(320L).setInterpolator(emphasizedDecelerate).start()
    }

    /** 日志详细度档位描述 TextView（档位选择器本体由 LogSegmentScrubBar 自管理） */
    internal var logLevelDesc: android.widget.TextView? = null

    // Material You 标准动效插值器
    internal val emphasizedDecelerate = LumenEasing.emphasizedDecelerate()   // 展开（减速收尾）
    internal val emphasizedAccelerate = LumenEasing.emphasizedAccelerate()   // 收起（加速开始）
    // 超长二级菜单使用独立的 Material 3 风格曲线：快速建立反馈，保留更长的柔和收尾。
    // 不复用上方插值器，避免改变弹窗、日志滑块等已有动画的节奏。
    internal val secondaryExpandInterpolator = LumenEasing.secondaryExpand()
    internal val secondaryCollapseInterpolator = LumenEasing.secondaryCollapse()

    /** 生成圆角背景（应用 Monet 动态色） */
    private fun roundedColor(color: Int): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = resources.displayMetrics.density * 15f
            setColor(color)
        }

    /** 生成滑动滑块背景（primary 圆角，随选中项滑动） */
    internal fun logLevelThumbBg(): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = resources.displayMetrics.density * 10f
            setColor(monetColors.primary)
        }

    /**
     * 切换日志详细度档位：写偏好 + 描述联动。
     * 滑块滑动、文字颜色渐变与弹簧回弹均由 LogSegmentScrubBar 内部完成。
     */
    internal fun commitLogLevel(index: Int) {
        val verbose = index == 1
        runCatching {
            prefs().edit {
                putString(
                    HookEntry.PREF_LOG_LEVEL,
                    if (verbose) HookEntry.LOG_LEVEL_COMPLETE else HookEntry.LOG_LEVEL_MINIMAL
                )
            }
        }.onFailure { t ->
            Log.e("BilibiliInnocentLab", "write log level failed", t)
        }
        logVerbose = verbose
        updateLogLevelDesc()
    }

    /** 更新档位描述文本（跟随当前 logVerbose） */
    private fun updateLogLevelDesc() {
        val desc = logLevelDesc ?: return
        desc.text = getString(if (logVerbose) R.string.log_level_complete_desc else R.string.log_level_minimal_desc)
    }

    internal fun currentNoRootDisplayState(): NoRootDisplayState {
        val appContext = applicationContext
        val desired = NoRootSupportStore.isDesiredEnabled(appContext)
        return NoRootSupportState.displayState(
            sdkInt = AndroidVersion.code,
            status = NoRootSupportStore.readStatus(appContext),
            currentSnapshot = NoRootSupportStore.readSnapshot(appContext),
            currentTargetVersionCode = installedBilibiliVersionCode(),
            currentTargetUpdateTime = installedBilibiliLastUpdateTime(),
            scope = if (desired) {
                NPatchScopeProbe.cached(appContext)
            } else {
                NPatchScopeProbe.ScopeState.UNKNOWN
            },
            probe = HostRuntimeProbeClient.status(),
            embeddedModeBlocked = com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.EmbeddedModePolicy
                .isSettingsBlocked(appContext)
        )
    }

    /** “未确认”卡片要把最近一次宿主回执的时间说清楚，否则用户无从判断该不该验证。 */
    private fun lastReceiptLabel(): CharSequence = DateUtils.getRelativeTimeSpanString(
        NoRootSupportStore.lastReceiptReceivedAt(applicationContext),
        System.currentTimeMillis(),
        DateUtils.MINUTE_IN_MILLIS
    )

    /** 查询失败时返回 0；状态归并据此拒绝把旧宿主 heartbeat 视为当前激活。 */
    private fun installedBilibiliVersionCode(): Long = runCatching {
        packageManager.getPackageInfo(NoRootSupportState.TARGET_PACKAGE, 0)
            .versionCodeCompat
    }.getOrDefault(0L)

    private fun installedBilibiliLastUpdateTime(): Long = runCatching {
        packageManager.getPackageInfo(NoRootSupportState.TARGET_PACKAGE, 0).lastUpdateTime
    }.getOrDefault(0L)

    @StringRes
    internal fun noRootStatusText(state: NoRootDisplayState): Int = when (state) {
        NoRootDisplayState.UNSUPPORTED_OS -> R.string.no_root_status_unsupported_os
        NoRootDisplayState.EMBEDDED_UNSUPPORTED -> R.string.embedded_mode_unsupported
        NoRootDisplayState.DISABLED -> R.string.no_root_status_disabled
        NoRootDisplayState.CHECKING -> R.string.no_root_status_checking
        NoRootDisplayState.MANAGER_MISSING -> R.string.no_root_status_manager_missing
        NoRootDisplayState.MODULE_NOT_REGISTERED -> R.string.no_root_status_module_not_registered
        NoRootDisplayState.SCOPE_MISSING -> R.string.no_root_status_scope_missing
        NoRootDisplayState.CONFIRMING -> R.string.no_root_status_confirming
        NoRootDisplayState.UNCONFIRMED -> R.string.no_root_status_unconfirmed
        NoRootDisplayState.NOT_RUNNING -> R.string.no_root_status_not_running
        NoRootDisplayState.SYNCING -> R.string.no_root_status_syncing
        NoRootDisplayState.RESTART_REQUIRED -> R.string.no_root_status_restart_required
        NoRootDisplayState.DISABLE_RESTART_REQUIRED ->
            R.string.no_root_status_disable_restart_required
        NoRootDisplayState.DISABLE_RESTART_REQUIRED_ACTIVE ->
            R.string.no_root_status_disable_restart_required
        NoRootDisplayState.ACTIVE -> R.string.no_root_status_active
        NoRootDisplayState.CONNECTION_TIMEOUT -> R.string.no_root_status_connection_timeout
        NoRootDisplayState.ERROR -> R.string.no_root_status_error
    }

    /** 刷新免 Root 状态；激活卡片使用同一份已校验状态快照单独归并。 */
    private fun renderNoRootUi() {
        val state = currentNoRootDisplayState()
        noRootDesiredEnabled = NoRootSupportStore.isDesiredEnabled(applicationContext)
        noRootProgrammaticSwitch = true
        noRootSwitch?.apply {
            isChecked = noRootDesiredEnabled
            isEnabled = noRootDesiredEnabled ||
                (
                    AndroidVersion.isAtLeast(AndroidVersion.P) &&
                        state != NoRootDisplayState.EMBEDDED_UNSUPPORTED &&
                        noRootPrefsBridge != null
                    )
        }
        noRootProgrammaticSwitch = false
        // 补丁信息要查一次 PackageManager，同一轮渲染只读一次并传给状态行和按钮。
        val patch = com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.NPatchRuntimeProfiles.read(applicationContext)
        val embedded = patch.mode == com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.NPatchMode.EMBEDDED
        noRootStatusView?.text = if (embedded && state != NoRootDisplayState.EMBEDDED_UNSUPPORTED) getString(noRootStatusText(state)) + "\n" +
            getString(R.string.npatch_embed_usage) else getString(noRootStatusText(state))
        renderNoRootAction(state, patch)

        renderActivationUi(noRootState = state)
        refreshNoRootScope()
    }

    /** B12：只在需要用户出手时给一个入口，其余状态收起避免噪声。 */
    private fun renderNoRootAction(
        state: NoRootDisplayState,
        patch: com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.NPatchRuntimeProfile
    ) {
        val actionView = noRootActionView ?: return
        val label: Int
        val click: () -> Unit
        when (NoRootActionPolicy.kind(state, patch)) {
            NoRootActionKind.VERIFY -> {
                label = R.string.no_root_action_verify
                click = ::verifyNoRootHostRuntime
            }
            NoRootActionKind.JOIN_SCOPE -> {
                label = R.string.no_root_action_add_scope
                click = { showScopeJoinConfirmDialog(actionView) }
            }
            NoRootActionKind.OPEN_MANAGER -> {
                label = R.string.no_root_action_open_manager
                click = ::openNpatchManager
            }
            NoRootActionKind.NONE -> {
                actionView.isVisible = false
                actionView.setOnClickListener(null)
                return
            }
        }
        actionView.setText(label)
        actionView.setOnClickListener { click() }
        actionView.isVisible = true
    }

    /**
     * 用户在确认框里同意后，经 Manager 认证通道把本模块加入哔哩哔哩的作用域。结果以读回为准，
     * 随后强制复查一次作用域探针，让状态行立即离开 SCOPE_MISSING；宿主仍需重启才会加载模块。
     */
    internal fun joinNPatchScope() {
        val appContext = applicationContext
        NPatchRemoteGateway.requestScopeAsync(appContext, listOf(NoRootSupportState.TARGET_PACKAGE)) { result ->
            NPatchScopeProbe.refreshAsync(appContext, force = true) {
                runOnUiThread { if (!isFinishing && !isDestroyed) renderNoRootUi() }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                runCatching { toast(getString(NoRootActionPolicy.message(result))) }
                renderNoRootUi()
            }
        }
    }

    /**
     * 验证流程：先把哔哩哔哩拉起来，再走完整探测窗口。宿主已在运行时回执立刻到，
     * 冷启动时靠窗口内重发与新心跳确认；仍无回执才判定“模块未生效”。
     */
    internal fun verifyNoRootHostRuntime() {
        val appContext = applicationContext
        val opened = runCatching {
            packageManager
                .getLaunchIntentForPackage(NoRootSupportState.TARGET_PACKAGE)
                ?.let { startActivityOrElse(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } ?: false
        }.getOrDefault(false)
        if (!opened) {
            toast(getString(R.string.no_root_restart_launch_failed))
            return
        }
        HostRuntimeProbeClient.probeAsync(appContext, verify = true) {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) renderNoRootUi()
            }
        }
        renderNoRootUi()
    }

    private fun openNpatchManager() {
        val intent = FrameworkManagerLauncher.resolvePackage(applicationContext, NPATCH_MANAGER_PACKAGE)
        if (intent == null) {
            runCatching { toast(getString(R.string.no_root_action_manager_unavailable)) }
            return
        }
        runCatching { startActivity(intent) }
            .onFailure {
                runCatching { toast(getString(R.string.no_root_action_manager_unavailable)) }
            }
    }

    /**
     * 作用域查询只在设置页前台、免 Root 已开启时低频执行。结果变化才重新渲染，
     * 避免探测回调与 renderNoRootUi 互相触发。
     */
    private fun refreshNoRootScope() {
        val appContext = applicationContext
        if (!NoRootSupportStore.isDesiredEnabled(appContext)) return
        NPatchScopeProbe.refreshAsync(appContext) {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) renderNoRootUi()
            }
        }
    }

    /**
     * B12：回到设置页时问一次“模块现在还在跑吗”。这里不放在 renderNoRootUi 里，
     * 否则结算回调会把渲染再触发一次，形成每 1.5 秒一轮的自激。
     */
    private fun refreshNoRootProbe() {
        val appContext = applicationContext
        val status = NoRootSupportStore.readStatus(appContext)
        if (!status.desiredEnabled && status.syncState != NoRootSupportStore.SyncState.DISABLE_RESTART_REQUIRED) return
        HostRuntimeProbeClient.probeAsync(appContext, verify = false) {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) renderNoRootUi()
            }
        }
    }

    /**
     * 单快照渲染激活卡片，避免 Binder 在背景、图标、标题分别读取状态时到达而出现混合 UI。
     */
    private fun renderActivationUi(
        framework: ModernFrameworkStatus = RemoteHookConfigStore.status(),
        noRootState: NoRootDisplayState = currentNoRootDisplayState()
    ) {
        val lspatchReceipt = lspatchActivationReceiptTracker.receiptFor(
            framework.connectionId
        )
        val lspatchHostState = NoRootSupportState.lspatchHostReceiptState(
            configState = lspatchReceipt?.bootstrap?.configState,
            installChainState = lspatchReceipt?.bootstrap?.installChainState
        )
        val channel = HostConfigChannels.read(applicationContext, framework)
        val displayState = NoRootSupportState.activationDisplayState(
            rootActive = framework.capable,
            frameworkCheckPending = frameworkStatusCheckPending && !framework.connected,
            displayState = noRootState,
            lspatchFramework = channel == HostConfigChannel.LSPATCH,
            lspatchHostState = lspatchHostState,
            nPatchFramework = channel == HostConfigChannel.NPATCH
        )
        val activated = displayState == ActivationDisplayState.ACTIVE_LSPOSED ||
            displayState == ActivationDisplayState.ACTIVE_LSPATCH ||
            displayState == ActivationDisplayState.ACTIVE_NPATCH
        val darkTheme = (resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val accentColor = DiagnosticStatusPalette.color(
            ActivationCardVisualSpec.tone(displayState),
            darkTheme
        )
        activationCardView?.apply {
            background = skinCardBackground(monetColors.surfaceVariant, ActivationCardVisualSpec.CORNER_RADIUS_DP)
            // 涟漪必须常驻前景：整卡已可点击，长按弹性高光与轻点反馈都靠它。
            // 未激活态的 accent 光晕只画边缘（外发光/内发光/描边三层 stroke），
            // 叠在涟漪之上不遮挡按压反馈。
            val ripple = selfRippleBackground(ActivationCardVisualSpec.CORNER_RADIUS_DP)
            foreground = if (activated) ripple else android.graphics.drawable.LayerDrawable(arrayOf(
                ripple,
                ActivationCardAccentDrawable(accentColor, resources.displayMetrics.density)
            ))
        }
        val activationContentColor = getColor(R.color.colorTextDark)
        activationIconView?.apply {
            setImageResource(if (activated) R.mipmap.ic_success else R.mipmap.ic_warn)
            imageTintList = ColorStateList.valueOf(accentColor)
        }
        activationTitleView?.textColor = activationContentColor
        activationSourceView?.textColor = activationContentColor
        activationVersionView?.textColor = activationContentColor
        activationTitleView?.setText(
            when (displayState) {
                ActivationDisplayState.CHECKING -> R.string.module_activation_checking
                ActivationDisplayState.EMBEDDED_UNSUPPORTED -> R.string.embedded_mode_unsupported_title
                ActivationDisplayState.ACTIVE_LSPOSED,
                ActivationDisplayState.ACTIVE_LSPATCH,
                ActivationDisplayState.ACTIVE_NPATCH -> R.string.module_is_activated
                ActivationDisplayState.LSPATCH_WAITING_FOR_HOST ->
                    R.string.module_activation_lspatch_waiting_host_title
                ActivationDisplayState.LSPATCH_HOST_FAILED ->
                    R.string.module_activation_lspatch_host_failed_title
                ActivationDisplayState.SCOPE_MISSING ->
                    R.string.module_activation_scope_missing_title
                ActivationDisplayState.CONFIRMING ->
                    R.string.module_activation_confirming_title
                ActivationDisplayState.UNCONFIRMED ->
                    R.string.module_activation_unconfirmed_title
                ActivationDisplayState.NOT_RUNNING ->
                    R.string.module_activation_not_running_title
                ActivationDisplayState.UNAVAILABLE -> R.string.module_activation_not_detected
            }
        )
        // 只有真的要展示多用户提示时才放开换行；判定来自状态而不是文案长度，避免翻译一改
        // 就悄悄退回单行省略。
        val showsSecondaryUserText = displayState == ActivationDisplayState.UNAVAILABLE &&
            !framework.connected &&
            moduleUserSpace.possibleSecondaryOrCloneProfile
        val showsUserSpaceHint = showsSecondaryUserText || moduleUserSpace.sameUser == false
        activationSourceView?.apply {
            val baseText = when (displayState) {
                ActivationDisplayState.EMBEDDED_UNSUPPORTED -> getString(R.string.embedded_mode_unsupported)
                ActivationDisplayState.ACTIVE_LSPATCH -> ActivationFrameworkSource.lspatch(framework).let { source ->
                    if (source.apiVersion == null) getString(R.string.activated_by_noapi, source.name)
                    else getString(R.string.activated_by, source.name, source.apiVersion)
                }
                ActivationDisplayState.ACTIVE_LSPOSED -> if (framework.apiVersion > 0) getString(
                    R.string.activated_by,
                    framework.name,
                    framework.apiVersion
                ) else getString(
                    R.string.activated_by_noapi,
                    framework.name
                )
                ActivationDisplayState.ACTIVE_NPATCH ->
                    getString(if (com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.NPatchRuntimeProfiles
                            .read(applicationContext).mode == com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.NPatchMode.EMBEDDED)
                        R.string.no_root_activated_by_npatch_embedded else R.string.no_root_activated_by_npatch)
                ActivationDisplayState.LSPATCH_WAITING_FOR_HOST ->
                    getString(R.string.module_activation_lspatch_waiting_host)
                ActivationDisplayState.LSPATCH_HOST_FAILED ->
                    getString(R.string.module_activation_lspatch_host_failed)
                ActivationDisplayState.SCOPE_MISSING ->
                    getString(R.string.module_activation_scope_missing)
                ActivationDisplayState.CONFIRMING ->
                    getString(R.string.module_activation_confirming)
                ActivationDisplayState.UNCONFIRMED ->
                    getString(R.string.module_activation_unconfirmed, lastReceiptLabel())
                ActivationDisplayState.NOT_RUNNING ->
                    getString(R.string.module_activation_not_running)
                ActivationDisplayState.CHECKING ->
                    getString(R.string.module_activation_waiting_framework)
                ActivationDisplayState.UNAVAILABLE -> when {
                    framework.connected ->
                        getString(R.string.module_activation_framework_unsupported)
                    // 分身/工作资料用户里"收不到服务"几乎总是"该用户下没启用模块"，而不是
                    // "框架没装"。旧文案把两者压成同一句，用户无从判断该去哪里改。
                    moduleUserSpace.possibleSecondaryOrCloneProfile -> getString(
                        R.string.module_activation_service_unavailable_secondary_user,
                        moduleUserSpace.moduleUserId
                    )
                    else -> getString(R.string.module_activation_service_unavailable)
                }
            }
            val mismatchText = moduleUserSpace.targetUserId
                ?.takeIf { moduleUserSpace.sameUser == false }
                ?.let { targetUserId ->
                    getString(
                        R.string.module_activation_user_space_mismatch,
                        moduleUserSpace.moduleUserId,
                        targetUserId
                    )
                }
            text = listOfNotNull(baseText, mismatchText).joinToString(separator = "\n")
            val showsLspatchAction = displayState == ActivationDisplayState.LSPATCH_WAITING_FOR_HOST ||
                displayState == ActivationDisplayState.LSPATCH_HOST_FAILED
            val showsScopeAction = displayState == ActivationDisplayState.SCOPE_MISSING
            val showsRuntimeAction = displayState == ActivationDisplayState.CONFIRMING ||
                displayState == ActivationDisplayState.UNCONFIRMED ||
                displayState == ActivationDisplayState.NOT_RUNNING
            // 多用户和 LSPatch/作用域/存活验证的操作提示都必须完整可见；正常状态仍保持单行省略。
            if (showsUserSpaceHint || showsLspatchAction || showsScopeAction || showsRuntimeAction) {
                isSingleLine = false
                maxLines = Int.MAX_VALUE
            } else {
                isSingleLine = true
                maxLines = 1
            }
            isVisible = true
        }
        diagnosticsSummaryView?.apply {
            val publishState = RemoteHookConfigStore.diagnostics().state
            val skinFallback = currentSkinDiagnostics()?.fallbackReason != null
            val noRootNeedsAttention = when (noRootState) {
                NoRootDisplayState.MANAGER_MISSING,
                NoRootDisplayState.MODULE_NOT_REGISTERED,
                NoRootDisplayState.SCOPE_MISSING,
                NoRootDisplayState.RESTART_REQUIRED,
                NoRootDisplayState.DISABLE_RESTART_REQUIRED,
                NoRootDisplayState.DISABLE_RESTART_REQUIRED_ACTIVE,
                NoRootDisplayState.CONNECTION_TIMEOUT,
                NoRootDisplayState.ERROR -> true
                else -> false
            }
            val (statusRes, statusTone) = when (
                ActivationCardVisualSpec.diagnosticsSummaryState(
                    displayState = displayState,
                    publishFailed = publishState == RemoteHookConfigPublishState.FAILED,
                    skinFallback = skinFallback,
                    noRootNeedsAttention = noRootNeedsAttention,
                    standardPublisherBypassed = com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.StandardPublisherPolicy
                        .isBypassed(NoRootSupportStore.isDesiredEnabled(applicationContext))
                )
            ) {
                ActivationSummaryState.ACTION_REQUIRED ->
                    R.string.diagnostics_entry_action_required to
                        DiagnosticStatusTone.ACTION_REQUIRED
                ActivationSummaryState.ATTENTION ->
                    R.string.diagnostics_entry_attention to DiagnosticStatusTone.ATTENTION
                ActivationSummaryState.INFO ->
                    R.string.diagnostics_entry_checking to DiagnosticStatusTone.INFO
                ActivationSummaryState.READY ->
                    R.string.diagnostics_entry_ready to DiagnosticStatusTone.OK
            }
            setText(statusRes)
            alpha = 1f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(
                DiagnosticStatusPalette.color(
                    statusTone,
                    darkTheme = (resources.configuration.uiMode and
                        android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                        android.content.res.Configuration.UI_MODE_NIGHT_YES
                )
            )
            diagnosticsEntryView?.contentDescription = buildString {
                append(getString(R.string.diagnostics_title))
                append(". ")
                append(getString(statusRes))
            }
        }
    }

    /**
     * LSPatch 服务或安装档案只说明通道类型。主页每次进入前台或服务连接改变时最多
     * 发起一次有界查询；有效回执按 connectionId 绑定，服务重连、页面离开和迟到回调都不能
     * 复用旧的“已激活”证据。
     */
    private fun requestLspatchHostReceipt(framework: ModernFrameworkStatus) {
        if (!userTermsDecision.isAuthorized ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        ) {
            lspatchActivationReceiptTracker.endSession()
            return
        }
        if (!com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.LspatchRuntimeProfiles.usesDirectConfig(applicationContext, framework)) {
            lspatchActivationReceiptTracker.clearConnectionEvidence()
            return
        }
        val request = lspatchActivationReceiptTracker.begin(framework.connectionId) ?: return
        HostRuntimeDiagnosticsQueryClient.query(applicationContext) { result ->
            if (isFinishing || isDestroyed ||
                !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            ) return@query
            val current = RemoteHookConfigStore.status()
            if (!com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.LspatchRuntimeProfiles.usesDirectConfig(applicationContext, current)) {
                lspatchActivationReceiptTracker.clearConnectionEvidence()
                renderActivationUi(current)
                return@query
            }
            val receipt = result.snapshot.takeIf {
                result.status == HostRuntimeDiagnosticsQueryClient.Status.READY
            }
            if (!lspatchActivationReceiptTracker.accept(
                    request = request,
                    currentConnectionId = current.connectionId,
                    value = receipt
                )
            ) return@query
            renderActivationUi(current)
        }
    }

    /**
     * 用户开启后才在后台构造快照并连接 NPatch；WeakReference 避免异步回调延长
     * Activity 生命周期。关闭分支不调用此方法，因此不会触发任何 NPatch 连接。
     */
    internal fun enableAndSynchronizeNoRootSupport() {
        if (com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.EmbeddedModePolicy.isSettingsBlocked(applicationContext)) {
            renderNoRootUi()
            toast(getString(R.string.embedded_mode_unsupported))
            return
        }
        val bridge = noRootPrefsBridge ?: run {
            renderNoRootUi()
            return
        }
        if (AndroidVersion.isLessThan(AndroidVersion.P)) {
            renderNoRootUi()
            return
        }
        noRootStatusView?.setText(R.string.no_root_status_checking)
        val appContext = applicationContext
        if (!NoRootSupportController.setDesiredEnabled(appContext, enabled = true)) {
            renderNoRootUi()
            toast(getString(R.string.no_root_enable_failed))
            return
        }
        val generation = NoRootSupportController.beginSynchronization(appContext) ?: run {
            renderNoRootUi()
            return
        }
        val activityRef = WeakReference(this)
        Thread({
            NoRootSupportController.synchronize(appContext, bridge, generation) {
                val activity = activityRef.get() ?: return@synchronize
                activity.runOnUiThread {
                    if (!activity.isFinishing && !activity.isDestroyed) activity.renderNoRootUi()
                }
            }
        }, "InnocentLab-NoRootSync").apply { isDaemon = true }.start()
    }

    internal fun synchronizeNoRootSupportIfEnabled() {
        if (AndroidVersion.isLessThan(AndroidVersion.P) ||
            !NoRootSupportStore.isDesiredEnabled(applicationContext)
        ) return
        val bridge = noRootPrefsBridge ?: return
        noRootStatusView?.setText(R.string.no_root_status_checking)
        val appContext = applicationContext
        val generation = NoRootSupportController.beginSynchronization(appContext) ?: return
        val activityRef = WeakReference(this)
        Thread({
            NoRootSupportController.synchronize(appContext, bridge, generation) {
                val activity = activityRef.get() ?: return@synchronize
                activity.runOnUiThread {
                    if (!activity.isFinishing && !activity.isDestroyed) activity.renderNoRootUi()
                }
            }
        }, "InnocentLab-NoRootRefresh").apply { isDaemon = true }.start()
    }

    internal fun disableNoRootSupport() {
        val accepted = NoRootSupportController.setDesiredEnabled(
            applicationContext,
            enabled = false
        )
        if (!accepted) toast(getString(R.string.no_root_disable_failed))
        renderNoRootUi()
    }

    /** 由 [ModalPresenter] 复用的受保护皮肤与弹性边界桥接入口。 */
    internal fun clearModalElasticInteractions() = clearElasticInteractions()
    internal fun styleModalSkinControls(root: View) = stylePreparedSkinControls(root)
    internal fun installModalLiquidStretch(target: View, canStretch: () -> Boolean) =
        installPreparedLiquidStretch(target, canStretch)
    internal fun notifyModalSkinPositionChanged() = notifyPreparedSkinPositionChanged()
    internal fun modalSurfaceBackground(color: Int, radiusDp: Float = ModalPresenter.MODAL_CORNER_RADIUS_DP) =
        skinModalBackground(color, radiusDp)
    internal val isModalLiquidSkinEffective: Boolean get() = isLiquidSkinEffective
    internal val isModalMaterialYouSkinEffective: Boolean get() = isMaterialYouSkinEffective

    /**
     * 自绘点击涟漪背景（统一入口，不解析主题属性 selectableItemBackground*）。
     * 部分客户设备装有全局主题模块（如 Monet-All），会替换/劫持主题属性解析——
     * 若返回的 drawable 为不透明实心色，会盖住宿主内容（表现为「只剩空位但可点击」）。
     * 自绘 RippleDrawable（透明 content + 圆角 mask）视觉与系统 ripple 一致，
     * 且不受任何第三方主题/资源 hook 影响。
     *
     * @param cornerRadiusDp 涟漪 mask 圆角：行级条目用小圆角，圆形图标按钮传半径（宽高一半）
     */
    /** 浅色主题的白色涟漪不透明度：玻璃表面约 226–230，按下提亮到约 243。 */
    private val LIGHT_THEME_RIPPLE_ALPHA = 0x8C

    internal fun selfRippleBackground(cornerRadiusDp: Float = 10f): CoverableRippleDrawable {
        val density = resources.displayMetrics.density
        // 局部 val 不能命名为 cornerRadius：同名会遮蔽 GradientDrawable 的 setCornerRadius
        // 属性，apply 块里给它赋值会报 "'val' cannot be reassigned"。
        val radiusPx = cornerRadiusDp * density
        // content 必须与 mask 同圆角：RippleDrawable.getOutline() 只取第一个非 mask 层，
        // 透明 ColorDrawable 的 outline 报出的是 radius=0 的**直角**矩形（不是 NaN），
        // 弹性长按高光（ElasticInteractionController.TouchHighlight）据此裁剪，
        // 设计圆角全在 mask 上，于是高光边缘变成方角、与涟漪边缘对不上。
        // content 仍然全透明，视觉与阴影都不变，只是让轮廓说真话。
        val content = GradientDrawable().apply {
            cornerRadius = radiusPx
            setColor(Color.TRANSPARENT)
        }
        val mask = GradientDrawable().apply {
            cornerRadius = radiusPx
            setColor(Color.WHITE)
        }
        // 涟漪色随主题：深色沿用浅灰提亮；浅色改用白色提亮。原来两种主题都取 colorTextGray，
        // 浅色下它是深灰 #323B42，展开/收起条目按下时先冒出一团灰黑光斑、再铺成整行灰底，
        // 读作"动画开始/结束时压了一层黑色遮罩"（2026-09-24 用户报告，真机录屏确认是涟漪）。
        val darkTheme = ColorUtils.calculateLuminance(monetColors.surface) < 0.5
        val rippleColor = if (darkTheme) {
            ColorUtils.setAlphaComponent(getColor(R.color.colorTextGray), 0x30)
        } else {
            ColorUtils.setAlphaComponent(Color.WHITE, LIGHT_THEME_RIPPLE_ALPHA)
        }
        return CoverableRippleDrawable(rippleColor, content, mask)
    }

    internal fun renderPendingTermsUi(snapshot: UserTermsAuthorizationSnapshot) {
        if (!snapshot.consentState.isAcceptancePending) return
        val status = RemoteHookConfigStore.status()
        val noRootDesired = NoRootSupportStore.isDesiredEnabled(applicationContext)
        termsPendingStatusView?.text = if (snapshot.failureCode == UserTermsAuthorizationCoordinator.FAILURE_LOCAL_WRITE) {
            getString(R.string.user_terms_pending_local_failed)
        } else if (CommunicationCompatibilityStore.isEnabled(applicationContext)) {
            getString(R.string.communication_compatibility_pending)
        } else if (noRootDesired) {
            getString(noRootStatusText(currentNoRootDisplayState()))
        } else {
            when {
                snapshot.failureCode == UserTermsAuthorizationCoordinator.FAILURE_LOCAL_WRITE ->
                    getString(R.string.user_terms_pending_local_failed)
                snapshot.syncState == UserTermsSyncState.SYNCING ->
                    getString(R.string.user_terms_pending_syncing)
                snapshot.syncState == UserTermsSyncState.WAITING_FOR_SERVICE ->
                    getString(R.string.user_terms_pending_waiting)
                snapshot.syncState == UserTermsSyncState.UNSUPPORTED ->
                    getString(
                        R.string.user_terms_pending_unsupported,
                        status.name.ifBlank { "Xposed" },
                        status.apiVersion
                    )
                snapshot.syncState == UserTermsSyncState.FAILED ->
                    getString(R.string.user_terms_pending_failed)
                else -> getString(R.string.user_terms_pending_syncing)
            }
        }
        if (noRootDesired) {
            termsManagerLauncher?.isVisible = false
        } else {
            updateTermsManagerLauncher(status)
        }
        updateCommunicationCompatibilityHint()
        renderTermsGateDiagnostics()
    }

    internal fun renderTermsGateDiagnostics() {
        val valueView = termsDiagnosticsValueView ?: return
        val diagnostics = UserTermsGateDiagnostics.capture(
            applicationContext,
            termsAuthorizationSnapshot
        )
        val profileLine = getString(
            if (diagnostics.possibleSecondaryOrCloneProfile) {
                R.string.user_terms_diagnostics_profile_secondary
            } else {
                R.string.user_terms_diagnostics_profile_primary
            }
        )
        val frameworkLine = if (diagnostics.frameworkConnected) {
            getString(
                R.string.user_terms_diagnostics_framework_connected,
                listOfNotNull(
                    diagnostics.frameworkName.ifBlank { "Xposed" },
                    diagnostics.frameworkVersion
                ).joinToString(" "),
                diagnostics.frameworkApiVersion
            )
        } else {
            getString(R.string.user_terms_diagnostics_framework_disconnected)
        }
        val remoteLine = getString(
            when {
                !diagnostics.frameworkConnected ->
                    R.string.user_terms_diagnostics_remote_unknown
                diagnostics.remoteCapabilityAvailable ->
                    R.string.user_terms_diagnostics_remote_available
                else -> R.string.user_terms_diagnostics_remote_unavailable
            }
        )
        val targetLine = if (diagnostics.targetPackageVisible) {
            val targetUserId = requireNotNull(diagnostics.targetUserId)
            val targetUid = requireNotNull(diagnostics.targetUid)
            getString(
                R.string.user_terms_diagnostics_target_visible,
                targetUserId,
                targetUid
            )
        } else {
            getString(R.string.user_terms_diagnostics_target_not_visible)
        }
        val sameUserLine = getString(
            when (diagnostics.sameAndroidUser) {
                true -> R.string.user_terms_diagnostics_same_user_yes
                false -> R.string.user_terms_diagnostics_same_user_no
                null -> R.string.user_terms_diagnostics_same_user_unknown
            }
        )
        valueView.text = (listOf(
            getString(
                R.string.user_terms_diagnostics_module_identity,
                diagnostics.moduleUserId,
                diagnostics.moduleUid
            ),
            profileLine,
            frameworkLine,
            remoteLine,
            targetLine,
            sameUserLine,
            getString(
                R.string.user_terms_diagnostics_failure,
                diagnostics.failureCode
                    ?: getString(R.string.user_terms_diagnostics_failure_none)
            )
        ) + frameworkDiagnosticsDetails(
            this, diagnostics.frameworkName, diagnostics.frameworkVersion,
            diagnostics.frameworkVersionCode, diagnostics.frameworkProperties,
            diagnostics.frameworkConnectionId, diagnostics.frameworkFailureCode
        )).joinToString("\n")
    }

    internal fun updateTermsManagerLauncher(status: ModernFrameworkStatus) {
        val launcher = termsManagerLauncher ?: return
        launcher.isVisible = FrameworkManagerLauncher.resolve(
            applicationContext,
            status
        ) != null && (!status.connected || !status.capable)
    }

    internal fun createTermsNeutralRoot(): NativeFrameLayout = NativeFrameLayout(this).apply {
        background = neutralWindowBackground()
        isFocusable = true
        isFocusableInTouchMode = true
    }

    internal fun createTermsActionButton(
        text: CharSequence,
        filled: Boolean,
        onClick: () -> Unit
    ): NativeTextView {
        val density = resources.displayMetrics.density
        return NativeTextView(this).apply {
            this.text = text
            textColor = if (filled) monetColors.onPrimary else getColor(R.color.colorTextGray)
            textSize = 14f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(
                (10 * density).toInt(),
                (12 * density).toInt(),
                (10 * density).toInt(),
                (12 * density).toInt()
            )
            background = if (filled) {
                val radius = 20 * density
                val content = GradientDrawable().apply {
                    cornerRadius = radius
                    setColor(monetColors.primary)
                }
                val mask = GradientDrawable().apply {
                    cornerRadius = radius
                    setColor(Color.WHITE)
                }
                RippleDrawable(
                    ColorStateList.valueOf(
                        ColorUtils.setAlphaComponent(monetColors.onPrimary, 0x33)
                    ),
                    content,
                    mask
                )
            } else {
                selfRippleBackground(14f)
            }
            skinActionButton(this, filled, if (filled) 20f else 14f)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    /**
     * 面板右下角那颗"关闭"。
     *
     * GitHub 面板与**叠在它上面**的遥测说明面板必须用同一颗：两张卡片矩形已经完全重合，
     * 按钮样式不同会让"关闭"在切换时左右跳一下——实测 `createTermsActionButton`（14f、
     * 粗体、左右 10dp）比这颗（15f、常规、左右 20dp）窄 38px，右边缘对齐但文字对不上。
     */
    internal fun createPanelCloseButton(onClick: () -> Unit): NativeTextView {
        val density = resources.displayMetrics.density
        return NativeTextView(this).apply {
            text = getString(R.string.dialog_close)
            textColor = getColor(R.color.colorTextGray)
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(
                (20 * density).toInt(),
                (11 * density).toInt(),
                (20 * density).toInt(),
                (11 * density).toInt()
            )
            background = selfRippleBackground(14f)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    /** AppCompat 的显式应用语言为空时表示跟随系统，不额外维护一份语言偏好。 */
    internal fun currentAppLanguage(): AppLanguage {
        val locale = AppCompatDelegate.getApplicationLocales()[0]
            ?: return AppLanguage.SYSTEM
        if (locale.language.equals("en", ignoreCase = true)) return AppLanguage.ENGLISH
        if (!locale.language.equals("zh", ignoreCase = true)) return AppLanguage.SYSTEM

        val isTraditional = locale.script.equals("Hant", ignoreCase = true) ||
            locale.country.equals("TW", ignoreCase = true) ||
            locale.country.equals("HK", ignoreCase = true) ||
            locale.country.equals("MO", ignoreCase = true)
        return if (isTraditional) {
            AppLanguage.TRADITIONAL_CHINESE
        } else {
            AppLanguage.SIMPLIFIED_CHINESE
        }
    }




    internal fun isLiquidRealtimeCaptureSupported(): Boolean = AndroidVersion.code >= 31

    private fun importLiquidBackground(uri: Uri) {
        if (liquidBackgroundImportInProgress) return
        liquidBackgroundImportInProgress = true
        liquidBackgroundDialog?.setCancelable(false)
        toast(getString(R.string.liquid_background_processing))
        liquidBackgroundTask = liquidBackgroundWorker.submit {
            val result = LiquidBackgroundStore.importFromUri(applicationContext, uri)
            if (result is LiquidBackgroundImportResult.Success &&
                MaterialColorSourceStore.read(this) != MaterialColorSource.SYSTEM
            ) {
                ModuleBackgroundSeed.prepare(applicationContext)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                liquidBackgroundImportInProgress = false
                liquidBackgroundDialog?.setCancelable(true)
                when (result) {
                    is LiquidBackgroundImportResult.Success -> {
                        toast(getString(R.string.liquid_background_import_success))
                        finishLiquidBackgroundChange()
                    }
                    is LiquidBackgroundImportResult.Failure -> toast(
                        getString(liquidBackgroundFailureText(result.reason))
                    )
                }
            }
        }
    }





    /** 右上角 GitHub 图标的二级菜单。 */
    internal fun scheduleReleaseHighlights() {
        updateUiHandler.removeCallbacks(showHighlightsWhenIdle)
        if (highlightsDisposed || isFinishing || isDestroyed ||
            highlightNavigationInFlight || (pendingHighlightsFrom == null && pendingHighlightDestination == null) || !updateUiResumed) return
        val root = settingsSearchRoot ?: return
        if (!root.isLaidOut) {
            if (!highlightsLayoutPending) {
                highlightsLayoutPending = true
                root.doOnLayout { highlightsLayoutPending = false; scheduleReleaseHighlights() }
            }
            return
        }
        if (activeConfirmDialog?.isShowing == true || !hasWindowFocus()) return
        updateUiHandler.postDelayed(showHighlightsWhenIdle, 450L)
    }

    internal fun revealHighlightDestination(settingId: String) {
        if (!userTermsDecision.isAuthorized || isFinishing || isDestroyed || highlightsDisposed) return
        val destination = ReleaseHighlightsCatalog.destinations.singleOrNull { it.settingId == settingId }
            ?: return
        if (!updateUiResumed) {
            pendingHighlightDestination = settingId
            return
        }
        settingStore?.descriptor(settingId)?.let { settingsHome?.ensurePage(it.page) }
        val target = collectSettingsSearchTargets().singleOrNull { settingId in it.settingIds }
        if (target == null || settingsDestinations.resolve(settingId) { it === target.view && it.isAttachedToWindow } == null) {
            pendingHighlightDestination = null
            toast(getString(R.string.highlights_unavailable))
            return
        }
        cancelSettingsReveal()
        pendingHighlightDestination = settingId
        highlightNavigationInFlight = true
        val generation = ++highlightNavigationGeneration
        revealSettingsSearchTarget(target, fromHighlight = true) {
            if (generation != highlightNavigationGeneration || highlightsDisposed) return@revealSettingsSearchTarget
            highlightNavigationInFlight = false
            if (!updateUiResumed || activeConfirmDialog?.isShowing == true || !hasWindowFocus()) {
                scheduleReleaseHighlights()
                return@revealSettingsSearchTarget
            }
            pendingHighlightDestination = null
            if (destination.homeFilterOption) showHomeRecommendFilterDialog(SettingsCatalog.byId.getValue(settingId).storageKey)
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> settingsHome?.setPrewarmTouchActive(true)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> settingsHome?.setPrewarmTouchActive(false)
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        settingsHome?.onPrewarmWindowFocusChanged(hasFocus)
        if (hasFocus) {
            scheduleNoRootRelaunch()
            scheduleStartupGuides()
            scheduleReleaseHighlights()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        saveSettingsExpansionState(outState)
        outState.putBoolean("no_root_relaunch", pendingNoRootRelaunch)
        settingsHome?.saveState(outState)
        outState.putLong("compat_retry_revision", compatibilityRetryTracker.pendingRevision ?: 0L)
        outState.putInt("compat_retry_failures", compatibilityRetryTracker.failures)
        if (releaseHighlightsDialog?.isShowing == true) activeHighlightsFrom?.let {
            outState.putInt("highlights_from",it)
            outState.putBoolean("highlights_automatic",activeHighlightsAutomatic)
        }
        pendingHighlightDestination?.let { outState.putString("highlights_destination",it) }
        super.onSaveInstanceState(outState)
    }

    internal fun createGitHubMenuRow(
        @StringRes titleRes: Int,
        @StringRes subtitleRes: Int,
        onClick: () -> Unit
    ): NativeLinearLayout = createGitHubMenuRow(
        title = getString(titleRes),
        subtitle = getString(subtitleRes),
        highlight = false,
        onClick = onClick
    )

    /**
     * 可滑动的选中面：与 [createGitHubMenuRow] 高亮行同一套皮肤选中背景，但独立成一个 View，
     * 供单选列表把"选中框"从旧项平移到新项（见 JEV 灵敏度面板）。
     */
    internal fun createSelectionIndicator(radiusDp: Float = 14f): View =
        View(this).also { skinSelectionControl(it, radiusDp, selected = true) }

    internal fun createSkinSlidingSelection(radiusDp: Float = 14f):
        com.lumen.coacervation.engine.widget.LumenSlidingSelection {
        val appearance = createSelectionIndicator(radiusDp)
        lateinit var selection: com.lumen.coacervation.engine.widget.LumenSlidingSelection
        selection = com.lumen.coacervation.engine.widget.LumenSlidingSelection(
            this, appearance.background ?: android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT),
            notifyPositionChanged = { notifyPreparedSkinSurfaceTransformChanged(selection) }
        ).apply { indicator.foreground = appearance.foreground }
        return selection
    }

    internal fun createGitHubMenuRow(
        title: CharSequence,
        subtitle: CharSequence,
        highlight: Boolean,
        onClick: () -> Unit
    ): NativeLinearLayout {
        val density = resources.displayMetrics.density
        return NativeLinearLayout(this).apply {
            orientation = NativeLinearLayout.VERTICAL
            setPadding(
                (16 * density).toInt(),
                (13 * density).toInt(),
                (16 * density).toInt(),
                (13 * density).toInt()
            )
            if (highlight) {
                // 高亮行走选中面背景；涟漪放前景，避免被皮肤表面整份覆盖后丢失按压反馈。
                skinSelectionControl(this, 14f, selected = true)
                foreground = selfRippleBackground(14f)
            } else {
                background = selfRippleBackground(14f)
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }

            addView(
                NativeTextView(this@MainActivity).apply {
                    text = title
                    textColor = if (highlight) monetColors.primary
                    else getColor(R.color.colorTextGray)
                    textSize = 16f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                },
                NativeLinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            // 空副标题不建视图：TextView 即使文本为空也会占满一行行高，加上 4dp 上边距
            // 等于每行凭空多出约 18dp。只有解码方式/优先视频解码那两张纯标题面板会传空串，
            // 其余 30 多个调用点都带副标题，行高不变。
            if (subtitle.isNotBlank()) addView(
                NativeTextView(this@MainActivity).apply {
                    text = subtitle
                    textColor = getColor(R.color.colorTextDark)
                    textSize = 12f
                    alpha = 0.72f
                    setLineSpacing(3 * density, 1f)
                },
                NativeLinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (4 * density).toInt() }
            )
        }
    }

    /** 遥测范围变更需用户单独确认，不随详情页入口点击自动授权。 */
    internal var telemetryDisclosurePrompted = false

    internal fun createTelemetryMenuRow(
        dialog: Dialog,
        dialogContainer: NativeLinearLayout,
        showControl: Boolean = false
    ): NativeLinearLayout {
        val density = resources.displayMetrics.density
        val initialEnabled = TelemetryStore.displayState(applicationContext).enabled
        val summary = NativeTextView(this).apply {
            text = getString(
                if (initialEnabled) R.string.telemetry_enabled_summary
                else R.string.telemetry_disabled_summary
            )
            textColor = getColor(R.color.colorTextDark)
            textSize = 12f
            alpha = 0.72f
            setLineSpacing(3 * density, 1f)
            // 为两种状态预留同一文本高度，换行差异不再改变弹窗整体高度。
            addOnLayoutChangeListener { view, left, _, right, _, oldLeft, _, oldRight, _ ->
                if (right - left == oldRight - oldLeft && minimumHeight > 0) return@addOnLayoutChangeListener
                val availableWidth = view.width - compoundPaddingLeft - compoundPaddingRight
                if (availableWidth > 0) {
                    minimumHeight = listOf(R.string.telemetry_enabled_summary, R.string.telemetry_disabled_summary)
                        .maxOf { res ->
                            val label = getString(res)
                            android.text.StaticLayout.Builder.obtain(label, 0, label.length, paint, availableWidth)
                                .setIncludePad(includeFontPadding)
                                .setLineSpacing(lineSpacingExtra, lineSpacingMultiplier).build().height
                        } + compoundPaddingTop + compoundPaddingBottom
                }
            }
        }
        val textColumn = NativeLinearLayout(this).apply {
            orientation = NativeLinearLayout.VERTICAL
            addView(
                NativeTextView(this@MainActivity).apply {
                    text = getString(R.string.telemetry_title)
                    textColor = getColor(R.color.colorTextGray)
                    textSize = 16f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                },
                NativeLinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            addView(
                summary,
                NativeLinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (4 * density).toInt() }
            )
        }
        val infoButton = NativeTextView(this).apply {
            text = "ⓘ"
            contentDescription = getString(R.string.telemetry_info_button)
            textColor = monetColors.primary
            textSize = 20f
            gravity = Gravity.CENTER
            setPadding((10 * density).toInt())
            background = selfRippleBackground(20f)
            isClickable = true
            isFocusable = true
            setOnClickListener { source ->
                // GitHub 面板**不关**：子面板从 ⓘ 长出来，展开端正好盖住这张卡片，
                // 收起时再露出它。两张矩形都必须在点击这一刻取——形变一开始卡片就会被
                // 改 alpha 和 outline，事后取到的位置不是用户看到的那个。
                showTelemetryInfoDialog(
                    origin = modalAnchorBounds(source),
                    // 按**可见表面**取，不是容器矩形：气泡的小角那条在 padding 里，
                    // 拿容器矩形会让子面板上方多出 9dp。
                    cover = modalSurfaceBounds(dialog, dialogContainer),
                    parentDialog = dialog,
                    parentContainer = dialogContainer,
                    recoilAnchor = source
                )
            }
        }
        // GitHub 二级页只导航，不创建开关，也不因整行点击改变遥测选择。
        if (!showControl) {
            return NativeLinearLayout(this).apply {
                orientation = NativeLinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((16 * density).toInt(), (11 * density).toInt(),
                    (10 * density).toInt(), (11 * density).toInt())
                isClickable = false
                isFocusable = false
                addView(textColumn, NativeLinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(infoButton, NativeLinearLayout.LayoutParams(
                    (44 * density).toInt(), (44 * density).toInt()
                ).apply { marginStart = (6 * density).toInt() })
            }
        }
        var programmaticChange = false
        val telemetrySwitch =
            com.Bilibili_Innocent_Lab.xposedmodule.ui.view.MaterialSwitch(this, null).apply {
                text = ""
                contentDescription = getString(R.string.telemetry_title)
                isChecked = initialEnabled
                setOnCheckedChangeListener { _, enabled ->
                    if (programmaticChange) return@setOnCheckedChangeListener
                    if (enabled && !TelemetryStore.hasCurrentDisclosure(applicationContext)) {
                        programmaticChange = true
                        isChecked = false
                        programmaticChange = false
                        dismissWithAnimation(dialog, dialogContainer) { showTelemetryDisclosureDialog() }
                        return@setOnCheckedChangeListener
                    }
                    val saved = TelemetryStore.writeConsentChoice(applicationContext, enabled)
                    if (!saved) {
                        programmaticChange = true
                        isChecked = !enabled
                        programmaticChange = false
                        toast(getString(R.string.telemetry_choice_save_failed))
                        return@setOnCheckedChangeListener
                    }
                    animateTelemetrySummary(summary, getString(
                        if (enabled) R.string.telemetry_enabled_summary
                        else R.string.telemetry_disabled_summary
                    ))
                    if (enabled) TelemetryCoordinator.maybeUpload(applicationContext)
                }
            }

        return NativeLinearLayout(this).apply {
            orientation = NativeLinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                (16 * density).toInt(),
                (11 * density).toInt(),
                (10 * density).toInt(),
                (11 * density).toInt()
            )
            background = selfRippleBackground(14f)
            isClickable = true
            isFocusable = true
            setOnClickListener { telemetrySwitch.toggle() }
            addView(
                textColumn,
                NativeLinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f
                )
            )
            addView(
                telemetrySwitch,
                NativeLinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = (6 * density).toInt() }
            )
        }
    }

    /** 复用气泡亮暗说明的 120ms 淡出 / 180ms 淡入节奏，快速切换只保留最新文案。 */
    private fun animateTelemetrySummary(view: NativeTextView, text: String) {
        LumenAnimator.property(view).withEndAction(null).cancel()
        if (!view.isAttachedToWindow) { view.text = text; view.alpha = 0.72f; return }
        if (view.text.toString() == text) {
            LumenAnimator.property(view).alpha(0.72f).setDuration(180L).setInterpolator(emphasizedDecelerate).start()
            return
        }
        LumenAnimator.property(view).alpha(0f).setDuration(120L).setInterpolator(emphasizedAccelerate)
            .withEndAction {
                view.text = text
                LumenAnimator.property(view).alpha(0.72f).setDuration(180L)
                    .setInterpolator(emphasizedDecelerate).start()
            }.start()
    }

    internal fun playerQualityLabel(qn: Int): String = when (qn) {
        16 -> "360P"
        32 -> "480P"
        64 -> "720P"
        74 -> "720P60"
        80 -> "1080P"
        112 -> getString(R.string.player_quality_1080p_high_bitrate)
        116 -> "1080P60"
        120 -> "4K"
        127 -> "8K"
        else -> getString(R.string.player_default_quality_follow_host)
    }

    internal fun playerCodecPreferenceLabel(value: Int): String = when (PlayerCodecPreference.fromValue(value)) {
        PlayerCodecPreference.FOLLOW_HOST -> getString(R.string.player_codec_preference_follow)
        PlayerCodecPreference.H264 -> getString(R.string.player_codec_preference_h264)
        PlayerCodecPreference.H265 -> getString(R.string.player_codec_preference_h265)
        PlayerCodecPreference.AV1 -> getString(R.string.player_codec_preference_av1)
    }

    internal fun playerDecodeModeLabel(value: Int): String = when (PlayerDecodeMode.fromValue(value)) {
        PlayerDecodeMode.FOLLOW_HOST -> getString(R.string.player_decode_mode_follow)
        PlayerDecodeMode.FORCE_HARDWARE -> getString(R.string.player_decode_mode_hardware)
        PlayerDecodeMode.FORCE_SOFTWARE -> getString(R.string.player_decode_mode_software)
    }

    internal fun updatePlayerCodecSummaries() {
        playerCodecPreferenceSummaryView?.text = getString(
            R.string.player_codec_preference_current,
            playerCodecPreferenceLabel(playerCodecPreference)
        )
        playerDecodeModeSummaryView?.text = getString(
            R.string.player_decode_mode_current,
            playerDecodeModeLabel(playerDecodeMode)
        )
    }

    private fun playerSpeedLabel(percent: Int): String = if (percent == PlayerSpeedConfig.FOLLOW_HOST) {
        getString(R.string.player_speed_follow_host)
    } else {
        getString(R.string.player_speed_multiplier, PlayerSpeedConfig.formatMultiplier(percent))
    }

    private fun playerSpeedMenuLabel(percents: List<Int>): String = if (percents.isEmpty()) {
        getString(R.string.player_speed_follow_host)
    } else {
        PlayerSpeedConfig.formatMenuSummary(percents)
    }

    internal fun updatePlayerSpeedSummaries() {
        playerLongPressSpeedSummary?.text = if (playerDisableLongPress) {
            getString(R.string.player_long_press_speed_paused, playerSpeedLabel(playerLongPressSpeedPercent))
        } else playerSpeedLabel(playerLongPressSpeedPercent)
        playerDefaultSpeedSummary?.text = playerSpeedLabel(playerDefaultSpeedPercent)
        playerSpeedMenuSummary?.text = playerSpeedMenuLabel(playerSpeedMenuPercents)
    }

    /** 手动入口只展示已保存规则；宿主点选统一在管理面板确认。 */
    internal fun refreshRecommendationBlocklistSummaries() {
        homeRecommendBlockedTids = prefs().getString(FeaturePreferences.HOME_RECOMMEND_BLOCKED_TIDS, "").orEmpty()
        homeRecommendBlockedAuthors = prefs().getString(FeaturePreferences.HOME_RECOMMEND_BLOCKED_AUTHORS, "").orEmpty()
        homeRecommendBlockedTidsSummaryView?.text = ruleEntryText(
            R.string.home_recommend_blocked_tids, R.string.home_recommend_blocked_tids_empty,
            R.string.home_recommend_blocked_tids_current, recommendationRuleCount(homeRecommendBlockedTids, tags = true)
        )
        homeRecommendBlockedAuthorsSummaryView?.text = ruleEntryText(
            R.string.home_recommend_blocked_authors, R.string.home_recommend_blocked_authors_empty,
            R.string.home_recommend_blocked_authors_current, recommendationRuleCount(homeRecommendBlockedAuthors, tags = false)
        )
    }

    /** 读取当前更新渠道（未知/损坏值回退稳定版，兼容旧版本升级）。 */
    internal fun readUpdateChannel(
        prefs: android.content.SharedPreferences
    ): GitHubReleaseChecker.UpdateChannel =
        GitHubReleaseChecker.UpdateChannel.fromStorageValue(
            prefs.getString(UpdateChannelStore.KEY_CHANNEL, null)
        )

    /** 渠道对应的成功检查时间 key；稳定版优先新 key，缺失时迁移读取旧版本共用时间。 */
    private fun lastCheckKey(
        prefs: android.content.SharedPreferences,
        channel: GitHubReleaseChecker.UpdateChannel
    ): String = when (channel) {
        GitHubReleaseChecker.UpdateChannel.STABLE ->
            if (prefs.contains(PREF_LAST_CHECK_STABLE)) PREF_LAST_CHECK_STABLE
            else PREF_LAST_SUCCESSFUL_UPDATE_CHECK
        GitHubReleaseChecker.UpdateChannel.PREVIEW -> PREF_LAST_CHECK_PREVIEW
        GitHubReleaseChecker.UpdateChannel.CANARY -> PREF_LAST_CHECK_CANARY
    }

    private fun checkingToastRes(channel: GitHubReleaseChecker.UpdateChannel): Int = when (channel) {
        GitHubReleaseChecker.UpdateChannel.STABLE -> R.string.update_checking_stable
        GitHubReleaseChecker.UpdateChannel.PREVIEW -> R.string.update_checking_preview
        GitHubReleaseChecker.UpdateChannel.CANARY -> R.string.update_checking_canary
    }

    private fun latestToastRes(channel: GitHubReleaseChecker.UpdateChannel): Int = when (channel) {
        GitHubReleaseChecker.UpdateChannel.STABLE -> R.string.update_latest_stable
        GitHubReleaseChecker.UpdateChannel.PREVIEW -> R.string.update_latest_preview
        GitHubReleaseChecker.UpdateChannel.CANARY -> R.string.update_latest_canary
    }

    private fun failedToastRes(channel: GitHubReleaseChecker.UpdateChannel): Int = when (channel) {
        GitHubReleaseChecker.UpdateChannel.STABLE -> R.string.update_check_failed_stable
        GitHubReleaseChecker.UpdateChannel.PREVIEW -> R.string.update_check_failed_preview
        GitHubReleaseChecker.UpdateChannel.CANARY -> R.string.update_check_failed_canary
    }

    /**
     * 按当前渠道检查更新。自动检查由进程级首次前台停留门禁触发；
     * 手动检查始终执行并反馈结果。切换渠道后会自动发起一次新渠道检查。
     */
    internal fun checkForUpdates(manual: Boolean) {
        val updatePrefs = applicationContext.getSharedPreferences(UpdateChannelStore.PREF_FILE, MODE_PRIVATE)
        val channel = readUpdateChannel(updatePrefs)
        if (!updateUiResumed) return
        val request = UpdateCheckCoordinator.Request(channel, manual)
        val requestToStart = updateCheckCoordinator.submit(request)
        if (requestToStart == null) {
            if (manual) toast(getString(checkingToastRes(channel)))
            return
        }
        startUpdateCheck(requestToStart, updatePrefs)
    }

    /** 启动协调器已接受的请求；完成后会自动接续渠道切换期间排队的最后一次手动检查。 */
    private fun startUpdateCheck(
        request: UpdateCheckCoordinator.Request,
        updatePrefs: android.content.SharedPreferences
    ) {
        val channel = request.channel
        val sequence = ColdStartUpdateSession.state.beginRequest()
        if (request.manual) {
            toast(getString(checkingToastRes(channel)))
        }
        val activityRef = WeakReference(this)
        Thread({
            val result = runCatching { GitHubReleaseChecker.fetchLatestRelease(channel) }
            Handler(Looper.getMainLooper()).post {
                val selected = GitHubReleaseChecker.UpdateChannel.fromStorageValue(
                    updatePrefs.getString(UpdateChannelStore.KEY_CHANNEL, null)
                )
                result.onSuccess { release ->
                    if (ColdStartUpdateSession.state.accept(sequence, channel, selected, release, BuildConfig.VERSION_NAME)) {
                        ColdStartUpdateSession.notifyChanged()
                    }
                }
                val activity = activityRef.get() ?: return@post
                if (activity.isFinishing || activity.isDestroyed) return@post
                val selectedChannel = activity.readUpdateChannel(updatePrefs)
                val completion = activity.updateCheckCoordinator.complete(channel, selectedChannel)
                result.onSuccess {
                    updatePrefs.edit()
                        .putLong(activity.lastCheckKey(updatePrefs, channel), System.currentTimeMillis())
                        .apply()
                    // 网络已确认可用；遥测仍独立执行授权、单飞和 24 小时节流。
                    if (activity.updateUiResumed) TelemetryCoordinator.maybeUpload(activity.applicationContext)
                }
                if (completion.shouldDeliverResult && ColdStartUpdateSession.state.isCurrentRequest(sequence) && activity.updateUiResumed) {
                    result.fold(
                        onSuccess = { release ->
                            activity.handleReleaseCheckResult(channel, release, request.manual)
                        },
                        onFailure = { error ->
                            Log.w("BilibiliInnocentLab", "release check failed", error)
                            if (request.manual) {
                                activity.toast(activity.getString(activity.failedToastRes(channel)))
                            }
                        }
                    )
                } else {
                    result.exceptionOrNull()?.let { error ->
                        Log.w(
                            "BilibiliInnocentLab",
                            "stale release check failed for " + channel.storageValue,
                            error
                        )
                    }
                }
                completion.nextRequest?.let { next ->
                    if (activity.updateUiResumed) activity.startUpdateCheck(next, updatePrefs)
                    else activity.updateCheckCoordinator.complete(next.channel, selectedChannel)
                }
                activity.scheduleReleaseHighlights()
            }
        }, "github-release-check").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * 按渠道处理检查结果的三态比较：
     * - 远端更高 → 自动检查展示气泡；手动检查弹更新窗（Alpha 带预发布标识）；
     * - 本地更高：稳定版渠道明确提示"本地高于最新稳定版"，避免误报"已是最新"
     *   或提示降级；预览渠道远端已是最高可选版本，按"无更新"处理；
     * - 相等 → 手动检查时提示该渠道已是最新。
     */
    private fun handleReleaseCheckResult(
        channel: GitHubReleaseChecker.UpdateChannel,
        release: GitHubReleaseChecker.ReleaseInfo,
        manual: Boolean
    ) {
        when (GitHubReleaseChecker.compareVersions(release.tagName, BuildConfig.VERSION_NAME, channel)) {
            GitHubReleaseChecker.VersionRelation.REMOTE_NEWER -> {
                renderUpdateBadge()
                if (manual) showUpdateDialogWhenIdle(channel, release)
            }
            GitHubReleaseChecker.VersionRelation.LOCAL_NEWER -> {
                if (manual) {
                    val resId = if (channel == GitHubReleaseChecker.UpdateChannel.STABLE) {
                        R.string.update_local_ahead_stable
                    } else {
                        latestToastRes(channel)
                    }
                    toast(getString(resId))
                }
            }
            GitHubReleaseChecker.VersionRelation.EQUAL -> {
                if (manual) toast(getString(latestToastRes(channel)))
            }
            null -> {
                // 两侧标签应已被解析器保证合法；异常到达时按无更新处理，不打扰用户。
                if (manual) toast(getString(latestToastRes(channel)))
            }
        }
    }

    /**
     * 锚点弹窗的两种形态。
     *
     * [CONTAINER]：来源是整行设置项，弹窗形变到屏幕中央的大卡片。
     * [BUBBLE]：来源是工具栏上的小图标，弹窗贴在图标旁边并伸出指向它的小角。
     */
    internal enum class AnchorStyle { CONTAINER, BUBBLE }

    internal fun adaptiveModalMaxWidthPx(maxWidthDp: Int = AdaptiveWindowLayout.MODAL_MAX_WIDTH_DP): Int =
        AdaptiveWindowLayout.modalMaxWidthPx(usableWindowSizePx().first, resources.displayMetrics.density, maxWidthDp)

    internal fun modalPreferredWidth(maxWidthDp: Int): Int =
        AdaptiveWindowLayout.modalMaxWidthPx(usableWindowSizePx().first, resources.displayMetrics.density, maxWidthDp)

    internal fun modalScrollMaxHeight(capDp: Int, windowFraction: Float, minFloorDp: Int = 120): Int =
        AdaptiveWindowLayout.modalScrollMaxHeightPx(
            usableWindowSizePx().second,
            resources.displayMetrics.density,
            capDp,
            windowFraction,
            minFloorDp
        )

    /**
     * 勾选式屏蔽面板的"面"描述符：把四个面的差异全部收敛到这一处。
     *
     * "我的"页 / 底栏 / 首页顶栏标签 / 首页组件共用同一条
     * 宿主扫描 → 跨进程查询 → 勾选 → 写回 selector 的链路，面板本身完全一致。
     */
    // internal：出现在外移弹窗的参数类型里（showComponentManualRuleEditor 等）。
    internal class ComponentPickerSurface(
        val surface: String,
        @StringRes val titleRes: Int,
        @StringRes val hintRes: Int,
        @StringRes val labelRes: Int,
        val selectorsKey: String,
        val rulesKey: String,
        val status: PickerStatusText,
        val currentRules: () -> String,
        val onRulesSaved: (String) -> Unit,
        val summaryView: () -> NativeTextView?,
        /** 仅"我的"页有历史遗留的 id 名单；其余面为 null。 */
        val legacyIdsKey: String? = null,
        /**
         * 非 null 时，手填规则编辑器上会多一个「全量禁止」开关，写入这个哨兵。
         *
         * 只有组件库资源池用它：那个面的候选要等宿主真的请求过清单才会出现，
         * 扫描为空时逐条手打池名并不现实，得给个"整份都不要"的出口。
         * 其余四个面的候选在页面打开时就齐了，不需要这条。
         */
        val blockAllSentinel: String? = null
    )

    /**
     * 面板状态文案。
     *
     * 用现成字符串而不是 `@StringRes`：`"我的"`页沿用它原有的专属文案（措辞不动），
     * 另外三个面共用一套带面名占位符的通用文案，两者格式化参数的形状并不一致。
     */
    // internal：作为 ComponentPickerSurface 的构造参数类型出现在外移代码里。
    internal class PickerStatusText(
        val querying: String,
        val waitingPage: String,
        val unavailable: String,
        val invalid: String,
        val storeFailed: String,
        val stale: String,
        val legacy: String,
        val ready: (Int) -> String
    )

    private fun mineStatusText() = PickerStatusText(
        querying = getString(R.string.custom_mine_component_snapshot_querying),
        waitingPage = getString(R.string.custom_mine_component_snapshot_waiting_page),
        unavailable = getString(R.string.custom_mine_component_snapshot_unavailable),
        invalid = getString(R.string.custom_mine_component_snapshot_invalid),
        storeFailed = getString(R.string.custom_mine_component_snapshot_store_failed),
        stale = getString(R.string.custom_mine_component_snapshot_stale),
        legacy = getString(R.string.custom_mine_component_snapshot_legacy),
        ready = { count -> getString(R.string.custom_mine_component_snapshot_ready, count) }
    )

    private fun genericStatusText(@StringRes nameRes: Int): PickerStatusText {
        val name = getString(nameRes)
        return PickerStatusText(
            querying = getString(R.string.component_picker_snapshot_querying, name),
            waitingPage = getString(R.string.component_picker_snapshot_waiting_page, name),
            unavailable = getString(R.string.component_picker_snapshot_unavailable, name),
            invalid = getString(R.string.component_picker_snapshot_invalid, name),
            storeFailed = getString(R.string.component_picker_snapshot_store_failed, name),
            stale = getString(R.string.component_picker_snapshot_stale, name),
            legacy = getString(R.string.component_picker_snapshot_legacy, name),
            ready = { count ->
                getString(R.string.component_picker_snapshot_ready, name, count)
            }
        )
    }

    internal fun mineComponentPickerSurface() = ComponentPickerSurface(
        surface = MineComponentSnapshotCodec.SURFACE_MINE,
        titleRes = R.string.custom_mine_component_hide_dialog_title,
        hintRes = R.string.custom_mine_component_hide_hint,
        labelRes = R.string.custom_mine_component_hide,
        selectorsKey = FeaturePreferences.MINE_COMPONENT_HIDDEN_SELECTORS,
        rulesKey = FeaturePreferences.MINE_COMPONENT_HIDDEN_RULES,
        status = mineStatusText(),
        currentRules = { mineComponentHiddenRules },
        onRulesSaved = { mineComponentHiddenRules = it },
        summaryView = { mineComponentRulesSummaryView },
        legacyIdsKey = FeaturePreferences.MINE_COMPONENT_HIDDEN_IDS
    )

    internal fun bottomBarPickerSurface() = ComponentPickerSurface(
        surface = MineComponentSnapshotCodec.SURFACE_BOTTOM_BAR,
        titleRes = R.string.custom_bottom_bar_hide_dialog_title,
        hintRes = R.string.custom_bottom_bar_hide_hint,
        labelRes = R.string.custom_bottom_bar_hide,
        selectorsKey = FeaturePreferences.BOTTOM_BAR_HIDDEN_SELECTORS,
        rulesKey = FeaturePreferences.BOTTOM_BAR_HIDDEN_RULES,
        status = genericStatusText(R.string.component_picker_surface_bottom_bar),
        currentRules = { bottomBarHiddenRules },
        onRulesSaved = { bottomBarHiddenRules = it },
        summaryView = { bottomBarRulesSummaryView }
    )

    internal fun homeTabPickerSurface() = ComponentPickerSurface(
        surface = MineComponentSnapshotCodec.SURFACE_HOME_TABS,
        titleRes = R.string.custom_home_tab_hide_dialog_title,
        hintRes = R.string.custom_home_tab_hide_hint,
        labelRes = R.string.custom_home_tab_hide,
        selectorsKey = FeaturePreferences.HOME_TAB_HIDDEN_SELECTORS,
        rulesKey = FeaturePreferences.HOME_TAB_HIDDEN_RULES,
        status = genericStatusText(R.string.component_picker_surface_home_tabs),
        currentRules = { homeTabHiddenRules },
        onRulesSaved = { homeTabHiddenRules = it },
        summaryView = { homeTabRulesSummaryView }
    )

    internal fun homeComponentPickerSurface() = ComponentPickerSurface(
        surface = MineComponentSnapshotCodec.SURFACE_HOME_COMPONENTS,
        titleRes = R.string.custom_home_component_hide_dialog_title,
        hintRes = R.string.custom_home_component_hide_hint,
        labelRes = R.string.custom_home_component_hide,
        selectorsKey = FeaturePreferences.HOME_COMPONENT_HIDDEN_SELECTORS,
        rulesKey = FeaturePreferences.HOME_COMPONENT_HIDDEN_RULES,
        status = genericStatusText(R.string.component_picker_surface_home_components),
        currentRules = { homeComponentHiddenRules },
        onRulesSaved = { homeComponentHiddenRules = it },
        summaryView = { homeComponentRulesSummaryView }
    )

    internal fun componentPoolPickerSurface() = ComponentPickerSurface(
        surface = MineComponentSnapshotCodec.SURFACE_COMPONENT_POOLS,
        titleRes = R.string.component_pool_block_dialog_title,
        hintRes = R.string.component_pool_block_hint,
        labelRes = R.string.component_pool_block,
        selectorsKey = FeaturePreferences.COMPONENT_POOL_BLOCKED_SELECTORS,
        rulesKey = FeaturePreferences.COMPONENT_POOL_BLOCKED_RULES,
        status = genericStatusText(R.string.component_picker_surface_component_pools),
        currentRules = { componentPoolBlockedRules },
        onRulesSaved = { componentPoolBlockedRules = it },
        summaryView = { componentPoolRulesSummaryView },
        blockAllSentinel = ComponentLibraryPoolMatcher.MATCH_ALL_POOLS
    )

    /** 勾选数 + 手填规则的两行摘要；两者是并集关系，缺一方就只显示另一方。 */
    internal fun ComponentPickerSurface.summaryText(): String {
        val selectorCount = MineComponentSelectionCodec.decode(
            prefs().getString(selectorsKey, "").orEmpty()
        ).size
        val selectorSummary = if (selectorCount > 0) {
            getString(R.string.custom_mine_component_selected_count, selectorCount)
        } else {
            ""
        }
        val rules = currentRules()
        val manualSummary = ruleSummary(rules)
        return when {
            selectorSummary.isEmpty() -> manualSummary
            rules.isBlank() -> selectorSummary
            else -> "$selectorSummary\n$manualSummary"
        }
    }

    // internal：外移的组件选择弹窗在保存后要刷新摘要行。
    internal fun ComponentPickerSurface.refreshSummary() {
        summaryView()?.text = getString(labelRes) + "\n" + summaryText()
    }

    internal fun queryComponentSnapshotAndOpenPicker(spec: ComponentPickerSurface) {
        if (!componentSnapshotQueryInFlight.add(spec.surface)) return
        toast(spec.status.querying)
        MineComponentSnapshotQueryClient.query(this, spec.surface) { result ->
            componentSnapshotQueryInFlight.remove(spec.surface)
            if (isFinishing || isDestroyed ||
                !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            ) return@query
            when (result.status) {
                MineComponentSnapshotQueryClient.Status.READY -> {
                    val snapshot = result.snapshot
                    if (snapshot != null && snapshot.entries.isNotEmpty()) {
                        spec.refreshSummary()
                        showComponentPickerDialog(spec, snapshot)
                    } else {
                        showComponentSnapshotFallback(spec, spec.status.invalid)
                    }
                }

                MineComponentSnapshotQueryClient.Status.WAITING_PAGE ->
                    showComponentSnapshotFallback(spec, spec.status.waitingPage)

                MineComponentSnapshotQueryClient.Status.TARGET_UNAVAILABLE ->
                    showComponentSnapshotFallback(spec, spec.status.unavailable)

                MineComponentSnapshotQueryClient.Status.INVALID_RESPONSE ->
                    showComponentSnapshotFallback(spec, spec.status.invalid)

                MineComponentSnapshotQueryClient.Status.STORE_FAILED ->
                    showComponentSnapshotFallback(
                        spec,
                        spec.status.storeFailed,
                        result.snapshot
                    )
            }
        }
    }

    // 外移的 recommendVideoDurationSummary() 要用它；扩展函数看不见 private 成员，
    // 按 SettingsUiSource 的既定做法放宽成 internal，而不是把它也搬出去。
    internal fun formatDurationSeconds(totalSeconds: Int): String {
        val hours = totalSeconds / 3_600
        val minutes = (totalSeconds % 3_600) / 60
        val seconds = totalSeconds % 60
        val paddedMinutes = minutes.toString().padStart(2, '0')
        val paddedSeconds = seconds.toString().padStart(2, '0')
        return if (hours > 0) {
            "$hours:$paddedMinutes:$paddedSeconds"
        } else {
            "${totalSeconds / 60}:$paddedSeconds"
        }
    }

    internal fun formatPlayCount(count: Int): String {
        if (count >= 100_000_000) {
            val whole = count / 100_000_000
            val tenths = (count % 100_000_000) / 10_000_000
            return if (tenths == 0) "${whole}亿" else "${whole}.${tenths}亿"
        }
        if (count >= 10_000) {
            val whole = count / 10_000
            val tenths = (count % 10_000) / 1_000
            return if (tenths == 0) "${whole}万" else "${whole}.${tenths}万"
        }
        return count.toString()
    }

    internal fun openExternalUrl(url: String) {
        val uri = Uri.parse(url)
        if (uri.scheme != "https") {
            toast(getString(R.string.open_link_failed))
            return
        }
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW, uri).apply {
                    addCategory(Intent.CATEGORY_BROWSABLE)
                }
            )
        } catch (_: ActivityNotFoundException) {
            toast(getString(R.string.open_link_failed))
        }
    }

    /**
     * 应用预见式返回（Android 14+）：能力由清单 android:enableOnBackInvokedCallback=true
     * 声明；运行时 per-window 开关是隐藏接口（Window#setEnableOnBackInvokedCallback），
     * 经 [PredictiveBack] 反射调用，失败（hidden API 限制/ROM 无此方法）时保持系统默认。
     * 模块界面无自定义 back 拦截逻辑，启用后由系统直接处理返回，无兼容性问题。
     */
    internal fun applyPredictiveBack() {
        PredictiveBack.apply(window, predictiveBackEnabled)
    }

    /** 手动亮色开关生效（写 prefs + 更新状态，供确认对话框确认后调用） */
    internal fun onFreeCopyLightModeChanged(value: Boolean) {
        bindSettingsStateMirrors()
        settingsState.persistBoolean(
            key = HookEntry.PREF_FREE_COPY_LIGHT_MODE,
            previous = freeCopyLightMode,
            requested = value,
            failureMessage = "write free copy light mode prefs failed"
        )
    }

    /**
     * 手动亮色开关下方 tip 文本切换动画（淡出 → 换文本 → 淡入）。
     * 自动跟随开/关时文本在「跟随控制」/「手动描述」之间切换——纯文本变化
     * 会在父布局里瞬时重排（割裂感），这里用 alpha 交叉淡化让切换连贯；
     * 不重建界面（recreate 会整页排版跳动，已弃用）。
     */
    internal fun animateLightModeTip() {
        val tv = lightModeTipView ?: return
        val newText = getString(
            if (freeCopyAutoLight) R.string.free_copy_light_mode_auto_tip
            else R.string.free_copy_light_mode_tip
        )
        if (tv.textToString() == newText) return
        LumenAnimator.property(tv).cancel()
        // 淡出 → 换文本（此时不可见，父布局重排无割裂感）→ 淡入
        LumenAnimator.property(tv)
            .alpha(0f)
            .setDuration(120L)
            .setInterpolator(emphasizedAccelerate)
            .withEndAction {
                tv.text = newText
                LumenAnimator.property(tv)
                    .alpha(0.6f)
                    .setDuration(180L)
                    .setInterpolator(emphasizedDecelerate)
                    .start()
            }
            .start()
    }

    /**
     * Dialog dismiss 后焦点可能晚一帧回到 Activity；仅在 RESUMED 时短暂复查一次，
     * 真正退到后台或 Activity 已销毁时绝不拉起系统页面。
     */
    internal fun finishNoRootRestartFlush(
        result: NoRootSupportController.FlushResult,
        allowFocusRetry: Boolean = true,
        openHost: Boolean = false
    ) {
        if (isFinishing || isDestroyed ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        ) return
        if (!hasWindowFocus()) {
            if (allowFocusRetry) {
                window.decorView.postDelayed(
                    { finishNoRootRestartFlush(result, allowFocusRetry = false, openHost = openHost) },
                    100L
                )
            }
            return
        }
        renderNoRootUi()
        val messageRes = when (result) {
            NoRootSupportController.FlushResult.SUCCESS -> null
            NoRootSupportController.FlushResult.FAILED -> R.string.no_root_restart_sync_failed
            NoRootSupportController.FlushResult.TIMED_OUT ->
                if (openHost) R.string.no_root_restart_sync_failed else R.string.no_root_restart_sync_timeout
        }
        messageRes?.let { toast(getString(it)) }
        if (openHost) {
            if (result == NoRootSupportController.FlushResult.SUCCESS) verifyNoRootHostRuntime()
        } else openBilibiliAppDetails(this)
    }

    internal fun toggleSecondaryMenu(section: SettingsSearchSection) {
        val expanded = when (section) {
            SettingsSearchSection.PURIFICATION_ADVANCED -> purificationAdvancedExpanded
            SettingsSearchSection.ENHANCEMENT_ADVANCED -> enhancementAdvancedExpanded
            SettingsSearchSection.APPEARANCE -> appearanceExpanded
            SettingsSearchSection.COMPATIBILITY -> compatibilityExpanded
            else -> return
        }
        setSecondaryMenuExpanded(section, !expanded)
    }

    /** 返回是否真的展开/收起，供设置搜索确定等待布局的时间。 */
    private fun setSecondaryMenuExpanded(section: SettingsSearchSection, expanded: Boolean): Boolean {
        val content: View
        val chevron: View
        when (section) {
            SettingsSearchSection.PURIFICATION_ADVANCED -> {
                val changed = purificationAdvancedExpanded != expanded
                purificationAdvancedExpanded = expanded
                settingsExpansionState.setSecondary(section.name, expanded)
                if (!changed) return false
                content = purificationAdvancedContent ?: return false
                chevron = purificationAdvancedChevron ?: return false
            }
            SettingsSearchSection.ENHANCEMENT_ADVANCED -> {
                val changed = enhancementAdvancedExpanded != expanded
                enhancementAdvancedExpanded = expanded
                settingsExpansionState.setSecondary(section.name, expanded)
                if (!changed) return false
                content = enhancementAdvancedContent ?: return false
                chevron = enhancementAdvancedChevron ?: return false
            }
            SettingsSearchSection.APPEARANCE -> {
                val changed = appearanceExpanded != expanded
                appearanceExpanded = expanded
                settingsExpansionState.setSecondary(section.name, expanded)
                if (!changed) return false
                content = appearanceContent ?: return false
                chevron = appearanceChevron ?: return false
            }
            SettingsSearchSection.COMPATIBILITY -> {
                val changed = compatibilityExpanded != expanded
                compatibilityExpanded = expanded
                settingsExpansionState.setSecondary(section.name, expanded)
                if (!changed) return false
                content = compatibilityContent ?: return false
                chevron = compatibilityChevron ?: return false
            }
            else -> return false
        }
        animateSecondarySection(content, chevron, expanded)
        return true
    }

    /** 只修饰组内标题；不改变分类 marker、点击入口或内容容器的水平留白。 */
    internal fun NativeTextView.applyAdvancedSubsectionStyle() {
        textSize = AdvancedSubsectionStyle.TITLE_SP
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textColor = monetColors.primary
        alpha = 1f
        isSingleLine = false
        ellipsize = null
        ViewCompat.setAccessibilityHeading(this, true)
    }

    /** Each category builds directly into its final content parent and independent key namespace. */
    internal fun advancedCategoryScope(category: AdvancedSettingsCategory): com.Bilibili_Innocent_Lab.xposedmodule.ui.meguviz.LinearSettingsScope {
        check(category !in advancedCategorySections) { "Category already constructed: $category" }
        val root = when (category.section) {
            SettingsSearchSection.PURIFICATION_ADVANCED -> purificationAdvancedContent
            SettingsSearchSection.ENHANCEMENT_ADVANCED -> enhancementAdvancedContent
            else -> error("Category does not own an advanced section")
        } as NativeLinearLayout
        val categories = AdvancedSettingsCategory.entries.filter { it.section == category.section }
        val index = categories.indexOf(category)
        val density = resources.displayMetrics.density
        val horizontalPadding = SettingsMenuSpacing.referenceContentPaddingPx(density)
        val headerVerticalPadding = (11f * density).toInt()
        val scope = com.Bilibili_Innocent_Lab.xposedmodule.ui.meguviz.SettingsScope(
            checkNotNull(meguvizSession), root,
            object : io.github.jichuo1.meguviz.ui.ParentPolicy<NativeLinearLayout, NativeLinearLayout.LayoutParams> {}
        ) { width, height -> NativeLinearLayout.LayoutParams(width, height) }
        lateinit var body: com.Bilibili_Innocent_Lab.xposedmodule.ui.meguviz.LinearSettingsScope
        with(scope) {
            if (!category.collapsible) {
                val title = textView(key = "category:${category.name}:title", lparams = params(widthMatchParent = true) {
                    topMargin = ((if (index == 0) 4f else 18f) * density).toInt()
                    bottomMargin = (6f * density).toInt()
                })
                advancedCategoryMarkers[category] = title
                val content = linearLayout(key = "category:${category.name}:content", lparams = params(widthMatchParent = true),
                    init = { orientation = NativeLinearLayout.VERTICAL }) { body = this }
                advancedCategorySections[category] = AdvancedCategorySection(title, content, chevron = null, expanded = true)
            } else {
                lateinit var header: NativeLinearLayout
                lateinit var chevron: android.widget.ImageView
                lateinit var content: NativeLinearLayout
                expandingCard(key = "category:${category.name}:card", lparams = params(widthMatchParent = true) {
                    topMargin = ((if (index == 0) 4f else 8f) * density).toInt()
                }, init = {
                    orientation = NativeLinearLayout.VERTICAL
                    setCardSurface(this@MainActivity, monetColors.surface, 12f)
                }) {
                    header = linearLayout(key = "category:${category.name}:header", lparams = params(widthMatchParent = true), init = {
                        orientation = NativeLinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = (48f * density).toInt()
                        setPadding(horizontalPadding, headerVerticalPadding, horizontalPadding, headerVerticalPadding)
                        foreground = selfRippleBackground(12f)
                        isClickable = true
                        isFocusable = true
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                        setOnClickListener { toggleAdvancedCategory(category) }
                    }) {
                        view(key = "category:${category.name}:accent", lparams = params(
                            (3f * density).toInt().coerceAtLeast(1), (18f * density).toInt()
                        ) { marginEnd = (10f * density).toInt() }) {
                            background = GradientDrawable().apply {
                                cornerRadius = 2f * density
                                setColor(monetColors.primary)
                            }
                            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        }
                        advancedCategoryMarkers[category] = textView(key = "category:${category.name}:title",
                            lparams = params(0, ViewGroup.LayoutParams.WRAP_CONTENT) { weight = 1f })
                        chevron = imageView(key = "category:${category.name}:chevron",
                            lparams = params((18f * density).toInt(), (18f * density).toInt())) {
                            setImageResource(R.drawable.ic_chevron_down)
                            imageTintList = ColorStateList.valueOf(getColor(R.color.colorTextGray))
                            alpha = 0.82f
                            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        }
                    }
                    content = linearLayout(key = "category:${category.name}:content", lparams = params(widthMatchParent = true), init = {
                        orientation = NativeLinearLayout.VERTICAL
                        visibility = View.GONE
                        setPadding(horizontalPadding, 0, horizontalPadding, (12f * density).toInt())
                    }) { body = this }
                }
                advancedCategorySections[category] = AdvancedCategorySection(header, content, chevron)
            }
        }
        return body
    }

    internal fun advancedCategoryTitle(category: AdvancedSettingsCategory, configure: NativeTextView.() -> Unit) {
        val title = checkNotNull(advancedCategoryMarkers[category]) { "Build the final category container before its rows" }
        title.configure()
        title.alpha = 0.92f
        title.textColor = if (category.collapsible) getColor(R.color.colorTextGray) else monetColors.primary
        title.textSize = if (category.collapsible) 14f else 12f
        title.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        if (category.collapsible) advancedCategorySections.getValue(category).header.contentDescription = title.text
    }

    /** 各分类独立切换；展开一个分类时保留其他分类的当前状态。 */
    private fun toggleAdvancedCategory(category: AdvancedSettingsCategory) {
        val target = advancedCategorySections[category] ?: return
        setAdvancedCategoryExpanded(category, expanded = !target.expanded)
    }

    private fun setAdvancedCategoryExpanded(
        category: AdvancedSettingsCategory,
        expanded: Boolean
    ) {
        if (!category.collapsible) return
        settingsExpansionState.setCategory(category.name, expanded)
        val section = advancedCategorySections[category] ?: return
        if (section.expanded == expanded) return
        val chevron = section.chevron ?: return
        section.expanded = expanded
        section.header.isActivated = expanded
        animateSecondarySection(section.content, chevron, expanded)
    }

    /** 设置搜索命中隐藏分类时，先展开其所属卡片再滚动和高亮。 */
    private fun expandAdvancedCategoryContaining(target: View): Boolean {
        val match = advancedCategorySections.entries.firstOrNull { (_, section) ->
            target === section.header || target.isSameOrDescendantOf(section.content)
        } ?: return false
        if (match.value.expanded) return false
        setAdvancedCategoryExpanded(match.key, expanded = true)
        return true
    }

    private fun View.isSameOrDescendantOf(ancestor: View): Boolean {
        var candidate: View? = this
        while (candidate != null) {
            if (candidate === ancestor) return true
            candidate = candidate.parent as? View
        }
        return false
    }

    /**
     * 二级菜单公共动效。
     *
     * 动画由 [SectionExpansionController] 驱动：单一进度弹簧统一控制卡片 clipBounds、
     * 内容行级联显影、兄弟控件滑行与箭头转角；布局全程保持展开态，p→0 收尾时
     * GONE 与同帧 offsets 复位互相抵消——不再出现"占位瞬移 + 内容事后淡入"的割裂。
     * 旧 ValueAnimator 逐帧写 layoutParams.height 的方案会让整棵设置树每帧重新
     * measure/layout，已被放弃。
     */
    private fun animateSecondarySection(
        content: View,
        chevron: View,
        expanded: Boolean,
        animate: Boolean = true,
    ) {
        val card = content.parent as? ViewGroup
        val contentGroup = content as? ViewGroup
        if (card == null || contentGroup == null) {
            content.visibility = if (expanded) View.VISIBLE else View.GONE
            chevron.rotation = if (expanded) 180f else 0f
            return
        }
        val controller = sectionExpansionControllers.getOrPut(content) {
            SectionExpansionController(
                card = card,
                content = contentGroup,
                chevron = chevron,
                density = resources.displayMetrics.density,
                notifyPositionChanged = ::notifyPreparedSkinPositionChanged,
                recoil = true
            )
        }
        controller.setExpanded(expanded, animate = animate)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        scheduleStartupGuides()
    }

    override fun onStart() {
        super.onStart()
        settingsHome?.setPrewarmStarted(true)
        UserTermsAuthorizationCoordinator.addListener(userTermsAuthorizationListener)
        RemoteHookConfigStore.addStatusListener(frameworkStatusListener)
        if (!userTermsDecision.isAuthorized) {
            termsAuthorizationSnapshot =
                UserTermsAuthorizationCoordinator.snapshot(applicationContext)
            termsAuthorizationSnapshot?.let(::renderPendingTermsUi)
            return
        }

        com.Bilibili_Innocent_Lab.xposedmodule.runtime.restart.RestartCapabilities.warm(applicationContext, force = true)
        val framework = RemoteHookConfigStore.status()
        frameworkServiceObserved = frameworkServiceObserved || framework.connected
        frameworkStatusCheckPending = !framework.connected && !frameworkServiceObserved
        activationMainHandler.removeCallbacks(frameworkStatusTimeout)
        if (frameworkStatusCheckPending) {
            activationMainHandler.postDelayed(
                frameworkStatusTimeout,
                FRAMEWORK_STATUS_SETTLE_MS
            )
        }
        // 用户空间在进程存活期间不会变，但宿主可能被装进/卸出当前用户，所以每次前台重采一次。
        moduleUserSpace = AndroidUserSpace.capture(applicationContext, HookEntry.TARGET_PACKAGE)
        requestLspatchHostReceipt(framework)
        renderActivationUi(framework)
        // 只在模块 App 前台、当前遥测授权有效且本地节流到期时查询有界宿主回执。
        if (!telemetryDisclosurePrompted && TelemetryStore.needsDisclosureReview(applicationContext)) {
            showTelemetryDisclosureDialog()
        }
        TelemetryCoordinator.maybeUpload(applicationContext)
        // 开关关着时直接返回，不发任何 IPC；打开时也不唤起宿主，见函数注释。
        autoConfirmRecommendationPicksIfEnabled { refreshRecommendationBlocklistSummaries() }
    }

    override fun onResume() {
        super.onResume()
        scheduleNoRootRelaunch()
        updateUiResumed = true
        ColdStartUpdateSession.observe(updateUiOwner, updateNoticeObserver)
        scheduleColdStartUpdate()
        renderUpdateBadge()
        if (!userTermsDecision.isAuthorized) return
        if (intent?.action == com.Bilibili_Innocent_Lab.xposedmodule.agent.ui.AgentTaskNotification.OPEN_LOGS) {
            intent.action = null
            window.decorView.post { if (!isFinishing && !isDestroyed && userTermsDecision.isAuthorized) showAgentLogsDialog() }
        }
        val selectionTag = InjectedUiLocale.syncFromAppCompat(applicationContext)
        InjectedUiLocale.setMirrorAndBroadcast(applicationContext, selectionTag)
        val framework = RemoteHookConfigStore.status()
        lspatchActivationReceiptTracker.startSession()
        requestLspatchHostReceipt(framework)
        // 先启动存活探测再渲染，让界面从“确认中”开始，而不是先闪一下“未确认”。
        refreshNoRootProbe()
        renderNoRootUi()
        synchronizeNoRootSupportIfEnabled()
        scheduleStartupGuides()
        scheduleReleaseHighlights()
        updateUiHandler.removeCallbacks(prewarmPluginManagerWhenIdle)
        updateUiHandler.postDelayed(prewarmPluginManagerWhenIdle, 600L)
    }

    override fun onStop() {
        settingsHome?.setPrewarmStarted(false)
        compatibilityPendingRetry?.cancel()

        UserTermsAuthorizationCoordinator.removeListener(userTermsAuthorizationListener)
        RemoteHookConfigStore.removeStatusListener(frameworkStatusListener)
        activationMainHandler.removeCallbacks(frameworkStatusTimeout)
        lspatchActivationReceiptTracker.endSession()
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) settingsHome?.onLowMemory()
        super.onTrimMemory(level)
    }

    override fun onLowMemory() {
        settingsHome?.onLowMemory()
        super.onLowMemory()
    }

    override fun onPause() {
        cancelSettingsReveal(keepPendingHighlight = true)
        updateUiResumed = false
        updateUiHandler.removeCallbacksAndMessages(null)
        ColdStartUpdateSession.state.pause(updateUiOwner)
        ColdStartUpdateSession.stopObserving(updateUiOwner)
        githubUpdateBadge?.let(LumenAnimator::property)?.setListener(null)?.cancel()
        // 诊断中心使用透明窗口，打开它不保证主页收到 onStop；暂停即结束回执会话，
        // 返回时由 onResume 重新查询，避免把旧宿主状态当作当前证据。
        lspatchActivationReceiptTracker.endSession()
        // 用户离开设置页前刷新一次完整快照；开关关闭时直接返回，不连接 NPatch。
        if (userTermsDecision.isAuthorized) synchronizeNoRootSupportIfEnabled()
        super.onPause()
    }

    // 同上：出现在 RuntimeSettingsSearchTarget 的构造参数里，随之放宽。
    internal enum class SettingsSearchSection {
        GENERAL,
        PURIFICATION,
        PURIFICATION_ADVANCED,
        ENHANCEMENT,
        ENHANCEMENT_ADVANCED,
        BEAUTIFICATION,
        EXPERIMENTAL,
        APPEARANCE,
        COMPATIBILITY;

        val isAdvanced: Boolean
            get() = this == PURIFICATION_ADVANCED || this == ENHANCEMENT_ADVANCED
    }

    // internal 跟着 collectSettingsSearchTargets() 一起放宽：它出现在那个函数的返回类型里，
    // 留成 private 会报 "internal function exposes its private-in-class return type argument"。
    internal data class RuntimeSettingsSearchTarget(
        val item: SettingsSearchItem,
        val view: View,
        val section: SettingsSearchSection,
        val settingIds: Set<String> = emptySet(),
        val deferredSettingId: String? = null,
    )

    private fun settingsSearchSectionLabel(section: SettingsSearchSection): String =
        getString(
            when (section) {
                SettingsSearchSection.GENERAL -> R.string.settings_search_section_general
                SettingsSearchSection.PURIFICATION -> R.string.purify_settings
                SettingsSearchSection.PURIFICATION_ADVANCED -> R.string.purification_advanced_settings
                SettingsSearchSection.ENHANCEMENT -> R.string.enhancement_settings
                SettingsSearchSection.ENHANCEMENT_ADVANCED -> R.string.enhancement_advanced_settings
                SettingsSearchSection.BEAUTIFICATION -> R.string.settings_home_beautify
                SettingsSearchSection.EXPERIMENTAL -> R.string.experimental_features
                SettingsSearchSection.APPEARANCE -> R.string.settings_search_section_appearance
                SettingsSearchSection.COMPATIBILITY -> R.string.settings_search_section_compatibility
            }
        )

    /** 从当前本地化控件树构建索引，避免功能新增后还要维护第二份易失真的搜索目录。 */
    internal fun collectSettingsSearchTargets(): List<RuntimeSettingsSearchTarget> {
        val root = settingsSearchRoot ?: return emptyList()
        val targets = mutableListOf<RuntimeSettingsSearchTarget>()
        var nextKey = 0
        val liveRoomElementSearchDetail by lazy(LazyThreadSafetyMode.NONE) {
            LiveRoomElement.entries.joinToString(" ") { getString(it.liveRoomLabel()) }
        }
        val playerLandscapeElementSearchDetail by lazy(LazyThreadSafetyMode.NONE) {
            PlayerLandscapeElement.entries.joinToString(" ") { getString(it.playerLandscapeLabel()) }
        }
        val commentMethodSearchDetail by lazy(LazyThreadSafetyMode.NONE) {
            getString(R.string.comment_fish_built_in_rule) + " · " + getString(R.string.comment_fish_engine_mode)
        }

        fun collectText(view: View, output: MutableList<String>) {
            if (view is NativeTextView) {
                view.text?.toString()?.trim()?.takeIf(String::isNotEmpty)?.let(output::add)
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) collectText(view.getChildAt(index), output)
            }
        }

        fun addTarget(view: View, section: SettingsSearchSection) {
            val targetSection = when (view) {
                purificationAdvancedChevron?.parent -> SettingsSearchSection.PURIFICATION_ADVANCED
                enhancementAdvancedChevron?.parent -> SettingsSearchSection.ENHANCEMENT_ADVANCED
                appearanceChevron?.parent -> SettingsSearchSection.APPEARANCE
                compatibilityChevron?.parent -> SettingsSearchSection.COMPATIBILITY
                else -> section
            }
            val texts = mutableListOf<String>()
            collectText(view, texts)
            if (view === homeRecommendFilterEntryView) {
                // 原开关移入弹窗后，按六项原名搜索仍定位到这个入口及所属折叠区域。
                HomeRecommendFilterCatalog.preferenceKeys.forEach {
                    texts += getString(homeRecommendFilterLabel(it))
                }
            }
            if (view.id == R.id.comment_fish_method_entry) texts += commentMethodSearchDetail
            if (view.id == R.id.live_room_elements_entry) texts += liveRoomElementSearchDetail
            if (view.id == R.id.player_landscape_elements_entry) texts += playerLandscapeElementSearchDetail
            val title = texts.firstOrNull()?.lineSequence()?.firstOrNull()?.trim().orEmpty()
            if (title.isBlank()) return
            val key = "setting-${nextKey++}"
            targets += RuntimeSettingsSearchTarget(
                item = SettingsSearchItem(
                    key = key,
                    title = title,
                    detail = texts.drop(1).joinToString(" "),
                    section = advancedCategorySections.entries.firstOrNull { (_, group) ->
                        view === group.header || view.isSameOrDescendantOf(group.content)
                    }?.let { (category, _) ->
                        settingsSearchSectionLabel(targetSection) + " · " + getString(category.titleRes)
                    } ?: settingsSearchSectionLabel(targetSection)
                ),
                view = view,
                section = targetSection,
                settingIds = settingsDestinations.idsFor(view)
            )
        }

        fun visit(view: View, inheritedSection: SettingsSearchSection) {
            val section = when (view) {
                purificationSettingsRoot -> SettingsSearchSection.PURIFICATION
                enhancementSettingsRoot -> SettingsSearchSection.ENHANCEMENT
                beautificationSettingsRoot -> SettingsSearchSection.BEAUTIFICATION
                purificationAdvancedContent -> SettingsSearchSection.PURIFICATION_ADVANCED
                enhancementAdvancedContent -> SettingsSearchSection.ENHANCEMENT_ADVANCED
                experimentalSettingsRoot -> SettingsSearchSection.EXPERIMENTAL
                appearanceContent -> SettingsSearchSection.APPEARANCE
                compatibilityContent -> SettingsSearchSection.COMPATIBILITY
                else -> inheritedSection
            }
            val collapsedSectionRoot = view === purificationAdvancedContent ||
                view === enhancementAdvancedContent || view === appearanceContent ||
                view === compatibilityContent
                || advancedCategorySections.values.any { section ->
                    section.content === view
                }
            if (!collapsedSectionRoot && view.visibility != View.VISIBLE) return

            when {
                view is com.Bilibili_Innocent_Lab.xposedmodule.ui.view.MaterialSwitch ->
                    addTarget(view, section)
                view !== root && view is ViewGroup && view.isClickable ->
                    addTarget(view, section)
                view is NativeTextView && view.isClickable -> addTarget(view, section)
                view is ViewGroup -> {
                    for (index in 0 until view.childCount) {
                        visit(view.getChildAt(index), section)
                    }
                }
            }
        }

        (settingsHome?.searchRoots ?: listOf(root)).forEach { visit(it, SettingsSearchSection.GENERAL) }
        val indexedIds = targets.flatMap { it.settingIds }.toSet()
        val home = settingsHome
        if (home != null) settingStore?.descriptors?.filter { it.id !in indexedIds }?.forEach { descriptor ->
            val section = SettingsSearchSection.valueOf(descriptor.section)
            val detail = when (descriptor.titleRes) {
                R.string.comment_fish_method -> commentMethodSearchDetail
                R.string.live_room_elements_hidden -> liveRoomElementSearchDetail
                R.string.player_landscape_elements_hidden -> playerLandscapeElementSearchDetail
                else -> ""
            }
            targets += RuntimeSettingsSearchTarget(
                SettingsSearchItem("model:${descriptor.id}", getString(descriptor.titleRes), detail, settingsSearchSectionLabel(section)),
                home.pageRoot(descriptor.page), section, setOf(descriptor.id), descriptor.id,
            )
        }
        return targets
    }

    private fun clearSettingsSearchTargetHighlight() {
        val highlightView = settingsSearchHighlightView
        val highlightDrawable = settingsSearchHighlightDrawable
        val highlightAnimator = settingsSearchHighlightAnimator
        val highlightRunnable = settingsSearchHighlightRunnable
        settingsSearchHighlightView = null
        settingsSearchHighlightDrawable = null
        settingsSearchHighlightAnimator = null
        settingsSearchHighlightRunnable = null
        if (highlightRunnable != null) highlightView?.removeCallbacks(highlightRunnable)
        highlightAnimator?.cancel()
        if (highlightDrawable != null) highlightView?.overlay?.remove(highlightDrawable)
    }

    /** All navigation sources share cancellation, including a replacement on the same page. */
    private fun cancelSettingsReveal(keepPendingHighlight: Boolean = false) {
        settingsRevealRequest.cancel()
        clearSettingsSearchTargetHighlight()
        highlightNavigationGeneration++
        highlightNavigationInFlight = false
        if (!keepPendingHighlight) pendingHighlightDestination = null
    }

    internal fun scheduleSettingsSearchTargetHighlight(targetView: View) {
        clearSettingsSearchTargetHighlight()
        settingsSearchHighlightView = targetView
        val highlightRunnable = object : Runnable {
            override fun run() {
                if (settingsSearchHighlightRunnable !== this) return
                settingsSearchHighlightRunnable = null
                if (!updateUiResumed || isFinishing || isDestroyed || !targetView.isAttachedToWindow ||
                    targetView.width <= 0 || targetView.height <= 0
                ) {
                    clearSettingsSearchTargetHighlight()
                    return
                }

                val density = resources.displayMetrics.density
                val highlightDrawable = GradientDrawable().apply {
                    cornerRadius = 12f * density
                    setColor(ColorUtils.setAlphaComponent(monetColors.primary, 0x42))
                    setStroke(
                        (2f * density).toInt().coerceAtLeast(1),
                        ColorUtils.setAlphaComponent(monetColors.primary, 0xD0)
                    )
                    bounds = Rect(0, 0, targetView.width, targetView.height)
                    alpha = 0
                }
                targetView.overlay.add(highlightDrawable)
                settingsSearchHighlightDrawable = highlightDrawable

                val highlightAnimator = LumenAnimator.ofFloat(0f, 1f, 0f).apply {
                    duration = SETTINGS_SEARCH_HIGHLIGHT_DURATION_MS
                    interpolator = emphasizedDecelerate
                    addUpdateListener { animator ->
                        highlightDrawable.alpha =
                            (255f * (animator.animatedValue as Float)).toInt()
                    }
                    addListener(object : AnimatorListenerAdapter() {
                        private fun finish(animation: Animator) {
                            targetView.overlay.remove(highlightDrawable)
                            if (settingsSearchHighlightAnimator === animation) {
                                settingsSearchHighlightAnimator = null
                                settingsSearchHighlightDrawable = null
                                settingsSearchHighlightView = null
                            }
                        }

                        override fun onAnimationEnd(animation: Animator) = finish(animation)

                        override fun onAnimationCancel(animation: Animator) = finish(animation)
                    })
                }
                settingsSearchHighlightAnimator = highlightAnimator
                highlightAnimator.start()
            }
        }
        settingsSearchHighlightRunnable = highlightRunnable
        targetView.postDelayed(highlightRunnable, SETTINGS_SEARCH_HIGHLIGHT_DELAY_MS)
    }

    internal fun revealSettingsSearchTarget(
        target: RuntimeSettingsSearchTarget,
        fromHighlight: Boolean = false,
        afterReveal: (() -> Unit)? = null
    ) {
        target.deferredSettingId?.let { id ->
            val descriptor = settingStore?.descriptor(id) ?: return
            settingsHome?.ensurePage(descriptor.page)
            val built = collectSettingsSearchTargets().singleOrNull { it.deferredSettingId == null && id in it.settingIds }
            if (built != null) revealSettingsSearchTarget(built, fromHighlight, afterReveal)
            else toast(getString(R.string.highlights_unavailable))
            return
        }
        if (fromHighlight) {
            settingsRevealRequest.cancel()
            clearSettingsSearchTargetHighlight()
        } else cancelSettingsReveal()
        if (!updateUiResumed || isFinishing || isDestroyed) {
            cancelSettingsReveal(keepPendingHighlight = fromHighlight)
            return
        }
        val home = settingsHome
        val scrollView = if (home != null) home.revealPageFor(target.view) else settingsSearchScrollView
        if (scrollView == null || !target.view.isSameOrDescendantOf(scrollView)) {
            cancelSettingsReveal()
            return
        }
        when (target.section) {
            SettingsSearchSection.PURIFICATION_ADVANCED,
            SettingsSearchSection.ENHANCEMENT_ADVANCED,
            SettingsSearchSection.APPEARANCE,
            SettingsSearchSection.COMPATIBILITY -> {
                setSecondaryMenuExpanded(target.section, expanded = true)
            }
            SettingsSearchSection.GENERAL,
            SettingsSearchSection.PURIFICATION,
            SettingsSearchSection.ENHANCEMENT,
            SettingsSearchSection.BEAUTIFICATION,
            SettingsSearchSection.EXPERIMENTAL -> Unit
        }
        if (target.section.isAdvanced) expandAdvancedCategoryContaining(target.view)
        val expanding = listOfNotNull(purificationAdvancedContent, enhancementAdvancedContent,
            appearanceContent, compatibilityContent) + advancedCategorySections.values.map { it.content }
        val targetSections = expanding.filter { target.view.isSameOrDescendantOf(it) }
        val rect = Rect()
        var destinationY: Int? = null
        var scrollAnimator: ValueAnimator? = null
        val scrollMotion = SettingsRevealScrollMotion(
            currentPosition = { scrollView.scrollY },
            setPosition = { y -> scrollView.scrollTo(0, y) }
        )
        var token = 0L
        val observer = scrollView.viewTreeObserver
        val listener = android.view.ViewTreeObserver.OnPreDrawListener {
            if (!settingsRevealRequest.owns(token)) return@OnPreDrawListener true
            if (!updateUiResumed || isFinishing || isDestroyed || !target.view.isAttachedToWindow ||
                !scrollView.isAttachedToWindow || !target.view.isSameOrDescendantOf(scrollView)) {
                cancelSettingsReveal(keepPendingHighlight = fromHighlight && !updateUiResumed)
                return@OnPreDrawListener true
            }
            // Wait for the real expansion geometry and final transform, independent of animation scale.
            if (!scrollView.isLaidOut || scrollView.isLayoutRequested || target.view.isLayoutRequested ||
                target.view.width <= 0 || target.view.height <= 0 ||
                targetSections.any { it.isLayoutRequested || it.alpha != 1f || it.translationY != 0f }) {
                return@OnPreDrawListener true
            }
            if (!target.view.isShown) {
                cancelSettingsReveal()
                return@OnPreDrawListener true
            }
            target.view.getDrawingRect(rect)
            scrollView.offsetDescendantRectToMyCoords(target.view, rect)
            val child = scrollView.firstChildOrNull<View>()
            if (child == null) {
                cancelSettingsReveal()
                return@OnPreDrawListener true
            }
            val margins = child.layoutParams as? ViewGroup.MarginLayoutParams
            val range = (child.height + (margins?.topMargin ?: 0) + (margins?.bottomMargin ?: 0) -
                (scrollView.height - scrollView.paddingTop - scrollView.paddingBottom)).coerceAtLeast(0)
            // 目标停靠点在顶部悬浮栏之下：栏高 + 常规留白，避免定位到的控件被栏盖住。
            val topOffset = (home?.currentHeaderInset ?: 0) +
                (28 * resources.displayMetrics.density).toInt()
            val desiredY = (rect.top - topOffset).coerceIn(0, range)
            if (destinationY != desiredY) {
                // Async module status text can change the page height while navigation is in progress.
                scrollAnimator?.cancel()
                if (destinationY == null) {
                    // End any preceding native fling before this request takes scroll ownership.
                    scrollView.smoothScrollTo(scrollView.scrollX, scrollView.scrollY, 0)
                }
                destinationY = desiredY
                val scrollToken = scrollMotion.retarget(desiredY)
                if (!ValueAnimator.areAnimatorsEnabled() || scrollView.scrollY == desiredY) {
                    scrollMotion.frame(scrollToken, 1f)
                } else {
                    scrollAnimator = LumenAnimator.ofFloat(0f, 1f).apply {
                        duration = 250L
                        interpolator = android.view.animation.DecelerateInterpolator()
                        addUpdateListener {
                            if (settingsRevealRequest.owns(token)) {
                                scrollMotion.frame(scrollToken, it.animatedFraction)
                            }
                        }
                        start()
                    }
                }
            }
            // A clamped end-of-list target is complete at its actual scroll position, not after a timer.
            if (scrollView.scrollY == destinationY && settingsRevealRequest.complete(token)) {
                scheduleSettingsSearchTargetHighlight(target.view)
                afterReveal?.invoke()
            }
            true
        }
        token = settingsRevealRequest.begin {
            if (observer.isAlive) observer.removeOnPreDrawListener(listener)
            else scrollView.viewTreeObserver.removeOnPreDrawListener(listener)
            scrollMotion.cancel()
            scrollAnimator?.cancel()
            scrollAnimator = null
        }
        observer.addOnPreDrawListener(listener)
        scrollView.postInvalidateOnAnimation()
    }

    internal fun launchSettingsBackup() = launchSettingsBackup(useEntryTransition = true)

    internal fun launchSettingsBackup(useEntryTransition: Boolean) {
        val card = settingsBackupEntryView
        val title = settingsBackupEntryTitleView
        if (useEntryTransition && card != null && title != null && card.isAttachedToWindow && card.isShown) {
            clearPreparedElasticInteractions()
            ContainerMorphLauncher.launch(
                source = this,
                destination = SettingsBackupActivity::class.java,
                entry = card,
                title = title,
                start = settingsBackupLauncher::launch
            )
            return
        }
        ContainerMorphLauncher.clear(SettingsBackupActivity::class.java, card)
        settingsBackupLauncher.launch(Intent(this, classOf<SettingsBackupActivity>()))
        suppressLegacyActivityTransition()
    }

    internal fun launchPluginManager(highlightPluginId: String? = null) {
        // 在跳转动画和目标 Activity 创建之前抢先触发后台预热与非唤起宿主诊断查询。
        PluginManagementDialogController.prewarmAsync(
            context = applicationContext,
            includeCatalogNetworkRefresh = true
        )
        HostReceiptClient.queryPluginDiagnostics(applicationContext, allowWake = false) { snapshot ->
            PluginManagementDialogController.recordDiagnostics(snapshot)
        }
        val card = pluginManagerEntryView
        val title = pluginManagerEntryTitleView
        if (card != null && title != null && card.isAttachedToWindow && card.isShown) {
            clearPreparedElasticInteractions()
            ContainerMorphLauncher.launch(
                source = this,
                destination = PluginManagerActivity::class.java,
                entry = card,
                title = title,
                configure = { intent -> PluginManagerActivity.populateIntent(intent, highlightPluginId) },
                start = { startActivity(it) }
            )
            return
        }
        ContainerMorphLauncher.clear(PluginManagerActivity::class.java, null)
        startActivity(PluginManagerActivity.openIntent(this, highlightPluginId))
        suppressLegacyActivityTransition()
    }

    internal fun openPluginQuickPanel(
        highlightPluginId: String? = null,
        anchor: View? = null,
        morphAnchorBounds: SettingsBackupMotionRect? = null,
        coverBounds: SettingsBackupMotionRect? = null,
        recoilAnchor: View? = null,
        onDismissed: (() -> Unit)? = null
    ) {
        if (isFinishing || isDestroyed) return
        val token = ++pluginDiagnosticsQueryGen
        PluginManagementDialogController.show(
            host = pluginQuickPanelHost,
            diagnosticsSnapshot = PluginManagementDialogController.peekRuntimeDiagnostics(),
            highlightPluginId = highlightPluginId,
            anchor = anchor,
            morphAnchorBounds = morphAnchorBounds,
            coverBounds = coverBounds,
            recoilAnchor = recoilAnchor,
            onDismissed = onDismissed
        )
        HostReceiptClient.queryPluginDiagnostics(applicationContext, allowWake = false) { snapshot: PluginRuntimeDiagnosticsSnapshot? ->
            runOnUiThread {
                if (!isFinishing && !isDestroyed && token == pluginDiagnosticsQueryGen) {
                    PluginManagementDialogController.updateDiagnostics(snapshot)
                }
            }
        }
    }

    internal fun launchDiagnostics() {
        val entry = diagnosticsEntryView
        val title = diagnosticsEntryTitleView
        if (entry != null && title != null && entry.isAttachedToWindow && entry.isShown) {
            clearPreparedElasticInteractions()
            ContainerMorphLauncher.launch(
                source = this,
                destination = DiagnosticsActivity::class.java,
                entry = entry,
                title = title
            )
            return
        }
        ContainerMorphLauncher.clear(DiagnosticsActivity::class.java, null)
        startActivity(Intent(this, classOf<DiagnosticsActivity>()))
        suppressLegacyActivityTransition()
    }

    @Suppress("DEPRECATION")
    private fun suppressLegacyActivityTransition() {
        if (AndroidVersion.isAtMost(AndroidVersion.T)) {
            overridePendingTransition(0, 0)
        }
    }

    override fun onDestroy() {
        settingModelPreferences?.unregisterOnSharedPreferenceChangeListener(settingModelListener)
        settingModelPreferences = null
        settingStore?.close()
        settingStore = null
        meguvizSession?.close()
        meguvizSession = null
        settingDependencies.dispose()
        settingsHome?.dispose()
        settingsHome = null
        cancelSettingsReveal()
        compatibilityPendingRetry?.cancel()
        compatibilityRetryHint?.let(LumenAnimator::property)?.cancel()
        compatibilityRetryHint = null
        compatibilityRetryButton = null
        compatibilityModeSwitch = null

        highlightsDisposed = true
        settingsDestinations.clear()
        updateUiHandler.removeCallbacksAndMessages(null)
        ColdStartUpdateSession.state.pause(updateUiOwner)
        ColdStartUpdateSession.stopObserving(updateUiOwner)
        githubUpdateBadge?.let(LumenAnimator::property)?.setListener(null)?.cancel()
        githubUpdateBadge = null
        UserTermsAuthorizationCoordinator.removeListener(userTermsAuthorizationListener)
        RemoteHookConfigStore.removeStatusListener(frameworkStatusListener)
        activationMainHandler.removeCallbacks(frameworkStatusTimeout)
        lspatchActivationReceiptTracker.endSession()
        finishPreparedLiquidStretch(liquidStretchViewport)
        liquidStretchViewport = null
        liquidStretchScrollTarget = null
        clearSettingsSearchTargetHighlight()
        settingsSearchRoot = null
        settingsSearchScrollView = null
        // Activity 销毁时主动关闭弹窗，避免 WindowLeaked（Activity has leaked window）
        ModalPresenter.dismissModalStack(activeConfirmDialog)
        activeConfirmDialog = null
        hostBackgroundEditor?.close(animate = false)
        hostBackgroundEditor = null
        liquidBackgroundDialog?.dismiss()
        liquidBackgroundDialog = null
        liquidBackgroundDialogContainer = null
        liquidBackgroundTask?.cancel(true)
        liquidBackgroundTask = null
        liquidBackgroundWorker.shutdownNow()
        // 清理 View 引用字段，彻底断开对 hierarchy 的持有
        appearanceContent?.let(LumenAnimator::property)?.setListener(null)
        appearanceContent?.let(LumenAnimator::property)?.cancel()
        appearanceChevron?.let(LumenAnimator::property)?.cancel()
        compatibilityContent?.let(LumenAnimator::property)?.setListener(null)
        compatibilityContent?.let(LumenAnimator::property)?.cancel()
        compatibilityChevron?.let(LumenAnimator::property)?.cancel()
        purificationAdvancedContent?.let(LumenAnimator::property)?.setListener(null)
        purificationAdvancedContent?.let(LumenAnimator::property)?.cancel()
        purificationAdvancedChevron?.let(LumenAnimator::property)?.cancel()
        enhancementAdvancedContent?.let(LumenAnimator::property)?.setListener(null)
        enhancementAdvancedContent?.let(LumenAnimator::property)?.cancel()
        enhancementAdvancedChevron?.let(LumenAnimator::property)?.cancel()
        sectionExpansionControllers.values.forEach { it.cancel() }
        sectionExpansionControllers.clear()
        advancedCategorySections.values.forEach { section ->
            LumenAnimator.property(section.content).setListener(null)
            LumenAnimator.property(section.content).cancel()
            section.chevron?.let(LumenAnimator::property)?.cancel()
        }
        advancedCategorySections.clear()
        advancedCategoryMarkers.clear()
        experimentalSettingsRoot = null
        appearanceContent = null
        appearanceChevron = null
        compatibilityContent = null
        compatibilityChevron = null
        purificationSettingsRoot = null
        enhancementSettingsRoot = null
        beautificationSettingsRoot = null
        refreshCopyAppearanceOptions = {}
        purificationAdvancedContent = null
        purificationAdvancedChevron = null
        enhancementAdvancedContent = null
        enhancementAdvancedChevron = null
        noRootSwitch = null
        noRootStatusView = null
        noRootActionView = null
        noRootPrefsBridge = null
        termsDialogHintView = null
        termsManagerLauncher = null
        termsPendingStatusView = null
        termsDiagnosticsValueView = null
        termsAuthorizationSnapshot = null
        activationCardView = null
        activationIconView = null
        activationTitleView = null
        activationSourceView = null
        activationVersionView = null
        ContainerMorphLauncher.clear(DiagnosticsActivity::class.java, diagnosticsEntryView)
        diagnosticsEntryView = null
        diagnosticsEntryTitleView = null
        diagnosticsSummaryView = null
        logLevelDesc = null
        playerQualitySummaryView = null
        playerCodecPreferenceSummaryView = null
        playerDecodeModeSummaryView = null
        playerBufferSummaryView = null
        playerLongPressSpeedSummary = null
        playerDefaultSpeedSummary = null
        playerSpeedMenuSummary = null
        homeTabRulesSummaryView = null
        homeRecommendTitleSummaryView = null
        cloudKeyFreezeRulesSummaryView = null
        cloudKeyFreezePickedSummaryView = null
        homeRecommendBlockedTidsSummaryView = null
        homeRecommendBlockedAuthorsSummaryView = null
        videoRelateBlockedAuthorsSummaryView = null
        videoRelateBlockedTagsSummaryView = null
        homeRecommendFilterEntryView = null
        homeRecommendFilterSummaryView = null
        homeComponentRulesSummaryView = null
        mineComponentRulesSummaryView = null
        bottomBarRulesSummaryView = null
        recommendVideoDurationSummaryView = null
        recommendVideoPlayCountSummaryView = null
        recommendVideoPublishTimeSummaryView = null
        commentKeywordSummaryView = null
        commentLevelSummaryView = null
        commentUserFilterSummaryView = null
        dynamicKeywordSummaryView = null
        dynamicAuthorSummaryView = null
        searchKeywordSummaryView = null
        searchAuthorSummaryView = null
        danmakuWeightSummaryView = null
        portraitContentFilterSummaryView = null
        videoRelateFilterSummaryView = null
        detailAppPromotionOverlapHintView = null
        liquidBackgroundSummaryView = null
        pluginDiagnosticsQueryGen++
        PluginManagementDialogController.clearIfHostDestroyed(this)
        activePluginQuickDialog?.dismiss()
        activePluginQuickDialog = null
        ContainerMorphLauncher.clear(PluginManagerActivity::class.java, pluginManagerEntryView)
        pluginManagerEntryView = null
        pluginManagerEntryTitleView = null
        ContainerMorphLauncher.clear(SettingsBackupActivity::class.java, settingsBackupEntryView)
        settingsBackupEntryView = null
        settingsBackupEntryTitleView = null
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        restoreSettingsExpansionState(savedInstanceState)
        pendingNoRootRelaunch = savedInstanceState?.getBoolean("no_root_relaunch") ?: false
        pendingHighlightsFrom = ReleaseHighlightsStore.prepare(applicationContext)
        if (savedInstanceState?.containsKey("highlights_from") == true) {
            savedInstanceState.getInt("highlights_from",-1)
                .takeIf { it in 0 until ReleaseHighlightsCatalog.currentRevision }?.let {
                    pendingHighlightsFrom = it
                    pendingHighlightsAutomatic = savedInstanceState.getBoolean("highlights_automatic",true)
                }
        }
        pendingHighlightDestination = savedInstanceState?.getString("highlights_destination")
            ?.takeIf { id -> ReleaseHighlightsCatalog.destinations.any { it.settingId == id } }

        // Neutral pre-consent backdrop does not initialize preferences or a rendering session.
        findViewById<View>(Android_R.id.content).background = neutralWindowBackground()

        // 条款门禁必须先于现有 prefs、跨进程镜像、主布局和自动更新检查。
        termsConsentState = UserTermsConsentStore.readStateOrInitialize(applicationContext)
        compatibilityRetryTracker.restore(savedInstanceState?.getLong("compat_retry_revision") ?: 0L,
            savedInstanceState?.getInt("compat_retry_failures") ?: 0, termsConsentState.pendingAcceptance?.revision)
        userTermsDecision = termsConsentState.decision
        if (!userTermsDecision.isAuthorized) {
            termsAuthorizationSnapshot =
                UserTermsAuthorizationCoordinator.snapshot(applicationContext)
            when {
                termsConsentState.isAcceptancePending -> showPendingTermsPage(
                    requireNotNull(termsAuthorizationSnapshot)
                )
                userTermsDecision == UserTermsDecision.UNDECIDED -> showUserTermsGate()
                userTermsDecision == UserTermsDecision.DECLINED -> showUserTermsDeclinedPage()
                else -> Unit
            }
            return
        }
        // 授权门禁之后预热；只读异步检查不会弹授权。
        com.Bilibili_Innocent_Lab.xposedmodule.runtime.restart.RestartCapabilities.warm(applicationContext)
        prepareSkinSession()

        // 读取广告开关配置：prefs() 只创建一次跨进程 bridge，两个开关复用（降低初始化开销）
        val modulePrefs = runCatching { prefs() }.onFailure { t ->
            Log.e("BilibiliInnocentLab", "init prefs failed", t)
        }.getOrNull()
        noRootPrefsBridge = modulePrefs
        // 设置页对模块偏好的一次性只读快照。原来这里往下有 115 段
        // `runCatching { modulePrefs?.getX(KEY, default) }.getOrDefault(default)` 样板，
        // 默认值被抄了第三份（另两份在字段初始值与 SettingsCatalog）。现在默认值只有目录一个
        // 来源，读取只加锁一次。**onCreate 内同步执行的偏好写入只有两处 putLong**
        // （心跳时间戳、自由复制修订号），都不在这些读取键里，所以快照不会读到过期值。
        val uiSettings = ModuleUiSettings.read(modulePrefs)
        noLoginEnabled = uiSettings.bool(FeaturePreferences.NO_LOGIN_ENABLED)
        incognitoEnabled = uiSettings.bool(FeaturePreferences.INCOGNITO_ENABLED)
        skipGuestOnboarding = uiSettings.bool(FeaturePreferences.SKIP_GUEST_ONBOARDING)
        noRootDesiredEnabled = NoRootSupportStore.isDesiredEnabled(applicationContext)
        if (
            modulePrefs != null &&
            SettingsImportApplier.hasPendingRecovery(applicationContext)
        ) {
            runCatching {
                check(
                    SettingsImportApplier.recoverPending(
                        applicationContext,
                        ModuleSettingsStore(modulePrefs)
                    )
                ) { "pending settings import is not fully recovered" }
            }.onFailure { throwable ->
                Log.w("BilibiliInnocentLab", "recover pending settings import failed", throwable)
            }
        }
        // 写 prefs 通道哨兵（时间戳）：B 站进程据此判断 YukiHookAPI prefs 跨进程通道
        // 是否可用——可用时开关解析「确定关闭」才删除 hookinfo.pb 还原原生；不可用
        // （部分 LSPosed 版本无 DirectAccessService/路径差异）时保守不删，避免
        // 每次冷启动误删有效缓存导致全量分析重建（冷启动慢的根源）
        runCatching {
            liquidBackgroundWorker.execute {
                runCatching {
                    modulePrefs?.edit { putLong(HookEntry.PREF_PREFS_ALIVE_TS, System.currentTimeMillis()) }
                }
            }
        }
        adskipEnabled = uiSettings.bool(HookEntry.PREF_ENABLED)
        gamecardAdEnabled = uiSettings.bool(HookEntry.PREF_GAMECARD_ENABLED)
        hideVideoDetailAppPromotion = uiSettings.bool(FeaturePreferences.HIDE_VIDEO_DETAIL_APP_PROMOTION)
        hideFollowUpRecommend = uiSettings.bool(FeaturePreferences.HIDE_FOLLOW_UP_RECOMMEND)
        bannerAdEnabled = uiSettings.bool(HookEntry.PREF_BANNER_ENABLED)
        hideLiveHomePromotion = uiSettings.bool(FeaturePreferences.HIDE_LIVE_HOME_PROMOTION)
        hideHomeGameMenu = uiSettings.bool(FeaturePreferences.HIDE_HOME_GAME_MENU)
        hideHomeSearchDefaultWord = uiSettings.bool(FeaturePreferences.HIDE_HOME_SEARCH_DEFAULT_WORD)
        homeVerticalOpenDetail = uiSettings.bool(FeaturePreferences.HOME_VERTICAL_OPEN_DETAIL)
        HomeRecommendFilterCatalog.preferenceKeys.forEach { key ->
            applyHomeRecommendFilterValue(key, uiSettings.bool(key))
        }
        removeHomeRecommendCmV2 = uiSettings.bool(FeaturePreferences.REMOVE_HOME_RECOMMEND_CM_V2)
        homeRecommendTitleFilterEnabled = uiSettings.bool(FeaturePreferences.HOME_RECOMMEND_TITLE_FILTER_ENABLED)
        homeRecommendTitleKeywords = uiSettings.string(FeaturePreferences.HOME_RECOMMEND_TITLE_FILTER_KEYWORDS)
        homeRecommendBlockedTids = uiSettings.string(FeaturePreferences.HOME_RECOMMEND_BLOCKED_TIDS)
        homeRecommendBlockedAuthors = uiSettings.string(FeaturePreferences.HOME_RECOMMEND_BLOCKED_AUTHORS)
        homeRecommendSectionPickEnabled =
            uiSettings.bool(FeaturePreferences.HOME_RECOMMEND_SECTION_PICK_ENABLED)
        blockAiDeclaredVideos = uiSettings.bool(FeaturePreferences.BLOCK_AI_DECLARED_VIDEOS)
        blockAiDeclaredVideosStrongMode =
            uiSettings.bool(FeaturePreferences.BLOCK_AI_DECLARED_VIDEOS_STRONG_MODE)
        biliAccessKeyAuthorized = uiSettings.bool(FeaturePreferences.BILI_ACCESS_KEY_AUTHORIZED)
        blockAiDeclaredVideosPrecheck = uiSettings.bool(FeaturePreferences.BLOCK_AI_DECLARED_VIDEOS_PRECHECK)
        videoRelateBlockedAuthors = uiSettings.string(FeaturePreferences.VIDEO_RELATE_BLOCKED_AUTHORS)
        videoRelateBlockedTags = uiSettings.string(FeaturePreferences.VIDEO_RELATE_BLOCKED_TAGS)
        removeHomeRecommendVertical = uiSettings.bool(FeaturePreferences.REMOVE_HOME_RECOMMEND_VERTICAL)
        homeTabHiddenRules = uiSettings.string(FeaturePreferences.HOME_TAB_HIDDEN_RULES)
        homeComponentHiddenRules = uiSettings.string(FeaturePreferences.HOME_COMPONENT_HIDDEN_RULES)
        componentPoolBlockedRules = uiSettings.string(FeaturePreferences.COMPONENT_POOL_BLOCKED_RULES)
        bottomBarHiddenRules = uiSettings.string(FeaturePreferences.BOTTOM_BAR_HIDDEN_RULES)
        recommendVideoMinDurationSeconds =
            uiSettings.int(FeaturePreferences.RECOMMEND_VIDEO_MIN_DURATION_SECONDS)
                .coerceAtLeast(0)
        recommendVideoMaxDurationSeconds =
            uiSettings.int(FeaturePreferences.RECOMMEND_VIDEO_MAX_DURATION_SECONDS)
                .coerceAtLeast(0)
        recommendVideoMinPlayCount =
            uiSettings.int(FeaturePreferences.RECOMMEND_VIDEO_MIN_PLAY_COUNT)
                .coerceAtLeast(0)
        recommendVideoMaxPlayCount =
            uiSettings.int(FeaturePreferences.RECOMMEND_VIDEO_MAX_PLAY_COUNT)
                .coerceAtLeast(0)
        recommendVideoPublishTimeRule =
            uiSettings.string(FeaturePreferences.RECOMMEND_VIDEO_PUBLISH_TIME_RULE)
        removeStoryAds = uiSettings.bool(FeaturePreferences.REMOVE_STORY_ADS)
        removeStoryLive = uiSettings.bool(FeaturePreferences.REMOVE_STORY_LIVE)
        removeStoryGames = uiSettings.bool(FeaturePreferences.REMOVE_STORY_GAMES)
        removeStoryBangumi = uiSettings.bool(FeaturePreferences.REMOVE_STORY_BANGUMI)
        removeStoryCourses = uiSettings.bool(FeaturePreferences.REMOVE_STORY_COURSES)
        removeStoryShortDrama = uiSettings.bool(FeaturePreferences.REMOVE_STORY_SHORT_DRAMA)
        removeStoryShopping = uiSettings.bool(FeaturePreferences.REMOVE_STORY_SHOPPING)
        removeStoryMovies = uiSettings.bool(FeaturePreferences.REMOVE_STORY_MOVIES)
        removeStoryDocumentaries = uiSettings.bool(FeaturePreferences.REMOVE_STORY_DOCUMENTARIES)
        removeStoryTv = uiSettings.bool(FeaturePreferences.REMOVE_STORY_TV)
        removeStoryVariety = uiSettings.bool(FeaturePreferences.REMOVE_STORY_VARIETY)
        removeStoryMusic = uiSettings.bool(FeaturePreferences.REMOVE_STORY_MUSIC)
        hideMineVip = uiSettings.bool(FeaturePreferences.HIDE_MINE_VIP)
        keepMineVipSpace = uiSettings.bool(FeaturePreferences.KEEP_MINE_VIP_SPACE)
        mineComponentHiddenRules = uiSettings.string(FeaturePreferences.MINE_COMPONENT_HIDDEN_RULES)
        blockAppUpdate = uiSettings.bool(FeaturePreferences.BLOCK_APP_UPDATE)
        blockComponentLibraryDownload = uiSettings.bool(FeaturePreferences.BLOCK_COMPONENT_LIBRARY_DOWNLOAD)
        hideDynamicCityTab = uiSettings.bool(FeaturePreferences.HIDE_DYNAMIC_CITY_TAB)
        hideDynamicSchoolTab = uiSettings.bool(FeaturePreferences.HIDE_DYNAMIC_SCHOOL_TAB)
        preferDynamicVideoTab = uiSettings.bool(FeaturePreferences.PREFER_DYNAMIC_VIDEO_TAB)
        showFullNumbers = uiSettings.bool(FeaturePreferences.SHOW_FULL_NUMBERS)
        hidePlayerPortraitControl = uiSettings.bool(FeaturePreferences.HIDE_PLAYER_PORTRAIT_CONTROL)
        hidePlayerInteractiveOverlays = uiSettings.bool(FeaturePreferences.HIDE_PLAYER_INTERACTIVE_OVERLAYS)
        hidePlayerEndPageRecommend = uiSettings.bool(FeaturePreferences.HIDE_PLAYER_END_PAGE_RECOMMEND)
        hidePlayerEndPageRecommendAd = uiSettings.bool(FeaturePreferences.HIDE_PLAYER_END_PAGE_RECOMMEND_AD)
        hidePlayerPopupPromotion = uiSettings.bool(FeaturePreferences.HIDE_PLAYER_POPUP_PROMOTION)
        hidePgcAutoActivityPopup = uiSettings.bool(FeaturePreferences.HIDE_PGC_AUTO_ACTIVITY_POPUP)
        transparentPlayerStatusBar = uiSettings.bool(FeaturePreferences.TRANSPARENT_PLAYER_STATUS_BAR)
        removeDetailHonor = uiSettings.bool(FeaturePreferences.REMOVE_DETAIL_HONOR)
        removeDetailLiveOrder = uiSettings.bool(FeaturePreferences.REMOVE_DETAIL_LIVE_ORDER)
        removeDetailUgcSeason = uiSettings.bool(FeaturePreferences.REMOVE_DETAIL_UGC_SEASON)
        removeDetailUpVipLabel = uiSettings.bool(FeaturePreferences.REMOVE_DETAIL_UP_VIP_LABEL)
        removeDetailTopicTags = uiSettings.bool(FeaturePreferences.REMOVE_DETAIL_TOPIC_TAGS)
        removeDetailStaffFollow = uiSettings.bool(FeaturePreferences.REMOVE_DETAIL_STAFF_FOLLOW)
        removeDetailHotBanner = uiSettings.bool(FeaturePreferences.REMOVE_DETAIL_HOT_BANNER)
        videoRelateUgcOnly = uiSettings.bool(FeaturePreferences.VIDEO_RELATE_UGC_ONLY)
        removeRelateCommercial = uiSettings.bool(FeaturePreferences.REMOVE_RELATE_COMMERCIAL)
        removeRelateGame = uiSettings.bool(FeaturePreferences.REMOVE_RELATE_GAME)
        removeRelateLive = uiSettings.bool(FeaturePreferences.REMOVE_RELATE_LIVE)
        removeRelateCourse = uiSettings.bool(FeaturePreferences.REMOVE_RELATE_COURSE)
        removeRelateSpecial = uiSettings.bool(FeaturePreferences.REMOVE_RELATE_SPECIAL)
        videoRelateMatchingEnhancementEnabled = uiSettings.bool(FeaturePreferences.VIDEO_RELATE_MATCHING_ENHANCEMENT_ENABLED)
        videoRelateStrongModeEnabled = uiSettings.bool(FeaturePreferences.VIDEO_RELATE_STRONG_MODE_ENABLED)
        videoRelateReasonFilterEnabled = uiSettings.bool(FeaturePreferences.VIDEO_RELATE_REASON_FILTER_ENABLED)
        videoRelateReasonFilterKeywords =
            uiSettings.string(FeaturePreferences.VIDEO_RELATE_REASON_FILTER_KEYWORDS)
                .take(VideoRelateFilterDraft.MAX_KEYWORDS_LENGTH)
        playerDefaultQualityQn = PlayerQualityConfig.normalize(
            uiSettings.int(FeaturePreferences.PLAYER_DEFAULT_QUALITY_QN)
        )
        playerCodecPreference = PlayerCodecPreference.fromValue(
            uiSettings.int(FeaturePreferences.PLAYER_CODEC_PREFERENCE)
        ).value
        playerDecodeMode = PlayerDecodeMode.fromValue(
            uiSettings.int(FeaturePreferences.PLAYER_DECODE_MODE)
        ).value
        playerBufferMode = PlayerBufferMode.fromValue(uiSettings.int(FeaturePreferences.PLAYER_BUFFER_MODE)).value
        playerBufferSeconds = PlayerBufferConfig.normalizeSeconds(uiSettings.int(FeaturePreferences.PLAYER_BUFFER_SECONDS))
        playerBufferMemoryMb = PlayerBufferConfig.normalizeMemoryMb(uiSettings.int(FeaturePreferences.PLAYER_BUFFER_MEMORY_MB))
        playerBufferDiskMb = PlayerBufferConfig.normalizeDiskMb(uiSettings.int(FeaturePreferences.PLAYER_BUFFER_DISK_MB))
        playerBufferWifiOnly = uiSettings.bool(FeaturePreferences.PLAYER_BUFFER_WIFI_ONLY)
        playerDisableLongPress = uiSettings.bool(FeaturePreferences.PLAYER_DISABLE_LONG_PRESS)
        playerLongPressSpeedPercent = PlayerSpeedConfig.normalize(
            uiSettings.int(FeaturePreferences.PLAYER_LONG_PRESS_SPEED_PERCENT)
        )
        playerDefaultSpeedPercent = PlayerSpeedConfig.normalize(
            uiSettings.int(FeaturePreferences.PLAYER_DEFAULT_SPEED_PERCENT)
        )
        playerSpeedMenuPercents = PlayerSpeedConfig.effectiveMenuPercents(
            playerDefaultSpeedPercent,
            uiSettings.string(FeaturePreferences.PLAYER_SPEED_MENU_PERCENTS)
        )
        removeCommentSearchLinks = uiSettings.bool(FeaturePreferences.REMOVE_COMMENT_SEARCH_LINKS)
        removeCommentEmptyGuide = uiSettings.bool(FeaturePreferences.REMOVE_COMMENT_EMPTY_GUIDE)
        removeCommentVoteWidgets = uiSettings.bool(FeaturePreferences.REMOVE_COMMENT_VOTE_WIDGETS)
        removeCommentFollowButtons = uiSettings.bool(FeaturePreferences.REMOVE_COMMENT_FOLLOW_BUTTONS)
        removeCommentQoe = uiSettings.bool(FeaturePreferences.REMOVE_COMMENT_QOE)
        removeCommentOperations = uiSettings.bool(FeaturePreferences.REMOVE_COMMENT_OPERATIONS)
        removeCommentHotspot = uiSettings.bool(FeaturePreferences.REMOVE_COMMENT_HOTSPOT)
        removeCommentReplyButton = uiSettings.bool(FeaturePreferences.REMOVE_COMMENT_REPLY_BUTTON)
        blockCommentQuickReply = uiSettings.bool(FeaturePreferences.BLOCK_COMMENT_QUICK_REPLY)
        hideCommentSection = uiSettings.bool(FeaturePreferences.HIDE_COMMENT_SECTION)
        replyTopologyEnabled = uiSettings.bool(FeaturePreferences.REPLY_TOPOLOGY_ENABLED)
        commentClassicStyle = uiSettings.bool(FeaturePreferences.COMMENT_CLASSIC_STYLE)
        commentKeywordFilterEnabled = uiSettings.bool(FeaturePreferences.COMMENT_KEYWORD_FILTER_ENABLED)
        commentFilterKeywords = uiSettings.string(FeaturePreferences.COMMENT_FILTER_KEYWORDS)
        commentMinLevelFilterEnabled = uiSettings.bool(FeaturePreferences.COMMENT_MIN_LEVEL_FILTER_ENABLED)
        commentMinLevel =
            uiSettings.int(FeaturePreferences.COMMENT_MIN_LEVEL).coerceIn(1, 6)
        dynamicKeywordFilterEnabled = uiSettings.bool(FeaturePreferences.DYNAMIC_KEYWORD_FILTER_ENABLED)
        dynamicSemanticFilterEnabled = uiSettings.bool(FeaturePreferences.DYNAMIC_SEMANTIC_FILTER_ENABLED)
        danmakuSemanticFilterEnabled = uiSettings.bool(FeaturePreferences.DANMAKU_SEMANTIC_FILTER_ENABLED)
        commentSemanticFilterEnabled = uiSettings.bool(FeaturePreferences.COMMENT_SEMANTIC_FILTER_ENABLED)
        videoSemanticFilterEnabled = uiSettings.bool(FeaturePreferences.VIDEO_SEMANTIC_FILTER_ENABLED)
        dynamicFilterKeywords = uiSettings.string(FeaturePreferences.DYNAMIC_FILTER_KEYWORDS)
        dynamicAuthorFilterEnabled = uiSettings.bool(FeaturePreferences.DYNAMIC_AUTHOR_FILTER_ENABLED)
        dynamicAuthorFilterRules = uiSettings.string(FeaturePreferences.DYNAMIC_AUTHOR_FILTER_RULES)
        removeDynamicPromotions = uiSettings.bool(FeaturePreferences.REMOVE_DYNAMIC_PROMOTIONS)
        removeDynamicChargeOnly = uiSettings.bool(FeaturePreferences.REMOVE_DYNAMIC_CHARGE_ONLY)
        hideDynamicTopicList = uiSettings.bool(FeaturePreferences.HIDE_DYNAMIC_TOPIC_LIST)
        hideDynamicFrequentVisits = uiSettings.bool(FeaturePreferences.HIDE_DYNAMIC_FREQUENT_VISITS)
        removeDynamicLiveUpEntries = uiSettings.bool(FeaturePreferences.REMOVE_DYNAMIC_LIVE_UP_ENTRIES)
        removeSearchCommercial = uiSettings.bool(FeaturePreferences.REMOVE_SEARCH_COMMERCIAL)
        hideSearchHomeRecommend = uiSettings.bool(FeaturePreferences.HIDE_SEARCH_HOME_RECOMMEND)
        searchKeywordFilterEnabled = uiSettings.bool(FeaturePreferences.SEARCH_KEYWORD_FILTER_ENABLED)
        searchFilterKeywords = uiSettings.string(FeaturePreferences.SEARCH_FILTER_KEYWORDS)
        searchAuthorFilterEnabled = uiSettings.bool(FeaturePreferences.SEARCH_AUTHOR_FILTER_ENABLED)
        searchAuthorFilterRules = uiSettings.string(FeaturePreferences.SEARCH_AUTHOR_FILTER_RULES)
        removeAtOnlyComments = uiSettings.bool(FeaturePreferences.REMOVE_AT_ONLY_COMMENTS)
        commentUserFilterEnabled = uiSettings.bool(FeaturePreferences.COMMENT_USER_FILTER_ENABLED)
        commentUserFilterRules = uiSettings.string(FeaturePreferences.COMMENT_USER_FILTER_RULES)
        commentFishFilterEnabled = uiSettings.bool(FeaturePreferences.COMMENT_FISH_FILTER_ENABLED)
        commentFishSensitivity = FishScorePolicy.Sensitivity.fromId(
            uiSettings.string(FeaturePreferences.COMMENT_FISH_SENSITIVITY)).id
        commentFishBuiltInRule = BuiltInCommentRule.fromId(uiSettings.string(FeaturePreferences.COMMENT_FISH_BUILT_IN_RULE)).id
        commentFishEngineMode = com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.OjinjinEngineMode.fromId(
            uiSettings.string(FeaturePreferences.COMMENT_FISH_ENGINE_MODE)).id
        commentFishStrongMode = uiSettings.bool(FeaturePreferences.COMMENT_FISH_STRONG_MODE)
        commentFishNicknameWords = uiSettings.string(FeaturePreferences.COMMENT_FISH_NICKNAME_WORDS)
        commentFishTextWords = uiSettings.string(FeaturePreferences.COMMENT_FISH_TEXT_WORDS)
        commentFishWhitelist = uiSettings.string(FeaturePreferences.COMMENT_FISH_WHITELIST)
        commentFishProtectHighLevel = uiSettings.bool(FeaturePreferences.COMMENT_FISH_PROTECT_HIGH_LEVEL)
        danmakuWeightFilterEnabled = uiSettings.bool(FeaturePreferences.DANMAKU_WEIGHT_FILTER_ENABLED)
        danmakuWeightMinimum = DanmakuPurifyPolicy.normalizeWeight(
            uiSettings.int(FeaturePreferences.DANMAKU_WEIGHT_FILTER_MINIMUM)
        )
        removeVipColorfulDanmaku = uiSettings.bool(FeaturePreferences.REMOVE_VIP_COLORFUL_DANMAKU)
        blockLiveRoomSwitch = uiSettings.bool(FeaturePreferences.BLOCK_LIVE_ROOM_SWITCH)
        liveRoomElementsEnabled = uiSettings.bool(FeaturePreferences.LIVE_ROOM_ELEMENTS_ENABLED)
        playerLandscapeElementsEnabled = uiSettings.bool(FeaturePreferences.PLAYER_LANDSCAPE_ELEMENTS_ENABLED)
        liveRoomDoubleTapPause = uiSettings.bool(FeaturePreferences.LIVE_ROOM_DOUBLE_TAP_PAUSE)
        purifyShareContent = uiSettings.bool(FeaturePreferences.PURIFY_SHARE_CONTENT)
        shareMiniProgramDirectLink = uiSettings.bool(FeaturePreferences.SHARE_MINI_PROGRAM_DIRECT_LINK)
        weChatShareCompat = uiSettings.bool(FeaturePreferences.WECHAT_SHARE_COMPAT)
        forceExternalBrowser = uiSettings.bool(FeaturePreferences.FORCE_EXTERNAL_BROWSER)
        systemMediaNotification = uiSettings.bool(FeaturePreferences.SYSTEM_MEDIA_NOTIFICATION)
        homeFrameLegacyLock = uiSettings.bool(FeaturePreferences.HOME_FRAME_LEGACY_LOCK)
        homeRecommendEarlyLoad = uiSettings.bool(FeaturePreferences.HOME_RECOMMEND_EARLY_LOAD)
        feedPreventAutoRefresh = uiSettings.bool(FeaturePreferences.FEED_PREVENT_AUTO_REFRESH)
        vipAutoClaimExperience = uiSettings.bool(FeaturePreferences.VIP_AUTO_CLAIM_EXPERIENCE)
        vipAutoClaimBcoin = uiSettings.bool(FeaturePreferences.VIP_AUTO_CLAIM_BCOIN)
        cloudKeyFreeze = uiSettings.bool(FeaturePreferences.CLOUD_KEY_FREEZE_ENABLED)
        cloudKeyFreezeRules = uiSettings.string(FeaturePreferences.CLOUD_KEY_FREEZE_RULES)
        cloudKeyFreezeObserve = uiSettings.bool(FeaturePreferences.CLOUD_KEY_FREEZE_OBSERVE)
        cloudKeyFreezePicked = uiSettings.string(FeaturePreferences.CLOUD_KEY_FREEZE_PICKED)
        splashAutoNight = uiSettings.bool(FeaturePreferences.SPLASH_AUTO_NIGHT)
        brandSplashSkip = uiSettings.bool(FeaturePreferences.BRAND_SPLASH_SKIP)
        brandSplashCustom = uiSettings.bool(FeaturePreferences.BRAND_SPLASH_CUSTOM)
        showBvAsAv = uiSettings.bool(FeaturePreferences.SHOW_BV_AS_AV)
        blockTeenagersModePrompt = uiSettings.bool(FeaturePreferences.BLOCK_TEENAGERS_MODE_PROMPT)
        purifySplashAds = uiSettings.bool(FeaturePreferences.PURIFY_SPLASH_ADS)
        hostBottomBarLiquidGlass = uiSettings.bool(FeaturePreferences.HOST_BOTTOM_BAR_LIQUID_GLASS)
        hostBottomBarGlassAppearance = com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.HostChromeAppearance.read(
            uiSettings.string(FeaturePreferences.HOST_BOTTOM_BAR_GLASS_MATERIAL),
            uiSettings.string(FeaturePreferences.HOST_BOTTOM_BAR_GLASS_RENDERER),
            bottom = true, enabled = hostBottomBarLiquidGlass)
        hostBottomBarTouchGlow = uiSettings.bool(FeaturePreferences.HOST_BOTTOM_BAR_TOUCH_GLOW)
        loadHostCardSettings(uiSettings)
        hostBottomBarCompact = uiSettings.bool(FeaturePreferences.HOST_BOTTOM_BAR_COMPACT)
        hostBottomBarIconOnly = uiSettings.bool(FeaturePreferences.HOST_BOTTOM_BAR_ICON_ONLY)
        hostMineGarbDim = uiSettings.bool(FeaturePreferences.HOST_MINE_GARB_DIM)
        hostBottomBarBadgeAccent = uiSettings.bool(FeaturePreferences.HOST_BOTTOM_BAR_BADGE_ACCENT)
        hostWindowBlur = uiSettings.bool(FeaturePreferences.HOST_WINDOW_BLUR)
        hostUiPowerSaving = uiSettings.bool(FeaturePreferences.HOST_UI_POWER_SAVING)
        hostTopBarLiquidGlass = uiSettings.bool(FeaturePreferences.HOST_TOP_BAR_LIQUID_GLASS)
        hostTopBarGlassAppearance = com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.HostChromeAppearance.read(
            uiSettings.string(FeaturePreferences.HOST_TOP_BAR_GLASS_MATERIAL),
            uiSettings.string(FeaturePreferences.HOST_TOP_BAR_GLASS_RENDERER),
            bottom = false, enabled = hostTopBarLiquidGlass)
        hostTopBarTouchGlow = uiSettings.bool(FeaturePreferences.HOST_TOP_BAR_TOUCH_GLOW)
        merchAdEnabled = uiSettings.bool(HookEntry.PREF_MERCH_ENABLED)
        freeCopyEnabled = uiSettings.bool(HookEntry.PREF_FREE_COPY_ENABLED)
        freeCopyDescEnabled = uiSettings.bool(HookEntry.PREF_FREE_COPY_DESC_ENABLED)
        freeCopyTitleEnabled = uiSettings.bool(FeaturePreferences.FREE_COPY_TITLE_ENABLED)
        // 跨进程权威镜像：避开 LSPosed API 93+ 对默认 SharedPreferences 的重定向。
        // 仅在首次缺少镜像或开关状态实际变化时异步落盘，避免冷启动主线程同步 fsync。
        val freeCopySnapshotEnabled = freeCopyEnabled
        val freeCopySnapshotDescEnabled = freeCopyDescEnabled
        runCatching {
            liquidBackgroundWorker.execute {
                runCatching {
                    val existing = FreeCopyConfigStore.read(applicationContext)
                    if (existing == null ||
                        existing.commentEnabled != freeCopySnapshotEnabled ||
                        existing.descriptionEnabled != freeCopySnapshotDescEnabled
                    ) {
                        val revision = System.currentTimeMillis().coerceAtLeast(1L)
                        modulePrefs?.edit { putLong(HookEntry.PREF_FREE_COPY_CONFIG_REVISION, revision) }
                        check(
                            FreeCopyConfigStore.write(
                                applicationContext,
                                freeCopySnapshotEnabled,
                                freeCopySnapshotDescEnabled,
                                revision
                            )
                        ) { "atomic mirror write returned false" }
                    }
                }.onFailure { t ->
                    Log.e("BilibiliInnocentLab", "write free copy config mirror failed", t)
                }
            }
        }.onFailure { t ->
            Log.e("BilibiliInnocentLab", "schedule free copy config mirror failed", t)
        }
        freeCopyLightMode = uiSettings.bool(HookEntry.PREF_FREE_COPY_LIGHT_MODE)
        freeCopyAutoLight = uiSettings.bool(HookEntry.PREF_FREE_COPY_AUTO_LIGHT)
        roamingCompatEnabled = uiSettings.bool(HookEntry.PREF_ROAMING_COMPAT_ENABLED)
        predictiveBackEnabled = uiSettings.bool(HookEntry.PREF_PREDICTIVE_BACK_ENABLED)
        applyPredictiveBack()
        logEnabled = uiSettings.bool(HookEntry.PREF_LOG_ENABLED)
        logVerbose =
            uiSettings.string(HookEntry.PREF_LOG_LEVEL) != HookEntry.LOG_LEVEL_MINIMAL

        settingsState.bindSnapshot(uiSettings)
        bindSettingsStateMirrors()

        val descriptors = (SettingsUiCatalog.descriptors() + SettingsActionCatalog.descriptors() + RuntimeSettingsNavigationCatalog.descriptors()).distinctBy { it.id }
        settingStore = SettingStore(descriptors, descriptors.filter { it.favoriteEligible }
            .associate { it.storageKey to uiSettings.bool(it.storageKey) })
        settingModelPreferences = modulePrefs
        modulePrefs?.registerOnSharedPreferenceChangeListener(settingModelListener)
        refreshSettingAvailability()
        // Favorites may be built before the purification page or its method entry.
        refreshFishMethodEntry()

        // Direct typed View factories; Lumen retains visual and motion ownership.
        // Don't like it or want to switch back to XML writing? Can refer to res/layout/activity_main.xml
        // 不喜欢或者想切换回 XML 写法？可以参考 res/layout/activity_main.xml
        try {
            meguvizSession = setMeguvizContentView {
                linearLayout(key = "MainActivity:4569",
                lparams = params(matchParent = true),
                init = {
                    orientation = LinearLayout.VERTICAL
                }
            ) {
                linearLayout(key = "MainActivity:4575",
                    lparams = params(widthMatchParent = true),
                    init = {
                        gravity = Gravity.CENTER or Gravity.START
                        // presenter 把工具栏包进 58dp 高的长胶囊悬浮栏（48dp 按钮 +
                        // 上下各 5dp，29dp 圆角成正胶囊端头）。水平方向不设内边距：
                        // 由首尾按钮各自的 5dp 外边距提供与上下一致的内边距，
                        // 否则左右会比上下宽出一截，胶囊端头与按钮边缘的距离不统一。
                        updatePadding(vertical = 5.dp)
                        clipChildren = false
                        clipToPadding = false
                        // 自身保持透明：弹性手势按"有表面的控件"提升形变组，
                        // 背景加在 presenter 包的外层上，三枚图标各自独立回弹。
                        settingsFloatingToolbar = this
                    }
                ) {
                    imageView(key = "MainActivity:4591",
                        lparams = params(48.dp, 48.dp) {
                            marginStart = 5.dp
                        }
                    ) {
                        background = skinChromeOverlayBackground(monetColors.surface, 24f)
                        foreground = selfRippleBackground(24f)
                        updatePadding(10.dp)
                        setImageResource(R.drawable.ic_search)
                        imageTintList = stateColorResource(R.color.colorTextGray)
                        contentDescription = stringResource(R.string.settings_search_description)
                        setOnClickListener { showSettingsSearchDialog(it) }
                    }
                    space(key = "MainActivity:4604", lparams = params { weight = 1f })
                    imageView(key = "MainActivity:4605",
                        lparams = params(48.dp, 48.dp) {
                            marginEnd = 12.dp
                        }
                    ) {
                        background = skinChromeOverlayBackground(monetColors.surface, 24f)
                        foreground = selfRippleBackground(24f)
                        updatePadding(10.dp)
                        setImageResource(R.drawable.ic_restart)
                        imageTintList = stateColorResource(R.color.colorTextGray)
                        contentDescription = stringResource(R.string.restart_bilibili)
                        setOnClickListener { showRestartConfirmDialog(it) }
                    }
                    // The badge stays outside the circular button and does not change its anchor geometry.
                    frameLayout(key = "MainActivity:4619",
                        lparams = params(48.dp, 48.dp) { marginEnd = 5.dp },
                        init = {
                            clipChildren = false
                            clipToPadding = false
                        }
                    ) {
                        imageView(key = "MainActivity:4626",
                            lparams = params(48.dp, 48.dp)
                        ) {
                            background = skinChromeOverlayBackground(monetColors.surface, 24f)
                            foreground = selfRippleBackground(24f)
                            updatePadding(10.dp)
                            setImageResource(R.mipmap.ic_github)
                            imageTintList = stateColorResource(R.color.colorTextGray)
                            contentDescription = stringResource(R.string.github_menu_description)
                            setOnClickListener { showGitHubMenuDialog(it) }
                        }
                        textView(key = "MainActivity:4637",
                            lparams = params(22.dp, 15.dp) {
                                gravity = Gravity.END or Gravity.TOP
                                marginEnd = -5.dp
                                topMargin = -5.dp
                            }
                        ) {
                            githubUpdateBadge?.let(LumenAnimator::property)?.setListener(null)?.cancel()
                            githubUpdateBadge = this
                            // 角标不独占弹性手势：完整手势交给外层图标帧，长按拖动时
                            // 图标与角标作为一个整体形变（搜索/重启图标同款效果）。
                            tag = com.Bilibili_Innocent_Lab.xposedmodule.ui.interaction.ElasticInteractionController.EXCLUDED_TAG
                            text = stringResource(R.string.github_new_update_badge)
                            textSize = 8f
                            includeFontPadding = false
                            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                            textColor = monetColors.onPrimary
                            gravity = Gravity.CENTER
                            setPadding(0, 0, 0, 3.dp)
                            background = com.Bilibili_Innocent_Lab.xposedmodule.ui.widget.GithubUpdateBadgeDrawable(
                                monetColors.primary, resources.displayMetrics.density)
                            skinUpdateBadge(this)
                            visibility = View.INVISIBLE
                            isClickable = true
                            isFocusable = true
                            setOnClickListener {
                                ColdStartUpdateSession.state.noticeFor(UpdateChannelStore.read(applicationContext))?.let {
                                    showUpdateDialogWhenIdle(it.channel, it.release)
                                }
                            }
                            val badge = this
                            fun updateHitTarget() {
                                val frame = badge.parent as? ViewGroup ?: return
                                val toolbar = frame.parent as? ViewGroup ?: return
                                val hit = android.graphics.Rect(frame.left + badge.left, frame.top + badge.top,
                                    frame.left + badge.right, frame.top + badge.bottom)
                                hit.inset(-2.dp, -2.dp)
                                toolbar.touchDelegate = object : android.view.TouchDelegate(hit, badge) {
                                    override fun onTouchEvent(event: android.view.MotionEvent): Boolean =
                                        badge.visibility == View.VISIBLE && super.onTouchEvent(event)
                                }
                            }
                            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateHitTarget() }
                            post { updateHitTarget(); renderUpdateBadge() }
                        }
                    }
                }
                nestedScrollView(key = "MainActivity:4888",
                    lparams = params(matchParent = true) {
                        updateMargins(vertical = 10.dp)
                    },
                    init = {
                        liquidStretchScrollTarget = this
                        settingsSearchScrollView = this
                        isFillViewport = true
                        isVerticalFadingEdgeEnabled = true
                    }
                ) {
                    linearLayout(key = "MainActivity:4899",
                        lparams = params(widthMatchParent = true),
                        init = {
                            orientation = LinearLayout.VERTICAL
                            settingsSearchRoot = this
                        }
                    ) {

                    }
                }
                }
            }
        } catch (throwable: Throwable) {
            if (!SettingsUiCompatibility.isInvalidXmlDocumentFailure(throwable)) throw throwable
            showSettingsUiCompatibilityFallback(
                reason = "stale-attribute-document",
                failure = throwable
            )
            return
        }

        installSettingsHome(savedInstanceState)
        val skinRoot = findViewById<View>(Android_R.id.content)
        bindPreparedSkinRoot(
            skinRoot,
            ::handleSkinRendererFailure
        )
        // 两个进阶菜单已在各自大类末尾；首帧前只整理区域分组，不移动顶层卡片。
        settingsDestinations.forEachTarget { id, view -> settingDependencies.bind(view, id) }
        settingDependencies.start(modulePrefs)
        renderNoRootUi()
        // 首次连续前台停留十秒后，每进程至多一次自动检查；不在布局重建时重复启动。
        scheduleColdStartUpdate()
    }

    private fun activationPageCard(scope: com.Bilibili_Innocent_Lab.xposedmodule.ui.meguviz.LinearSettingsScope) = with(scope) {
        linearLayout(key = "MainActivity:4684",
            lparams = params(widthMatchParent = true) {
                updateMargins(horizontal = 15.dp)
                updateMargins(top = 10.dp, bottom = 5.dp)
            },
            init = {
                gravity = Gravity.CENTER or Gravity.START
                clipChildren = false
                clipToPadding = false
                // 首次绘制使用中性确认态；布局完成后由单快照 renderer 统一收敛。
                background = roundedColor(monetColors.surfaceVariant)
                // 整卡参与全局长按弹性（与「设置备份与恢复」同款）：涟漪放前景，
                // renderActivationUi 会在未激活态把 accent 光晕叠在它上面
                // （光晕只画边缘，不挡按压反馈）。
                // 可点击只为接住按下、成为弹性目标；轻点整卡**不**打开诊断，入口只有
                // 右侧「统一功能诊断」按钮（2026-09-24 用户要求，原先整卡都会跳转）。
                foreground = selfRippleBackground(ActivationCardVisualSpec.CORNER_RADIUS_DP)
                isClickable = true
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                activationCardView = this
                // 读屏不播报"可激活"：卡片只是状态展示。
                ViewCompat.replaceAccessibilityAction(this,
                    androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
                    null, null)
            }
        ) {
            imageView(key = "MainActivity:4709",
                lparams = params(25.dp, 25.dp) {
                    marginStart = 25.dp
                    marginEnd = 5.dp
                }
            ) {
                activationIconView = this
                setImageResource(R.mipmap.ic_warn)
                imageTintList = stateColorResource(R.color.white)
            }
            linearLayout(key = "MainActivity:4719",
                lparams = params(widthMatchParent = true),
                init = {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    clipChildren = false
                    clipToPadding = false
                    updatePadding(horizontal = 20.dp, vertical = 10.dp)
                }
            ) {
                linearLayout(key = "MainActivity:4727",
                    lparams = params { weight = 1f },
                    init = {
                        orientation = LinearLayout.VERTICAL
                    }
                ) {
                    textView(key = "MainActivity:4733",
                        lparams = params {
                            bottomMargin = 5.dp
                        }
                    ) {
                        activationTitleView = this
                        isSingleLine = true
                        ellipsize = TextUtils.TruncateAt.END
                        textColor = colorResource(R.color.white)
                        textSize = 18f
                        text = stringResource(R.string.module_activation_checking)
                    }
                    textView(key = "MainActivity:4745",
                        lparams = params {
                            bottomMargin = 5.dp
                        }
                    ) {
                        activationSourceView = this
                        alpha = 0.6f
                        isSingleLine = true
                        ellipsize = TextUtils.TruncateAt.END
                        textColor = colorResource(R.color.white)
                        textSize = 11f
                        text = stringResource(R.string.module_activation_waiting_framework)
                        isVisible = true
                    }
                    linearLayout(key = "MainActivity:4759",
                        lparams = params {
                            bottomMargin = 5.dp
                        },
                        init = {
                            gravity = Gravity.CENTER or Gravity.START
                        }
                    ) {
                        textView(key = "MainActivity:4767") {
                            activationVersionView = this
                            alpha = 0.8f
                            isSingleLine = true
                            ellipsize = TextUtils.TruncateAt.END
                            textColor = colorResource(R.color.white)
                            textSize = 13f
                            text = stringResource(
                                R.string.module_version,
                                BuildConfig.VERSION_NAME
                            )
                        }
                        textView(key = "MainActivity:4779",
                            lparams = params {
                                leftMargin = 5.dp
                            }
                        ) {
                            background = roundedColor(monetColors.tertiary)
                            updatePadding(horizontal = 5.dp, vertical = 2.dp)
                            isSingleLine = true
                            ellipsize = TextUtils.TruncateAt.END
                            textColor = colorResource(R.color.white)
                            textSize = 11f
                            isVisible = false
                        }
                    }
                    // 模板遗留占位文本：隐藏（无实际信息，与整体 UI 不一致）
                    textView(key = "MainActivity:4794") {
                        alpha = 0.8f
                        isSingleLine = true
                        ellipsize = TextUtils.TruncateAt.END
                        textColor = colorResource(R.color.white)
                        textSize = 13f
                        isVisible = false
                    }
                    textView(key = "MainActivity:noRootAction",
                        lparams = params(widthMatchParent = true) { topMargin = 6.dp }
                    ) {
                        text = stringResource(R.string.no_root_action_verify)
                        textColor = colorResource(R.color.white)
                        textSize = 13f
                        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                        gravity = Gravity.CENTER
                        updatePadding(vertical = 8.dp)
                        background = roundedColor(monetColors.tertiary)
                        foreground = selfRippleBackground(15f)
                        isClickable = true
                        isFocusable = true
                        isVisible = false
                        noRootActionView = this
                    }
                }
                linearLayout(key = "MainActivity:4803",
                    lparams = params(96.dp, 72.dp) {
                        marginStart = 10.dp
                    },
                    init = {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER
                        val density = resources.displayMetrics.density
                        val neutralColor = colorResource(R.color.colorTextGray)
                        val darkTheme = (resources.configuration.uiMode and
                            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                            android.content.res.Configuration.UI_MODE_NIGHT_YES
                        val surfaceColor = DiagnosticsEntryVisualSpec.surfaceColor(
                            darkTheme, neutralColor, monetColors.surface
                        )
                        background = skinMotionSurfaceBackground(
                            surfaceColor,
                            DiagnosticsEntryVisualSpec.CORNER_RADIUS_DP
                        )
                        val outline = GradientDrawable().apply {
                            cornerRadius = DiagnosticsEntryVisualSpec.CORNER_RADIUS_DP * density
                            setColor(android.graphics.Color.TRANSPARENT)
                            setStroke(
                                (DiagnosticsEntryVisualSpec.STROKE_WIDTH_DP * density)
                                    .toInt()
                                    .coerceAtLeast(2),
                                ColorUtils.setAlphaComponent(
                                    neutralColor,
                                    DiagnosticsEntryVisualSpec.STROKE_ALPHA
                                )
                            )
                        }
                        foreground = android.graphics.drawable.LayerDrawable(
                            arrayOf(
                                outline,
                                selfRippleBackground(
                                    DiagnosticsEntryVisualSpec.CORNER_RADIUS_DP
                                )
                            )
                        )
                        updatePadding(horizontal = 9.dp, vertical = 7.dp)
                        isClickable = true
                        isFocusable = true
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                        contentDescription = stringResource(R.string.diagnostics_title)
                        diagnosticsEntryView = this
                        setOnClickListener { launchDiagnostics() }
                    }
                ) {
                    textView(key = "MainActivity:4852", lparams = params(widthMatchParent = true)) {
                        diagnosticsEntryTitleView = this
                        gravity = Gravity.CENTER
                        text = stringResource(R.string.diagnostics_title)
                        textColor = colorResource(R.color.colorTextGray)
                        textSize = 12f
                        setTypeface(typeface, Typeface.BOLD)
                        isSingleLine = true
                        ellipsize = TextUtils.TruncateAt.END
                    }
                    textView(key = "MainActivity:4870",
                        lparams = params(widthMatchParent = true) {
                            topMargin = 5.dp
                        }
                    ) {
                        diagnosticsSummaryView = this
                        gravity = Gravity.CENTER
                        alpha = 1f
                        isSingleLine = true
                        ellipsize = TextUtils.TruncateAt.END
                        textColor = colorResource(R.color.colorTextDark)
                        textSize = 11f
                        setTypeface(typeface, Typeface.BOLD)
                        text = stringResource(R.string.diagnostics_entry_checking)
                    }
                }
            }
        }
    }

    private fun createSettingsExpansionState(
        schemaVersion: Int = SettingsExpansionState.SCHEMA_VERSION,
        savedValues: Map<String, Boolean> = emptyMap(),
    ) = SettingsExpansionState(
        secondaryNames = expansionSecondarySections.map { it.name }.toSet(),
        categoryDefaults = AdvancedSettingsCategory.entries.associate { it.name to !it.collapsible },
        fixedCategories = AdvancedSettingsCategory.entries.filterNot { it.collapsible }.map { it.name }.toSet(),
        schemaVersion = schemaVersion,
        savedValues = savedValues,
    )

    @Suppress("DEPRECATION")
    private fun restoreSettingsExpansionState(savedState: Bundle?) {
        val encoded = savedState?.getBundle(SettingsExpansionState.BUNDLE_KEY)
        val schema = encoded?.getInt("schema", 0) ?: 0
        val values = if (schema == SettingsExpansionState.SCHEMA_VERSION) encoded?.getBundle("values") else null
        val restored = settingsExpansionState.snapshot().keys.mapNotNull { key ->
            (values?.get(key) as? Boolean)?.let { key to it }
        }.toMap()
        settingsExpansionState = createSettingsExpansionState(schema, restored)
        purificationAdvancedExpanded = settingsExpansionState.secondary(SettingsSearchSection.PURIFICATION_ADVANCED.name)
        enhancementAdvancedExpanded = settingsExpansionState.secondary(SettingsSearchSection.ENHANCEMENT_ADVANCED.name)
        appearanceExpanded = settingsExpansionState.secondary(SettingsSearchSection.APPEARANCE.name)
        compatibilityExpanded = settingsExpansionState.secondary(SettingsSearchSection.COMPATIBILITY.name)
    }

    private fun saveSettingsExpansionState(outState: Bundle) {
        val values = Bundle()
        settingsExpansionState.snapshot().forEach { (key, expanded) -> values.putBoolean(key, expanded) }
        outState.putBundle(SettingsExpansionState.BUNDLE_KEY, Bundle().apply {
            putInt("schema", SettingsExpansionState.SCHEMA_VERSION)
            putBundle("values", values)
        })
    }

    /** Apply only this newly built page before its first layout and saved-scroll callback. */
    private fun applyRestoredSettingsExpansion(index: Int) {
        val sections = when (index) {
            1 -> setOf(SettingsSearchSection.PURIFICATION_ADVANCED)
            2 -> setOf(SettingsSearchSection.ENHANCEMENT_ADVANCED)
            4 -> setOf(SettingsSearchSection.APPEARANCE, SettingsSearchSection.COMPATIBILITY)
            else -> emptySet()
        }
        sections.forEach { section ->
            val (content, chevron) = when (section) {
                SettingsSearchSection.PURIFICATION_ADVANCED -> purificationAdvancedContent to purificationAdvancedChevron
                SettingsSearchSection.ENHANCEMENT_ADVANCED -> enhancementAdvancedContent to enhancementAdvancedChevron
                SettingsSearchSection.APPEARANCE -> appearanceContent to appearanceChevron
                SettingsSearchSection.COMPATIBILITY -> compatibilityContent to compatibilityChevron
                else -> null to null
            }
            if (content != null && chevron != null) {
                animateSecondarySection(content, chevron, settingsExpansionState.secondary(section.name), animate = false)
            }
        }
        advancedCategorySections.forEach { (category, section) ->
            if (category.section !in sections) return@forEach
            section.expanded = settingsExpansionState.category(category.name)
            val chevron = section.chevron
            if (chevron == null) {
                section.content.visibility = View.VISIBLE
            } else {
                section.header.isActivated = section.expanded
                animateSecondarySection(section.content, chevron, section.expanded, animate = false)
            }
        }
    }

    /**
     * 一页设置的构建计划。最小工作单元是步骤（一张卡、一个进阶分类、一段外观或实验性内容），不是整页：
     * 预建每帧推进一个步骤，切页/搜索/收藏跳转时同步补完；全部步骤完成后才统一收尾（展开状态、样式、依赖、可用性）。
     * 卡片里用 [deferStep] 推迟的进阶分类 / 区段按登记顺序紧随壳步骤之后执行（嵌套推迟保持深度优先），同步补完的顺序与拆分前逐语句一致。
     * 每个步骤在执行时才读偏好快照与镜像字段：推迟的步骤不能用壳构建时的过期快照。
     */
    private fun settingsPagePlan(index: Int, parent: NativeLinearLayout): SettingsPagePlan {
        val session = checkNotNull(meguvizSession)
        fun page() = com.Bilibili_Innocent_Lab.xposedmodule.ui.meguviz.SettingsScope(
            session, parent, object : io.github.jichuo1.meguviz.ui.ParentPolicy<NativeLinearLayout, NativeLinearLayout.LayoutParams> {}
        ) { width, height -> NativeLinearLayout.LayoutParams(width, height) }
        fun uiSettings() = ModuleUiSettings.read(runCatching { prefs() }.getOrNull())
        val steps: List<() -> Unit> = when (index) {
            1 -> listOf({ purifySettingsCard(page()) })
            2 -> listOf({ enhancementSettingsCard(page(), ::uiSettings) })
            3 -> listOf({ beautificationSettingsCard(page()) })
            4 -> listOf(
                {
                    with(page()) {
                        activationPageCard(this)
                        settingsBackupEntryCard(this)
                        space(key = "module:backup-gap", lparams = params(height = 10.dp))
                        pluginManagerEntryCard(this)
                        space(key = "module:plugin-gap", lparams = params(height = 10.dp))
                    }
                },
                {
                    with(page()) {
                        experimentalFeaturesCard(this, ::uiSettings)
                        space(key = "module:experimental-gap", lparams = params(height = 10.dp))
                    }
                },
                {
                    with(page()) {
                        logSettingsCard(this)
                        space(key = "module:log-gap", lparams = params(height = 10.dp))
                    }
                },
                {
                    with(page()) {
                        component(createPromotionItem("about-module", R.string.about_module, R.drawable.ic_meguviz_hook))
                        space(key = "module:about-gap", lparams = params(height = 10.dp))
                        component(createPromotionItem("about-module-extension", R.string.about_module_extension, R.drawable.ic_meguviz_ref))
                    }
                }
            )
            else -> error("Unknown settings page: $index")
        }
        return SettingsPagePlan(steps) {
            applyRestoredSettingsExpansion(index)
            styleHomeControls(parent)
            settingsDestinations.forEachTarget({ it.isSameOrDescendantOf(parent) }) { id, view ->
                settingDependencies.bind(view, id)
            }
            settingDependencies.start(settingModelPreferences)
            refreshSettingAvailability()
            if (index == 4) { renderActivationUi(); renderNoRootUi() }
        }
    }

    private fun installSettingsHome(savedState: Bundle?) {
        val scroll = settingsSearchScrollView ?: return
        val content = settingsSearchRoot ?: return
        val shell = scroll.parent as? NativeLinearLayout ?: return
        settingsHome = SettingsHomePresenter(
            activity = this,
            shell = shell,
            originalScroll = scroll,
            store = checkNotNull(settingStore),
            planPage = ::settingsPagePlan,
            floatingToolbar = settingsFloatingToolbar,
            savedState = savedState,
            installStretch = { target, allowed -> installPreparedLiquidStretch(target, allowed) },
            finishStretch = { target -> finishPreparedLiquidStretch(target) },
            skinPositionChanged = { notifyPreparedSkinPositionChanged() },
            skinScrollPositionChanged = { scroll -> notifyPreparedSkinScrollPositionChanged(scroll) },
            skinContentSource = { bindPreparedSkinContentSource(it) },
            navigationChanged = {
                cancelSettingsReveal()
            },
            navigationTouched = {
                if (settingsRevealRequest.isActive) cancelSettingsReveal()
            },
            prewarmSession = { meguvizSession },
            skinSurfaceTransformChanged = { notifyPreparedSkinSurfaceTransformChanged(it) }
        ).also {
            it.install()
            settingsSearchRoot = it.searchRoots.firstOrNull()
        }
        liquidStretchScrollTarget = null
    }

    internal fun styleHomeControls(root: View) = stylePreparedSkinControls(root)

    internal fun bindFavoriteSwitch(
        view: com.Bilibili_Innocent_Lab.xposedmodule.ui.view.MaterialSwitch,
        storageKey: String,
        directToggle: Boolean = true
    ) {
        val id = SettingsCatalog.byStorageKey[storageKey]?.id ?: return
        view.settingId = id
        settingStore?.takeIf { it.descriptor(id) != null }?.let { view.bindModel(it, id) }
        settingsDestinations.bind(id, view)
        settingDependencies.bind(view, id)
        view.supportsFavoriteToggle = directToggle
    }

    internal fun bindSettingDestination(view: View, storageKey: String) {
        SettingsCatalog.byStorageKey[storageKey]?.id?.let { settingsDestinations.bind(it, view) }
    }

    internal fun bindSettingDependency(view: View, id: String) = settingDependencies.bind(view, id)

    /**
     * 高级材质开关：液态玻璃材质已并入柔光美学，开关只决定是否加装这层材质。
     *
     * 打开时默认把全屏实时取样一起打开（renderer 仍按设备支持情况自动降级到标准档）；
     * 关闭时不保留失效的高负载偏好。材质写入失败只回退开关本身。
     */
    internal fun setAdvancedMaterial(button: CompoundButton, enabled: Boolean) {
        val target = if (enabled) SkinId.LIQUID else SkinId.MATERIAL_YOU
        if (LumenEngine.requestedMaterial(applicationContext) == target) return
        val persisted = runCatching {
            LumenEngine.selectMaterial(applicationContext, target, enabled)
        }.onFailure { throwable ->
            Log.e("BilibiliInnocentLab", "persist advanced material selection failed", throwable)
        }.getOrDefault(false)
        if (!persisted) {
            advancedMaterialProgrammaticSwitch = true
            button.isChecked = !enabled
            advancedMaterialProgrammaticSwitch = false
            toast(getString(R.string.skin_save_failed))
            return
        }
        button.post {
            if (!isFinishing && !isDestroyed) recreate()
        }
    }

    private fun createPromotionItem(
        key: String,
        @StringRes stringResource: Int,
        @DrawableRes imageResource: Int
    ) = settingsComponent {
        var linkLabel: NativeTextView? = null
        linearLayout(key = key,
            lparams = params(widthMatchParent = true) {
                updateMargins(left = 15.dp, right = 15.dp)
            },
            init = {
                gravity = Gravity.CENTER or Gravity.START
                background = skinCardBackground(monetColors.surfaceVariant)
                foreground = selfRippleBackground(15f)
                setPadding(10.dp)
                setOnClickListener {
                    linkLabel?.let { label -> label.urls.singleOrNull()?.onClick(label) }
                }
            }
        ) {
            imageView(key = "MainActivity:5047",
                lparams = params(35.dp, 35.dp) {
                    marginEnd = 10.dp
                }
            ) {
                setImageResource(imageResource)
            }
            textView(key = "MainActivity:5054",
                lparams = params(widthMatchParent = true)
            ) {
                autoLinkMask = Linkify.WEB_URLS
                setLineSpacing(6f, 1f)
                text = stringResource(stringResource)
                textColor = colorResource(R.color.colorTextGray)
                textSize = 11f
                // 保留自动链接的样式与目标，由整卡处理点击，文字区也能进入全局弹性手势。
                movementMethod = null
                isClickable = false
                isLongClickable = false
                isFocusable = false
                linkLabel = this
            }
        }
    }

    /**
     * Hide or show launcher icons
     *
     * - You may need the latest version of LSPosed to enable the function of hiding launcher
     *   icons in higher version systems
     *
     * 隐藏或显示启动器图标
     *
     * - 你可能需要 LSPosed 的最新版本以开启高版本系统中隐藏 APP 桌面图标功能
     * @param isShow whether to display / 是否显示
     */
    internal fun hideOrShowLauncherIcon(isShow: Boolean) {
        if (isShow)
            packageManager?.enableComponent(homeComponent, PackageManager.DONT_KILL_APP)
        else packageManager?.disableComponent(homeComponent, PackageManager.DONT_KILL_APP)
    }

    /**
     * Get launcher icon state
     *
     * 获取启动器图标状态
     * @return [Boolean] whether to display / 是否显示
     */
    internal val isLauncherIconShowing
        get() = packageManager?.isActivityComponentEnabled(homeComponent) == true
    internal fun writeSemanticSwitch(key: String, checked: Boolean) {
        bindSettingsStateMirrors()
        settingsState.persistBoolean(
            key = key,
            previous = settingsState.readBoolean(key),
            requested = checked,
            failureMessage = "write semantic filter switch failed"
        )
    }

}
