// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.view.ViewCompat
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.SectionExpansionController
import com.Bilibili_Innocent_Lab.xposedmodule.ui.view.ExpandingSkinCard

/** 标准手风琴卡片与分组入口行：使用 ExpandingSkinCard + SectionExpansionController + 矢量箭头。 */
internal object PluginGroupManagerRows {
    fun entry(host: PluginModalHost, onClick: (View) -> Unit): View = pluginManagerNavigationRow(
        host = host,
        title = host.activity.getString(R.string.plugin_groups_title),
        detail = host.activity.getString(R.string.plugin_groups_entry_summary),
        onClick = onClick,
        iconRes = R.drawable.ic_plugin_group_folder
    ).apply { id = R.id.plugin_groups_entry }

    fun accordion(
        host: PluginModalHost,
        title: String,
        subtitle: String,
        initiallyExpanded: Boolean,
        rememberExpanded: (Boolean) -> Unit,
        @DrawableRes iconRes: Int? = null,
        surfaceColor: Int = host.monetColors.surfaceVariant,
        cornerRadiusDp: Float = 15f,
        createContents: () -> View
    ): View {
        val activity = host.activity
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        return ExpandingSkinCard(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setCardSurface(activity, surfaceColor, cornerRadiusDp)
            activity.enablePassiveElasticCard(this, cornerRadiusDp)

            var expanded = initiallyExpanded
            var populated = false
            val body = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                clipToPadding = false
                visibility = View.GONE
                setPaddingRelative(dp(12), dp(2), dp(12), dp(12))
            }
            lateinit var header: LinearLayout
            lateinit var chevron: ImageView
            lateinit var expansion: SectionExpansionController

            fun ensurePopulated() {
                if (populated) return
                populated = true
                val contents = createContents()
                body.addView(contents, matchWrap())
                host.stylePreparedSkinControls(contents)
            }

            fun setDisclosure(animate: Boolean) {
                ViewCompat.setStateDescription(
                    header,
                    activity.getString(
                        if (expanded) R.string.plugin_groups_expanded else R.string.plugin_groups_collapsed
                    )
                )
                header.isActivated = expanded
                if (expanded) ensurePopulated()
                expansion.setExpanded(expanded, animate)
                if (animate) host.notifyPreparedSkinPositionChanged()
            }

            header = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(56)
                clipChildren = false
                clipToPadding = false
                setPaddingRelative(dp(16), dp(12), dp(16), dp(12))
                foreground = activity.skinSelfRippleBackground(cornerRadiusDp)
                isClickable = true
                isFocusable = true
                ViewCompat.setScreenReaderFocusable(this, true)
                if (iconRes != null) {
                    addView(ImageView(activity).apply {
                        setImageResource(iconRes)
                        imageTintList = ColorStateList.valueOf(host.monetColors.primary)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(12) })
                }
                addView(LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    clipChildren = false
                    clipToPadding = false
                    addView(TextView(activity).apply {
                        text = title
                        textSize = 15f
                        typeface = Typeface.DEFAULT_BOLD
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setTextColor(activity.getColor(R.color.colorTextGray))
                    }, matchWrap())
                    if (subtitle.isNotEmpty()) {
                        addView(TextView(activity).apply {
                            text = subtitle
                            textSize = 12.5f
                            alpha = 0.72f
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                            setTextColor(activity.getColor(R.color.colorTextDark))
                        }, matchWrap().apply { topMargin = dp(2) })
                    }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                chevron = ImageView(activity).apply {
                    setImageResource(R.drawable.ic_chevron_down)
                    imageTintList = ColorStateList.valueOf(activity.getColor(R.color.colorTextGray))
                    alpha = 0.82f
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                addView(chevron, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(10) })
                setOnClickListener {
                    expanded = !expanded
                    rememberExpanded(expanded)
                    setDisclosure(animate = true)
                }
            }
            addView(header, matchWrap())
            addView(body, matchWrap())

            expansion = SectionExpansionController(
                card = this,
                content = body,
                chevron = chevron,
                density = density,
                cornerRadiusDp = cornerRadiusDp,
                notifyPositionChanged = host::notifyPreparedSkinPositionChanged,
                recoil = true
            )
            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) = Unit
                override fun onViewDetachedFromWindow(view: View) {
                    expansion.cancel()
                }
            })
            setDisclosure(animate = false)
        }
    }

    private fun matchWrap() =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
}
