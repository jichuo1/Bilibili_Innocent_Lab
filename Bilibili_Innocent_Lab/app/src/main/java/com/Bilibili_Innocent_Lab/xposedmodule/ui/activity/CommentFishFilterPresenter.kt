// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.app.Dialog
import android.graphics.Typeface
import io.github.jichuo1.meguviz.drawable.android.RecipeDrawable
import io.github.jichuo1.meguviz.drawable.model.DrawingRecipe
import io.github.jichuo1.meguviz.drawable.model.FillSpec
import io.github.jichuo1.meguviz.drawable.model.Length
import io.github.jichuo1.meguviz.drawable.model.ShapeSpec
import android.provider.OpenableColumns
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import androidx.annotation.StringRes
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.BuiltInCommentRule
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FishScorePolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.OjinjinEngineMode
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentClassifierModelCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentModelProfile
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentPageContextTracker
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.InstalledCommentModelRecord
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.OfficialCommentModelSpec
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostReceiptClient
import java.util.Locale
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginStatusSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiChangeBus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiState
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiStatus
import java.io.Closeable
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.CommentClassifierModelStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.CommentClassifierReleaseClient
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.CommentModelDeviceBenchmark
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.CommentModelDownloadControl
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.CommentModelLocalBenchmark
import com.Bilibili_Innocent_Lab.xposedmodule.settings.prefs
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.SettingsCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.ui.meguviz.LinearSettingsScope
import com.Bilibili_Innocent_Lab.xposedmodule.ui.widget.MaxHeightScrollView
import io.github.jichuo1.meguviz.android.extensions.textColor
import io.github.jichuo1.meguviz.android.extensions.toast
import android.widget.LinearLayout as NativeLinearLayout
import android.widget.TextView as NativeTextView

private val fishPluginUiExecutor = ShutdownSafeExecutor("bil-fish-plugin-ui")
private val fishMethodUiExecutor = ShutdownSafeExecutor("bil-fish-method-ui")
private val commentPromoTipGenerations = WeakHashMap<View, AtomicLong>()

private fun promoTipGeneration(view: View): AtomicLong = synchronized(commentPromoTipGenerations) {
    commentPromoTipGenerations.getOrPut(view) { AtomicLong(0L) }
}

/**
 * 「屏蔽 AI 评论与回复」及其判定方式、敏感度、自定义词和保护设置。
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
        materialSwitch(key = "CommentFishFilterPresenter:promo-enabled",
            lparams = params(widthMatchParent = true) {
                topMargin = 12.dp
                bottomMargin = 5.dp
            }
        ) {
            bindFavoriteSwitch(this, FeaturePreferences.COMMENT_PROMO_FILTER_ENABLED, directToggle = true)
            text = stringResource(R.string.comment_promo_filter)
            isAllCaps = false
            textColor = colorResource(R.color.colorTextGray)
            textSize = 15f
            isChecked = commentPromoFilterEnabled
            setOnCheckedChangeListener { button, checked ->
                applyModeledToggle(FeaturePreferences.COMMENT_PROMO_FILTER_ENABLED, checked, button)
            }
        }
        textView(key = "CommentFishFilterPresenter:promo-tip", lparams = params(widthMatchParent = true)) {
            alpha = 0.6f
            setLineSpacing(6f, 1f)
            text = stringResource(R.string.comment_promo_filter_tip)
            textColor = colorResource(R.color.colorTextDark)
            textSize = 12f
            commentPromoTipView = this
            val tipView = this
            val observerAdded = AtomicBoolean(false)
            val observing = AtomicBoolean(false)
            var changeSubscription: Closeable? = null
            var lastSeenRevision = -1L

            fun stopTipObserving() {
                observing.set(false)
                promoTipGeneration(tipView).incrementAndGet()
                changeSubscription?.close()
                changeSubscription = null
            }

            fun startTipObserving() {
                if (!tipView.isAttachedToWindow || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
                if (!observing.compareAndSet(false, true)) return
                lastSeenRevision = MediaPluginUiChangeBus.currentRevision(OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID)
                changeSubscription?.close()
                changeSubscription = MediaPluginUiChangeBus.subscribe(OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID) {
                    if (observing.get() && tipView.isAttachedToWindow && !isDestroyed) {
                        lastSeenRevision = MediaPluginUiChangeBus.currentRevision(OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID)
                        refreshCommentPromoTip(tipView)
                    }
                }
                refreshCommentPromoTip(tipView)
            }

            val tipLifecycleObserver = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> startTipObserving()
                    Lifecycle.Event.ON_RESUME -> {
                        if (observing.get() && tipView.isAttachedToWindow && !isDestroyed) {
                            val currentRevision = MediaPluginUiChangeBus.currentRevision(OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID)
                            if (currentRevision != lastSeenRevision) {
                                lastSeenRevision = currentRevision
                                refreshCommentPromoTip(tipView)
                            }
                        }
                    }
                    Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> stopTipObserving()
                    else -> Unit
                }
            }

            fun attachTipObserver() {
                if (observerAdded.compareAndSet(false, true)) {
                    lifecycle.addObserver(tipLifecycleObserver)
                }
                startTipObserving()
            }

            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) {
                    attachTipObserver()
                }

                override fun onViewDetachedFromWindow(view: View) {
                    stopTipObserving()
                    if (observerAdded.compareAndSet(true, false)) {
                        lifecycle.removeObserver(tipLifecycleObserver)
                    }
                }
            })
            if (isAttachedToWindow) {
                attachTipObserver()
            }
        }
        textViewAction(
            key = "CommentFishFilterPresenter:detection-method",
            lparams = params(widthMatchParent = true),
            init = {
                id = R.id.comment_fish_method_entry
                commentFishMethodEntryView = this
                bindSettingDestination(this, FeaturePreferences.COMMENT_FISH_ENGINE_MODE)
                bindSettingDestination(this, FeaturePreferences.COMMENT_FISH_BUILT_IN_RULE)
                textColor = colorResource(R.color.colorTextGray)
                textSize = 15f
                setLineSpacing(5f, 1f)
                setPadding(12.dp, 10.dp, 12.dp, 10.dp)
                background = selfRippleBackground(10f)
                isClickable = true
                isFocusable = true
                refreshFishMethodEntry(this)
                addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(view: View) {
                        refreshFishMethodEntry(view as NativeTextView)
                    }

                    override fun onViewDetachedFromWindow(view: View) = Unit
                })
            }
        ) { ref, anchor ->
            val token = ref.token()
            showCommentFishDetectionMethodDialog(anchor) {
                if (token.isCurrent()) refreshFishMethodEntry(ref.get())
            }
        }
        fishSettingRow(
            this, "CommentFishFilterPresenter:sensitivity", FeaturePreferences.COMMENT_FISH_SENSITIVITY,
            initialValue = commentFishSensitivity,
            summary = { commentFishSensitivitySummaryText(it) },
            mirror = { commentFishSensitivity = it }
        ) { anchor, onSaved ->
            showCommentFishSensitivityDialog(anchor, onSaved)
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
            bindSettingDependency(this, SettingsCatalog.ID_COMMENT_FISH_STRONG_MODE)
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
    }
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

private data class FishModelInventory(
    val records: Map<String, InstalledCommentModelRecord>,
    val catalog: List<OfficialCommentModelSpec>
) {
    fun resolve(modeId: String) = CommentClassifierModelCatalog.resolveSelectionToInstalled(
        OjinjinEngineMode.fromId(modeId), records, catalog
    )

    fun activeModelIds(modeId: String): Set<String> =
        resolve(modeId).takeIf { it.isReady }?.modelMappings?.values?.toSet().orEmpty()
}

private fun readFishModelInventory(store: CommentClassifierModelStore) = FishModelInventory(
    store.listInstalledRecords().associateBy { it.id },
    store.loadCachedCatalog()
)

internal fun MainActivity.refreshFishMethodEntry(row: NativeTextView? = null) {
    val mode = OjinjinEngineMode.fromId(commentFishEngineMode)
    val rule = BuiltInCommentRule.fromId(commentFishBuiltInRule)
    val title = getString(R.string.comment_fish_method)
    fun summary(label: String) = title + "\n" + getString(R.string.comment_fish_method_preferred, label)
    if (mode == OjinjinEngineMode.RULES_ONLY) {
        row?.text = summary(commentFishBuiltInRuleLabel(rule))
        if (settingDependencies.updateUnavailableFishMode(null)) refreshSettingAvailability()
        refreshCommentPromoTip()
        return
    }
    if (row != null && !row.isAttachedToWindow) {
        row.text = title
        return
    }
    val store = CommentClassifierModelStore.fromContext(applicationContext)
    fishMethodUiExecutor.submit {
        val inventory = readFishModelInventory(store)
        runOnUiThread {
            if (isDestroyed || commentFishEngineMode != mode.id || commentFishBuiltInRule != rule.id) return@runOnUiThread
            val plan = inventory.resolve(mode.id)
            if (settingDependencies.updateUnavailableFishMode(if (plan.isReady) null else mode.id)) refreshSettingAvailability()
            if (row != null && row.isAttachedToWindow) {
                val label = when {
                    !plan.isReady -> commentFishBuiltInRuleLabel(rule)
                    mode == OjinjinEngineMode.CASCADE -> getString(R.string.comment_fish_engine_mode_cascade)
                    else -> plan.modelMappings.values.singleOrNull()?.let(inventory.records::get)?.displayName
                        ?: mode.id
                }
                row.text = if (plan.isReady) summary(label) else
                    title + "\n" + getString(R.string.comment_fish_method_summary_fallback, label)
            }
            refreshCommentPromoTip()
        }
    }
}

internal fun MainActivity.inspectCommentPromoReadinessAsync(
    onResult: (CommentPromoReadiness) -> Unit
) {
    val appContext = applicationContext
    val store = CommentClassifierModelStore.fromContext(appContext)
    fishMethodUiExecutor.submit {
        val inventory = runCatching { readFishModelInventory(store) }
            .getOrElse { FishModelInventory(emptyMap(), emptyList()) }
        val pluginSnapshot = runCatching {
            MediaPluginUiStatus.inspect(appContext, OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID)
        }.getOrNull()
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            onResult(
                CommentPromoReadinessEvaluator.evaluate(
                    selectedEngineModeId = commentFishEngineMode,
                    records = inventory.records,
                    catalog = inventory.catalog,
                    pluginSnapshot = pluginSnapshot
                )
            )
        }
    }
}

internal fun MainActivity.refreshCommentPromoTip(targetView: NativeTextView? = commentPromoTipView) {
    val tipView = targetView ?: commentPromoTipView ?: return
    if (isDestroyed || !tipView.isAttachedToWindow) return
    val genCounter = promoTipGeneration(tipView)
    val gen = genCounter.incrementAndGet()
    commentPromoRefreshGen = gen.toInt()
    val appContext = applicationContext
    val store = CommentClassifierModelStore.fromContext(appContext)
    fishMethodUiExecutor.submit {
        val inventory = runCatching { readFishModelInventory(store) }
            .getOrElse { FishModelInventory(emptyMap(), emptyList()) }
        val localSnapshot = runCatching {
            MediaPluginUiStatus.inspect(appContext, OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID)
        }.getOrNull()
        runOnUiThread {
            if (isDestroyed || gen != genCounter.get() || !tipView.isAttachedToWindow) return@runOnUiThread
            if (localSnapshot?.isTransientError == true) {
                if (commentPromoFilterEnabled) {
                    tipView.text = formatFishPluginStatus(localSnapshot)
                    tipView.textColor = getColor(R.color.colorTextDark)
                    tipView.alpha = 0.72f
                } else {
                    tipView.text = getString(R.string.comment_promo_filter_tip)
                    tipView.textColor = getColor(R.color.colorTextDark)
                    tipView.alpha = 0.6f
                }
                return@runOnUiThread
            }
            val localReadiness = CommentPromoReadinessEvaluator.evaluate(
                selectedEngineModeId = commentFishEngineMode,
                records = inventory.records,
                catalog = inventory.catalog,
                pluginSnapshot = localSnapshot
            )
            renderCommentPromoTip(tipView, localReadiness)
            if (!localReadiness.pluginUsable) return@runOnUiThread
            HostReceiptClient.queryPluginDiagnostics(appContext, allowWake = false) { diagnosticsSnapshot ->
                if (diagnosticsSnapshot == null || isDestroyed || gen != genCounter.get()) return@queryPluginDiagnostics
                fishMethodUiExecutor.submit {
                    val runtimeSnapshot = runCatching {
                        MediaPluginUiStatus.inspect(
                            context = appContext,
                            pluginId = OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID,
                            diagnosticsSnapshot = diagnosticsSnapshot
                        )
                    }.getOrNull() ?: return@submit
                    runOnUiThread {
                        if (isDestroyed || gen != genCounter.get() || !tipView.isAttachedToWindow) return@runOnUiThread
                        if (runtimeSnapshot.isTransientError) return@runOnUiThread
                        val runtimeReadiness = CommentPromoReadinessEvaluator.evaluate(
                            selectedEngineModeId = commentFishEngineMode,
                            records = inventory.records,
                            catalog = inventory.catalog,
                            pluginSnapshot = runtimeSnapshot
                        )
                        renderCommentPromoTip(tipView, runtimeReadiness)
                    }
                }
            }
        }
    }
}

private fun MainActivity.commentPromoModelLabel(readiness: CommentPromoReadiness): String {
    val name = readiness.selectedModelName?.takeIf(String::isNotBlank)
    if (name != null) return name
    return if (OjinjinEngineMode.fromId(commentFishEngineMode) == OjinjinEngineMode.CASCADE) {
        getString(R.string.comment_fish_engine_mode_cascade)
    } else {
        commentFishEngineMode
    }
}

private fun MainActivity.formatCommentPromoIssueReason(readiness: CommentPromoReadiness): String {
    val transient = readiness.pluginSnapshot?.takeIf { it.isTransientError }
    if (transient != null) return formatFishPluginStatus(transient)
    return when (readiness.status) {
        CommentPromoReadinessStatus.READY ->
            getString(R.string.comment_promo_filter_tip_ready, commentPromoModelLabel(readiness))
        CommentPromoReadinessStatus.READY_RESTART_REQUIRED ->
            getString(R.string.comment_promo_filter_tip_restart_required, commentPromoModelLabel(readiness))
        CommentPromoReadinessStatus.RULES_ONLY_UNSUPPORTED ->
            getString(R.string.comment_promo_filter_tip_rules_unsupported)
        CommentPromoReadinessStatus.MODEL_UNSUPPORTED ->
            getString(R.string.comment_promo_filter_tip_model_unsupported, commentPromoModelLabel(readiness))
        CommentPromoReadinessStatus.MODEL_MISSING ->
            getString(R.string.comment_promo_filter_tip_model_missing, commentPromoModelLabel(readiness))
        CommentPromoReadinessStatus.PLUGIN_UNAVAILABLE -> {
            val detail = readiness.pluginSnapshot?.let(::formatFishPluginStatus)
                ?: getString(R.string.comment_fish_method_runtime_missing)
            getString(R.string.comment_promo_filter_tip_plugin_needed, detail)
        }
    }
}

private fun MainActivity.renderCommentPromoTip(tipView: NativeTextView, readiness: CommentPromoReadiness) {
    if (!commentPromoFilterEnabled) {
        tipView.text = if (readiness.isEffective) {
            getString(R.string.comment_promo_filter_tip_off_cac_ready, commentPromoModelLabel(readiness))
        } else {
            getString(R.string.comment_promo_filter_tip)
        }
        tipView.textColor = getColor(R.color.colorTextDark)
        tipView.alpha = 0.6f
        return
    }
    val transient = readiness.pluginSnapshot?.takeIf { it.isTransientError }
    if (transient != null) {
        tipView.text = formatFishPluginStatus(transient)
        tipView.textColor = getColor(R.color.colorTextDark)
        tipView.alpha = 0.72f
        return
    }
    tipView.text = formatCommentPromoIssueReason(readiness)
    if (readiness.isEffective) {
        tipView.textColor = getColor(R.color.colorTextDark)
        tipView.alpha = 0.72f
    } else {
        tipView.textColor = monetColors.primary
        tipView.alpha = 0.92f
    }
}

internal fun MainActivity.showCommentPromoModelGuideDialog(
    anchor: View? = null,
    initialReadiness: CommentPromoReadiness,
    onCommitEnable: () -> Unit
) {
    val density = resources.displayMetrics.density
    fun dp(value: Int) = (value * density).toInt()
    val dialog = Dialog(this).also { installDialogElasticInteraction(it) }
    val container = createModalContainer()
    var guideDismissed = false
    var currentReadiness = initialReadiness

    container.addView(NativeTextView(this).apply {
        text = getString(R.string.comment_promo_guide_title)
        textColor = getColor(R.color.colorTextDark)
        textSize = 19f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        ViewCompat.setAccessibilityHeading(this, true)
    })

    val messageView = createModalTip("").apply {
        textColor = getColor(R.color.colorTextDark)
        textSize = 14f
        setLineSpacing(5 * density, 1f)
    }
    container.addView(
        MaxHeightScrollView(this, modalScrollMaxHeight(300, 0.45f)).apply {
            addView(messageView, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        },
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dp(12)
            bottomMargin = dp(14)
        }
    )

    val actionsBox = NativeLinearLayout(this).apply {
        orientation = NativeLinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
    }
    container.addView(
        actionsBox,
        NativeLinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    )

    lateinit var renderGuideState: (CommentPromoReadiness) -> Unit
    fun recheckAndRefreshGuide() {
        refreshFishMethodEntry(commentFishMethodEntryView)
        inspectCommentPromoReadinessAsync { next ->
            if (guideDismissed || isFinishing || isDestroyed || !dialog.isShowing) return@inspectCommentPromoReadinessAsync
            if (next.isEffective) {
                guideDismissed = true
                dismissWithAnimation(dialog, container) { onCommitEnable() }
            } else {
                renderGuideState(next)
            }
        }
    }

    renderGuideState = { readiness ->
        currentReadiness = readiness
        messageView.text = getString(
            R.string.comment_promo_guide_message,
            formatCommentPromoIssueReason(readiness)
        )
        actionsBox.removeAllViews()
        lateinit var primaryButton: View
        if (readiness.canPickInstalledCac) {
            primaryButton = createTermsActionButton(
                getString(R.string.comment_promo_guide_choose_cac),
                filled = true
            ) {
                if (guideDismissed || !dialog.isShowing) return@createTermsActionButton
                val cover = modalSurfaceBounds(dialog, container)
                showCommentFishDetectionMethodDialog(
                    anchor = primaryButton,
                    coverBounds = cover
                ) {
                    recheckAndRefreshGuide()
                }
            }
        } else {
            primaryButton = createTermsActionButton(
                getString(R.string.comment_promo_guide_manage_models),
                filled = true
            ) {
                if (guideDismissed || !dialog.isShowing) return@createTermsActionButton
                val cover = modalSurfaceBounds(dialog, container)
                showCommentClassifierModelsDialog(
                    anchor = primaryButton,
                    coverBounds = cover
                ) {
                    recheckAndRefreshGuide()
                }
            }
        }
        actionsBox.addView(
            primaryButton,
            NativeLinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        val enableAnywayButton = createTermsActionButton(
            getString(R.string.comment_promo_guide_enable_anyway),
            filled = false
        ) {
            if (guideDismissed) return@createTermsActionButton
            guideDismissed = true
            dismissWithAnimation(dialog, container) { onCommitEnable() }
        }
        actionsBox.addView(
            enableAnywayButton,
            NativeLinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(8) }
        )
        val cancelButton = createTermsActionButton(getString(R.string.dialog_cancel), filled = false) {
            if (guideDismissed) return@createTermsActionButton
            guideDismissed = true
            dismissWithAnimation(dialog, container) {}
        }
        actionsBox.addView(
            cancelButton,
            NativeLinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(8) }
        )
        if (dialog.isShowing) {
            styleModalSkinControls(actionsBox)
            notifyModalSkinPositionChanged()
        }
    }

    renderGuideState(currentReadiness)
    presentModalDialog(
        dialog = dialog,
        container = container,
        morphAnchor = anchor,
        onDismissed = { guideDismissed = true }
    )
}

private fun MainActivity.saveFishDetectionMethod(choice: FishDetectionMethod): Boolean {
    val engineMode = when (choice) {
        is FishDetectionMethod.Rule -> OjinjinEngineMode.RULES_ONLY.id
        is FishDetectionMethod.Model -> choice.modelId
    }
    return runCatching {
        prefs().edit {
            if (choice is FishDetectionMethod.Rule) {
                putString(FeaturePreferences.COMMENT_FISH_BUILT_IN_RULE, choice.rule.id)
            }
            putString(FeaturePreferences.COMMENT_FISH_ENGINE_MODE, engineMode)
        }
        if (choice is FishDetectionMethod.Rule) commentFishBuiltInRule = choice.rule.id
        commentFishEngineMode = engineMode
    }.onFailure {
        Log.e("BilibiliInnocentLab", "write comment detection method failed", it)
        toast(getString(R.string.comment_fish_method_save_failed))
    }.isSuccess
}

private fun MainActivity.formatFishPluginStatus(snapshot: MediaPluginStatusSnapshot): String {
    if (snapshot.isTransientError) {
        return getString(R.string.player_plugin_status_check_failed, snapshot.inspectError ?: "UNKNOWN")
    }
    val versionSuffix = snapshot.versionName?.takeIf(String::isNotBlank)?.let { " ($it)" }.orEmpty()
    return when (snapshot.state) {
        MediaPluginUiState.READY -> getString(R.string.comment_fish_method_runtime_ready, versionSuffix)
        MediaPluginUiState.INSTALLED_RESTART_REQUIRED ->
            getString(R.string.comment_fish_plugin_restart_required, versionSuffix)
        MediaPluginUiState.DISABLED -> getString(R.string.comment_fish_method_runtime_disabled, versionSuffix)
        MediaPluginUiState.ABI_UNSUPPORTED ->
            getString(R.string.comment_fish_method_runtime_abi, snapshot.runtimeAbi ?: "unknown")
        MediaPluginUiState.QUARANTINED ->
            getString(R.string.comment_fish_method_runtime_quarantined, snapshot.quarantineReason?.name ?: "UNKNOWN")
        MediaPluginUiState.NOT_INSTALLED -> getString(R.string.comment_fish_method_runtime_missing)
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

private sealed interface FishDetectionMethod {
    data class Rule(val rule: BuiltInCommentRule) : FishDetectionMethod
    data class Model(val modelId: String) : FishDetectionMethod
}

internal fun MainActivity.showCommentFishDetectionMethodDialog(
    anchor: View? = null,
    coverBounds: SettingsBackupMotionRect? = null,
    onMethodChanged: () -> Unit = {}
) {
    val previousDialog = activeConfirmDialog
    val store = CommentClassifierModelStore.fromContext(applicationContext)
    fishMethodUiExecutor.submit {
        val inventory = readFishModelInventory(store)
        runOnUiThread {
            if (isFinishing || isDestroyed || !updateUiResumed ||
                (anchor != null && (!anchor.isAttachedToWindow || !anchor.isShown)) ||
                (activeConfirmDialog != null && activeConfirmDialog !== previousDialog)
            ) return@runOnUiThread
            presentFishDetectionMethods(anchor, coverBounds, onMethodChanged, store, inventory)
        }
    }
}

private fun MainActivity.presentFishDetectionMethods(
    anchor: View?,
    coverBounds: SettingsBackupMotionRect?,
    onMethodChanged: () -> Unit,
    store: CommentClassifierModelStore,
    initialInventory: FishModelInventory
) {
    val density = resources.displayMetrics.density
    val dialog = Dialog(this).also { installDialogElasticInteraction(it) }
    val container = createModalContainer().apply { id = R.id.comment_fish_method_panel }

    fun rowParams(topDp: Int = 0) = NativeLinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = (topDp * density).toInt() }

    container.addView(NativeTextView(this).apply {
        text = getString(R.string.comment_fish_method)
        textSize = 18f
        typeface = Typeface.DEFAULT_BOLD
        textColor = getColor(R.color.colorTextGray)
        ViewCompat.setAccessibilityHeading(this, true)
    }, rowParams())
    val status = createModalTip(getString(R.string.comment_fish_method_loading))
    container.addView(status, rowParams(6))

    val options = NativeLinearLayout(this).apply {
        orientation = NativeLinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
    }
    container.addView(MaxHeightScrollView(this, modalScrollMaxHeight(440, 0.50f)).apply {
        clipToPadding = false
        addView(options, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }, rowParams(8))

    fun render(inventory: FishModelInventory) {
        options.removeAllViews()
        val mode = OjinjinEngineMode.fromId(commentFishEngineMode)
        val fallback = BuiltInCommentRule.fromId(commentFishBuiltInRule)
        val selection = inventory.resolve(mode.id)
        val fallbackMode = mode.id.takeIf { mode != OjinjinEngineMode.RULES_ONLY && !selection.isReady }
        if (settingDependencies.updateUnavailableFishMode(fallbackMode)) refreshSettingAvailability()
        val selected: FishDetectionMethod = if (selection.isReady) {
            FishDetectionMethod.Model(
                if (mode == OjinjinEngineMode.CASCADE) mode.id
                else selection.modelMappings.values.first()
            )
        } else FishDetectionMethod.Rule(fallback)
        val baseStatus = getString(when {
            mode == OjinjinEngineMode.RULES_ONLY -> R.string.comment_fish_method_single
            selection.isReady -> R.string.comment_fish_method_model_fallback
            else -> R.string.comment_fish_method_missing_fallback
        })
        status.text = if (commentPromoFilterEnabled) {
            "$baseStatus\n${getString(R.string.comment_fish_method_promo_note)}"
        } else {
            baseStatus
        }
        fun addChoice(method: FishDetectionMethod, label: String, description: String) {
            val checked = method == selected
            val alreadyConfigured = checked && (method is FishDetectionMethod.Model ||
                mode == OjinjinEngineMode.RULES_ONLY)
            val stateLabel = when {
                alreadyConfigured -> getString(R.string.comment_fish_method_selected)
                checked -> getString(R.string.comment_fish_method_fallback_badge)
                else -> null
            }
            val detail = if (stateLabel == null) description else "$stateLabel · $description"
            val row = createGitHubMenuRow(label, detail, checked) {
                if (!dialog.isShowing || alreadyConfigured) return@createGitHubMenuRow
                if (saveFishDetectionMethod(method)) {
                    dismissWithAnimation(dialog, container, onMethodChanged)
                }
            }.apply {
                id = R.id.comment_fish_method_option
                isSelected = checked
                if (stateLabel != null) ViewCompat.setStateDescription(this, stateLabel)
            }
            options.addView(row, rowParams(4))
        }
        for (rule in BuiltInCommentRule.entries) {
            addChoice(FishDetectionMethod.Rule(rule), commentFishBuiltInRuleLabel(rule), getString(when (rule) {
                BuiltInCommentRule.LEGACY -> R.string.comment_fish_built_in_legacy_tip
                BuiltInCommentRule.OJINJIN -> R.string.comment_fish_method_ojinjin_rule_tip
            }))
        }
        for (record in inventory.records.values) {
            val promoTag = if (CommentPageContextTracker.supportsPromoForRecord(record)) {
                getString(R.string.comment_fish_model_promo_badge)
            } else {
                null
            }
            val description = listOf(
                record.versionTag.takeIf(String::isNotBlank),
                formatModelSizeText(record.sizeBytes),
                promoTag
            ).filterNotNull().joinToString(" · ")
            addChoice(FishDetectionMethod.Model(record.id), record.displayName, description)
        }
        if (inventory.resolve(OjinjinEngineMode.CASCADE.id).isReady) {
            addChoice(FishDetectionMethod.Model(OjinjinEngineMode.CASCADE.id),
                getString(R.string.comment_fish_engine_mode_cascade),
                getString(R.string.comment_fish_method_cascade_ready))
        }
        if (dialog.isShowing) {
            styleModalSkinControls(options)
            notifyModalSkinPositionChanged()
        }
    }

    fun refresh() {
        fishMethodUiExecutor.submit {
            val inventory = readFishModelInventory(store)
            runOnUiThread {
                if (dialog.isShowing && !isFinishing && !isDestroyed) render(inventory)
            }
        }
    }

    val more = createTermsActionButton(getString(R.string.comment_fish_method_more), filled = true) {
        if (!dialog.isShowing) return@createTermsActionButton
        val cover = modalSurfaceBounds(dialog, container) ?: return@createTermsActionButton
        showCommentClassifierModelsDialog(
            anchor = container.findViewById(R.id.comment_fish_method_more),
            coverBounds = cover
        ) {
            refresh()
            onMethodChanged()
        }
    }.apply { id = R.id.comment_fish_method_more }
    container.addView(more, rowParams(12))
    container.addView(createTermsActionButton(getString(R.string.dialog_close), filled = false) {
        dismissWithAnimation(dialog, container) {}
    }, rowParams(6))
    // Lumen captures the destination title baseline before the first frame. Populate the
    // centered wrap-content panel before it is measured, just as on subsequent close.
    render(initialInventory)
    presentModalDialog(dialog, container, anchor, coverBounds = coverBounds)
}

/** 按需下载 OjinjinNet / MeguvizCAC 全版本官方模型与导入本地 `.zip` 的管理面板。 */
internal fun MainActivity.showCommentClassifierModelsDialog(
    anchor: View? = null,
    coverBounds: SettingsBackupMotionRect? = null,
    onModelsChanged: () -> Unit
) {
    val density = resources.displayMetrics.density
    val dialog = Dialog(this).also { installDialogElasticInteraction(it) }
    val container = createModalContainer().apply { id = R.id.comment_fish_model_download_panel }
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
        createModalTip(getString(R.string.comment_fish_method_download_tip)),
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
        clipChildren = false
        clipToPadding = false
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
    val pluginStatusGeneration = AtomicLong(0L)
    var pluginChangeSubscription: Closeable? = null
    val pluginStatus = createModalStatusCard().apply {
        text = getString(R.string.comment_fish_plugin_checking)
    }
    fun refreshPluginStatus() {
        if (dialogDismissed || isDestroyed) return
        val token = pluginStatusGeneration.incrementAndGet()
        MediaPluginUiStatus.inspectAsync(applicationContext, OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID) { snapshot ->
            runOnUiThread {
                if (!isDestroyed && !dialogDismissed && token == pluginStatusGeneration.get() && pluginStatus.isAttachedToWindow) {
                    pluginStatus.text = formatFishPluginStatus(snapshot)
                }
            }
        }
    }
    fun cleanupPluginObserver() {
        pluginStatusGeneration.incrementAndGet()
        pluginChangeSubscription?.close()
        pluginChangeSubscription = null
    }
    val managePlugin = createTermsActionButton(getString(R.string.comment_fish_plugin_manager), filled = false) {
        val cover = modalSurfaceBounds(dialog, container) ?: return@createTermsActionButton
        val sourceView = container.findViewById<View>(R.id.comment_fish_model_runtime_action)
        openPluginQuickPanel(
            highlightPluginId = OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID,
            morphAnchorBounds = sourceView?.let(::modalAnchorBounds),
            coverBounds = cover,
            onDismissed = ::refreshPluginStatus,
            recoilAnchor = sourceView
        )
    }.apply { id = R.id.comment_fish_model_runtime_action }

    fun triggerFullUiRefresh() {
        refreshUi()
        detailRefreshCallback?.invoke()
    }

    fun startDownloadFromManager(spec: OfficialCommentModelSpec) {
        startOfficialModelDownload(spec, store, activeControls, downloadingProgress, isDismissed = { dialogDismissed }) {
            triggerFullUiRefresh()
            onModelsChanged()
        }
        triggerFullUiRefresh()
    }

    fun deleteInstalledWithConfirm(modelId: String, title: String, sizeBytes: Long, source: View) {
        val cover = modalSurfaceBounds(dialog, container) ?: return
        showCommentModelDeleteConfirmDialog(title, sizeBytes, anchor = source, coverBounds = cover) {
            store.deleteModel(modelId)
            triggerFullUiRefresh()
            onModelsChanged()
        }
    }

    fun deleteAction(modelId: String, title: String, sizeBytes: Long): View {
        lateinit var button: View
        button = createTermsActionButton(getString(R.string.comment_fish_model_delete), filled = false) {
            deleteInstalledWithConfirm(modelId, title, sizeBytes, button)
        }
        return button
    }

    fun addOfficialModelRow(
        spec: OfficialCommentModelSpec,
        installedRecords: Map<String, InstalledCommentModelRecord>,
        deviceBenchmarks: Map<String, CommentModelDeviceBenchmark>,
        activeModelIds: Set<String>
    ) {
        val installedId = CommentClassifierModelCatalog.findInstalledIdForSelection(spec.id, installedRecords)
        val installedRecord = installedId?.let { installedRecords[it] }
        val deviceBench = if (installedId != null && installedRecord != null) {
            deviceBenchmarks[installedId]?.takeIf { it.sha256.equals(installedRecord.sha256, ignoreCase = true) }
        } else {
            null
        }
        val isDownloaded = installedId != null
        val isActive = installedId != null && installedId in activeModelIds
        val progressPct = downloadingProgress[spec.id]
        val latestBadge = if (spec.isLatestInRepo) "[${getString(R.string.comment_fish_model_latest_badge)}] " else ""
        val statusBadge = when {
            progressPct != null -> getString(R.string.comment_fish_model_downloading, progressPct)
            isActive -> getString(R.string.comment_fish_method_model_selected)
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
            setOnClickListener { source ->
                val cover = modalSurfaceBounds(dialog, container) ?: return@setOnClickListener
                showCommentModelDetailDialog(
                    spec = spec,
                    store = store,
                    isActiveLookup = { modelId, records ->
                        modelId in FishModelInventory(records, catalogModels).activeModelIds(commentFishEngineMode)
                    },
                    downloadingProgress = downloadingProgress,
                    onRegisterRefresh = { next, expected ->
                        if (next != null) {
                            detailRefreshCallback = next
                        } else if (expected == null || detailRefreshCallback === expected) {
                            detailRefreshCallback = null
                        }
                    },
                    onDownload = { startDownloadFromManager(spec) },
                    onCancelDownload = { activeControls[spec.id]?.cancel() },
                    onDelete = { targetId ->
                        store.deleteModel(targetId)
                        triggerFullUiRefresh()
                        onModelsChanged()
                    },
                    onBenchmarkUpdated = { refreshUi() },
                    anchor = source,
                    coverBounds = cover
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
                val promoTag = if (CommentPageContextTracker.supportsPromoForSpec(spec)) {
                    " · ${getString(R.string.comment_fish_model_promo_badge)}"
                } else {
                    ""
                }
                text = "$sizeText · ${spec.versionTag}$promoTag · ${getString(R.string.comment_fish_model_tap_detail)}"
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
        val activeModelIds = FishModelInventory(installedRecords, catalogModels).activeModelIds(commentFishEngineMode)
        scrollList.addView(pluginStatus, NativeLinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (6 * density).toInt() })
        scrollList.addView(managePlugin, NativeLinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (12 * density).toInt() })

        // Custom local .zip card
        val customCard = createModalStatusCard().apply {
            val activeTag = if (CommentClassifierModelCatalog.CUSTOM_LOCAL_MODEL_ID in activeModelIds) {
                "[${getString(R.string.comment_fish_method_model_selected)}] "
            } else {
                ""
            }
            text = if (customRecord != null) {
                val promoTag = if (CommentPageContextTracker.supportsPromoForRecord(customRecord)) {
                    " · ${getString(R.string.comment_fish_model_promo_badge)}"
                } else {
                    ""
                }
                "$activeTag${getString(R.string.comment_fish_engine_mode_custom_local)}\n" +
                    "${customRecord.displayName} (${customRecord.formatHint}, ${customRecord.sizeBytes / 1024} KB)$promoTag"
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
                                if (!dialogDismissed) refreshUi()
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
            scrollList.addView(
                deleteAction(customRecord.id, customRecord.displayName, customRecord.sizeBytes),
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
            if (spec.isLatestInRepo || isDownloaded || isDownloading) {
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
            val isActive = rec.id in activeModelIds
            val statusBadge = if (isActive) {
                getString(R.string.comment_fish_method_model_selected)
            } else {
                getString(R.string.comment_fish_model_status_ready)
            }
            scrollList.addView(
                createModalStatusCard().apply {
                    text = "[$statusBadge] ${rec.displayName}\n${rec.versionTag.ifBlank { rec.id }} (${rec.sizeBytes / 1024} KB)"
                },
                NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (6 * density).toInt() }
            )
            scrollList.addView(
                deleteAction(rec.id, rec.displayName, rec.sizeBytes),
                NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (4 * density).toInt() }
            )
        }

        for (spec in primaryVisible) {
            addOfficialModelRow(spec, installedRecords, deviceBenchmarks, activeModelIds)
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
                    addOfficialModelRow(spec, installedRecords, deviceBenchmarks, activeModelIds)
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
        cleanupPluginObserver()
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
    pluginChangeSubscription = MediaPluginUiChangeBus.subscribe(OFFICIAL_COMMENT_CLASSIFIER_PLUGIN_ID) {
        if (!dialogDismissed && !isDestroyed) {
            refreshPluginStatus()
        }
    }
    presentModalDialog(
        dialog,
        container,
        anchor,
        onExpanded = ::refreshPluginStatus,
        coverBounds = coverBounds,
        onDismissed = {
            dialogDismissed = true
            cleanupPluginObserver()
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
    isDismissed: () -> Boolean,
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
                        if (!isDestroyed && !isDismissed() && spec.id in activeControls) {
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
            if (!isDestroyed && !isDismissed()) {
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
    val radiusDp = heightDp / 2f
    val trackColor = (getColor(R.color.colorTextGray) and 0x00FFFFFF) or 0x26000000
    val track = NativeLinearLayout(this).apply {
        orientation = NativeLinearLayout.HORIZONTAL
        weightSum = 100f
        background = RecipeDrawable.forView(
            this,
            DrawingRecipe.of(ShapeSpec.roundRect(Length.dp(radiusDp)), FillSpec.solid(trackColor))
        )
    }
    if (clamped > 0) {
        track.addView(
            View(this).apply {
                background = RecipeDrawable.forView(
                    this,
                    DrawingRecipe.of(ShapeSpec.roundRect(Length.dp(radiusDp)), FillSpec.solid(monetColors.primary))
                )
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
    isActiveLookup: (String, Map<String, InstalledCommentModelRecord>) -> Boolean,
    downloadingProgress: Map<String, Int>,
    onRegisterRefresh: ((() -> Unit)?, (() -> Unit)?) -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onDelete: (String) -> Unit,
    onBenchmarkUpdated: () -> Unit,
    anchor: View,
    coverBounds: SettingsBackupMotionRect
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
        val isActive = installedId != null && isActiveLookup(installedId, installedRecords)
        val progressPct = downloadingProgress[spec.id]
        val latestBadge = if (spec.isLatestInRepo) " · ${getString(R.string.comment_fish_model_latest_badge)}" else ""
        val promoBadge = if (CommentPageContextTracker.supportsPromoForSpec(spec)) {
            " · ${getString(R.string.comment_fish_model_promo_badge)}"
        } else {
            ""
        }
        val statusBadge = when {
            progressPct != null -> getString(R.string.comment_fish_model_downloading, progressPct)
            isActive -> getString(R.string.comment_fish_method_model_selected)
            installedId != null -> getString(R.string.comment_fish_model_status_ready)
            else -> getString(R.string.comment_fish_model_status_missing)
        }
        statusSubtitleView.text = "${spec.repo.displayName} ${spec.versionTag} · $sizeText$latestBadge$promoBadge · [$statusBadge]"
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
            installedId != null -> {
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
                lateinit var delete: View
                delete = createTermsActionButton(getString(R.string.comment_fish_model_delete), filled = false) {
                    val cover = modalSurfaceBounds(dialog, container) ?: return@createTermsActionButton
                    showCommentModelDeleteConfirmDialog(displayTitle, spec.sizeBytes, delete, cover) {
                        onDelete(installedId)
                    }
                }
                actionsLayout.addView(delete, NativeLinearLayout.LayoutParams(-1, -2))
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

    val refreshToken: () -> Unit = ::rebuildDetailActions
    onRegisterRefresh(refreshToken, null)
    rebuildDetailActions()

    container.addView(
        createTermsActionButton(getString(R.string.dialog_close), filled = false) {
            detailClosed = true
            onRegisterRefresh(null, refreshToken)
            dismissWithAnimation(dialog, container) {}
        },
        NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = (6 * density).toInt() }
    )
    presentModalDialog(
        dialog,
        container,
        morphAnchor = anchor,
        coverBounds = coverBounds,
        onDismissed = {
            detailClosed = true
            onRegisterRefresh(null, refreshToken)
        }
    )
}

private fun MainActivity.showCommentModelDeleteConfirmDialog(
    displayName: String,
    sizeBytes: Long,
    anchor: View?,
    coverBounds: SettingsBackupMotionRect,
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
            dismissWithAnimation(dialog, container, onConfirm)
        },
        NativeLinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (6 * density).toInt() }
    )
    container.addView(
        createTermsActionButton(getString(R.string.comment_fish_model_cancel), filled = false) {
            dismissWithAnimation(dialog, container) {}
        },
        NativeLinearLayout.LayoutParams(-1, -2)
    )
    presentModalDialog(dialog, container, anchor, coverBounds = coverBounds)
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
