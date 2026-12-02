package com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui

import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.SectionExpansionController

/** The header owns disclosure and remains visible while detail views are detached. */
internal object PluginGroupManagerRows {
    fun entry(host: PluginModalHost, onClick: (View) -> Unit): View = pluginManagerNavigationRow(
        host,
        host.activity.getString(R.string.plugin_groups_title),
        host.activity.getString(R.string.plugin_groups_entry_summary),
        onClick,
        iconRes = R.drawable.ic_plugin_group_folder
    ).apply { id = R.id.plugin_groups_entry }

    fun accordion(
        host: PluginModalHost,
        title: String,
        subtitle: String,
        initiallyExpanded: Boolean,
        rememberExpanded: (Boolean) -> Unit,
        createContents: () -> View
    ): View {
        val activity = host.activity
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            var expanded = initiallyExpanded
            val body = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                clipToPadding = false
                visibility = View.GONE
            }
            lateinit var header: LinearLayout
            lateinit var expansion: SectionExpansionController
            fun dropCollapsedContents() {
                if (!expanded && body.visibility == View.GONE && body.childCount > 0) body.removeAllViews()
            }
            fun setDisclosure(animate: Boolean) {
                ViewCompat.setStateDescription(header, activity.getString(
                    if (expanded) R.string.plugin_groups_expanded else R.string.plugin_groups_collapsed
                ))
                if (expanded && body.childCount == 0) {
                    val contents = createContents()
                    body.addView(contents, matchWrap())
                    host.stylePreparedSkinControls(contents)
                }
                expansion.setExpanded(expanded, animate)
                dropCollapsedContents()
                if (animate) host.notifyPreparedSkinPositionChanged()
            }
            header = row(host, title, subtitle, "⌄") {
                expanded = !expanded
                rememberExpanded(expanded)
                setDisclosure(animate = true)
            }
            addView(header, matchWrap())
            addView(body, matchWrap())
            expansion = SectionExpansionController(
                card = this,
                content = body,
                chevron = header.getChildAt(1),
                density = activity.resources.displayMetrics.density,
                cornerRadiusDp = 15f,
                notifyPositionChanged = {
                    dropCollapsedContents()
                    host.notifyPreparedSkinPositionChanged()
                }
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

    private fun row(
        host: PluginModalHost,
        title: String,
        subtitle: String,
        marker: String,
        onClick: () -> Unit
    ): LinearLayout {
        val activity = host.activity
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        return LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(58)
            setPaddingRelative(dp(14), dp(8), dp(14), dp(8))
            background = host.skinCardBackground(host.monetColors.surfaceVariant, 15f)
            foreground = activity.skinSelfRippleBackground(15f)
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(activity).apply {
                    text = title
                    textSize = 15f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(activity.getColor(R.color.colorTextGray))
                }, matchWrap())
                if (subtitle.isNotEmpty()) addView(TextView(activity).apply {
                    text = subtitle
                    textSize = 13f
                    setTextColor(activity.getColor(R.color.colorTextDark))
                }, matchWrap())
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(activity).apply {
                text = marker
                textSize = 20f
                gravity = Gravity.CENTER
                setTextColor(host.monetColors.primary)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(24), ViewGroup.LayoutParams.WRAP_CONTENT))
            ViewCompat.setScreenReaderFocusable(this, true)
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    private fun matchWrap() =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
}
