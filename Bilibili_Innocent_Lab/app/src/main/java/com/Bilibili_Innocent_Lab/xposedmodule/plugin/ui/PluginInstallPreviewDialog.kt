// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

@file:Suppress("SetTextI18n")

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallPreview
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallRejectReason
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallUserDecision
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginTrustOrigin
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.AdaptiveWindowLayout
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.BoundedModalContainer
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.DiagnosticStatusPalette
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.DiagnosticStatusTone
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.SettingsBackupMotionRect
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.usableWindowSizePx
import com.Bilibili_Innocent_Lab.xposedmodule.ui.skin.activity.SkinnedActivity
import com.Bilibili_Innocent_Lab.xposedmodule.ui.view.MaterialSwitch
import com.Bilibili_Innocent_Lab.xposedmodule.ui.widget.MaxHeightScrollView
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginTier
import io.github.jichuo1.meguviz.android.extensions.isUiInNightMode
import io.github.jichuo1.meguviz.drawable.android.RecipeDrawable
import io.github.jichuo1.meguviz.drawable.model.DrawingRecipe
import io.github.jichuo1.meguviz.drawable.model.FillSpec
import io.github.jichuo1.meguviz.drawable.model.Length
import io.github.jichuo1.meguviz.drawable.model.ShapeSpec
import java.util.Locale

internal object PluginInstallPreviewDialog {

    private var cachedFilledBtnColor: Int? = null
    private var cachedFilledBtnRecipe: DrawingRecipe? = null
    private val transparent20Recipe = DrawingRecipe.of(
        ShapeSpec.roundRect(Length.dp(20f)),
        FillSpec.solid(Color.TRANSPARENT)
    )
    private val mask20Recipe = DrawingRecipe.of(
        ShapeSpec.roundRect(Length.dp(20f)),
        FillSpec.solid(Color.WHITE)
    )

    fun confirmInstalledPermissions(
        host: PluginModalHost,
        displayName: String,
        entry: PluginIndexEntry,
        onCancel: () -> Unit,
        onConfirm: () -> Unit,
        coverBounds: SettingsBackupMotionRect? = null,
        parentDialog: Dialog? = null,
        actionLabel: String? = null,
        anchor: View? = null,
        actionDescription: String? = null
    ) {
        val lang = strings(host.activity)
        val permsText = if (entry.permissions.isEmpty()) {
            lang.noPermissions
        } else {
            entry.permissions.sortedBy { it.ordinal }.joinToString("\n") { "• ${lang.permissionLabel(it)}" }
        }
        val sections = buildList {
            add("$displayName\n${entry.pluginId} · v${entry.versionName} (${entry.versionCode})\n${lang.tierLabel(entry.tier)}")
            entry.publicKeySha256?.takeIf { it.isNotBlank() }?.let { add("${lang.signerPrefix}$it") }
            add("${lang.permissionsSectionTitle}\n$permsText")
            add("${lang.packageShaPrefix}${entry.packageSha256}")
            if (actionDescription != null) add(actionDescription)
        }
        val label = actionLabel ?: lang.authorizeAction
        showConfirmAction(
            host = host,
            title = label,
            message = sections.joinToString("\n\n"),
            confirmLabel = label,
            cancelLabel = lang.cancelAction,
            onConfirm = onConfirm,
            onCancel = onCancel,
            coverBounds = coverBounds,
            parentDialog = parentDialog,
            anchor = anchor
        )
    }

    fun showInstallPreview(
        host: PluginModalHost,
        preview: PluginInstallPreview,
        sourceLabel: String,
        onDecision: (PluginInstallUserDecision, allowIdentityMigration: Boolean) -> Unit,
        onCancel: () -> Unit,
        anchor: View? = null,
        coverBounds: SettingsBackupMotionRect? = null
    ) {
        val activity = host.activity
        if (activity.isFinishing || activity.isDestroyed) {
            onCancel()
            return
        }
        if (coverBounds == null) {
            host.currentActiveDialog()?.dismiss()
        }

        val lang = strings(activity)
        val density = activity.resources.displayMetrics.density
        val darkTheme = activity.resources.configuration.isUiInNightMode
        val dialog = Dialog(activity)
        val container = createModalContainer(host, density)

        container.addView(TextView(activity).apply {
            text = if (preview.isUpgrade) lang.upgradeTitle else lang.installTitle
            setTextColor(activity.getColor(R.color.colorTextGray))
            textSize = 19f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }, matchWrap())

        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        // 1. Identity card
        val headerCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            val p = (14 * density).toInt()
            setPadding(p, p, p, p)
            background = host.skinCardBackground(host.monetColors.surfaceVariant, 15f)
            activity.enablePassiveElasticCard(this, 15f)

            addView(TextView(activity).apply {
                text = preview.displayName
                setTextColor(activity.getColor(R.color.colorTextGray))
                textSize = 16f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }, matchWrap())

            addView(TextView(activity).apply {
                text = "${preview.pluginId} · v${preview.versionName} (${preview.versionCode})"
                setTextColor(activity.getColor(R.color.colorTextDark))
                textSize = 12f
                alpha = 0.78f
            }, matchWrap().apply { topMargin = (3 * density).toInt() })

            val badges = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                clipChildren = false
                clipToPadding = false
            }
            badges.addView(
                statusChip(
                    host = host,
                    text = lang.tierLabel(preview.tier),
                    tone = if (preview.tier == PluginTier.SIGNED_CODE) DiagnosticStatusTone.INFO else DiagnosticStatusTone.OK,
                    darkTheme = darkTheme,
                    density = density
                ),
                wrapWrap()
            )
            val (trustText, trustTone) = when (preview.trustOrigin) {
                PluginTrustOrigin.OFFICIAL_SIGNED -> lang.trustOfficial to DiagnosticStatusTone.OK
                PluginTrustOrigin.OFFICIAL_BUILTIN -> lang.trustBuiltin to DiagnosticStatusTone.OK
                PluginTrustOrigin.UNSIGNED_DECLARATIVE -> lang.trustDeclarative to DiagnosticStatusTone.INFO
                PluginTrustOrigin.EXTERNAL_SIGNED -> lang.trustExternal to DiagnosticStatusTone.ATTENTION
            }
            badges.addView(
                statusChip(
                    host = host,
                    text = trustText,
                    tone = trustTone,
                    darkTheme = darkTheme,
                    density = density
                ),
                wrapWrap().apply { marginStart = (6 * density).toInt() }
            )
            addView(badges, matchWrap().apply { topMargin = (8 * density).toInt() })
        }
        body.addView(headerCard, matchWrap())

        // 2. Signature & digest verification
        val digestCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            val p = (14 * density).toInt()
            setPadding(p, p, p, p)
            background = host.skinCardBackground(host.monetColors.surfaceVariant, 15f)
            activity.enablePassiveElasticCard(this, 15f)
            addView(sectionTitle(activity, lang.verificationSectionTitle), matchWrap())
            addView(detailText(activity, "${lang.sourcePrefix}$sourceLabel", density), matchWrap().apply { topMargin = (6 * density).toInt() })
            addView(
                detailText(activity, "${lang.packageShaPrefix}${shortHex(preview.packageSha256)}", density),
                matchWrap().apply { topMargin = (4 * density).toInt() }
            )
            if (preview.verifiedSignerSha256 != null) {
                addView(
                    detailText(
                        activity,
                        "${lang.signerPrefix}${preview.verifiedSignerKeyId ?: "-"} (${shortHex(preview.verifiedSignerSha256)})",
                        density
                    ),
                    matchWrap().apply { topMargin = (4 * density).toInt() }
                )
            }
            if (preview.isUpgrade) {
                val oldV = preview.existingVersionCode?.toString() ?: "?"
                val addedCount = preview.permissionDiff?.addedPermissions?.size ?: 0
                addView(
                    detailText(
                        activity,
                        lang.upgradeSummary(oldV, preview.versionCode, addedCount),
                        density
                    ),
                    matchWrap().apply { topMargin = (4 * density).toInt() }
                )
            }
        }
        body.addView(digestCard, matchWrap().apply { topMargin = (10 * density).toInt() })

        if (preview.trustOrigin == PluginTrustOrigin.EXTERNAL_SIGNED) {
            body.addView(
                noticeBanner(
                    activity = activity,
                    text = lang.externalSignerNotice,
                    tone = DiagnosticStatusTone.ATTENTION,
                    darkTheme = darkTheme,
                    density = density
                ),
                matchWrap().apply { topMargin = (10 * density).toInt() }
            )
        }

        // 3. Declared permissions & capabilities
        val permsCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            val p = (14 * density).toInt()
            setPadding(p, p, p, p)
            background = host.skinCardBackground(host.monetColors.surfaceVariant, 15f)
            activity.enablePassiveElasticCard(this, 15f)
            addView(sectionTitle(activity, lang.permissionsSectionTitle), matchWrap())
            if (preview.declaredPermissions.isEmpty()) {
                addView(detailText(activity, lang.noPermissions, density), matchWrap().apply { topMargin = (6 * density).toInt() })
            } else {
                preview.declaredPermissions
                    .sortedBy { it.ordinal }
                    .forEach { perm ->
                        addView(
                            detailText(activity, "• ${lang.permissionLabel(perm)}", density),
                            matchWrap().apply { topMargin = (5 * density).toInt() }
                        )
                    }
            }
            if (preview.requiredCapabilities.isNotEmpty() || preview.declaredCapabilities.isNotEmpty()) {
                val capText = buildString {
                    if (preview.requiredCapabilities.isNotEmpty()) {
                        append(lang.requiredCapsPrefix)
                        append(preview.requiredCapabilities.joinToString(", ") { it.capabilityId })
                    }
                    if (preview.declaredCapabilities.isNotEmpty()) {
                        if (isNotEmpty()) append('\n')
                        append(lang.declaredCapsPrefix)
                        append(preview.declaredCapabilities.joinToString(", "))
                    }
                }
                addView(detailText(activity, capText, density), matchWrap().apply { topMargin = (6 * density).toInt() })
            }
        }
        body.addView(permsCard, matchWrap().apply { topMargin = (10 * density).toInt() })

        if (preview.unknownRequiredCapabilities.isNotEmpty()) {
            body.addView(
                noticeBanner(
                    activity = activity,
                    text = "${lang.unknownCapsNotice}${preview.unknownRequiredCapabilities.joinToString(", ")}",
                    tone = DiagnosticStatusTone.ATTENTION,
                    darkTheme = darkTheme,
                    density = density
                ),
                matchWrap().apply { topMargin = (10 * density).toInt() }
            )
        }

        if (preview.conflictFeatureIds.isNotEmpty()) {
            body.addView(
                noticeBanner(
                    activity = activity,
                    text = "${lang.conflictFeaturesNotice}${preview.conflictFeatureIds.joinToString(", ")}",
                    tone = DiagnosticStatusTone.INFO,
                    darkTheme = darkTheme,
                    density = density
                ),
                matchWrap().apply { topMargin = (10 * density).toInt() }
            )
        }

        if (preview.sharedDedupLibraries.isNotEmpty()) {
            body.addView(
                noticeBanner(
                    activity = activity,
                    text = lang.sharedNativeDedupNotice(
                        preview.sharedDedupLibraries,
                        preview.estimatedDedupSavedBytes
                    ),
                    tone = DiagnosticStatusTone.OK,
                    darkTheme = darkTheme,
                    density = density
                ),
                matchWrap().apply { topMargin = (10 * density).toInt() }
            )
        }

        if (preview.conflictingNativeLibraries.isNotEmpty()) {
            body.addView(
                noticeBanner(
                    activity = activity,
                    text = "${lang.conflictingNativeNotice}${preview.conflictingNativeLibraries.joinToString(", ")}",
                    tone = DiagnosticStatusTone.ATTENTION,
                    darkTheme = darkTheme,
                    density = density
                ),
                matchWrap().apply { topMargin = (10 * density).toInt() }
            )
        }

        val migratableBlock = preview.requiresIdentityMigration &&
            (preview.blockedReason == PluginInstallRejectReason.SIGNER_MISMATCH ||
                preview.blockedReason == PluginInstallRejectReason.TIER_MISMATCH)
        val hardBlocked = preview.blockedReason != null && !migratableBlock

        if (preview.blockedReason != null) {
            body.addView(
                noticeBanner(
                    activity = activity,
                    text = lang.blockedMessage(preview.blockedReason, preview.blockedDetail),
                    tone = DiagnosticStatusTone.ACTION_REQUIRED,
                    darkTheme = darkTheme,
                    density = density
                ),
                matchWrap().apply { topMargin = (10 * density).toInt() }
            )
        }

        var migrationConfirmed = false
        var installOnlyBtn: TextView? = null
        var installEnableBtn: TextView? = null

        if (migratableBlock) {
            val migrationCard = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                clipChildren = false
                clipToPadding = false
                val p = (12 * density).toInt()
                setPadding(p, p, p, p)
                background = host.skinCardBackground(host.monetColors.surfaceVariant, 14f)
                activity.enablePassiveElasticCard(this, 14f)
                addView(TextView(activity).apply {
                    text = lang.allowMigrationToggle
                    setTextColor(activity.getColor(R.color.colorTextGray))
                    textSize = 13f
                    setLineSpacing(2 * density, 1f)
                }, LinearLayout.LayoutParams(0, wrapContent, 1f).apply {
                    marginEnd = (10 * density).toInt()
                })
                addView(MaterialSwitch(activity, null).apply {
                    isChecked = false
                    setOnCheckedChangeListener { _, checked ->
                        migrationConfirmed = checked
                        val enabled = checked
                        installOnlyBtn?.isEnabled = enabled
                        installOnlyBtn?.alpha = if (enabled) 1f else 0.42f
                        installEnableBtn?.isEnabled = enabled
                        installEnableBtn?.alpha = if (enabled) 1f else 0.42f
                    }
                }, wrapWrap())
            }
            body.addView(migrationCard, matchWrap().apply { topMargin = (10 * density).toInt() })
        }

        val scrollMaxH = AdaptiveWindowLayout.modalScrollMaxHeightPx(
            activity.usableWindowSizePx().second,
            density,
            capDp = 440,
            windowFraction = 0.58f,
            minFloorDp = 150
        )
        val scroll = MaxHeightScrollView(activity, scrollMaxH).apply {
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            clipToPadding = false
            addView(body, ViewGroup.LayoutParams(matchParent, wrapContent))
        }
        container.addView(scroll, matchWrap().apply { topMargin = (12 * density).toInt() })

        var handled = false
        fun finishCancel() {
            if (handled) return
            handled = true
            dismissModal(host, dialog, container) { onCancel() }
        }

        val buttonRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        buttonRow.addView(
            modalButton(host, lang.cancelAction, filled = false) {
                finishCancel()
            }
        )
        if (!hardBlocked) {
            val initialEnabled = !migratableBlock
            installOnlyBtn = modalButton(host, lang.installOnlyAction, filled = false) {
                if (!handled && (!migratableBlock || migrationConfirmed)) {
                    handled = true
                    dismissModal(host, dialog, container) {
                        onDecision(PluginInstallUserDecision.INSTALL_DISABLED, migrationConfirmed)
                    }
                }
            }.apply {
                isEnabled = initialEnabled
                alpha = if (initialEnabled) 1f else 0.42f
            }
            buttonRow.addView(installOnlyBtn, wrapWrap().apply { marginStart = (8 * density).toInt() })

            installEnableBtn = modalButton(host, lang.installEnableAction, filled = true) {
                if (!handled && (!migratableBlock || migrationConfirmed)) {
                    handled = true
                    dismissModal(host, dialog, container) {
                        onDecision(PluginInstallUserDecision.INSTALL_AND_AUTHORIZE, migrationConfirmed)
                    }
                }
            }.apply {
                isEnabled = initialEnabled
                alpha = if (initialEnabled) 1f else 0.42f
            }
            buttonRow.addView(installEnableBtn, wrapWrap().apply { marginStart = (8 * density).toInt() })
        }
        if (coverBounds != null && coverBounds.isValid) {
            container.addView(View(activity), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        container.addView(buttonRow, matchWrap().apply { topMargin = (16 * density).toInt() })

        host.onActiveDialogChanged(dialog)
        host.presentModal(
            dialog = dialog,
            container = container,
            anchor = anchor,
            coverBounds = coverBounds,
            onDismissCleanup = {
                if (host.currentActiveDialog() === dialog) {
                    host.onActiveDialogChanged(null)
                }
                if (!handled) {
                    handled = true
                    onCancel()
                }
            },
            onRequestDismiss = {
                finishCancel()
            }
        )
    }

    fun permissionLabel(context: Context, permission: PluginPermission): String =
        strings(context).permissionLabel(permission)

    fun showConfirmAction(
        host: PluginModalHost,
        title: String,
        message: String,
        confirmLabel: String,
        cancelLabel: String,
        onConfirm: () -> Unit,
        onCancel: () -> Unit,
        coverBounds: SettingsBackupMotionRect? = null,
        parentDialog: Dialog? = null,
        anchor: View? = null
    ) {
        val activity = host.activity
        if (activity.isFinishing || activity.isDestroyed) {
            onCancel()
            return
        }
        if (coverBounds == null && parentDialog == null) {
            host.currentActiveDialog()?.dismiss()
        }

        val density = activity.resources.displayMetrics.density
        val dialog = Dialog(activity)
        val container = createModalContainer(host, density)

        container.addView(TextView(activity).apply {
            text = title
            setTextColor(activity.getColor(R.color.colorTextGray))
            textSize = 18.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }, matchWrap())

        container.addView(TextView(activity).apply {
            text = message
            setTextColor(activity.getColor(R.color.colorTextDark))
            textSize = 13.5f
            setLineSpacing(2 * density, 1f)
            alpha = 0.86f
        }, matchWrap().apply { topMargin = (10 * density).toInt() })

        var handled = false
        val buttonRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        buttonRow.addView(modalButton(host, cancelLabel, filled = false) {
            if (!handled) {
                handled = true
                dismissModal(host, dialog, container) { onCancel() }
            }
        })
        buttonRow.addView(
            modalButton(host, confirmLabel, filled = true) {
                if (!handled) {
                    handled = true
                    dismissModal(host, dialog, container) { onConfirm() }
                }
            },
            wrapWrap().apply { marginStart = (8 * density).toInt() }
        )
        if (coverBounds != null && coverBounds.isValid) {
            container.addView(View(activity), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        container.addView(buttonRow, matchWrap().apply { topMargin = (18 * density).toInt() })

        host.onActiveDialogChanged(dialog)
        host.presentModal(
            dialog = dialog,
            container = container,
            anchor = anchor,
            coverBounds = coverBounds,
            onDismissCleanup = {
                if (host.currentActiveDialog() === dialog) {
                    host.onActiveDialogChanged(parentDialog?.takeIf { it.isShowing })
                }
                if (!handled) {
                    handled = true
                    onCancel()
                }
            },
            onRequestDismiss = {
                if (!handled) {
                    handled = true
                    dismissModal(host, dialog, container) { onCancel() }
                }
            }
        )
    }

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

    private fun sectionTitle(context: Context, title: String) = TextView(context).apply {
        text = title
        setTextColor(context.getColor(R.color.colorTextGray))
        textSize = 14.5f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private fun detailText(context: Context, text: String, density: Float) = TextView(context).apply {
        this.text = text
        setTextColor(context.getColor(R.color.colorTextDark))
        textSize = 12.5f
        alpha = 0.84f
        setLineSpacing(2 * density, 1f)
    }

    private fun noticeBanner(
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
            textSize = 13.5f
            if (filled) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding((14 * density).toInt(), (9 * density).toInt(), (14 * density).toInt(), (9 * density).toInt())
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
        afterDismiss: () -> Unit
    ) = host.dismissModal(
        dialog = dialog,
        container = container,
        afterDismiss = afterDismiss
    )

    private fun shortHex(hex: String): String =
        if (hex.length <= 20) hex else "${hex.take(12)}…${hex.takeLast(8)}"

    private fun formatByteSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    private fun matchWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )

    private fun wrapWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )

    private const val matchParent = ViewGroup.LayoutParams.MATCH_PARENT
    private const val wrapContent = ViewGroup.LayoutParams.WRAP_CONTENT

    private fun strings(context: Context): PreviewStrings {
        val locales = context.resources.configuration.locales
        val locale = if (locales.isEmpty) Locale.getDefault() else locales[0]
        if (!locale.language.equals("zh", ignoreCase = true)) return PreviewStrings.EN
        val script = locale.script
        val country = locale.country
        return if (script.equals("Hant", ignoreCase = true) ||
            country.equals("TW", ignoreCase = true) ||
            country.equals("HK", ignoreCase = true) ||
            country.equals("MO", ignoreCase = true)
        ) {
            PreviewStrings.ZH_HANT
        } else {
            PreviewStrings.ZH_CN
        }
    }

    private sealed interface PreviewStrings {
        val installTitle: String
        val upgradeTitle: String
        val trustOfficial: String
        val trustBuiltin: String
        val trustDeclarative: String
        val trustExternal: String
        val verificationSectionTitle: String
        val sourcePrefix: String
        val packageShaPrefix: String
        val signerPrefix: String
        val externalSignerNotice: String
        val permissionsSectionTitle: String
        val noPermissions: String
        val requiredCapsPrefix: String
        val declaredCapsPrefix: String
        val unknownCapsNotice: String
        val conflictFeaturesNotice: String
        val conflictingNativeNotice: String
        val allowMigrationToggle: String
        val cancelAction: String
        val installOnlyAction: String
        val authorizeAction: String
        val installEnableAction: String

        fun sharedNativeDedupNotice(libs: List<String>, savedBytes: Long): String
        fun tierLabel(tier: PluginTier): String
        fun upgradeSummary(oldVer: String, newVer: Int, addedPermissions: Int): String
        fun permissionLabel(permission: PluginPermission): String
        fun blockedMessage(reason: PluginInstallRejectReason, detail: String?): String

        data object ZH_CN : PreviewStrings {
            override val installTitle = "安装插件确认"
            override val upgradeTitle = "升级插件确认"
            override val trustOfficial = "官方签名"
            override val trustBuiltin = "内置可信"
            override val trustDeclarative = "声明式规则包"
            override val trustExternal = "外部第三方签名"
            override val verificationSectionTitle = "校验与签名指纹"
            override val sourcePrefix = "来源："
            override val packageShaPrefix = "整包 SHA-256："
            override val signerPrefix = "签名者："
            override val externalSignerNotice = "注意：该包使用外部第三方公钥自签名，而非官方发布密钥。请仅在确认来源可信后再授权安装。"
            override val permissionsSectionTitle = "声明权限与宿主能力"
            override val noPermissions = "未申请额外特权"
            override val requiredCapsPrefix = "请求宿主能力："
            override val declaredCapsPrefix = "提供能力："
            override val unknownCapsNotice = "存在当前模块未识别的能力请求："
            override val conflictFeaturesNotice = "注意：将与以下内置功能产生接管/互斥关系："
            override val conflictingNativeNotice = "注意：检测到以下附带原生库与已安装插件存在版本/摘要冲突（同进程不可同时加载）："
            override val allowMigrationToggle = "允许切换签名者或分级迁移（将重置旧授权状态）"
            override val cancelAction = "取消"
            override val installOnlyAction = "仅安装"
            override val authorizeAction = "授权并启用"
            override val installEnableAction = "安装并启用"

            override fun sharedNativeDedupNotice(libs: List<String>, savedBytes: Long) =
                "共享库检测：将与已安装插件自动去重并归并调用路径（${libs.joinToString(", ")}，预计节省 ${formatByteSize(savedBytes)}）"

            override fun tierLabel(tier: PluginTier) = when (tier) {
                PluginTier.DECLARATIVE_BUNDLE -> "Tier B · 声明式"
                PluginTier.SIGNED_CODE -> "Tier C · 签名代码"
            }

            override fun upgradeSummary(oldVer: String, newVer: Int, addedPermissions: Int) =
                "版本升级：v$oldVer -> v$newVer · 待授权权限：$addedPermissions 项"

            override fun permissionLabel(permission: PluginPermission) = when (permission) {
                PluginPermission.L0_DATA_ONLY -> "L0 · 被动声明（内容规则 / 主题）"
                PluginPermission.L1_CONTENT_FILTER -> "L1 · 内容过滤（弹幕 / 评论）"
                PluginPermission.L2_ADAPT_AND_HOOK -> "L2 · 宿主适配与 Hook 注册（高风险）"
                PluginPermission.L3_NATIVE_OR_PRIVILEGED -> "L3 · 原生库与特权媒体运行时（最高风险）"
            }

            override fun blockedMessage(reason: PluginInstallRejectReason, detail: String?) = when (reason) {
                PluginInstallRejectReason.SAME_VERSION_DIFFERENT_PACKAGE -> "已存在相同版本号但摘要不一致的包，已拒绝覆盖安装"
                PluginInstallRejectReason.DOWNGRADE_REJECTED -> "禁止降级覆盖安装（${detail.orEmpty()}）；如需退回旧版请使用卡片上的「回滚」"
                PluginInstallRejectReason.REVOKED_PACKAGE -> "该安装包摘要已被本地安全策略吊销，禁止安装"
                PluginInstallRejectReason.REVOKED_PLUGIN -> "该插件 ID 已被安全策略吊销，禁止安装"
                PluginInstallRejectReason.REVOKED_SIGNER -> "该签名公钥已被吊销，禁止安装"
                PluginInstallRejectReason.BELOW_MIN_SAFE_VERSION -> "低于本地安全版本下限，已阻止安装"
                PluginInstallRejectReason.SIGNER_MISMATCH -> "签名者公钥与已安装版本不一致，默认阻断迁移"
                PluginInstallRejectReason.TIER_MISMATCH -> "插件分级与已安装版本不一致，默认阻断迁移"
                PluginInstallRejectReason.INDEX_CORRUPT -> "插件仓储索引损坏，无法提交安装"
                PluginInstallRejectReason.UNSAFE_PATH -> "包路径异常或不安全"
                PluginInstallRejectReason.NO_PREVIOUS_GENERATION -> "不存在可切换的历史代次"
                PluginInstallRejectReason.UNSUPPORTED_CAPABILITY -> "当前模块版本不支持该插件必需的宿主能力（${detail.orEmpty()}），请先升级模块"
                PluginInstallRejectReason.MODULE_VERSION_INCOMPATIBLE -> "当前模块版本过低（${detail.orEmpty()}），请先升级模块"
            }
        }

        data object ZH_HANT : PreviewStrings {
            override val installTitle = "安裝外掛程式確認"
            override val upgradeTitle = "升級外掛程式確認"
            override val trustOfficial = "官方簽章"
            override val trustBuiltin = "內建可信"
            override val trustDeclarative = "宣告式規則套件"
            override val trustExternal = "外部第三方簽章"
            override val verificationSectionTitle = "驗證與簽章指紋"
            override val sourcePrefix = "來源："
            override val packageShaPrefix = "封裝 SHA-256："
            override val signerPrefix = "簽章者："
            override val externalSignerNotice = "注意：此套件使用外部第三方金鑰自簽，並非官方發行金鑰。請確認來源可信後再安裝。"
            override val permissionsSectionTitle = "宣告權限與宿主能力"
            override val noPermissions = "未申請額外權限"
            override val requiredCapsPrefix = "請求宿主能力："
            override val declaredCapsPrefix = "提供能力："
            override val unknownCapsNotice = "包含目前模組未識別的能力請求："
            override val conflictFeaturesNotice = "注意：將與以下內建功能產生接管／互斥："
            override val conflictingNativeNotice = "注意：偵測到以下附帶原生程式庫與已安裝外掛程式存在版本／雜湊衝突（同處理程序不可同時載入）："
            override val allowMigrationToggle = "允許切換簽章者或分級遷移（將重設舊授權）"
            override val cancelAction = "取消"
            override val installOnlyAction = "僅安裝"
            override val authorizeAction = "授權並啟用"
            override val installEnableAction = "安裝並啟用"

            override fun sharedNativeDedupNotice(libs: List<String>, savedBytes: Long) =
                "共用程式庫偵測：將與已安裝外掛程式自動去重並歸併呼叫路徑（${libs.joinToString(", ")}，預估節省 ${formatByteSize(savedBytes)}）"

            override fun tierLabel(tier: PluginTier) = when (tier) {
                PluginTier.DECLARATIVE_BUNDLE -> "Tier B · 宣告式"
                PluginTier.SIGNED_CODE -> "Tier C · 簽章程式碼"
            }

            override fun upgradeSummary(oldVer: String, newVer: Int, addedPermissions: Int) =
                "版本升級：v$oldVer -> v$newVer · 待授權權限：$addedPermissions 項"

            override fun permissionLabel(permission: PluginPermission) = when (permission) {
                PluginPermission.L0_DATA_ONLY -> "L0 · 被動宣告（規則／主題）"
                PluginPermission.L1_CONTENT_FILTER -> "L1 · 內容過濾（彈幕／評論）"
                PluginPermission.L2_ADAPT_AND_HOOK -> "L2 · 宿主適配與 Hook 註冊（高風險）"
                PluginPermission.L3_NATIVE_OR_PRIVILEGED -> "L3 · 原生程式庫與特權媒體執行環境（最高風險）"
            }

            override fun blockedMessage(reason: PluginInstallRejectReason, detail: String?) = when (reason) {
                PluginInstallRejectReason.SAME_VERSION_DIFFERENT_PACKAGE -> "已存在相同版本代碼但雜湊不一致的封裝，已拒絕覆寫"
                PluginInstallRejectReason.DOWNGRADE_REJECTED -> "禁止降級安裝（${detail.orEmpty()}）；若需退回舊版請使用「回復」"
                PluginInstallRejectReason.REVOKED_PACKAGE -> "此封裝雜湊已被安全性原則撤銷"
                PluginInstallRejectReason.REVOKED_PLUGIN -> "此外掛程式 ID 已被撤銷"
                PluginInstallRejectReason.REVOKED_SIGNER -> "此簽章公開金鑰已被撤銷"
                PluginInstallRejectReason.BELOW_MIN_SAFE_VERSION -> "低於安全版本下限，已阻止安裝"
                PluginInstallRejectReason.SIGNER_MISMATCH -> "簽章公開金鑰與已安裝版本不一致"
                PluginInstallRejectReason.TIER_MISMATCH -> "外掛程式分級與已安裝版本不一致"
                PluginInstallRejectReason.INDEX_CORRUPT -> "外掛程式索引損毀，無法寫入"
                PluginInstallRejectReason.UNSAFE_PATH -> "路徑不安全"
                PluginInstallRejectReason.NO_PREVIOUS_GENERATION -> "無先前版本可切換"
                PluginInstallRejectReason.UNSUPPORTED_CAPABILITY -> "目前模組版本不支援此外掛程式必需的宿主能力（${detail.orEmpty()}），請先升級模組"
                PluginInstallRejectReason.MODULE_VERSION_INCOMPATIBLE -> "目前模組版本過低（${detail.orEmpty()}），請先升級模組"
            }
        }

        data object EN : PreviewStrings {
            override val installTitle = "Confirm Plugin Install"
            override val upgradeTitle = "Confirm Plugin Upgrade"
            override val trustOfficial = "Official Signed"
            override val trustBuiltin = "Built-in Trusted"
            override val trustDeclarative = "Declarative Bundle"
            override val trustExternal = "External 3rd-Party Key"
            override val verificationSectionTitle = "Verification & Fingerprints"
            override val sourcePrefix = "Source: "
            override val packageShaPrefix = "Package SHA-256: "
            override val signerPrefix = "Signer: "
            override val externalSignerNotice = "Warning: signed with an external 3rd-party key instead of the official release key. Install only if you trust the publisher."
            override val permissionsSectionTitle = "Declared Permissions & Capabilities"
            override val noPermissions = "No privileged permissions requested"
            override val requiredCapsPrefix = "Requires host capabilities: "
            override val declaredCapsPrefix = "Provides capabilities: "
            override val unknownCapsNotice = "Unrecognized capability requirement(s): "
            override val conflictFeaturesNotice = "Overlaps built-in module feature(s): "
            override val conflictingNativeNotice = "Warning: native library version/hash conflict with installed plugin(s); cannot coexist in one process: "
            override val allowMigrationToggle = "Allow signer/tier identity migration (resets previous grants)"
            override val cancelAction = "Cancel"
            override val installOnlyAction = "Install Only"
            override val authorizeAction = "Authorize and enable"
            override val installEnableAction = "Install & Enable"

            override fun sharedNativeDedupNotice(libs: List<String>, savedBytes: Long) =
                "Shared library dedup: will merge runtime call path & deduplicate ${libs.joinToString(", ")} (saves ~${formatByteSize(savedBytes)})"

            override fun tierLabel(tier: PluginTier) = when (tier) {
                PluginTier.DECLARATIVE_BUNDLE -> "Tier B · Declarative"
                PluginTier.SIGNED_CODE -> "Tier C · Signed Code"
            }

            override fun upgradeSummary(oldVer: String, newVer: Int, addedPermissions: Int) =
                "Upgrade: v$oldVer -> v$newVer · Permissions to authorize: $addedPermissions"

            override fun permissionLabel(permission: PluginPermission) = when (permission) {
                PluginPermission.L0_DATA_ONLY -> "L0 · Passive declaration (rules / theme)"
                PluginPermission.L1_CONTENT_FILTER -> "L1 · Content filtering (danmaku / comments)"
                PluginPermission.L2_ADAPT_AND_HOOK -> "L2 · Host adaptation & Hook registration (Elevated)"
                PluginPermission.L3_NATIVE_OR_PRIVILEGED -> "L3 · Native binaries & media runtime (Privileged)"
            }

            override fun blockedMessage(reason: PluginInstallRejectReason, detail: String?) = when (reason) {
                PluginInstallRejectReason.SAME_VERSION_DIFFERENT_PACKAGE -> "Blocked: another package with the same versionCode already exists"
                PluginInstallRejectReason.DOWNGRADE_REJECTED -> "Downgrade rejected (${detail.orEmpty()}). Use Rollback on the installed card instead"
                PluginInstallRejectReason.REVOKED_PACKAGE -> "Blocked: package digest is revoked"
                PluginInstallRejectReason.REVOKED_PLUGIN -> "Blocked: plugin ID is revoked"
                PluginInstallRejectReason.REVOKED_SIGNER -> "Blocked: signer key is revoked"
                PluginInstallRejectReason.BELOW_MIN_SAFE_VERSION -> "Blocked: versionCode is below safety floor"
                PluginInstallRejectReason.SIGNER_MISMATCH -> "Signer key differs from the currently installed version"
                PluginInstallRejectReason.TIER_MISMATCH -> "Plugin tier differs from the currently installed version"
                PluginInstallRejectReason.INDEX_CORRUPT -> "Plugin repository index is corrupt"
                PluginInstallRejectReason.UNSAFE_PATH -> "Unsafe package path"
                PluginInstallRejectReason.NO_PREVIOUS_GENERATION -> "No previous generation available"
                PluginInstallRejectReason.UNSUPPORTED_CAPABILITY -> "Current module does not support required host capability (${detail.orEmpty()}); update module first"
                PluginInstallRejectReason.MODULE_VERSION_INCOMPATIBLE -> "Module version too old (${detail.orEmpty()}); update module first"
            }
        }
    }
}
