package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.app.Dialog
import android.graphics.drawable.GradientDrawable
import android.provider.OpenableColumns
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import androidx.annotation.StringRes
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.BuiltInCommentRule
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FishScorePolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.OjinjinEngineMode
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentClassifierModelCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentModelProfile
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentModelRoleHint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.InstalledCommentModelRecord
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.OfficialCommentModelSpec
import java.util.Locale
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginStatusSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiState
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.CommentClassifierModelStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.CommentClassifierReleaseClient
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.CommentModelDeviceBenchmark
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.CommentModelDownloadControl
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.CommentModelLocalBenchmark
import com.Bilibili_Innocent_Lab.xposedmodule.settings.prefs
import com.Bilibili_Innocent_Lab.xposedmodule.ui.meguviz.LinearSettingsScope
import io.github.jichuo1.meguviz.android.extensions.textColor
import io.github.jichuo1.meguviz.android.extensions.toast
import android.widget.LinearLayout as NativeLinearLayout
import android.widget.TextView as NativeTextView

private val fishPluginUiExecutor = ShutdownSafeExecutor("bil-fish-plugin-ui")

/**
 * 「屏蔽 AI 评论与回复」的设置行：总开关、敏感度、检测引擎/模型档位、按需模型下载管理、
 * 强力模式、两份自定义词、放行名单、高等级保护与薄运行时插件快捷入口。
 */
internal fun MainActivity.commentFishFilterSettingsRows(performer: LinearSettingsScope) {
    with(performer) {
        materialSwitch(key = "CommentFishFilterPresenter:enabled",
            lparams = params(widthMatchParent = true) {
                topMargin = 12.dp
                bottomMargin = 5.dp
            }
        ) {
            bindFavoriteSwitch(this, FeaturePreferences.COMMENT_FISH_FILTER_ENABLED, directToggle = true)
            text = stringResource(R.string.comment_fish_filter)
            isAllCaps = false
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
            isChecked = commentFishFilterEnabled
            setOnCheckedChangeListener { button, checked ->
                applyModeledToggle(FeaturePreferences.COMMENT_FISH_FILTER_ENABLED, checked, button)
            }
        }
        textView(key = "CommentFishFilterPresenter:tip", lparams = params(widthMatchParent = true)) {
            alpha = 0.6f
            setLineSpacing(6f, 1f)
            text = stringResource(R.string.comment_fish_filter_tip)
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
        }
        fishSettingRow(
            this, "CommentFishFilterPresenter:sensitivity", FeaturePreferences.COMMENT_FISH_SENSITIVITY,
            initialValue = commentFishSensitivity,
            summary = { commentFishSensitivitySummaryText(it) },
            mirror = { commentFishSensitivity = it }
        ) { anchor, onSaved ->
            showCommentFishSensitivityDialog(anchor, onSaved)
        }
        fishSettingRow(
            this, "CommentFishFilterPresenter:built-in-rule", FeaturePreferences.COMMENT_FISH_BUILT_IN_RULE,
            initialValue = commentFishBuiltInRule,
            summary = { id ->
                getString(R.string.comment_fish_built_in_rule) + "\n" +
                    getString(R.string.comment_fish_current, commentFishBuiltInRuleLabel(BuiltInCommentRule.fromId(id)))
            },
            mirror = { commentFishBuiltInRule = it }
        ) { anchor, onSaved ->
            showFishChoiceDialog(
                titleRes = R.string.comment_fish_built_in_rule,
                options = BuiltInCommentRule.entries.map { rule ->
                    FishChoice(rule.id, commentFishBuiltInRuleLabel(rule), getString(
                        when (rule) {
                            BuiltInCommentRule.LEGACY -> R.string.comment_fish_built_in_legacy_tip
                            BuiltInCommentRule.OJINJIN -> R.string.comment_fish_built_in_ojinjin_tip
                        }
                    ))
                },
                selectedId = commentFishBuiltInRule,
                anchor = anchor,
                onSelected = onSaved
            )
        }
        var refreshPluginAndModelRows: () -> Unit = {}
        var engineModeRowRef: NativeTextView? = null
        fishSettingRow(
            this, "CommentFishFilterPresenter:engine-mode", FeaturePreferences.COMMENT_FISH_ENGINE_MODE,
            initialValue = commentFishEngineMode,
            summary = { commentFishEngineModeSummaryText(it) },
            mirror = { commentFishEngineMode = it },
            configure = { engineModeRowRef = this }
        ) { anchor, onSaved ->
            showCommentFishEngineModeDialog(anchor) { selected ->
                onSaved(selected)
                refreshPluginAndModelRows()
            }
        }
        var modelManagerRowRef: NativeTextView? = null
        textViewAction(
            key = "CommentFishFilterPresenter:model-manager",
            lparams = params(widthMatchParent = true),
            init = {
                modelManagerRowRef = this
                textColor = colorResource(R.color.colorTextGray)
                textSize = 15f
                setLineSpacing(5f, 1f)
                setPadding(12.dp, 10.dp, 12.dp, 10.dp)
                background = selfRippleBackground(10f)
                isClickable = true
                isFocusable = true
                text = commentFishModelManagerSummaryText()
            }
        ) { _, anchor ->
            showCommentClassifierModelsDialog(anchor) {
                refreshPluginAndModelRows()
            }
        }
        materialSwitch(key = "CommentFishFilterPresenter:strong-mode",
            lparams = params(widthMatchParent = true) {
                topMargin = 12.dp
                bottomMargin = 5.dp
            }
        ) {
            bindFavoriteSwitch(this, FeaturePreferences.COMMENT_FISH_STRONG_MODE, directToggle = true)
            text = stringResource(R.string.comment_fish_strong_mode)
            isAllCaps = false
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
            isChecked = commentFishStrongMode
            setOnCheckedChangeListener { button, checked ->
                applyModeledToggle(FeaturePreferences.COMMENT_FISH_STRONG_MODE, checked, button)
            }
        }
        textView(key = "CommentFishFilterPresenter:strong-mode-tip", lparams = params(widthMatchParent = true)) {
            alpha = 0.6f
            setLineSpacing(6f, 1f)
            text = stringResource(R.string.comment_fish_strong_mode_tip)
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
        }
        fishRuleRow(this, "CommentFishFilterPresenter:nickname", FeaturePreferences.COMMENT_FISH_NICKNAME_WORDS,
            R.string.comment_fish_nickname_words, R.string.comment_fish_words_dialog_hint,
            { commentFishNicknameWords }, { commentFishNicknameWords = it })
        fishRuleRow(this, "CommentFishFilterPresenter:text", FeaturePreferences.COMMENT_FISH_TEXT_WORDS,
            R.string.comment_fish_text_words, R.string.comment_fish_words_dialog_hint,
            { commentFishTextWords }, { commentFishTextWords = it })
        fishRuleRow(this, "CommentFishFilterPresenter:whitelist", FeaturePreferences.COMMENT_FISH_WHITELIST,
            R.string.comment_fish_whitelist, R.string.comment_fish_whitelist_dialog_hint,
            { commentFishWhitelist }, { commentFishWhitelist = it })
        materialSwitch(key = "CommentFishFilterPresenter:protect",
            lparams = params(widthMatchParent = true) {
                topMargin = 12.dp
                bottomMargin = 5.dp
            }
        ) {
            bindFavoriteSwitch(this, FeaturePreferences.COMMENT_FISH_PROTECT_HIGH_LEVEL, directToggle = true)
            text = stringResource(R.string.comment_fish_protect_high_level)
            isAllCaps = false
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
            isChecked = commentFishProtectHighLevel
            setOnCheckedChangeListener { button, checked ->
                applyModeledToggle(FeaturePreferences.COMMENT_FISH_PROTECT_HIGH_LEVEL, checked, button)
            }
        }
        textView(key = "CommentFishFilterPresenter:protect-tip", lparams = params(widthMatchParent = true)) {
            alpha = 0.6f
            setLineSpacing(6f, 1f)
            text = stringResource(R.string.comment_fish_protect_high_level_tip)
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
        }
        textView(
            key = "CommentFishFilterPresenter:plugin-status",
            lparams = params(widthMatchParent = true) { topMargin = 8.dp }
        ) {
            alpha = 0.72f
            setLineSpacing(6f, 1f)
            text = stringResource(R.string.comment_fish_plugin_checking)
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
            var observing = false
            var generation = 0L
            val statusView = this
            fun triggerRefresh() {
                val token = generation
                engineModeRowRef?.text = commentFishEngineModeSummaryText(commentFishEngineMode)
                modelManagerRowRef?.text = commentFishModelManagerSummaryText()
                fishPluginUiExecutor.submit {
                    MediaPluginUiStatus.inspectAsync(applicationContext, OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID) { snapshot ->
                        runOnUiThread {
                            if (observing && token == generation && statusView.isAttachedToWindow && !isDestroyed) {
                                statusView.text = formatFishPluginStatus(snapshot)
                                engineModeRowRef?.text = commentFishEngineModeSummaryText(commentFishEngineMode)
                                modelManagerRowRef?.text = commentFishModelManagerSummaryText()
                            }
                        }
                    }
                }
            }
            refreshPluginAndModelRows = ::triggerRefresh
            fun start() {
                if (observing || !statusView.isAttachedToWindow || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
                observing = true
                generation++
                triggerRefresh()
            }
            fun stop() {
                observing = false
                generation++
            }
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_START) start()
                else if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_DESTROY) stop()
            }
            statusView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    lifecycle.addObserver(observer)
                    start()
                }
                override fun onViewDetachedFromWindow(v: View) {
                    stop()
                    lifecycle.removeObserver(observer)
                }
            })
        }
        textViewAction(
            key = "CommentFishFilterPresenter:plugin-manager",
            lparams = params(widthMatchParent = true),
            init = {
                textColor = colorResource(R.color.colorTextGray)
                textSize = 15f
                setPadding(12.dp, 10.dp, 12.dp, 10.dp)
                background = selfRippleBackground(10f)
                isClickable = true
                isFocusable = true
                text = stringResource(R.string.comment_fish_plugin_manager)
            }
        ) { _, anchor ->
            openPluginQuickPanel(
                highlightPluginId = OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID,
                morphAnchorBounds = modalAnchorBounds(anchor),
                onDismissed = { refreshPluginAndModelRows() }
            )
        }
    }
}

private fun MainActivity.commentFishModelManagerSummaryText(): String {
    val store = CommentClassifierModelStore.fromContext(applicationContext)
    val officialCount = store.installedOfficialIds().size
    val customRec = store.customModelRecord()
    val customLabel = if (customRec != null) {
        getString(R.string.comment_fish_model_custom_loaded, customRec.displayName)
    } else {
        getString(R.string.comment_fish_model_custom_none)
    }
    return getString(R.string.comment_fish_model_manager) + "\n" +
        getString(R.string.comment_fish_model_manager_summary, officialCount, customLabel)
}

/** 一行"标题 + 当前值"的规则入口：点开沿用项目的规则编辑弹窗，确认后写模块配置。 */
private fun MainActivity.fishRuleRow(
    performer: LinearSettingsScope,
    viewKey: String,
    preferenceKey: String,
    @StringRes titleRes: Int,
    @StringRes hintRes: Int,
    read: () -> String,
    mirror: (String) -> Unit
) {
    fishSettingRow(
        performer, viewKey, preferenceKey, initialValue = read(),
        summary = { ruleEntryText(titleRes, R.string.comment_fish_words_empty, R.string.comment_fish_current, it) },
        mirror = mirror,
        configure = {
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
        }
    ) { anchor, onSaved ->
        showRuleEditorDialog(titleRes, hintRes, read(), anchor = anchor, onConfirm = onSaved)
    }
}

private fun MainActivity.fishSettingRow(
    performer: LinearSettingsScope,
    viewKey: String,
    preferenceKey: String,
    initialValue: String,
    summary: (String) -> CharSequence,
    mirror: (String) -> Unit,
    configure: NativeTextView.() -> Unit = {},
    openEditor: (View, (String) -> Unit) -> Unit
) {
    with(performer) {
        textViewAction(
            key = viewKey,
            lparams = params(widthMatchParent = true),
            init = {
                bindSettingDestination(this, preferenceKey)
                textColor = colorResource(R.color.colorTextGray)
                textSize = 15f
                setLineSpacing(5f, 1f)
                setPadding(12.dp, 10.dp, 12.dp, 10.dp)
                background = selfRippleBackground(10f)
                isClickable = true
                isFocusable = true
                configure()
                text = summary(initialValue)
            }
        ) { ref, anchor ->
            val token = ref.token()
            openEditor(anchor) { value ->
                mirror(value)
                writeFishText(preferenceKey, value)
                if (token.isCurrent()) ref.get().text = summary(value)
            }
        }
    }
}

private fun MainActivity.writeFishText(key: String, value: String) {
    runCatching { prefs().edit { putString(key, value) } }.onFailure { throwable ->
        Log.e("BilibiliInnocentLab", "write comment fish filter prefs failed", throwable)
    }
}

private fun MainActivity.commentFishBuiltInRuleLabel(rule: BuiltInCommentRule): String = getString(
    when (rule) {
        BuiltInCommentRule.LEGACY -> R.string.comment_fish_built_in_legacy
        BuiltInCommentRule.OJINJIN -> R.string.comment_fish_built_in_ojinjin
    }
)

internal fun MainActivity.commentFishSensitivitySummaryText(id: String): String =
    getString(R.string.comment_fish_sensitivity) + "\n" +
        getString(R.string.comment_fish_current, commentFishSensitivityLabel(FishScorePolicy.Sensitivity.fromId(id)))

private fun MainActivity.commentFishSensitivityLabel(sensitivity: FishScorePolicy.Sensitivity): String = getString(
    when (sensitivity) {
        FishScorePolicy.Sensitivity.LOOSE -> R.string.comment_fish_sensitivity_loose
        FishScorePolicy.Sensitivity.STANDARD -> R.string.comment_fish_sensitivity_standard
        FishScorePolicy.Sensitivity.STRICT -> R.string.comment_fish_sensitivity_strict
    }
)

private fun MainActivity.commentFishSensitivityTip(sensitivity: FishScorePolicy.Sensitivity): String = getString(
    when (sensitivity) {
        FishScorePolicy.Sensitivity.LOOSE -> R.string.comment_fish_sensitivity_loose_tip
        FishScorePolicy.Sensitivity.STANDARD -> R.string.comment_fish_sensitivity_standard_tip
        FishScorePolicy.Sensitivity.STRICT -> R.string.comment_fish_sensitivity_strict_tip
    }
)

internal fun MainActivity.commentFishEngineModeSummaryText(id: String): String =
    getString(R.string.comment_fish_engine_mode) + "\n" +
        getString(R.string.comment_fish_current, commentFishEngineModeLabel(OjinjinEngineMode.fromId(id)))

private fun MainActivity.resolveSpecForEngineMode(
    mode: OjinjinEngineMode,
    catalog: List<OfficialCommentModelSpec>
): OfficialCommentModelSpec? {
    val builtinId = CommentClassifierModelCatalog.legacyAliasFor(mode.id)?.let(OjinjinEngineMode::fromId) ?: mode
    if (builtinId == OjinjinEngineMode.CASCADE ||
        builtinId == OjinjinEngineMode.CUSTOM_LOCAL ||
        builtinId == OjinjinEngineMode.RULES_ONLY
    ) {
        return null
    }
    val roleHint = when (builtinId) {
        OjinjinEngineMode.NANO -> CommentModelRoleHint.OJINJIN_NANO
        OjinjinEngineMode.LITE -> CommentModelRoleHint.OJINJIN_LITE
        OjinjinEngineMode.PRO -> CommentModelRoleHint.OJINJIN_PRO
        else -> null
    }
    if (roleHint != null) {
        val sorted = CommentClassifierModelCatalog.sortCatalog(catalog)
        sorted.firstOrNull { it.roleHint == roleHint }?.let { return it }
    }
    return CommentClassifierModelCatalog.findOfficial(mode.id, catalog)
}

private fun MainActivity.commentFishEngineModeLabel(
    mode: OjinjinEngineMode,
    catalog: List<OfficialCommentModelSpec>? = null,
    installed: Map<String, InstalledCommentModelRecord>? = null
): String {
    val builtinId = CommentClassifierModelCatalog.legacyAliasFor(mode.id)?.let(OjinjinEngineMode::fromId) ?: mode
    when (builtinId) {
        OjinjinEngineMode.CASCADE -> return getString(R.string.comment_fish_engine_mode_cascade)
        OjinjinEngineMode.CUSTOM_LOCAL -> return getString(R.string.comment_fish_engine_mode_custom_local)
        OjinjinEngineMode.RULES_ONLY -> return getString(R.string.comment_fish_engine_mode_rules)
        else -> {}
    }
    val store = CommentClassifierModelStore.fromContext(applicationContext)
    val pool = catalog ?: store.loadCachedCatalog()
    val installedMap = installed ?: store.listInstalledRecords().associateBy { it.id }
    val resolved = CommentClassifierModelCatalog.resolveSelectionToInstalled(mode, installedMap, pool)
    val selected = resolved.modelMappings.values.singleOrNull()?.let(installedMap::get)
    if (selected != null) {
        val title = pool.firstOrNull { it.id == selected.id }?.profile?.title
        return title?.takeIf(String::isNotBlank) ?: selected.displayName
    }
    resolveSpecForEngineMode(mode, pool)?.let { spec ->
        return spec.profile?.title?.ifBlank { spec.title } ?: spec.title
    }
    return when (builtinId) {
        OjinjinEngineMode.NANO -> getString(R.string.comment_fish_engine_mode_nano)
        OjinjinEngineMode.LITE -> getString(R.string.comment_fish_engine_mode_lite)
        OjinjinEngineMode.PRO -> getString(R.string.comment_fish_engine_mode_pro)
        else -> mode.id
    }
}

private fun MainActivity.commentFishEngineModeTip(
    mode: OjinjinEngineMode,
    catalog: List<OfficialCommentModelSpec>? = null
): String {
    val builtinId = CommentClassifierModelCatalog.legacyAliasFor(mode.id)?.let(OjinjinEngineMode::fromId) ?: mode
    when (builtinId) {
        OjinjinEngineMode.CASCADE -> return getString(R.string.comment_fish_engine_mode_cascade_tip)
        OjinjinEngineMode.CUSTOM_LOCAL -> return getString(R.string.comment_fish_engine_mode_custom_local_tip)
        OjinjinEngineMode.RULES_ONLY -> return getString(R.string.comment_fish_engine_mode_rules_tip)
        else -> {}
    }
    val pool = catalog ?: CommentClassifierModelStore.fromContext(applicationContext).loadCachedCatalog()
    val spec = resolveSpecForEngineMode(mode, pool)
    if (spec != null) {
        val sizeText = formatModelSizeText(spec.sizeBytes)
        val desc = spec.profile?.shortDescription?.trim().orEmpty()
        return if (desc.isNotEmpty()) {
            "$sizeText · $desc"
        } else {
            "$sizeText · ${spec.repo.displayName} ${spec.versionTag}"
        }
    }
    return mode.id
}

private fun MainActivity.formatFishPluginStatus(snapshot: MediaPluginStatusSnapshot): String {
    val versionSuffix = snapshot.versionName?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
    val store = CommentClassifierModelStore.fromContext(applicationContext)
    val installedRecords = store.listInstalledRecords().associateBy { it.id }
    val cachedCatalog = store.loadCachedCatalog()
    val selectedMode = OjinjinEngineMode.fromId(commentFishEngineMode)
    val resolved = CommentClassifierModelCatalog.resolveSelectionToInstalled(selectedMode, installedRecords, cachedCatalog)
    val modelStateLabel = when {
        selectedMode == OjinjinEngineMode.RULES_ONLY -> commentFishEngineModeLabel(selectedMode, cachedCatalog, installedRecords)
        resolved.isReady -> getString(R.string.comment_fish_model_status_ready)
        else -> getString(R.string.comment_fish_model_status_missing)
    }
    return when (snapshot.state) {
        MediaPluginUiState.READY -> getString(R.string.comment_fish_plugin_ready, versionSuffix, modelStateLabel)
        MediaPluginUiState.INSTALLED_RESTART_REQUIRED ->
            getString(R.string.comment_fish_plugin_restart_required, versionSuffix)
        MediaPluginUiState.DISABLED -> getString(R.string.comment_fish_plugin_disabled, versionSuffix)
        MediaPluginUiState.ABI_UNSUPPORTED ->
            getString(R.string.comment_fish_plugin_abi_unsupported, snapshot.runtimeAbi ?: "unknown")
        MediaPluginUiState.QUARANTINED ->
            getString(R.string.comment_fish_plugin_quarantined, snapshot.quarantineReason?.name ?: "UNKNOWN")
        MediaPluginUiState.NOT_INSTALLED -> getString(R.string.comment_fish_plugin_not_installed)
    }
}

/** 判定敏感度三选一；与评论等级选择共用同一套弹窗结构与关闭动画。 */
internal fun MainActivity.showCommentFishSensitivityDialog(anchor: View? = null, onSelected: (String) -> Unit) {
    showFishChoiceDialog(
        titleRes = R.string.comment_fish_sensitivity,
        options = FishScorePolicy.Sensitivity.entries.map {
            FishChoice(it.id, commentFishSensitivityLabel(it), commentFishSensitivityTip(it))
        },
        selectedId = commentFishSensitivity,
        anchor = anchor,
        onSelected = onSelected
    )
}

/** AI 检测引擎 / 模型档位选择弹窗（去重展示智能档位、最新 MeguvizCAC 与已下载的特定版本）。 */
internal fun MainActivity.showCommentFishEngineModeDialog(anchor: View? = null, onSelected: (String) -> Unit) {
    val store = CommentClassifierModelStore.fromContext(applicationContext)
    val installedRecords = store.listInstalledRecords().associateBy { it.id }
    val cachedCatalog = store.loadCachedCatalog()
    val specById = cachedCatalog.associateBy { it.id }
    val options = buildList<OjinjinEngineMode> {
        val seenCanonical = HashSet<String>()
        val seenIds = HashSet<String>()
        val latestOjRoles = setOf(
            com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentModelRoleHint.OJINJIN_NANO.id,
            com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentModelRoleHint.OJINJIN_LITE.id,
            com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentModelRoleHint.OJINJIN_PRO.id
        )
        fun addUnique(mode: OjinjinEngineMode) {
            val canonical = CommentClassifierModelCatalog.canonicalIdFor(mode.id)
            if ((seenCanonical.add(canonical) || mode.id == commentFishEngineMode) && seenIds.add(mode.id)) {
                add(mode)
            }
        }
        // 1. OjinjinNet 四大智能档位（自动匹配已下载的最新版 Nano/Lite/Pro）
        addUnique(OjinjinEngineMode.CASCADE)
        addUnique(OjinjinEngineMode.NANO)
        addUnique(OjinjinEngineMode.LITE)
        addUnique(OjinjinEngineMode.PRO)

        // 2. MeguvizCAC 最新系列变体（按 均衡 -> 高敏感 -> 轻量 排序）
        for (spec in cachedCatalog) {
            if (spec.isLatestInRepo &&
                spec.repo == com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentModelRepo.MEGUVIZ_CAC
            ) {
                addUnique(OjinjinEngineMode.fromId(spec.id))
            }
        }

        // 3. 用户实际已下载的其他版本（例如历史旧版 v1.4.0、v0.2.0 或当前选中的版本化 ID）
        for (rec in installedRecords.values) {
            if (rec.id == CommentClassifierModelCatalog.CUSTOM_LOCAL_MODEL_ID) continue
            val spec = specById[rec.id]
            val coveredBySmartOjinjin = spec?.isLatestInRepo == true &&
                spec.repo == com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentModelRepo.OJINJIN_NET &&
                spec.roleHint.id in latestOjRoles
            if (!coveredBySmartOjinjin || rec.id == commentFishEngineMode) {
                addUnique(OjinjinEngineMode.fromId(rec.id))
            }
        }

        // 4. 确保用户当前配置项若非内置ID也可见，再附本地模型与纯内置规则
        if (commentFishEngineMode.isNotBlank() && commentFishEngineMode !in seenIds) {
            addUnique(OjinjinEngineMode.fromId(commentFishEngineMode))
        }
        addUnique(OjinjinEngineMode.CUSTOM_LOCAL)
        addUnique(OjinjinEngineMode.RULES_ONLY)
    }
    showFishChoiceDialog(
        titleRes = R.string.comment_fish_engine_mode,
        options = options.map { mode ->
            val label = commentFishEngineModeLabel(mode, cachedCatalog, installedRecords)
            val title = if (mode == OjinjinEngineMode.RULES_ONLY) label else {
                val ready = CommentClassifierModelCatalog.resolveSelectionToInstalled(
                    mode, installedRecords, cachedCatalog
                ).isReady
                val status = getString(if (ready) R.string.comment_fish_model_status_ready else R.string.comment_fish_model_status_missing)
                "[$status] $label"
            }
            FishChoice(mode.id, title, commentFishEngineModeTip(mode, cachedCatalog))
        },
        selectedId = commentFishEngineMode,
        anchor = anchor,
        onSelected = onSelected
    )
}

/** 按需下载 OjinjinNet / MeguvizCAC 全版本官方模型与导入本地 `.zip` 的管理面板。 */
internal fun MainActivity.showCommentClassifierModelsDialog(
    anchor: View? = null,
    onModelsChanged: () -> Unit
) {
    val density = resources.displayMetrics.density
    val dialog = Dialog(this).also { installDialogElasticInteraction(it) }
    val container = createModalContainer()
    val store = CommentClassifierModelStore.fromContext(applicationContext)
    val activeControls = HashMap<String, CommentModelDownloadControl>()
    val downloadingProgress = HashMap<String, Int>()
    var catalogModels: List<OfficialCommentModelSpec> = store.loadCachedCatalog()
    var showHiddenOldVersions = false
    var dialogDismissed = false
    var syncStatusText = getString(R.string.comment_fish_model_catalog_syncing)
    var refreshUi: () -> Unit = {}

    container.addView(
        NativeTextView(this).apply {
            text = getString(R.string.comment_fish_model_manager)
            textColor = getColor(R.color.colorTextDark)
            textSize = 17f
            setLineSpacing(4 * density, 1f)
        },
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = (8 * density).toInt() }
    )

    container.addView(
        createModalTip(getString(R.string.comment_fish_model_panel_tip)),
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = (6 * density).toInt() }
    )

    val syncStatusView = createModalTip(syncStatusText)
    container.addView(
        syncStatusView,
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = (10 * density).toInt() }
    )

    val scrollList = NativeLinearLayout(this).apply {
        orientation = NativeLinearLayout.VERTICAL
    }
    val scrollView = ScrollView(this).apply {
        addView(scrollList, ViewGroup.LayoutParams(-1, -2))
    }
    container.addView(
        scrollView,
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f
        )
    )

    var detailRefreshCallback: (() -> Unit)? = null

    fun triggerFullUiRefresh() {
        refreshUi()
        detailRefreshCallback?.invoke()
    }

    fun selectModelAsActive(modelId: String) {
        commentFishEngineMode = modelId
        writeFishText(FeaturePreferences.COMMENT_FISH_ENGINE_MODE, modelId)
        triggerFullUiRefresh()
        onModelsChanged()
    }

    fun startDownloadFromManager(spec: OfficialCommentModelSpec) {
        startOfficialModelDownload(spec, store, activeControls, downloadingProgress) {
            triggerFullUiRefresh()
            onModelsChanged()
        }
        triggerFullUiRefresh()
    }

    fun deleteInstalledWithConfirm(modelId: String, title: String, sizeBytes: Long) {
        showCommentModelDeleteConfirmDialog(title, sizeBytes, anchor = null) {
            store.deleteModel(modelId)
            triggerFullUiRefresh()
            onModelsChanged()
        }
    }

    fun addOfficialModelRow(
        spec: OfficialCommentModelSpec,
        installedRecords: Map<String, InstalledCommentModelRecord>,
        deviceBenchmarks: Map<String, CommentModelDeviceBenchmark>,
        activeModeId: String
    ) {
        val installedId = CommentClassifierModelCatalog.findInstalledIdForSelection(spec.id, installedRecords)
        val installedRecord = installedId?.let { installedRecords[it] }
        val deviceBench = if (installedId != null && installedRecord != null) {
            deviceBenchmarks[installedId]?.takeIf { it.sha256.equals(installedRecord.sha256, ignoreCase = true) }
        } else {
            null
        }
        val isDownloaded = installedId != null
        val isActive = isDownloaded && (activeModeId == installedId || activeModeId == spec.id || activeModeId == spec.legacyId)
        val progressPct = downloadingProgress[spec.id]
        val latestBadge = if (spec.isLatestInRepo) "[${getString(R.string.comment_fish_model_latest_badge)}] " else ""
        val statusBadge = when {
            progressPct != null -> getString(R.string.comment_fish_model_downloading, progressPct)
            isActive -> getString(R.string.comment_fish_model_in_use)
            isDownloaded -> getString(R.string.comment_fish_model_status_ready)
            else -> getString(R.string.comment_fish_model_status_missing)
        }
        val profile = spec.profile
        val displayTitle = profile?.title?.ifBlank { spec.title } ?: spec.title
        val sizeText = formatModelSizeText(spec.sizeBytes)

        val card = NativeLinearLayout(this).apply {
            orientation = NativeLinearLayout.VERTICAL
            setPadding((12 * density).toInt(), (10 * density).toInt(), (12 * density).toInt(), (10 * density).toInt())
            background = skinCardBackground(monetColors.surfaceVariant, 14f)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                showCommentModelDetailDialog(
                    spec = spec,
                    store = store,
                    isActiveLookup = { commentFishEngineMode },
                    downloadingProgress = downloadingProgress,
                    onRegisterRefresh = { cb -> detailRefreshCallback = cb },
                    onDownload = { startDownloadFromManager(spec) },
                    onCancelDownload = { activeControls[spec.id]?.cancel() },
                    onUse = { selectModelAsActive(it) },
                    onDelete = { targetId -> deleteInstalledWithConfirm(targetId, displayTitle, spec.sizeBytes) },
                    onBenchmarkUpdated = { refreshUi() }
                )
            }
        }
        card.addView(
            NativeTextView(this).apply {
                text = "[$statusBadge] $latestBadge$displayTitle"
                textColor = getColor(R.color.colorTextDark)
                textSize = 14f
                setLineSpacing(3 * density, 1f)
            },
            NativeLinearLayout.LayoutParams(-1, -2)
        )
        card.addView(
            NativeTextView(this).apply {
                text = "$sizeText · ${spec.versionTag} · ${getString(R.string.comment_fish_model_tap_detail)}"
                textColor = getColor(R.color.colorTextGray)
                textSize = 11.5f
            },
            NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (3 * density).toInt() }
        )
        val catchBar = profile?.resolvedCatchBar()
        val safeBar = profile?.resolvedSafeBar()
        val speedBar = profile?.resolvedSpeedBar(deviceBench?.throughputPerSec)
            ?: deviceBench?.let { CommentModelProfile().resolvedSpeedBar(it.throughputPerSec) }
        if (catchBar != null || safeBar != null || speedBar != null) {
            if (catchBar != null) {
                card.addView(
                    createCompactBarRow(getString(R.string.comment_fish_model_metric_catch), catchBar),
                    NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (6 * density).toInt() }
                )
            }
            if (safeBar != null) {
                card.addView(
                    createCompactBarRow(getString(R.string.comment_fish_model_metric_safe), safeBar),
                    NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (4 * density).toInt() }
                )
            }
            if (speedBar != null) {
                card.addView(
                    createCompactBarRow(getString(R.string.comment_fish_model_metric_speed), speedBar),
                    NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (4 * density).toInt() }
                )
            }
        } else if (!profile?.shortDescription.isNullOrBlank()) {
            card.addView(
                NativeTextView(this).apply {
                    text = profile!!.shortDescription
                    textColor = getColor(R.color.colorTextGray)
                    textSize = 12f
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                },
                NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (5 * density).toInt() }
            )
        }
        scrollList.addView(
            card,
            NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (7 * density).toInt() }
        )
    }

    fun rebuildModelRows() {
        syncStatusView.text = syncStatusText
        scrollList.removeAllViews()
        val installedRecords = store.listInstalledRecords().associateBy { it.id }
        val deviceBenchmarks = store.loadDeviceBenchmarks()
        val customRecord = installedRecords[CommentClassifierModelCatalog.CUSTOM_LOCAL_MODEL_ID]
        val activeModeId = commentFishEngineMode

        // Custom local .zip card
        val customCard = createModalStatusCard().apply {
            val activeTag = if (activeModeId == CommentClassifierModelCatalog.CUSTOM_LOCAL_MODEL_ID) {
                "[${getString(R.string.comment_fish_model_in_use)}] "
            } else {
                ""
            }
            text = if (customRecord != null) {
                "$activeTag${getString(R.string.comment_fish_engine_mode_custom_local)}\n" +
                    "${customRecord.displayName} (${customRecord.formatHint}, ${customRecord.sizeBytes / 1024} KB)"
            } else {
                "${getString(R.string.comment_fish_engine_mode_custom_local)}\n${getString(R.string.comment_fish_model_custom_none)}"
            }
        }
        scrollList.addView(
            customCard,
            NativeLinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (6 * density).toInt() }
        )
        val customBtn = createTermsActionButton(
            text = getString(R.string.comment_fish_model_import_zip),
            filled = true
        ) {
            launchCommentClassifierModelZipPicker { uri ->
                fishPluginUiExecutor.submit {
                    val res = runCatching {
                        val name = resolvePickedDisplayName(uri) ?: "custom_model.zip"
                        val opened = contentResolver.openInputStream(uri)
                            ?: error("Cannot open selected file")
                        opened.use { input -> store.importCustomModelZip(input, name) }
                    }
                    runOnUiThread {
                        if (!isDestroyed) {
                            res.onSuccess { rec ->
                                toast(getString(R.string.comment_fish_model_import_ok, rec.displayName))
                                refreshUi()
                                onModelsChanged()
                            }.onFailure { err ->
                                toast(getString(R.string.comment_fish_model_import_failed, err.message ?: "error"))
                            }
                        }
                    }
                }
            }
        }
        scrollList.addView(
            customBtn,
            NativeLinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (6 * density).toInt() }
        )
        if (customRecord != null) {
            if (activeModeId != CommentClassifierModelCatalog.CUSTOM_LOCAL_MODEL_ID) {
                scrollList.addView(
                    createTermsActionButton(getString(R.string.comment_fish_model_use_now), filled = false) {
                        selectModelAsActive(CommentClassifierModelCatalog.CUSTOM_LOCAL_MODEL_ID)
                    },
                    NativeLinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (4 * density).toInt() }
                )
            }
            scrollList.addView(
                createTermsActionButton(getString(R.string.comment_fish_model_delete), filled = false) {
                    showCommentModelDeleteConfirmDialog(customRecord.displayName, customRecord.sizeBytes, anchor = null) {
                        store.deleteModel(CommentClassifierModelCatalog.CUSTOM_LOCAL_MODEL_ID)
                        refreshUi()
                        onModelsChanged()
                    }
                },
                NativeLinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (10 * density).toInt() }
            )
        }

        val sortedCatalog = CommentClassifierModelCatalog.sortCatalog(catalogModels)
        val primaryVisible = ArrayList<OfficialCommentModelSpec>(sortedCatalog.size)
        val hiddenOlder = ArrayList<OfficialCommentModelSpec>()
        for (spec in sortedCatalog) {
            val installedId = CommentClassifierModelCatalog.findInstalledIdForSelection(spec.id, installedRecords)
            val isDownloaded = installedId != null
            val isDownloading = spec.id in downloadingProgress
            val isActive = activeModeId == installedId || activeModeId == spec.id || activeModeId == spec.legacyId
            if (spec.isLatestInRepo || isDownloaded || isDownloading || isActive) {
                primaryVisible += spec
            } else {
                hiddenOlder += spec
            }
        }

        // Extra installed records not in remote catalog (e.g. deleted release still cached offline)
        val extraInstalled = installedRecords.values.filter { rec ->
            rec.id != CommentClassifierModelCatalog.CUSTOM_LOCAL_MODEL_ID &&
                sortedCatalog.none { it.id == rec.id || it.legacyId == rec.id }
        }
        for (rec in extraInstalled) {
            val isActive = activeModeId == rec.id
            val statusBadge = if (isActive) {
                getString(R.string.comment_fish_model_in_use)
            } else {
                getString(R.string.comment_fish_model_status_ready)
            }
            scrollList.addView(
                createModalStatusCard().apply {
                    text = "[$statusBadge] ${rec.displayName}\n${rec.versionTag.ifBlank { rec.id }} (${rec.sizeBytes / 1024} KB)"
                },
                NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (6 * density).toInt() }
            )
            if (!isActive) {
                scrollList.addView(
                    createTermsActionButton(getString(R.string.comment_fish_model_use_now), filled = true) {
                        selectModelAsActive(rec.id)
                    },
                    NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (4 * density).toInt() }
                )
            }
            scrollList.addView(
                createTermsActionButton(getString(R.string.comment_fish_model_delete), filled = false) {
                    showCommentModelDeleteConfirmDialog(rec.displayName, rec.sizeBytes, anchor = null) {
                        store.deleteModel(rec.id)
                        refreshUi()
                        onModelsChanged()
                    }
                },
                NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (4 * density).toInt() }
            )
        }

        for (spec in primaryVisible) {
            addOfficialModelRow(spec, installedRecords, deviceBenchmarks, activeModeId)
        }

        if (hiddenOlder.isNotEmpty()) {
            val toggleText = if (showHiddenOldVersions) {
                getString(R.string.comment_fish_model_old_versions_hide, hiddenOlder.size)
            } else {
                getString(R.string.comment_fish_model_old_versions_show, hiddenOlder.size)
            }
            scrollList.addView(
                createTermsActionButton(toggleText, filled = false) {
                    showHiddenOldVersions = !showHiddenOldVersions
                    rebuildModelRows()
                },
                NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (10 * density).toInt() }
            )
            if (showHiddenOldVersions) {
                for (spec in hiddenOlder) {
                    addOfficialModelRow(spec, installedRecords, deviceBenchmarks, activeModeId)
                }
            }
        }
    }

    refreshUi = ::rebuildModelRows
    rebuildModelRows()

    // 每次打开模型管理页时自动从 GitHub Releases 拉取 OjinjinNet 与 MeguvizCAC 全部版本（含新版与历史旧版）
    fishPluginUiExecutor.submit {
        val result = CommentClassifierReleaseClient.fetchAllReleases(cachedCatalog = catalogModels)
        if (result.fromRemote) {
            runCatching { store.saveCachedCatalog(result.models) }
        }
        runOnUiThread {
            if (!isDestroyed && !dialogDismissed) {
                catalogModels = result.models
                syncStatusText = if (result.fromRemote) {
                    getString(R.string.comment_fish_model_catalog_synced, result.models.size)
                } else {
                    val reason = result.failedRepos.values.firstOrNull() ?: "network"
                    getString(R.string.comment_fish_model_catalog_sync_failed, reason)
                }
                refreshUi()
                detailRefreshCallback?.invoke()
            }
        }
    }

    val closeBtn = createTermsActionButton(getString(R.string.dialog_close), filled = false) {
        dialogDismissed = true
        detailRefreshCallback = null
        for (ctrl in activeControls.values) ctrl.cancel()
        dismissWithAnimation(dialog, container) {}
    }
    container.addView(
        closeBtn,
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = (12 * density).toInt() }
    )
    presentModalDialog(
        dialog,
        container,
        anchor,
        onDismissed = {
            dialogDismissed = true
            detailRefreshCallback = null
            for (ctrl in activeControls.values) ctrl.cancel()
            onModelsChanged()
        }
    )
}

private fun MainActivity.startOfficialModelDownload(
    spec: OfficialCommentModelSpec,
    store: CommentClassifierModelStore,
    activeControls: MutableMap<String, CommentModelDownloadControl>,
    downloadingProgress: MutableMap<String, Int>,
    onUpdate: () -> Unit
) {
    if (spec.id in activeControls) return
    val ctrl = CommentModelDownloadControl()
    activeControls[spec.id] = ctrl
    downloadingProgress[spec.id] = 0
    fishPluginUiExecutor.submit {
        var lastPct = -1
        val result = runCatching {
            store.downloadOfficialModel(spec, ctrl) { done, total ->
                val pct = if (total > 0L) ((done * 100L) / total).toInt().coerceIn(0, 100) else 0
                if (pct != lastPct && (pct - lastPct >= 5 || pct == 100)) {
                    lastPct = pct
                    runOnUiThread {
                        if (!isDestroyed && spec.id in activeControls) {
                            downloadingProgress[spec.id] = pct
                            onUpdate()
                        }
                    }
                }
            }
        }
        runOnUiThread {
            activeControls.remove(spec.id)
            downloadingProgress.remove(spec.id)
            if (!isDestroyed) {
                result.onFailure { err ->
                    if (!ctrl.isCancelled()) {
                        toast(getString(R.string.comment_fish_model_download_failed, err.message ?: "error"))
                    }
                }
                onUpdate()
            }
        }
    }
}

private fun MainActivity.resolvePickedDisplayName(uri: android.net.Uri): String? = runCatching {
    contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    }
}.getOrNull() ?: uri.lastPathSegment

private fun MainActivity.formatModelSizeText(sizeBytes: Long): String =
    if (sizeBytes >= 1024L * 1024L) {
        String.format(Locale.US, "%.2f MB", sizeBytes / (1024.0 * 1024.0))
    } else {
        "${(sizeBytes / 1024L).coerceAtLeast(1L)} KB"
    }

private fun MainActivity.createHorizontalProgressStrip(pct: Int, heightDp: Int): View {
    val density = resources.displayMetrics.density
    val clamped = pct.coerceIn(0, 100)
    val radiusPx = (heightDp * density) / 2f
    val trackColor = (getColor(R.color.colorTextGray) and 0x00FFFFFF) or 0x26000000
    val track = NativeLinearLayout(this).apply {
        orientation = NativeLinearLayout.HORIZONTAL
        weightSum = 100f
        background = GradientDrawable().apply {
            cornerRadius = radiusPx
            setColor(trackColor)
        }
    }
    if (clamped > 0) {
        track.addView(
            View(this).apply {
                background = GradientDrawable().apply {
                    cornerRadius = radiusPx
                    setColor(monetColors.primary)
                }
            },
            NativeLinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, clamped.toFloat())
        )
    }
    if (clamped < 100) {
        track.addView(
            View(this),
            NativeLinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, (100 - clamped).toFloat())
        )
    }
    track.layoutParams = NativeLinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        (heightDp * density).toInt()
    )
    return track
}

private fun MainActivity.createCompactBarRow(label: String, pct: Int): View {
    val density = resources.displayMetrics.density
    return NativeLinearLayout(this).apply {
        orientation = NativeLinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(
            NativeTextView(this@createCompactBarRow).apply {
                text = label
                textColor = getColor(R.color.colorTextGray)
                textSize = 11f
            },
            NativeLinearLayout.LayoutParams((54 * density).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        addView(
            createHorizontalProgressStrip(pct, heightDp = 6),
            NativeLinearLayout.LayoutParams(0, (6 * density).toInt(), 1f).apply {
                marginStart = (6 * density).toInt()
            }
        )
    }
}

private fun MainActivity.createDetailMetricRow(label: String, valueText: String, pct: Int?): View {
    val density = resources.displayMetrics.density
    return NativeLinearLayout(this).apply {
        orientation = NativeLinearLayout.VERTICAL
        addView(
            NativeLinearLayout(this@createDetailMetricRow).apply {
                orientation = NativeLinearLayout.HORIZONTAL
                addView(
                    NativeTextView(this@createDetailMetricRow).apply {
                        text = label
                        textColor = getColor(R.color.colorTextDark)
                        textSize = 13f
                    },
                    NativeLinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                )
                addView(
                    NativeTextView(this@createDetailMetricRow).apply {
                        text = valueText
                        textColor = getColor(R.color.colorTextGray)
                        textSize = 13f
                    },
                    NativeLinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
            },
            NativeLinearLayout.LayoutParams(-1, -2)
        )
        if (pct != null) {
            addView(
                createHorizontalProgressStrip(pct, heightDp = 8),
                NativeLinearLayout.LayoutParams(-1, (8 * density).toInt()).apply {
                    topMargin = (4 * density).toInt()
                }
            )
        }
    }
}

private fun MainActivity.formatSpeedValueText(
    profile: CommentModelProfile?,
    deviceBench: CommentModelDeviceBenchmark?,
    fallbackBar: Int?
): String? {
    if (deviceBench != null) {
        val tpsStr = if (deviceBench.throughputPerSec >= 100.0) {
            String.format(Locale.US, "%.0f", deviceBench.throughputPerSec)
        } else {
            String.format(Locale.US, "%.1f", deviceBench.throughputPerSec)
        }
        val msStr = if (deviceBench.avgLatencyMs < 10.0) {
            String.format(Locale.US, "%.1f", deviceBench.avgLatencyMs)
        } else {
            String.format(Locale.US, "%.0f", deviceBench.avgLatencyMs)
        }
        return getString(R.string.comment_fish_model_metric_device_speed, tpsStr, msStr)
    }
    profile?.mflops?.takeIf { it > 0.0 }?.let { ops ->
        val tierRes = when {
            ops <= 50.0 -> R.string.comment_fish_model_speed_fast_ultra
            ops <= 1000.0 -> R.string.comment_fish_model_speed_fast
            ops <= 8000.0 -> R.string.comment_fish_model_speed_medium
            else -> R.string.comment_fish_model_speed_slow
        }
        val opsStr = if (ops >= 100.0) {
            String.format(Locale.US, "%.0f", ops)
        } else {
            String.format(Locale.US, "%.1f", ops)
        }
        return getString(R.string.comment_fish_model_metric_mflops, getString(tierRes), opsStr)
    }
    profile?.throughputPerSec?.takeIf { it > 0.0 }?.let { tps ->
        val num = if (tps >= 100.0) String.format(Locale.US, "%.0f", tps) else String.format(Locale.US, "%.1f", tps)
        return getString(R.string.comment_fish_model_metric_tps, num)
    }
    return fallbackBar?.let { "$it/100" }
}

private fun MainActivity.showCommentModelDetailDialog(
    spec: OfficialCommentModelSpec,
    store: CommentClassifierModelStore,
    isActiveLookup: () -> String,
    downloadingProgress: Map<String, Int>,
    onRegisterRefresh: ((() -> Unit)?) -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onUse: (String) -> Unit,
    onDelete: (String) -> Unit,
    onBenchmarkUpdated: () -> Unit
) {
    val density = resources.displayMetrics.density
    val dialog = Dialog(this).also { installDialogElasticInteraction(it) }
    val container = createModalContainer()
    val profile: CommentModelProfile? = spec.profile
    val displayTitle = profile?.title?.ifBlank { spec.title } ?: spec.title
    val sizeText = formatModelSizeText(spec.sizeBytes)

    container.addView(
        NativeTextView(this).apply {
            text = displayTitle
            textColor = getColor(R.color.colorTextDark)
            textSize = 17f
            setLineSpacing(4 * density, 1f)
        },
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = (4 * density).toInt() }
    )

    val statusSubtitleView = NativeTextView(this).apply {
        textColor = getColor(R.color.colorTextGray)
        textSize = 12f
        setLineSpacing(3 * density, 1f)
    }
    container.addView(
        statusSubtitleView,
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = (10 * density).toInt() }
    )

    val scrollBody = NativeLinearLayout(this).apply {
        orientation = NativeLinearLayout.VERTICAL
    }
    container.addView(
        ScrollView(this).apply { addView(scrollBody, ViewGroup.LayoutParams(-1, -2)) },
        NativeLinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
    )

    val actionsLayout = NativeLinearLayout(this).apply {
        orientation = NativeLinearLayout.VERTICAL
    }
    container.addView(
        actionsLayout,
        NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (10 * density).toInt() }
    )

    var detailClosed = false
    var benchmarking = false

    fun rebuildDetailBody(deviceBench: CommentModelDeviceBenchmark?) {
        scrollBody.removeAllViews()
        val speedBar = profile?.resolvedSpeedBar(deviceBench?.throughputPerSec)
            ?: deviceBench?.let { CommentModelProfile().resolvedSpeedBar(it.throughputPerSec) }
        val speedVal = formatSpeedValueText(profile, deviceBench, speedBar)

        if (profile != null || deviceBench != null) {
            val metricsCard = NativeLinearLayout(this).apply {
                orientation = NativeLinearLayout.VERTICAL
                setPadding((12 * density).toInt(), (10 * density).toInt(), (12 * density).toInt(), (10 * density).toInt())
                background = skinCardBackground(monetColors.surfaceVariant, 14f)
            }
            var hasRow = false
            val catchBar = profile?.resolvedCatchBar()
            val catchVal = profile?.catchRatePct?.let { String.format(Locale.US, "%.1f%%", it) }
                ?: catchBar?.let { "$it/100" }
            if (catchBar != null || catchVal != null) {
                metricsCard.addView(
                    createDetailMetricRow(getString(R.string.comment_fish_model_metric_catch), catchVal.orEmpty(), catchBar),
                    NativeLinearLayout.LayoutParams(-1, -2)
                )
                hasRow = true
            }
            val safeBar = profile?.resolvedSafeBar()
            val fprText = profile?.falsePositivePct?.let {
                val pctStr = String.format(Locale.US, "%.2f%%", it)
                getString(R.string.comment_fish_model_metric_fpr_detail, pctStr)
            } ?: safeBar?.let { "$it/100" }
            if (safeBar != null || fprText != null) {
                metricsCard.addView(
                    createDetailMetricRow(getString(R.string.comment_fish_model_metric_safe), fprText.orEmpty(), safeBar),
                    NativeLinearLayout.LayoutParams(-1, -2).apply { if (hasRow) topMargin = (8 * density).toInt() }
                )
                hasRow = true
            }
            if (speedBar != null || speedVal != null) {
                metricsCard.addView(
                    createDetailMetricRow(getString(R.string.comment_fish_model_metric_speed), speedVal.orEmpty(), speedBar),
                    NativeLinearLayout.LayoutParams(-1, -2).apply { if (hasRow) topMargin = (8 * density).toInt() }
                )
                hasRow = true
            }
            metricsCard.addView(
                createDetailMetricRow(getString(R.string.comment_fish_model_metric_size), sizeText, pct = null),
                NativeLinearLayout.LayoutParams(-1, -2).apply { if (hasRow) topMargin = (8 * density).toInt() }
            )
            scrollBody.addView(metricsCard, NativeLinearLayout.LayoutParams(-1, -2))

            if (profile != null && profile.shortDescription.isNotBlank()) {
                scrollBody.addView(
                    createModalStatusCard().apply { text = profile.shortDescription },
                    NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * density).toInt() }
                )
            }
            val noteParts = listOfNotNull(
                profile?.extraNote?.takeIf { it.isNotBlank() },
                profile?.benchmarkNote?.takeIf { it.isNotBlank() }?.let { getString(R.string.comment_fish_model_benchmark_note, it) }
            )
            if (noteParts.isNotEmpty()) {
                scrollBody.addView(
                    createModalTip(noteParts.joinToString("\n")),
                    NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * density).toInt() }
                )
            }
        } else {
            scrollBody.addView(
                createModalStatusCard().apply {
                    text = "${getString(R.string.comment_fish_model_metric_size)}: $sizeText\n" +
                        "${spec.repo.displayName} ${spec.versionTag} · ${spec.fileName}"
                },
                NativeLinearLayout.LayoutParams(-1, -2)
            )
            scrollBody.addView(
                createModalTip(getString(R.string.comment_fish_model_no_profile)),
                NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * density).toInt() }
            )
        }
    }

    fun rebuildDetailActions() {
        if (detailClosed || isDestroyed) return
        val installedRecords = store.listInstalledRecords().associateBy { it.id }
        val installedId = CommentClassifierModelCatalog.findInstalledIdForSelection(spec.id, installedRecords)
        val installedRecord = installedId?.let { installedRecords[it] }
        val deviceBench = if (installedId != null && installedRecord != null) {
            store.deviceBenchmarkFor(installedId, installedRecord.sha256)
        } else {
            null
        }
        val isDownloaded = installedId != null
        val activeId = isActiveLookup()
        val isActive = isDownloaded && (activeId == installedId || activeId == spec.id || activeId == spec.legacyId)
        val progressPct = downloadingProgress[spec.id]
        val latestBadge = if (spec.isLatestInRepo) " · ${getString(R.string.comment_fish_model_latest_badge)}" else ""
        val statusBadge = when {
            progressPct != null -> getString(R.string.comment_fish_model_downloading, progressPct)
            isActive -> getString(R.string.comment_fish_model_in_use)
            isDownloaded -> getString(R.string.comment_fish_model_status_ready)
            else -> getString(R.string.comment_fish_model_status_missing)
        }
        statusSubtitleView.text = "${spec.repo.displayName} ${spec.versionTag} · $sizeText$latestBadge · [$statusBadge]"
        rebuildDetailBody(deviceBench)

        actionsLayout.removeAllViews()
        when {
            progressPct != null -> {
                actionsLayout.addView(
                    createTermsActionButton(getString(R.string.comment_fish_model_cancel), filled = false) {
                        onCancelDownload()
                    },
                    NativeLinearLayout.LayoutParams(-1, -2)
                )
            }
            isDownloaded -> {
                if (!isActive) {
                    actionsLayout.addView(
                        createTermsActionButton(getString(R.string.comment_fish_model_use_now), filled = true) {
                            onUse(installedId)
                        },
                        NativeLinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (6 * density).toInt() }
                    )
                }
                val benchBtnText = when {
                    benchmarking -> getString(R.string.comment_fish_model_bench_running)
                    deviceBench != null -> getString(R.string.comment_fish_model_bench_rerun)
                    else -> getString(R.string.comment_fish_model_bench_run)
                }
                actionsLayout.addView(
                    createTermsActionButton(benchBtnText, filled = isActive) {
                        if (benchmarking) return@createTermsActionButton
                        benchmarking = true
                        rebuildDetailActions()
                        fishPluginUiExecutor.submit {
                            val outcome = CommentModelLocalBenchmark.runOnDevice(applicationContext, store, installedId)
                            runOnUiThread {
                                benchmarking = false
                                if (!isDestroyed) {
                                    when (outcome) {
                                        is CommentModelLocalBenchmark.LocalBenchmarkOutcome.Success -> onBenchmarkUpdated()
                                        CommentModelLocalBenchmark.LocalBenchmarkOutcome.RuntimePluginRequired ->
                                            toast(getString(R.string.comment_fish_model_bench_need_plugin))
                                        is CommentModelLocalBenchmark.LocalBenchmarkOutcome.Failed ->
                                            toast(getString(R.string.comment_fish_model_bench_failed, outcome.reason))
                                        CommentModelLocalBenchmark.LocalBenchmarkOutcome.ModelNotInstalled -> {}
                                    }
                                    if (!detailClosed) rebuildDetailActions()
                                }
                            }
                        }
                    },
                    NativeLinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (6 * density).toInt() }
                )
                actionsLayout.addView(
                    createTermsActionButton(getString(R.string.comment_fish_model_delete), filled = false) {
                        onDelete(installedId)
                    },
                    NativeLinearLayout.LayoutParams(-1, -2)
                )
            }
            else -> {
                actionsLayout.addView(
                    createTermsActionButton(getString(R.string.comment_fish_model_download), filled = true) {
                        onDownload()
                    },
                    NativeLinearLayout.LayoutParams(-1, -2)
                )
            }
        }
    }

    onRegisterRefresh(::rebuildDetailActions)
    rebuildDetailActions()

    container.addView(
        createTermsActionButton(getString(R.string.dialog_close), filled = false) {
            detailClosed = true
            onRegisterRefresh(null)
            dismissWithAnimation(dialog, container) {}
        },
        NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (6 * density).toInt() }
    )
    presentModalDialog(
        dialog,
        container,
        morphAnchor = null,
        onDismissed = {
            detailClosed = true
            onRegisterRefresh(null)
        }
    )
}

private fun MainActivity.showCommentModelDeleteConfirmDialog(
    displayName: String,
    sizeBytes: Long,
    anchor: View?,
    onConfirm: () -> Unit
) {
    val density = resources.displayMetrics.density
    val dialog = Dialog(this).also { installDialogElasticInteraction(it) }
    val container = createModalContainer()
    val sizeText = formatModelSizeText(sizeBytes)
    container.addView(
        NativeTextView(this).apply {
            text = getString(R.string.comment_fish_model_delete_confirm_title)
            textColor = getColor(R.color.colorTextDark)
            textSize = 17f
            setLineSpacing(4 * density, 1f)
        },
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = (8 * density).toInt() }
    )
    container.addView(
        createModalTip(getString(R.string.comment_fish_model_delete_confirm_message, displayName, sizeText)),
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = (12 * density).toInt() }
    )
    container.addView(
        createTermsActionButton(getString(R.string.comment_fish_model_delete), filled = true) {
            onConfirm()
            dismissWithAnimation(dialog, container) {}
        },
        NativeLinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (6 * density).toInt() }
    )
    container.addView(
        createTermsActionButton(getString(R.string.comment_fish_model_cancel), filled = false) {
            dismissWithAnimation(dialog, container) {}
        },
        NativeLinearLayout.LayoutParams(-1, -2)
    )
    presentModalDialog(dialog, container, anchor)
}

private data class FishChoice(val id: String, val title: String, val tip: String)

private fun MainActivity.showFishChoiceDialog(
    @StringRes titleRes: Int,
    options: List<FishChoice>,
    selectedId: String,
    anchor: View?,
    onSelected: (String) -> Unit
) {
    val density = resources.displayMetrics.density
    val dialog = Dialog(this).also { installDialogElasticInteraction(it) }
    val container = createModalContainer()

    container.addView(
        NativeTextView(this).apply {
            text = getString(titleRes)
            textColor = getColor(R.color.colorTextDark)
            textSize = 17f
            setLineSpacing(4 * density, 1f)
        },
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = (12 * density).toInt() }
    )
    val listLayout = NativeLinearLayout(this).apply {
        orientation = NativeLinearLayout.VERTICAL
    }
    options.forEachIndexed { index, item ->
        listLayout.addView(
            createGitHubMenuRow(
                title = item.title,
                subtitle = item.tip,
                highlight = item.id == selectedId
            ) {
                onSelected(item.id)
                dismissWithAnimation(dialog, container) {}
            },
            NativeLinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { if (index > 0) topMargin = (4 * density).toInt() }
        )
    }
    container.addView(
        ScrollView(this).apply { addView(listLayout, ViewGroup.LayoutParams(-1, -2)) },
        NativeLinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
    )
    val closeRow = NativeLinearLayout(this).apply {
        orientation = NativeLinearLayout.HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
    }
    closeRow.addView(
        NativeTextView(this).apply {
            text = getString(R.string.dialog_close)
            textColor = getColor(R.color.colorTextGray)
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding((20 * density).toInt(), (11 * density).toInt(), (20 * density).toInt(), (11 * density).toInt())
            background = selfRippleBackground(14f)
            isClickable = true
            isFocusable = true
            setOnClickListener { dismissWithAnimation(dialog, container) {} }
        }
    )
    container.addView(
        closeRow,
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = (14 * density).toInt() }
    )
    presentModalDialog(dialog, container, anchor)
}
