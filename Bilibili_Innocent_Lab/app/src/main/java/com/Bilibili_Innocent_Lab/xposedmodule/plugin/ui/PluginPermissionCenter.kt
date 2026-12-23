// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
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
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.widget.NestedScrollView
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.DiagnosticStatusPalette
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.DiagnosticStatusTone
import com.Bilibili_Innocent_Lab.xposedmodule.ui.interaction.ElasticInteractionController
import com.bilab.plugin.api.model.PluginPermission
import com.lumen.coacervation.engine.motion.pager.LumenInlinePager
import com.lumen.coacervation.engine.motion.pager.LumenPageScrollView
import com.lumen.coacervation.engine.widget.LumenSegmentScrubBar
import com.lumen.coacervation.engine.widget.NavigationBarColors
import io.github.jichuo1.meguviz.android.extensions.isUiInNightMode
import io.github.jichuo1.meguviz.android.extensions.toast
import io.github.jichuo1.meguviz.drawable.android.RecipeDrawable
import io.github.jichuo1.meguviz.drawable.model.DrawingRecipe
import io.github.jichuo1.meguviz.drawable.model.FillSpec
import io.github.jichuo1.meguviz.drawable.model.Length
import io.github.jichuo1.meguviz.drawable.model.ShapeSpec

/** Embedded permission views shared by the permission center, category and plugin detail Activities. */
internal class PluginPermissionCenter(
    private val host: PluginModalHost,
    content: LinearLayout,
    private val route: Route = Route.Overview,
    private val onTitleResolved: (String) -> Unit = {},
    private val onOpenPermission: (PluginPermission, View, TextView) -> Unit = { _, _, _ -> },
    private val onOpenPlugin: (PluginPermissionItem, View, TextView) -> Unit = { _, _, _ -> },
    savedState: Bundle? = null
) {
    sealed interface Route {
        data object Overview : Route
        data class Category(val permission: PluginPermission) : Route
        data class PluginDetail(val pluginId: String) : Route
    }

    private val activity = host.activity
    private var byPlugin = savedState?.getBoolean(KEY_BY_PLUGIN) == true
    private var pendingScrollY = savedState?.getInt(KEY_SCROLL_Y, 0)?.coerceAtLeast(0) ?: 0
    private var pendingTypeScrollY = savedState?.getInt(
        KEY_SCROLL_Y_TYPE,
        if (!byPlugin) pendingScrollY else 0
    )?.coerceAtLeast(0) ?: 0
    private var pendingPluginScrollY = savedState?.getInt(
        KEY_SCROLL_Y_PLUGIN,
        if (byPlugin) pendingScrollY else 0
    )?.coerceAtLeast(0) ?: 0
    private var items: List<PluginPermissionItem>? = null
    private var loadFailed = false
    private var changing = false
    private var request = 0L
    private var closed = false
    private var settledByScrub = false
    private var loadingSpinnerRunnable: Runnable? = null

    private val page = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
    }
    val scrollTarget: NestedScrollView = NestedScrollView(activity).apply {
        isFillViewport = true
        isVerticalFadingEdgeEnabled = false
        clipToPadding = false
        addView(page, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private var overviewShell: LinearLayout? = null
    private var overviewStatusHost: LinearLayout? = null
    private var overviewHeader: LinearLayout? = null
    private var overviewScrubBar: LumenSegmentScrubBar? = null
    private var overviewPager: LumenInlinePager? = null
    private var byPermissionScroll: LumenPageScrollView? = null
    private var byPluginScroll: LumenPageScrollView? = null
    private var byPermissionList: LinearLayout? = null
    private var byPluginList: LinearLayout? = null

    val scrollTargets: List<View>
        get() = if (route is Route.Overview) {
            listOfNotNull(byPermissionScroll, byPluginScroll)
        } else {
            listOf(scrollTarget)
        }

    init {
        if (route is Route.Overview) {
            installOverviewShell(content)
        } else {
            content.addView(scrollTarget, LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        PluginManagementDialogController.peekPermissionCenterItems()
            ?.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.displayName })
            ?.let { warm ->
                items = warm
                render()
                applyPendingScrollRestore()
            }
    }

    fun refresh() {
        if (!closed && !changing) load()
    }

    private fun cancelLoadingSpinner() {
        loadingSpinnerRunnable?.let(page::removeCallbacks)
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
                    render()
                }
            }
            loadingSpinnerRunnable = showSpinner
            page.postDelayed(showSpinner, 140L)
        }
        PluginManagementDialogController.loadPermissionCenter(host) { result ->
            if (closed || request != token) return@loadPermissionCenter
            cancelLoadingSpinner()
            val loaded = result.getOrNull()?.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.displayName })
            val needsRender = afterChange || items != loaded || loadFailed != result.isFailure
            if (afterChange) changing = false
            items = loaded
            loadFailed = result.isFailure
            if (needsRender) {
                render()
                applyPendingScrollRestore()
            }
        }
    }

    fun close() {
        cancelLoadingSpinner()
        byPermissionScroll?.onScrollPositionChanged = null
        byPluginScroll?.onScrollPositionChanged = null
        overviewScrubBar?.apply {
            onVisualMovement = null
            onScrubStart = null
            onScrub = null
            onScrubEnd = null
        }
        overviewPager?.apply {
            onPageSelected = {}
            onPositionChanged = {}
        }
        overviewShell = null
        overviewStatusHost = null
        overviewHeader = null
        overviewScrubBar = null
        overviewPager = null
        byPermissionScroll = null
        byPluginScroll = null
        byPermissionList = null
        byPluginList = null
        closed = true
        request++
    }

    fun saveState(): Bundle = Bundle().apply {
        putBoolean(KEY_BY_PLUGIN, byPlugin)
        if (route is Route.Overview) {
            val typeY = byPermissionScroll?.scrollY?.coerceAtLeast(0) ?: 0
            val pluginY = byPluginScroll?.scrollY?.coerceAtLeast(0) ?: 0
            putInt(KEY_SCROLL_Y_TYPE, typeY)
            putInt(KEY_SCROLL_Y_PLUGIN, pluginY)
            putInt(KEY_SCROLL_Y, if (byPlugin) pluginY else typeY)
        } else {
            putInt(KEY_SCROLL_Y, scrollTarget.scrollY.coerceAtLeast(0))
        }
    }

    private fun applyPendingScrollRestore() {
        if (route is Route.Overview) {
            val typeY = pendingTypeScrollY
            val pluginY = pendingPluginScrollY
            pendingTypeScrollY = 0
            pendingPluginScrollY = 0
            pendingScrollY = 0
            if (typeY > 0) {
                byPermissionScroll?.let { scroll ->
                    scroll.post { if (!closed) scroll.scrollTo(0, typeY) }
                }
            }
            if (pluginY > 0) {
                byPluginScroll?.let { scroll ->
                    scroll.post { if (!closed) scroll.scrollTo(0, pluginY) }
                }
            }
            return
        }
        val restoreY = pendingScrollY
        if (restoreY <= 0) return
        pendingScrollY = 0
        scrollTarget.post {
            if (!closed) scrollTarget.scrollTo(0, restoreY)
        }
    }

    private fun installOverviewShell(content: LinearLayout) {
        val shell = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        val statusHost = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            visibility = View.GONE
        }
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            visibility = View.GONE
            addView(summaryTextView(activity.getString(R.string.plugin_permission_center_summary)), matchWrap(dp(4)))
        }

        val permissionList = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(0, dp(4), 0, dp(4))
        }
        val pluginList = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(0, dp(4), 0, dp(4))
        }
        val permissionScroll = createInlinePageScroll(permissionList)
        val pluginScroll = createInlinePageScroll(pluginList)

        val inlinePager = LumenInlinePager(activity).apply {
            clipChildren = false
            clipToPadding = false
            visibility = View.GONE
            addView(permissionScroll, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(pluginScroll, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }

        val scrubBar = LumenSegmentScrubBar(activity, null).apply {
            tag = ElasticInteractionController.COOPERATIVE_TAG
            onVisualMovement = { host.notifyPreparedSkinSurfaceTransformChanged(it) }
            onScrubStart = { inlinePager.beginScrub() }
            onScrub = LumenSegmentScrubBar.OnScrubListener { inlinePager.scrubTo(it) }
            onScrubEnd = { _, velocity ->
                settledByScrub = true
                inlinePager.endScrub(velocity)
                post { settledByScrub = false }
            }
            configure(
                labels = listOf(
                    activity.getString(R.string.plugin_permission_browse_type),
                    activity.getString(R.string.plugin_permission_browse_plugin)
                ),
                colors = NavigationBarColors(
                    text = activity.getColor(R.color.colorTextGray),
                    selectedText = host.monetColors.primary,
                    highlight = host.monetColors.primary
                ),
                thumbBackground = selectionThumbBackground(12f),
                trackBackground = RecipeDrawable(
                    DrawingRecipe.of(ShapeSpec.roundRect(Length.dp(12f)), FillSpec.solid(Color.TRANSPARENT)),
                    activity.resources.displayMetrics.density
                ),
                selectedIndex = if (byPlugin) 1 else 0
            ) { index ->
                if (settledByScrub) {
                    settledByScrub = false
                } else {
                    inlinePager.selectPage(index)
                }
            }
        }
        inlinePager.onPageSelected = { index ->
            byPlugin = index == 1
            scrubBar.setSelectedIndex(index)
        }
        inlinePager.onPositionChanged = {
            host.notifyPreparedSkinPositionChanged()
        }
        inlinePager.selectPage(if (byPlugin) 1 else 0, animate = false)

        val tabBar = FrameLayout(activity).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = host.skinCardBackground(host.monetColors.surfaceVariant, 16f)
            addView(scrubBar, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        header.addView(tabBar, matchWrap(dp(12)))

        shell.addView(statusHost, matchWrap())
        shell.addView(header, matchWrap())
        shell.addView(inlinePager, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = dp(4) })
        content.addView(shell, LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        overviewShell = shell
        overviewStatusHost = statusHost
        overviewHeader = header
        overviewScrubBar = scrubBar
        overviewPager = inlinePager
        byPermissionScroll = permissionScroll
        byPluginScroll = pluginScroll
        byPermissionList = permissionList
        byPluginList = pluginList
    }

    private fun createInlinePageScroll(body: LinearLayout): LumenPageScrollView =
        LumenPageScrollView(activity, {}, {}).apply {
            isFillViewport = true
            isVerticalFadingEdgeEnabled = false
            clipChildren = false
            clipToPadding = false
            onScrollPositionChanged = { host.notifyPreparedSkinScrollPositionChanged(it) }
            addView(body, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }

    private fun selectionThumbBackground(radiusDp: Float): Drawable {
        val sample = View(activity).also { host.skinSelectionControl(it, radiusDp, selected = true) }
        return sample.background ?: RecipeDrawable.forView(
            sample,
            DrawingRecipe.of(
                ShapeSpec.roundRect(Length.dp(radiusDp)),
                FillSpec.solid(ColorUtils.setAlphaComponent(host.monetColors.primary, 0x26))
            )
        )
    }

    private fun summaryTextView(value: String): TextView = TextView(activity).apply {
        text = value
        textSize = 13f
        alpha = 0.78f
        setTextColor(activity.getColor(R.color.colorTextDark))
    }

    private fun render() {
        val snapshot = items
        val selectedPlugin = (route as? Route.PluginDetail)?.let { detail ->
            snapshot?.firstOrNull { it.state.entry.pluginId == detail.pluginId }
        }
        val pageTitle = when (route) {
            Route.Overview -> activity.getString(R.string.plugin_permission_center_title)
            is Route.Category -> permissionLabel(route.permission)
            is Route.PluginDetail -> selectedPlugin?.displayName ?: route.pluginId
        }
        ViewCompat.setAccessibilityPaneTitle(if (route is Route.Overview) overviewShell ?: page else page, pageTitle)
        if (selectedPlugin != null) onTitleResolved(selectedPlugin.displayName)

        if (route is Route.Overview) {
            renderOverviewState(snapshot)
            return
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
            route is Route.Category -> renderPermission(route.permission, snapshot)
            route is Route.PluginDetail -> {
                if (selectedPlugin != null) {
                    renderPlugin(selectedPlugin)
                } else {
                    addNoticeBanner(page, activity.getString(R.string.plugin_permission_no_plugins), DiagnosticStatusTone.INFO)
                }
            }
        }
        host.stylePreparedSkinControls(page)
        host.notifyPreparedSkinPositionChanged()
    }

    private fun renderOverviewState(snapshot: List<PluginPermissionItem>?) {
        val statusHost = overviewStatusHost ?: return
        val header = overviewHeader ?: return
        val pager = overviewPager ?: return
        val permissionList = byPermissionList ?: return
        val pluginList = byPluginList ?: return

        statusHost.removeAllViews()
        when {
            loadFailed -> {
                header.visibility = View.GONE
                pager.visibility = View.GONE
                statusHost.visibility = View.VISIBLE
                addNoticeBanner(statusHost, activity.getString(R.string.plugin_permission_load_failed), DiagnosticStatusTone.ATTENTION)
                statusHost.addView(
                    action(activity.getString(R.string.plugin_permission_retry), filled = false) { refresh() }
                        .apply { isEnabled = !changing },
                    matchWrap(dp(12))
                )
                host.stylePreparedSkinControls(statusHost)
            }
            snapshot == null -> {
                header.visibility = View.GONE
                pager.visibility = View.GONE
                statusHost.visibility = View.VISIBLE
                statusHost.addView(ProgressBar(activity), LinearLayout.LayoutParams(dp(36), dp(36)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = dp(24)
                })
            }
            else -> {
                statusHost.visibility = View.GONE
                header.visibility = View.VISIBLE
                pager.visibility = View.VISIBLE
                val targetIndex = if (byPlugin) 1 else 0
                if (pager.selectedPage != targetIndex) {
                    pager.selectPage(targetIndex, animate = false)
                    overviewScrubBar?.setSelectedIndex(targetIndex, animate = false)
                }
                populatePermissionList(permissionList, snapshot)
                populatePluginList(pluginList, snapshot)
                host.stylePreparedSkinControls(permissionList)
                host.stylePreparedSkinControls(pluginList)
            }
        }
        host.notifyPreparedSkinPositionChanged()
    }

    private fun populatePermissionList(container: LinearLayout, snapshot: List<PluginPermissionItem>) {
        container.removeAllViews()
        PluginPermission.entries.forEach { type ->
            val requested = snapshot.filter { type in it.state.requestedPermissions }
            val granted = requested.count { type in it.state.grantedPermissions }
            addRow(
                container = container,
                title = permissionLabel(type),
                detail = activity.getString(R.string.plugin_permission_type_count, granted, requested.size)
            ) { row ->
                val titleView = row.findViewById<TextView>(R.id.plugin_nav_row_title) ?: return@addRow
                onOpenPermission(type, row, titleView)
            }
        }
    }

    private fun populatePluginList(container: LinearLayout, snapshot: List<PluginPermissionItem>) {
        container.removeAllViews()
        if (snapshot.isEmpty()) {
            addNoticeBanner(container, activity.getString(R.string.plugin_permission_no_plugins), DiagnosticStatusTone.INFO)
        }
        snapshot.forEach { addPluginRow(container, it) }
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
        addRow(container, item.displayName, summary) { row ->
            val titleView = row.findViewById<TextView>(R.id.plugin_nav_row_title) ?: return@addRow
            onOpenPlugin(item, row, titleView)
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
                clipChildren = false
                clipToPadding = false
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
                        activity.toast(activity.getString(message), Toast.LENGTH_LONG)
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
            activity.enablePassiveElasticCard(this, 12f)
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
        private const val KEY_SCROLL_Y = "scroll_y"
        private const val KEY_SCROLL_Y_TYPE = "scroll_y_type"
        private const val KEY_SCROLL_Y_PLUGIN = "scroll_y_plugin"

        fun entry(host: PluginModalHost, open: (View) -> Unit): View = pluginManagerNavigationRow(
            host = host,
            title = host.activity.getString(R.string.plugin_permission_center_title),
            detail = host.activity.getString(R.string.plugin_permission_center_entry_summary),
            onClick = open,
            iconRes = R.drawable.ic_plugin_permissions
        ).apply { id = R.id.plugin_permission_center_entry }
    }
}

internal fun pluginManagerNavigationRow(
    host: PluginModalHost,
    title: String,
    detail: String,
    onClick: ((View) -> Unit)?,
    @DrawableRes iconRes: Int? = null,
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
            clipChildren = false
            clipToPadding = false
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
    }
}

private fun matchWrap(top: Int = 0) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = top }
