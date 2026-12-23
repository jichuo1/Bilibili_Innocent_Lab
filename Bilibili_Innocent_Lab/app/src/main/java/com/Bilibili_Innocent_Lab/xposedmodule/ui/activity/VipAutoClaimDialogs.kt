// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.app.Dialog
import android.graphics.Typeface
import io.github.jichuo1.meguviz.drawable.android.RecipeDrawable
import io.github.jichuo1.meguviz.drawable.model.DrawingRecipe
import io.github.jichuo1.meguviz.drawable.model.FillSpec
import io.github.jichuo1.meguviz.drawable.model.Length
import io.github.jichuo1.meguviz.drawable.model.ShapeSpec
import io.github.jichuo1.meguviz.drawable.model.StrokeSpec
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.method.PasswordTransformationMethod
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import androidx.core.content.edit
import androidx.core.graphics.ColorUtils
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.vip.VipAutoClaimPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.settings.prefs
import com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.RemoteHookConfigContract
import io.github.jichuo1.meguviz.android.extensions.textColor
import io.github.jichuo1.meguviz.android.extensions.toast
import android.widget.EditText as NativeEditText
import android.widget.LinearLayout as NativeLinearLayout
import android.widget.ScrollView as NativeScrollView
import android.widget.TextView as NativeTextView

/** 当前是否已具备大会员自动领取可用的凭据（已配置有效自定义 access_key，或已开启当前账号授权）。 */
internal fun MainActivity.hasVipAutoClaimCredentialReady(): Boolean {
    val customKey = runCatching {
        prefs().getString(RemoteHookConfigContract.KEY_VIP_CUSTOM_ACCESS_KEY, "").orEmpty()
    }.getOrDefault("")
    return biliAccessKeyAuthorized || VipAutoClaimPolicy.hasValidCustomAccessKey(customKey)
}

/** 列表入口摘要：绝不回显 access_key 原文，只呈现当前账号方式与就绪状态。 */
internal fun MainActivity.vipAutoClaimAccountSummary(): String {
    val customKey = runCatching {
        prefs().getString(RemoteHookConfigContract.KEY_VIP_CUSTOM_ACCESS_KEY, "").orEmpty()
    }.getOrDefault("")
    val status = when {
        VipAutoClaimPolicy.hasValidCustomAccessKey(customKey) ->
            getString(R.string.vip_auto_claim_account_summary_custom)

        biliAccessKeyAuthorized ->
            getString(R.string.vip_auto_claim_account_summary_current_authorized)

        else ->
            getString(R.string.vip_auto_claim_account_summary_current_unauthorized)
    }
    return "${getString(R.string.vip_auto_claim_account_title)}\n$status"
}

/** 刷新增强页「大会员自动领取账号」入口行的实时摘要。 */
internal fun MainActivity.updateVipAutoClaimAccountEntry() {
    vipAutoClaimAccountSummaryView?.text = vipAutoClaimAccountSummary()
}

/**
 * 开启「自动领取大会员经验 / B 币券」但尚未授权且未配置自定义 access_key 时的引导弹窗：
 * - 支持一键复用现有「获取哔哩哔哩 access_key」风险确认弹窗；
 * - 也支持直接转为填写自定义 access_key；
 * - 任一方式完成后回调 [onReady]，自动完成原开关的开启。
 */
internal fun MainActivity.showVipAccessKeyGuideDialog(
    anchor: View? = null,
    onReady: () -> Unit
) {
    if (hasVipAutoClaimCredentialReady()) {
        onReady()
        return
    }
    val density = resources.displayMetrics.density
    fun dp(value: Int) = (value * density).toInt()
    val dialog = Dialog(this).also { installDialogElasticInteraction(it) }
    val container = createModalContainer()
    container.addView(NativeTextView(this).apply {
        text = getString(R.string.vip_auto_claim_guide_title)
        textColor = getColor(R.color.colorTextDark)
        textSize = 19f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    })
    val message = createModalTip(getString(R.string.vip_auto_claim_guide_message)).apply {
        textColor = getColor(R.color.colorTextDark)
        textSize = 14f
        setLineSpacing(5 * density, 1f)
    }
    container.addView(
        NativeScrollView(this).apply { addView(message) },
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            modalScrollMaxHeight(300, 0.45f)
        ).apply {
            topMargin = dp(12)
            bottomMargin = dp(14)
        }
    )

    lateinit var authorizeButton: View
    authorizeButton = createTermsActionButton(
        getString(R.string.vip_auto_claim_guide_authorize_current),
        filled = true
    ) {
        showBiliAccessKeyConfirmDialog(
            anchor = authorizeButton,
            cover = modalSurfaceBounds(dialog, container)
        ) {
            updateVipAutoClaimAccountEntry()
            dismissWithAnimation(dialog, container) {
                if (hasVipAutoClaimCredentialReady()) onReady()
            }
        }
    }
    container.addView(
        authorizeButton,
        NativeLinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    )

    lateinit var customButton: View
    customButton = createTermsActionButton(
        getString(R.string.vip_auto_claim_guide_set_custom),
        filled = false
    ) {
        showVipCustomAccessKeyDialog(
            anchor = customButton,
            cover = modalSurfaceBounds(dialog, container)
        ) {
            if (hasVipAutoClaimCredentialReady()) {
                dismissWithAnimation(dialog, container) { onReady() }
            }
        }
    }
    container.addView(
        customButton,
        NativeLinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(8) }
    )

    val cancelButton = createTermsActionButton(getString(R.string.dialog_cancel), filled = false) {
        dismissWithAnimation(dialog, container) {}
    }
    container.addView(
        cancelButton,
        NativeLinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(8) }
    )
    presentModalDialog(dialog, container, anchor)
}

/**
 * 大会员自动领取账号 / 自定义 access_key 管理弹窗：
 * - 顶部状态卡实时显示当前凭据来源（自定义 / 当前登录账号已授权 / 未授权）；
 * - 若尚未开启「获取哔哩哔哩 access_key」，提供快捷按钮直接弹出既有风险确认框；
 * - 密码框支持粘贴、显隐切换、字符计数与严格格式校验；留空保存或点「清除」可恢复默认当前登录账号。
 */
internal fun MainActivity.showVipCustomAccessKeyDialog(
    anchor: View? = null,
    cover: SettingsBackupMotionRect? = null,
    onSaved: (() -> Unit)? = null
) {
    val density = resources.displayMetrics.density
    fun dp(value: Int) = (value * density).toInt()
    val prefs = prefs()
    val initialKey = VipAutoClaimPolicy.sanitizeCustomAccessKey(
        prefs.getString(RemoteHookConfigContract.KEY_VIP_CUSTOM_ACCESS_KEY, "")
    )
    val hadCustomKey = initialKey.isNotEmpty()

    val dialog = Dialog(this).also { installDialogElasticInteraction(it) }
    val container = createModalContainer()
    container.addView(NativeTextView(this).apply {
        text = getString(R.string.vip_auto_claim_account_title)
        textColor = getColor(R.color.colorTextDark)
        textSize = 19f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    })

    val body = NativeLinearLayout(this).apply { orientation = NativeLinearLayout.VERTICAL }
    val statusCard = createModalStatusCard()
    body.addView(
        statusCard,
        NativeLinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    )

    // 仅在独立打开本面板（非从引导弹窗嵌套打开）且尚未授权时展示快捷授权按钮，避免三层弹窗嵌套。
    if (cover == null && !biliAccessKeyAuthorized) {
        lateinit var authorizeShortcut: View
        authorizeShortcut = createTermsActionButton(
            getString(R.string.vip_auto_claim_guide_authorize_current),
            filled = false
        ) {
            showBiliAccessKeyConfirmDialog(
                anchor = authorizeShortcut,
                cover = modalSurfaceBounds(dialog, container)
            ) {
                if (isFinishing || isDestroyed) return@showBiliAccessKeyConfirmDialog
                updateVipAutoClaimAccountEntry()
                statusCard.text = buildVipCredentialStatusText(prefs)
                authorizeShortcut.visibility = if (biliAccessKeyAuthorized) View.GONE else View.VISIBLE
                onSaved?.invoke()
            }
        }
        body.addView(
            authorizeShortcut,
            NativeLinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(10) }
        )
    }

    body.addView(NativeTextView(this).apply {
        text = getString(R.string.vip_auto_claim_custom_key_label)
        textColor = getColor(R.color.colorTextGray)
        textSize = 14f
    }, NativeLinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(14)
    })

    val keyField = NativeEditText(this).apply {
        setText(initialKey)
        hint = getString(R.string.vip_auto_claim_custom_key_hint)
        textColor = getColor(R.color.colorTextDark)
        setHintTextColor(ColorUtils.setAlphaComponent(getColor(R.color.colorTextGray), 0x99))
        textSize = 14f
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        transformationMethod = PasswordTransformationMethod.getInstance()
        isSingleLine = false
        minLines = 1
        maxLines = 3
        setPadding(dp(14), dp(10), dp(14), dp(10))
        background = RecipeDrawable.forView(
            this,
            DrawingRecipe.of(
                ShapeSpec.roundRect(Length.dp(14f)),
                FillSpec.solid(monetColors.surfaceVariant)
            ).withStroke(
                StrokeSpec(
                    Length.dp(1f),
                    ColorUtils.setAlphaComponent(getColor(R.color.colorTextGray), 0x38)
                )
            )
        )
    }
    body.addView(
        keyField,
        NativeLinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(6) }
    )

    val counterView = NativeTextView(this).apply {
        textSize = 12f
        setTextColor(getColor(R.color.colorTextGray))
        alpha = 0.72f
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
    }
    val toggleView = NativeTextView(this).apply {
        textSize = 13f
        setTextColor(monetColors.primary)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        background = selfRippleBackground(10f)
        isClickable = true
        isFocusable = true
    }
    var visible = false
    fun refreshKeyControls() {
        counterView.text = getString(
            R.string.semantic_jev_api_key_counter,
            keyField.text?.length ?: 0,
            VipAutoClaimPolicy.CUSTOM_ACCESS_KEY_MAX_LENGTH
        )
        toggleView.text = getString(if (visible) R.string.semantic_jev_api_key_hide else R.string.semantic_jev_api_key_show)
    }
    toggleView.setOnClickListener {
        visible = !visible
        keyField.transformationMethod = if (visible) null else PasswordTransformationMethod.getInstance()
        keyField.setSelection(keyField.text?.length ?: 0)
        refreshKeyControls()
    }
    keyField.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = refreshKeyControls()
        override fun afterTextChanged(s: Editable?) = Unit
    })
    refreshKeyControls()
    body.addView(
        NativeLinearLayout(this).apply {
            orientation = NativeLinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(toggleView, NativeLinearLayout.LayoutParams(-2, -2))
            addView(counterView, NativeLinearLayout.LayoutParams(0, -2, 1f))
        },
        NativeLinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(2) }
    )

    body.addView(
        createModalTip(getString(R.string.vip_auto_claim_custom_key_help)),
        NativeLinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(6) }
    )
    statusCard.text = buildVipCredentialStatusText(prefs)

    container.addView(
        NativeScrollView(this).apply { addView(body) },
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            modalScrollMaxHeight(420, 0.56f)
        ).apply {
            topMargin = dp(12)
            bottomMargin = dp(14)
        }
    )

    if (hadCustomKey) {
        val clearButton = createTermsActionButton(getString(R.string.vip_auto_claim_custom_key_clear), filled = false) {
            val saved = runCatching {
                prefs.edit(commit = true) {
                    putString(RemoteHookConfigContract.KEY_VIP_CUSTOM_ACCESS_KEY, "")
                }
            }.onFailure { t ->
                Log.e("BilibiliInnocentLab", "clear vip custom access key failed", t)
            }.isSuccess
            if (!saved) {
                toast(getString(R.string.vip_auto_claim_custom_key_save_failed))
                return@createTermsActionButton
            }
            updateVipAutoClaimAccountEntry()
            dismissWithAnimation(dialog, container) {
                toast(getString(R.string.vip_auto_claim_custom_key_cleared))
                onSaved?.invoke()
            }
        }
        container.addView(
            clearButton,
            NativeLinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(8) }
        )
    }

    val buttons = NativeLinearLayout(this).apply {
        orientation = NativeLinearLayout.HORIZONTAL
        gravity = Gravity.END
    }
    buttons.addView(
        createTermsActionButton(getString(R.string.dialog_cancel), filled = false) {
            dismissWithAnimation(dialog, container) {}
        },
        NativeLinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    )
    buttons.addView(
        createTermsActionButton(getString(R.string.dialog_confirm), filled = true) {
            val raw = keyField.text?.toString().orEmpty()
            val normalized = when (val result = VipAutoClaimPolicy.validateCustomAccessKeyInput(raw)) {
                VipAutoClaimPolicy.CustomAccessKeyValidation.Empty -> ""
                is VipAutoClaimPolicy.CustomAccessKeyValidation.Valid -> result.normalized
                VipAutoClaimPolicy.CustomAccessKeyValidation.InvalidLength -> {
                    toast(
                        getString(
                            R.string.vip_auto_claim_custom_key_invalid_length,
                            VipAutoClaimPolicy.CUSTOM_ACCESS_KEY_MIN_LENGTH,
                            VipAutoClaimPolicy.CUSTOM_ACCESS_KEY_MAX_LENGTH
                        )
                    )
                    return@createTermsActionButton
                }

                VipAutoClaimPolicy.CustomAccessKeyValidation.InvalidCharacters -> {
                    toast(getString(R.string.vip_auto_claim_custom_key_invalid_chars))
                    return@createTermsActionButton
                }
            }
            val saved = runCatching {
                prefs.edit(commit = true) {
                    putString(RemoteHookConfigContract.KEY_VIP_CUSTOM_ACCESS_KEY, normalized)
                }
            }.onFailure { t ->
                Log.e("BilibiliInnocentLab", "write vip custom access key failed", t)
            }.isSuccess
            if (!saved) {
                toast(getString(R.string.vip_auto_claim_custom_key_save_failed))
                return@createTermsActionButton
            }
            updateVipAutoClaimAccountEntry()
            dismissWithAnimation(dialog, container) {
                toast(
                    getString(
                        if (normalized.isEmpty()) R.string.vip_auto_claim_custom_key_cleared
                        else R.string.vip_auto_claim_custom_key_saved
                    )
                )
                onSaved?.invoke()
            }
        },
        NativeLinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) }
    )
    container.addView(buttons)
    presentModalDialog(dialog, container, anchor, coverBounds = cover)
}

private fun MainActivity.buildVipCredentialStatusText(prefs: android.content.SharedPreferences): String {
    val hasCustom = VipAutoClaimPolicy.hasValidCustomAccessKey(
        prefs.getString(RemoteHookConfigContract.KEY_VIP_CUSTOM_ACCESS_KEY, "")
    )
    return when {
        hasCustom -> getString(R.string.vip_auto_claim_status_card_custom)
        biliAccessKeyAuthorized -> getString(R.string.vip_auto_claim_status_card_current_authorized)
        else -> getString(R.string.vip_auto_claim_status_card_current_unauthorized)
    }
}
