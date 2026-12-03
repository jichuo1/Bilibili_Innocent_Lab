package com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.widget.NestedScrollView
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.DiagnosticStatusPalette
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.DiagnosticStatusTone
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.PluginEntryTransitionOriginRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.PluginPermissionCenterTransitionOriginRegistry
import com.bilab.plugin.api.model.PluginPermission
import com.lumen.coacervation.engine.motion.pager.LumenPagePager
import com.lumen.coacervation.engine.widget.LumenSlidingSelection
import io.github.jichuo1.meguviz.android.extensions.isUiInNightMode
import io.github.jichuo1.meguviz.drawable.android.RecipeDrawable
import io.github.jichuo1.meguviz.drawable.model.DrawingRecipe
import io.github.jichuo1.meguviz.drawable.model.FillSpec
import io.github.jichuo1.meguviz.drawable.model.Length
import io.github.jichuo1.meguviz.drawable.model.ShapeSpec

/** Embedded browsing and package-level permission decisions for the 3rd-level permission Activity. */
internal class PluginPermissionCenter(
    private val host: PluginModalHost,
    content: LinearLayout,
    private val onPage: (String, NestedScrollView) -> Unit,
    private val onClose: () -> Unit,
    savedState: Bundle?
) {
    private val activity = host.activity
    private var byPlugin = savedState?.getBoolean(KEY_BY_PLUGIN) == true
    private var permission = savedState?.getString(KEY_PERMISSION)?.let { name ->
        PluginPermission.entries.firstOrNull { it.name == name }
    }
    private var pluginId = savedState?.getString(KEY_PLUGIN)
    private var items: List<PluginPermissionItem>? = null
    private var loadFailed = false
    private var changing = false
    private var request = 0L
    private var closed = false
    private var loadingSpinnerRunnable: Runnable? = null

    val isAtRoot: Boolean get() = pluginId == null && permission == null

    private data class Destination(val permission: PluginPermission?, val pluginId: String?)

    private data class Page(val destination: Destination, val content: LinearLayout, val scroll: NestedScrollView)

    private val pages = PermissionPages(activity)
    private val history = mutableListOf<Page>()
    private val page: LinearLayout get() = history[pages.selectedPage].content
    val scrollTarget: NestedScrollView get() = history[pages.selectedPage].scroll

    private var overviewSegmented: LumenSlidingSelection? = null
    private var overviewListHost: LinearLayout? = null

    init {
        content.addView(pages, LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addPage(Destination(null, null))
        if (permission != null) addPage(Destination(permission, null))
        if (pluginId != null) addPage(Destination(permission, pluginId))
        pages.selectPage(history.lastIndex, animate = false)
        pages.onPositionChanged = host::notifyPreparedSkinPositionChanged
        PluginManagementDialogController.peekPermissionCenterItems()
            ?.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.displayName })
            ?.let { warm ->
                items = warm
                render(navigated = false)
            }
    }

    private fun addPage(destination: Destination) {
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        val scroll = NestedScrollView(activity).apply {
            isFillViewport = true
            clipToPadding = false
            addView(body, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        history.add(Page(destination, body, scroll))
        // The stretch viewport may wrap the scroll view. Keep that change inside the page so
        // the pager retains both pages, their scroll offsets and its measured size mid-transition.
        pages.addView(FrameLayout(activity).apply {
            clipChildren = false
            clipToPadding = false
            addView(scroll, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    private fun selectPage(animate: Boolean) {
        val target = Destination(permission, pluginId)
        var index = history.indexOfFirst { it.destination == target }
        if (index < 0) {
            while (history.lastIndex > pages.selectedPage) {
                pages.removeViewAt(history.lastIndex)
                history.removeAt(history.lastIndex)
            }
            addPage(target)
            index = history.lastIndex
        }
        if (pages.selectedPage != index) pages.selectPage(index, animate)
    }

    fun refresh() {
        if (!closed && !changing) load()
    }

    private fun cancelLoadingSpinner() {
        loadingSpinnerRunnable?.let(pages::removeCallbacks)
        loadingSpinnerRunnable = null
    }

    private fun load(afterChange: Boolean = false) {
        val token = ++request
        cancelLoadingSpinner()
        if (items == null) {
            loadFailed = false
            val showSpinner = Runnable {
                loadingSpinnerRunnable = null
                if (!closed && request == token && items == null && !loadFailed) {
                    render(navigated = true)
                }
            }
            loadingSpinnerRunnable = showSpinner
            pages.postDelayed(showSpinner, 140L)
        }
        PluginManagementDialogController.loadPermissionCenter(host) { result ->
            if (closed || request != token) return@loadPermissionCenter
            cancelLoadingSpinner()
            val loaded = result.getOrNull()?.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.displayName })
            val needsRender = afterChange || items != loaded || loadFailed != result.isFailure
            if (afterChange) changing = false
            items = loaded
            loadFailed = result.isFailure
            if (needsRender) render()
        }
    }

    fun back() {
        when {
            pluginId != null -> pluginId = null
            permission != null -> permission = null
            else -> {
                onClose()
                return
            }
        }
        render(navigated = true)
    }

    fun close() {
        cancelLoadingSpinner()
        pages.onPositionChanged = {}
        overviewSegmented = null
        overviewListHost = null
        closed = true
        request++
    }

    fun saveState(): Bundle = Bundle().apply {
        putBoolean(KEY_BY_PLUGIN, byPlugin)
        putString(KEY_PERMISSION, permission?.name)
        putString(KEY_PLUGIN, pluginId)
    }

    private fun render(navigated: Boolean = false) {
        val title = activity.getString(R.string.plugin_permission_center_title)
        val snapshot = items
        val selectedPlugin = snapshot?.firstOrNull { it.state.entry.pluginId == pluginId }
        if (snapshot != null && selectedPlugin == null) pluginId = null
        selectPage(animate = navigated && items != null)
        val selectedPermission = permission
        val pageTitle = selectedPlugin?.displayName ?: selectedPermission?.let(::permissionLabel) ?: title
        ViewCompat.setAccessibilityPaneTitle(page, pageTitle)
        if (navigated || snapshot != null) onPage(pageTitle, scrollTarget)

        val isOverviewReady = !loadFailed && snapshot != null && selectedPlugin == null && selectedPermission == null
        if (isOverviewReady && overviewSegmented != null && overviewListHost?.parent === page) {
            // Preserve the LumenSlidingSelection pill across tab toggles so its sliding indicator animates smoothly.
            val targetIdx = if (byPlugin) 1 else 0
            overviewSegmented?.let { seg -> if (seg.selectedIndex != targetIdx) seg.select(targetIdx, animate = true) }
            populateOverviewList(requireNotNull(overviewListHost), snapshot)
            host.stylePreparedSkinControls(requireNotNull(overviewListHost))
            host.notifyPreparedSkinPositionChanged()
            return
        }

        if (pages.selectedPage == 0) {
            overviewSegmented = null
            overviewListHost = null
        }
        page.removeAllViews()
        when {
            loadFailed -> {
                addNoticeBanner(page, activity.getString(R.string.plugin_permission_load_failed), DiagnosticStatusTone.ATTENTION)
                addAction(activity.getString(R.string.plugin_permission_retry), filled = false, onClick = { refresh() })
            }
            snapshot == null -> {
                page.addView(ProgressBar(activity), LinearLayout.LayoutParams(dp(36), dp(36)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = dp(24)
                })
            }
            selectedPlugin != null -> renderPlugin(selectedPlugin)
            selectedPermission != null -> renderPermission(selectedPermission, snapshot)
            else -> renderOverview(snapshot)
        }
        host.stylePreparedSkinControls(page)
        host.notifyPreparedSkinPositionChanged()
    }

    private fun renderOverview(snapshot: List<PluginPermissionItem>) {
        addText(activity.getString(R.string.plugin_permission_center_summary))

        val normalColor = activity.getColor(R.color.colorTextGray)
        val selectedColor = host.monetColors.primary
        val segmented = host.createSkinSlidingSelection(12f).apply {
            clipChildren = false
            clipToPadding = false
            options.orientation = LinearLayout.HORIZONTAL
            listOf(R.string.plugin_permission_browse_type, R.string.plugin_permission_browse_plugin)
                .forEachIndexed { index, label ->
                    val option = TextView(activity).apply {
                        text = activity.getString(label)
                        textSize = 13.5f
                        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                        gravity = Gravity.CENTER
                        minimumHeight = dp(42)
                        setPadding(dp(12), dp(8), dp(12), dp(8))
                        background = activity.skinSelfRippleBackground(12f)
                        isClickable = true
                        isFocusable = true
                    }
                    addOption(
                        option,
                        LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                            if (index > 0) marginStart = dp(4)
                        }
                    )
                }
            setOnHighlightListener { index, weight ->
                val option = options.getChildAt(index) as? TextView
                option?.setTextColor(ColorUtils.blendARGB(normalColor, selectedColor, weight))
            }
            select(if (byPlugin) 1 else 0, animate = false)
            onSelect = { index ->
                val selectPlugin = index == 1
                if (byPlugin != selectPlugin) {
                    byPlugin = selectPlugin
                    render(navigated = false)
                }
            }
        }
        val tabBar = FrameLayout(activity).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = host.skinCardBackground(host.monetColors.surfaceVariant, 16f)
            addView(segmented, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        overviewSegmented = segmented
        page.addView(tabBar, matchWrap(dp(12)))

        val listHost = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        overviewListHost = listHost
        page.addView(listHost, matchWrap(dp(4)))
        populateOverviewList(listHost, snapshot)
    }

    private fun populateOverviewList(container: LinearLayout, snapshot: List<PluginPermissionItem>) {
        container.removeAllViews()
        if (byPlugin) {
            if (snapshot.isEmpty()) {
                addNoticeBanner(container, activity.getString(R.string.plugin_permission_no_plugins), DiagnosticStatusTone.INFO)
            }
            snapshot.forEach { addPluginRow(container, it) }
        } else {
            PluginPermission.entries.forEach { type ->
                val requested = snapshot.filter { type in it.state.requestedPermissions }
                val granted = requested.count { type in it.state.grantedPermissions }
                addRow(
                    container = container,
                    title = permissionLabel(type),
                    detail = activity.getString(R.string.plugin_permission_type_count, granted, requested.size)
                ) {
                    permission = type
                    render(navigated = true)
                }
            }
        }
    }

    private fun renderPermission(type: PluginPermission, snapshot: List<PluginPermissionItem>) {
        val (granted, notGranted) = snapshot.filter { type in it.state.requestedPermissions }
            .partition { type in it.state.grantedPermissions }
        listOf(
            R.string.plugin_permission_granted to granted,
            R.string.plugin_permission_not_granted to notGranted
        ).forEachIndexed { sectionIndex, (heading, plugins) ->
            addText(
                "${activity.getString(heading)} (${plugins.size})",
                heading = true,
                topMarginDp = if (sectionIndex == 0) 6 else 18
            )
            if (plugins.isEmpty()) {
                addNoticeBanner(page, activity.getString(R.string.plugin_permission_group_empty), DiagnosticStatusTone.INFO)
            }
            plugins.forEach { addPluginRow(page, it) }
        }
    }

    private fun addPluginRow(container: LinearLayout, item: PluginPermissionItem) {
        val state = item.state
        val summary = if (state.requestedPermissions.isEmpty()) {
            activity.getString(R.string.plugin_permission_no_requests)
        } else {
            activity.getString(
                R.string.plugin_permission_type_count,
                state.requestedPermissions.count { it in state.grantedPermissions },
                state.requestedPermissions.size
            )
        }
        addRow(container, item.displayName, summary) {
            pluginId = state.entry.pluginId
            render(navigated = true)
        }
    }

    private fun renderPlugin(item: PluginPermissionItem) {
        val state = item.state
        val entry = state.entry
        val darkTheme = activity.resources.configuration.isUiInNightMode

        val infoCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = host.skinCardBackground(host.monetColors.surfaceVariant, 15f)
            activity.enablePassiveElasticCard(this, 15f)
            addView(TextView(activity).apply {
                text = activity.getString(R.string.plugin_permission_plugin_identity, entry.pluginId, entry.versionName)
                textSize = 13f
                alpha = 0.78f
                setTextColor(activity.getColor(R.color.colorTextDark))
            }, matchWrap())
            val chips = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(
                    statusChip(
                        text = activity.getString(
                            if (entry.enabled) R.string.plugin_permission_plugin_enabled
                            else R.string.plugin_permission_plugin_disabled
                        ),
                        tone = if (entry.enabled) DiagnosticStatusTone.OK else DiagnosticStatusTone.INFO,
                        darkTheme = darkTheme
                    ),
                    LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                )
                if (item.isQuarantined) {
                    addView(
                        statusChip(
                            text = activity.getString(R.string.plugin_groups_member_quarantined),
                            tone = DiagnosticStatusTone.ACTION_REQUIRED,
                            darkTheme = darkTheme
                        ),
                        LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6) }
                    )
                }
            }
            addView(chips, matchWrap(dp(8)))
        }
        page.addView(infoCard, matchWrap(dp(4)))

        if (state.requestedPermissions.isEmpty()) {
            addNoticeBanner(page, activity.getString(R.string.plugin_permission_no_requests), DiagnosticStatusTone.INFO)
        }
        state.requestedPermissions.sortedBy { it.level }.forEach { type ->
            val granted = type in state.grantedPermissions
            val status = activity.getString(if (granted) R.string.plugin_permission_granted else R.string.plugin_permission_not_granted)
            val subtitle = if (type in entry.permissions) status else activity.getString(R.string.plugin_permission_inherited, status)
            val chip = statusChip(
                text = status,
                tone = if (granted) DiagnosticStatusTone.OK else DiagnosticStatusTone.ATTENTION,
                darkTheme = darkTheme
            )
            page.addView(
                pluginManagerNavigationRow(
                    host = host,
                    title = permissionLabel(type),
                    detail = subtitle,
                    onClick = null,
                    trailingView = chip
                ),
                matchWrap(dp(8))
            )
        }
        if (item.isQuarantined) {
            addNoticeBanner(page, activity.getString(R.string.plugin_permission_quarantined), DiagnosticStatusTone.ACTION_REQUIRED)
        }
        if (state.canAuthorize || state.canRevoke) {
            addNoticeBanner(page, activity.getString(R.string.plugin_permission_package_scope), DiagnosticStatusTone.INFO)
        }
        if (state.canAuthorize && !item.isQuarantined) {
            addAction(activity.getString(R.string.plugin_permission_authorize), filled = true) {
                confirm(item, authorize = true, anchor = it)
            }
        }
        if (state.canRevoke) {
            addAction(activity.getString(R.string.plugin_permission_revoke), filled = false) {
                confirm(item, authorize = false, anchor = it)
            }
        }
    }

    private fun confirm(item: PluginPermissionItem, authorize: Boolean, anchor: View) {
        if (closed || changing || host.currentActiveDialog() != null) return
        val entry = item.state.entry
        val label = activity.getString(if (authorize) R.string.plugin_permission_authorize else R.string.plugin_permission_revoke)
        val submit: () -> Unit = {
            if (!closed && !changing) {
                changing = true
                request++
                render()
                PluginManagementDialogController.changePluginPermission(host, entry, authorize) { changed ->
                    if (!closed) {
                        val message = when {
                            !changed -> R.string.plugin_permission_change_failed
                            authorize -> R.string.plugin_permission_authorized
                            else -> R.string.plugin_permission_revoked
                        }
                        Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
                        load(afterChange = true)
                    }
                }
            }
        }
        if (authorize) {
            PluginInstallPreviewDialog.confirmInstalledPermissions(
                host = host,
                entry = entry,
                displayName = item.displayName,
                parentDialog = null,
                anchor = anchor,
                onConfirm = submit,
                onCancel = {},
                actionLabel = label,
                actionDescription = activity.getString(R.string.plugin_permission_package_scope)
            )
        } else {
            PluginInstallPreviewDialog.showConfirmAction(
                host = host,
                title = label,
                anchor = anchor,
                message = activity.getString(R.string.plugin_permission_revoke_message, item.displayName),
                confirmLabel = label,
                cancelLabel = activity.getString(android.R.string.cancel),
                onConfirm = submit,
                onCancel = {}
            )
        }
    }

    private fun permissionLabel(type: PluginPermission): String = PluginInstallPreviewDialog.permissionLabel(activity, type)

    private fun addText(value: String, heading: Boolean = false, topMarginDp: Int = if (heading) 16 else 4) {
        page.addView(TextView(activity).apply {
            text = value
            textSize = if (heading) 15f else 13f
            if (!heading) alpha = 0.78f
            setTextColor(activity.getColor(if (heading) R.color.colorTextGray else R.color.colorTextDark))
            if (heading) {
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                ViewCompat.setAccessibilityHeading(this, true)
            }
        }, matchWrap(dp(topMarginDp)))
    }

    private fun addNoticeBanner(container: LinearLayout, text: String, tone: DiagnosticStatusTone) {
        val darkTheme = activity.resources.configuration.isUiInNightMode
        val accent = DiagnosticStatusPalette.color(tone, darkTheme)
        container.addView(TextView(activity).apply {
            this.text = text
            setTextColor(accent)
            textSize = 12.5f
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            val recipe = DrawingRecipe.of(
                ShapeSpec.roundRect(Length.dp(12f)),
                FillSpec.solid(ColorUtils.setAlphaComponent(accent, 0x1E))
            )
            background = RecipeDrawable.forView(this, recipe)
        }, matchWrap(dp(10)))
    }

    private fun statusChip(text: String, tone: DiagnosticStatusTone, darkTheme: Boolean): TextView {
        val accent = DiagnosticStatusPalette.color(tone, darkTheme)
        return TextView(activity).apply {
            this.text = text
            textSize = 11f
            setTextColor(activity.getColor(R.color.colorTextGray))
            setPadding(dp(8), dp(3), dp(8), dp(3))
            val recipe = DrawingRecipe.of(
                ShapeSpec.roundRect(Length.dp(9f)),
                FillSpec.solid(ColorUtils.setAlphaComponent(accent, 0x28))
            )
            background = RecipeDrawable.forView(this, recipe)
            host.skinStatusChip(this, accent)
        }
    }

    private fun addRow(container: LinearLayout, title: String, detail: String, onClick: ((View) -> Unit)? = null) {
        container.addView(pluginManagerNavigationRow(host, title, detail, onClick), matchWrap(dp(8)))
    }

    private fun addAction(label: String, filled: Boolean, onClick: (View) -> Unit) {
        page.addView(action(label, filled, onClick).apply { isEnabled = !changing }, matchWrap(dp(12)))
    }

    private fun action(label: String, filled: Boolean, onClick: (View) -> Unit): TextView = TextView(activity).apply {
        text = label
        textSize = 14f
        gravity = Gravity.CENTER
        minHeight = dp(48)
        setPadding(dp(14), dp(10), dp(14), dp(10))
        setTextColor(if (filled) host.monetColors.onPrimary else activity.getColor(R.color.colorTextGray))
        if (filled) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        foreground = activity.skinSelfRippleBackground(14f)
        host.skinActionButton(this, filled, 14f)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick(it) }
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    companion object {
        private const val KEY_BY_PLUGIN = "by_plugin"
        private const val KEY_PERMISSION = "permission"
        private const val KEY_PLUGIN = "plugin"

        fun entry(host: PluginModalHost, open: (View) -> Unit): View = pluginManagerNavigationRow(
            host = host,
            title = host.activity.getString(R.string.plugin_permission_center_title),
            detail = host.activity.getString(R.string.plugin_permission_center_entry_summary),
            onClick = open,
            iconRes = R.drawable.ic_plugin_permissions,
            originRegistry = PluginPermissionCenterTransitionOriginRegistry
        ).apply { id = R.id.plugin_permission_center_entry }
    }
}

internal fun pluginManagerNavigationRow(
    host: PluginModalHost,
    title: String,
    detail: String,
    onClick: ((View) -> Unit)?,
    @DrawableRes iconRes: Int? = null,
    originRegistry: PluginEntryTransitionOriginRegistry? = null,
    trailingView: View? = null
): View {
    val activity = host.activity
    val density = activity.resources.displayMetrics.density
    fun dp(value: Int) = (value * density).toInt()
    lateinit var titleView: TextView
    return LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(60)
        clipChildren = false
        clipToPadding = false
        setPaddingRelative(dp(15), dp(12), dp(14), dp(12))
        background = host.skinCardBackground(host.monetColors.surfaceVariant, 15f)
        if (iconRes != null) {
            addView(ImageView(activity).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(host.monetColors.primary)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(12) })
        }
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            titleView = TextView(activity).apply {
                id = R.id.plugin_nav_row_title
                text = title
                textSize = 15f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(activity.getColor(R.color.colorTextGray))
            }
            addView(titleView, matchWrap())
            addView(TextView(activity).apply {
                text = detail
                textSize = 12.5f
                alpha = 0.74f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(activity.getColor(R.color.colorTextDark))
            }, matchWrap(dp(3)))
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (trailingView != null) {
            addView(trailingView, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(10) })
        }
        if (onClick != null) {
            foreground = activity.skinSelfRippleBackground(15f)
            isClickable = true
            isFocusable = true
            ViewCompat.setScreenReaderFocusable(this, true)
            setOnClickListener { onClick(it) }
            addView(ImageView(activity).apply {
                setImageResource(R.drawable.ic_plugin_permission_forward)
                imageTintList = ColorStateList.valueOf(activity.getColor(R.color.colorTextDark))
                alpha = 0.72f
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(10) })
        } else {
            activity.enablePassiveElasticCard(this, 15f)
        }
        if (originRegistry != null) {
            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) {
                    val sourceWindow = activity.findViewById<View>(android.R.id.content) ?: return
                    originRegistry.register(view, titleView, sourceWindow)
                }

                override fun onViewDetachedFromWindow(view: View) {
                    originRegistry.clear(view)
                }
            })
        }
    }
}

private fun matchWrap(top: Int = 0) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = top }

/** Only explicit permission routes and Back may change the hierarchy. Each page owns its
 * vertical scrolling, while LCE handles motion, accessibility isolation and interrupted travel. */
private class PermissionPages(context: Context) : LumenPagePager(context) {
    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isFocusable = false
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean = !isSettled
    override fun onTouchEvent(event: MotionEvent): Boolean = !isSettled
    override fun canScrollHorizontally(direction: Int): Boolean = false

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean = when (action) {
        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id,
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id -> false
        else -> super.performAccessibilityAction(action, arguments)
    }
}
