package com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.core.view.ViewCompat
import androidx.core.widget.NestedScrollView
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.bilab.plugin.api.model.PluginPermission
import com.lumen.coacervation.engine.motion.pager.LumenPagePager

/** Embedded browsing and package-level permission decisions for the plugin manager Activity. */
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

    private data class Destination(val byPlugin: Boolean, val permission: PluginPermission?, val pluginId: String?)

    private data class Page(val destination: Destination, val content: LinearLayout, val scroll: NestedScrollView)

    private val pages = PermissionPages(activity)
    private val history = mutableListOf<Page>()
    private val page: LinearLayout get() = history[pages.selectedPage].content
    val scrollTarget: NestedScrollView get() = history[pages.selectedPage].scroll

    init {
        content.addView(pages, LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addPage(Destination(byPlugin, null, null))
        if (permission != null) addPage(Destination(byPlugin, permission, null))
        if (pluginId != null) addPage(Destination(byPlugin, permission, pluginId))
        pages.selectPage(history.lastIndex, animate = false)
        pages.onPositionChanged = host::notifyPreparedSkinPositionChanged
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
            addView(scroll, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }

    private fun selectPage(animate: Boolean) {
        val target = Destination(byPlugin, permission, pluginId)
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

    private fun load(afterChange: Boolean = false) {
        val token = ++request
        if (items == null) {
            loadFailed = false
            render(navigated = true)
        }
        PluginManagementDialogController.loadPermissionCenter(host) { result ->
            if (closed || request != token) return@loadPermissionCenter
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
        pages.onPositionChanged = {}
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
        page.removeAllViews()
        val selectedPermission = permission
        val pageTitle = selectedPlugin?.displayName ?: selectedPermission?.let(::permissionLabel) ?: title
        ViewCompat.setAccessibilityPaneTitle(page, pageTitle)
        if (navigated || snapshot != null) onPage(pageTitle, scrollTarget)
        when {
            loadFailed -> {
                addText(activity.getString(R.string.plugin_permission_load_failed), heading = true)
                addAction(activity.getString(R.string.plugin_permission_retry), filled = false, onClick = { refresh() })
            }
            snapshot == null -> {
                page.addView(ProgressBar(activity), LinearLayout.LayoutParams(dp(36), dp(36)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = dp(20)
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
        val tabs = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
        }
        listOf(R.string.plugin_permission_browse_type, R.string.plugin_permission_browse_plugin)
            .forEachIndexed { index, label ->
                val selectPlugin = index == 1
                tabs.addView(action(activity.getString(label), filled = byPlugin == selectPlugin) {
                    if (byPlugin != selectPlugin) {
                        byPlugin = selectPlugin
                        render(navigated = true)
                    }
                }.apply { isSelected = byPlugin == selectPlugin }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    if (selectPlugin) marginStart = dp(8)
                })
            }
        page.addView(tabs, matchWrap(dp(12)))
        if (byPlugin) {
            if (snapshot.isEmpty()) addText(activity.getString(R.string.plugin_permission_no_plugins))
            snapshot.forEach { addPluginRow(it) }
        } else {
            PluginPermission.entries.forEach { type ->
                val requested = snapshot.filter { type in it.state.requestedPermissions }
                val granted = requested.count { type in it.state.grantedPermissions }
                addRow(
                    permissionLabel(type),
                    activity.getString(R.string.plugin_permission_type_count, granted, requested.size)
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
        ).forEach { (heading, plugins) ->
            addText(activity.getString(heading), heading = true)
            if (plugins.isEmpty()) addText(activity.getString(R.string.plugin_permission_group_empty))
            plugins.forEach { addPluginRow(it) }
        }
    }

    private fun addPluginRow(item: PluginPermissionItem) {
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
        addRow(item.displayName, summary) {
            pluginId = state.entry.pluginId
            render(navigated = true)
        }
    }

    private fun renderPlugin(item: PluginPermissionItem) {
        val state = item.state
        val entry = state.entry
        addText(activity.getString(R.string.plugin_permission_plugin_identity, entry.pluginId, entry.versionName))
        addText(activity.getString(if (entry.enabled) R.string.plugin_permission_plugin_enabled
            else R.string.plugin_permission_plugin_disabled))

        if (state.requestedPermissions.isEmpty()) addText(activity.getString(R.string.plugin_permission_no_requests))
        state.requestedPermissions.sortedBy { it.level }.forEach { type ->
            val status = activity.getString(if (type in state.grantedPermissions) R.string.plugin_permission_granted
                else R.string.plugin_permission_not_granted)
            val subtitle = if (type in entry.permissions) status else activity.getString(R.string.plugin_permission_inherited, status)
            addRow(permissionLabel(type), subtitle)
        }
        if (item.isQuarantined) addText(activity.getString(R.string.plugin_permission_quarantined))
        if (state.canAuthorize || state.canRevoke) {
            addText(activity.getString(R.string.plugin_permission_package_scope))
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

    private fun addText(value: String, heading: Boolean = false) {
        page.addView(TextView(activity).apply {
            text = value
            textSize = if (heading) 16f else 14f
            setTextColor(activity.getColor(if (heading) R.color.colorTextGray else R.color.colorTextDark))
            if (heading) {
                typeface = Typeface.DEFAULT_BOLD
                ViewCompat.setAccessibilityHeading(this, true)
            }
        }, matchWrap(dp(if (heading) 18 else 6)))
    }

    private fun addRow(title: String, detail: String, onClick: ((View) -> Unit)? = null) {
        page.addView(pluginManagerNavigationRow(host, title, detail, onClick), matchWrap(dp(8)))
    }

    private fun addAction(label: String, filled: Boolean, onClick: (View) -> Unit) {
        page.addView(action(label, filled, onClick).apply { isEnabled = !changing }, matchWrap(dp(10)))
    }

    private fun action(label: String, filled: Boolean, onClick: (View) -> Unit): TextView = TextView(activity).apply {
        text = label
        textSize = 14f
        gravity = Gravity.CENTER
        minHeight = dp(48)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        setTextColor(if (filled) host.monetColors.onPrimary else activity.getColor(R.color.colorTextGray))
        background = host.skinCardBackground(if (filled) host.monetColors.primary else host.monetColors.surfaceVariant, 14f)
        foreground = activity.skinSelfRippleBackground(14f)
        host.skinActionButton(this, filled, 14f)
        isFocusable = true
        setOnClickListener { onClick(it) }
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    companion object {
        private const val KEY_BY_PLUGIN = "by_plugin"
        private const val KEY_PERMISSION = "permission"
        private const val KEY_PLUGIN = "plugin"

        fun entry(host: PluginModalHost, open: (View) -> Unit): View = pluginManagerNavigationRow(
            host,
            host.activity.getString(R.string.plugin_permission_center_title),
            host.activity.getString(R.string.plugin_permission_center_entry_summary),
            open,
            iconRes = R.drawable.ic_plugin_permissions
        ).apply { id = R.id.plugin_permission_center_entry }
    }
}

internal fun pluginManagerNavigationRow(
    host: PluginModalHost,
    title: String,
    detail: String,
    onClick: ((View) -> Unit)?,
    @DrawableRes iconRes: Int? = null
): View {
    val activity = host.activity
    val density = activity.resources.displayMetrics.density
    fun dp(value: Int) = (value * density).toInt()
    return LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(60)
        setPaddingRelative(dp(14), dp(10), dp(14), dp(10))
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
            addView(TextView(activity).apply {
                text = title
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(activity.getColor(R.color.colorTextGray))
            }, matchWrap())
            addView(TextView(activity).apply {
                text = detail
                textSize = 13f
                setTextColor(activity.getColor(R.color.colorTextDark))
            }, matchWrap(dp(3)))
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (onClick != null) {
            foreground = activity.skinSelfRippleBackground(15f)
            isFocusable = true
            ViewCompat.setScreenReaderFocusable(this, true)
            setOnClickListener { onClick(it) }
            addView(ImageView(activity).apply {
                setImageResource(R.drawable.ic_plugin_permission_forward)
                imageTintList = ColorStateList.valueOf(activity.getColor(R.color.colorTextDark))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(10) })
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
