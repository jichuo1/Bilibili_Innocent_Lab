// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Typeface
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.group.PluginGroup
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.group.PluginGroupStore
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.AdaptiveWindowLayout
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.BoundedModalContainer
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.DiagnosticStatusPalette
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.DiagnosticStatusTone
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.ModalPresenter
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.SettingsSearchItem
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.SettingsSearchMatcher
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.usableWindowSizePx
import com.Bilibili_Innocent_Lab.xposedmodule.ui.interaction.ElasticInteractionController
import com.lumen.coacervation.engine.controls.LumenReorderCallback
import com.lumen.coacervation.engine.controls.ReorderMotion
import com.lumen.coacervation.engine.motion.reorder.ReorderDepthMotion
import io.github.jichuo1.meguviz.android.extensions.isUiInNightMode
import io.github.jichuo1.meguviz.android.extensions.toast

internal data class PluginGroupMember(val entry: PluginIndexEntry, val name: String, val quarantined: Boolean)
internal data class PluginGroupManagementState(val groups: List<PluginGroup>, val installed: List<PluginGroupMember>)

internal sealed interface PluginGroupEdit {
    data class Create(val name: String, val firstMemberId: String? = null) : PluginGroupEdit
    data class Rename(val id: String, val name: String) : PluginGroupEdit
    data class Dissolve(val id: String) : PluginGroupEdit
    data class ReorderGroup(val id: String, val delta: Int) : PluginGroupEdit
    data class ReorderMember(val id: String, val pluginId: String, val delta: Int) : PluginGroupEdit
    data class MovePlugin(
        val pluginId: String,
        val groupId: String?,
        val anchorPluginId: String? = null,
        val placeAfterAnchor: Boolean = false
    ) : PluginGroupEdit
}

internal enum class PluginGroupBulkAction(@StringRes val label: Int, @StringRes val message: Int) {
    ENABLE(R.string.plugin_groups_enable_all, R.string.plugin_groups_enable_confirm),
    DISABLE(R.string.plugin_groups_disable_all, R.string.plugin_groups_disable_confirm),
    UNINSTALL(R.string.plugin_groups_uninstall_all, R.string.plugin_groups_uninstall_confirm)
}

internal object PluginGroupReorderRules {
    data class GroupSwapState(
        val targetKey: String? = null,
        val direction: Int = 0,
        val pointerY: Float = 0f
    )

    data class GroupMoveDecision(
        val landingIndex: Int,
        val nextState: GroupSwapState
    )

    fun canDragRow(isCustomGroup: Boolean, isMember: Boolean, customGroupCount: Int): Boolean = when {
        isCustomGroup -> customGroupCount > 1
        isMember -> customGroupCount > 0
        else -> false
    }

    /**
     * Allows every plugin row to yield smoothly across both grouped and ungrouped neighbors
     * as long as it never crosses above the top group header at index 0.
     */
    fun resolveMemberMove(from: Int, to: Int): Int? =
        if (from <= 0 || to <= 0 || from == to) null else to

    /**
     * Computes a single atomic landing index for a folded custom group header while blocking
     * immediate opposite-direction bounce-back until the pointer moves back past [reversalThresholdPx].
     */
    fun resolveGroupMove(
        from: Int,
        to: Int,
        pointerY: Float,
        reversalThresholdPx: Float,
        previousSwap: GroupSwapState,
        isCustomGroupAt: (Int) -> Boolean,
        keyAt: (Int) -> String?,
        groupHeaderFor: (Int) -> Int,
        lastGroupPosition: (Int) -> Int
    ): GroupMoveDecision? {
        if (from < 0 || to < 0 || from == to || !isCustomGroupAt(from)) return null
        val targetHeaderPos = groupHeaderFor(to)
        if (targetHeaderPos < 0 || targetHeaderPos == from || !isCustomGroupAt(targetHeaderPos)) return null
        val targetKey = keyAt(targetHeaderPos) ?: return null
        val direction = if (from < targetHeaderPos) 1 else -1
        if (previousSwap.targetKey == targetKey && previousSwap.direction == -direction) {
            val movedTowardNewDirection = (pointerY - previousSwap.pointerY) * direction
            if (movedTowardNewDirection < reversalThresholdPx) return null
        }
        val landing = if (direction > 0) lastGroupPosition(targetHeaderPos) else targetHeaderPos
        if (landing == from) return null
        return GroupMoveDecision(
            landingIndex = landing,
            nextState = GroupSwapState(
                targetKey = targetKey,
                direction = direction,
                pointerY = pointerY
            )
        )
    }
}

/** Management uses one vertically recycling list for group headers and installed members. */
internal class PluginGroupManagementPage(
    private val host: PluginModalHost,
    private val root: LinearLayout,
    private val onImport: () -> Unit,
    private val onExport: (PluginGroup) -> Unit,
    onScrollChanged: (View) -> Unit,
    initialQuery: String = ""
) {
    private val activity = host.activity
    private val menus = mutableSetOf<Dialog>()
    private var closed = false
    private var working = false
    private var loadToken = 0L
    private var state: PluginGroupManagementState? = null
    private var loadingTextRunnable: Runnable? = null
    var searchQuery = initialQuery
        private set
    private var handleKey: String? = null
    private var draggedRow: Row? = null
    private var dragMoved = false
    private var dragCancelled = false
    private var lastTouchY = 0f
    private var foldedGroupKey: String? = null
    private var foldedGroupMembers: List<Row.Member> = emptyList()
    private var groupSwapState = PluginGroupReorderRules.GroupSwapState()
    private val inDrag: Boolean get() = reorder.isDragging || draggedRow != null
    private var installedIds: Set<String> = emptySet()
    private val adapter = RowsAdapter()
    private val list = object : RecyclerView(activity) {
        private var ignoreUntilUp = false

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // Do not start another edit while the previous drop is settling or being saved.
                    ignoreUntilUp = inDrag || working
                    lastTouchY = event.y
                    if (!ignoreUntilUp) {
                        dragCancelled = false
                        dragMoved = false
                        groupSwapState = PluginGroupReorderRules.GroupSwapState()
                        handleKey = findChildViewUnder(event.x, event.y)?.let { child ->
                            val holder = getChildViewHolder(child) as? Holder
                            holder?.dragKeyAt(event.x - child.x, event.y - child.y)
                        }
                    }
                }
                MotionEvent.ACTION_MOVE -> if (!ignoreUntilUp) {
                    lastTouchY = event.y
                }
                MotionEvent.ACTION_CANCEL -> if (!ignoreUntilUp) {
                    dragCancelled = true
                }
            }
            return ignoreUntilUp || super.dispatchTouchEvent(event)
        }
    }.apply {
        layoutManager = LinearLayoutManager(activity)
        this.adapter = this@PluginGroupManagementPage.adapter
        clipChildren = false
        clipToPadding = false
        (itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        (itemAnimator as? DefaultItemAnimator)?.moveDuration = 240
        addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun onDrawOver(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
                if (inDrag || parent.itemAnimator?.isRunning == true) {
                    host.notifyPreparedSkinSurfaceTransformChanged(parent)
                }
            }
        })
        addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dx != 0 || dy != 0) onScrollChanged(recyclerView)
            }
        })
    }
    private val create = toolbarActionButton(R.string.plugin_groups_create, filled = true) { promptName(null, it) }
    private val importButton = toolbarActionButton(R.string.plugin_groups_import, filled = false) { if (!working) onImport() }
    private val feedback = TextView(activity).apply {
        setTextColor(activity.getColor(R.color.colorTextDark))
        textSize = 12.5f
        alpha = 0.78f
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        setPadding(dp(4), dp(8), dp(4), dp(6))
    }
    private val reorderMotion = ReorderDepthMotion().apply {
        onVisualMovement = { host.notifyPreparedSkinSurfaceTransformChanged(it) }
    }
    private val reorder: LumenReorderCallback = LumenReorderCallback(
        canDrag = { position ->
            val row = adapter.row(position)
            !reorder.isDragging && row != null && row.key == handleKey && canDrag(row)
        },
        onMove = ::previewMove,
        onDrop = { position ->
            val dragged = draggedRow
            val moved = dragMoved
            val cancelled = dragCancelled
            val foldedKey = foldedGroupKey
            val foldedMembers = foldedGroupMembers
            draggedRow = null
            dragMoved = false
            dragCancelled = false
            handleKey = null
            foldedGroupKey = null
            foldedGroupMembers = emptyList()
            groupSwapState = PluginGroupReorderRules.GroupSwapState()
            if (!closed) {
                val edit = if (!cancelled && moved && position >= 0 && dragged != null) {
                    resolveEditAfterDrop(dragged)
                } else null
                if (!cancelled && foldedKey != null && foldedMembers.isNotEmpty()) {
                    adapter.insertMembersAfterGroup(foldedKey, foldedMembers)
                }
                if (edit != null) {
                    submit(edit, retainDraggedOrder = true)
                } else if (cancelled || moved) {
                    render()
                } else {
                    host.notifyPreparedSkinPositionChanged()
                }
            }
        },
        motion = object : ReorderMotion {
            override fun onLift(view: View, targetScale: Float) = reorderMotion.lift(view, targetScale)
            override fun onDrop(view: View) = reorderMotion.drop(view)
        },
        onVisualMovement = { host.notifyPreparedSkinSurfaceTransformChanged(it) }
    )
    private val dragHelper = ItemTouchHelper(reorder)

    val importAnchor: View get() = importButton
    val scrollTarget: View get() = list

    init {
        root.removeAllViews()
        ViewCompat.setAccessibilityPaneTitle(root, activity.getString(R.string.plugin_groups_title))
        val actions = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
            addView(create, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(
                importButton,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) }
            )
        }
        root.addView(actions, matchWrap())
        root.addView(EditText(activity).apply {
            id = R.id.plugin_groups_search
            hint = activity.getString(R.string.plugin_groups_search)
            setSingleLine(true)
            textSize = 14f
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPaddingRelative(dp(14), dp(11), dp(14), dp(11))
            setTextColor(activity.getColor(R.color.colorTextDark))
            setHintTextColor(ColorUtils.setAlphaComponent(activity.getColor(R.color.colorTextGray), 0x88))
            setText(initialQuery)
            setSelection(text.length)
            doAfterTextChanged {
                searchQuery = it?.toString().orEmpty()
                if (!inDrag && !working) render()
            }
        }, matchWrap(dp(10)))
        root.addView(feedback, matchWrap())
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        dragHelper.attachToRecyclerView(list)
        host.stylePreparedSkinControls(root)
        PluginManagementDialogController.peekGroupManagementState()?.let { warm ->
            state = warm
            render()
        }
    }

    fun refresh() = loadGroupState()

    private fun cancelLoadingTextTimer() {
        loadingTextRunnable?.let(root::removeCallbacks)
        loadingTextRunnable = null
    }

    private fun loadGroupState(afterEdit: Boolean = false) {
        if (closed || inDrag || (working && !afterEdit)) return
        val token = ++loadToken
        cancelLoadingTextTimer()
        if (state == null) {
            val showLoading = Runnable {
                loadingTextRunnable = null
                if (!closed && state == null && loadToken == token) {
                    feedback.setText(R.string.plugin_groups_loading)
                }
            }
            loadingTextRunnable = showLoading
            root.postDelayed(showLoading, 140L)
        }
        PluginManagementDialogController.loadGroupManagement(host) { result ->
            if (closed || loadToken != token || inDrag) return@loadGroupManagement
            cancelLoadingTextTimer()
            if (afterEdit) working = false
            val loaded = result.getOrNull()
            if (loaded == null) {
                state = null
                adapter.submit(emptyList())
                create.isEnabled = false
                importButton.isEnabled = true
                feedback.setText(R.string.plugin_groups_load_failed)
            } else {
                val changed = afterEdit || state != loaded
                state = loaded
                if (changed) render()
            }
        }
    }

    fun close() {
        closed = true
        cancelLoadingTextTimer()
        menus.toList().asReversed().forEach { it.dismiss() }
        menus.clear()
        loadToken++
        draggedRow = null
        handleKey = null
        foldedGroupKey = null
        foldedGroupMembers = emptyList()
        groupSwapState = PluginGroupReorderRules.GroupSwapState()
        reorder.dispose()
        reorderMotion.onVisualMovement = null
        for (index in 0 until list.childCount) reorderMotion.cancel(list.getChildAt(index))
        dragHelper.attachToRecyclerView(null)
        list.adapter = null
    }

    private fun render() {
        val current = state ?: return
        val itemsById = current.installed.associateBy { it.entry.pluginId }
        installedIds = itemsById.keys
        val assigned = current.groups.flatMapTo(HashSet()) { it.pluginIds }
        val rows = buildList {
            for (group in current.groups) {
                val members = group.pluginIds.mapNotNull(itemsById::get)
                add(Row.Group(group, group.name, members.size))
                members.forEach { add(Row.Member(it, group.id, group.name)) }
            }
            val ungrouped = current.installed.filter { it.entry.pluginId !in assigned }
            val name = activity.getString(R.string.plugin_groups_ungrouped)
            add(Row.Group(null, name, ungrouped.size))
            ungrouped.forEach { add(Row.Member(it, null, name)) }
        }
        // Include the stable package ID in the searchable title so identically named plugins remain distinct.
        val query = searchQuery.trim()
        val visible = if (query.isEmpty()) rows else {
            val index = rows.map { row ->
                when (row) {
                    is Row.Group -> SettingsSearchItem(row.key, "${row.name} ${row.group?.id.orEmpty()}", "", "")
                    is Row.Member -> SettingsSearchItem(row.key, "${row.member.name} ${row.member.entry.pluginId}", "", row.groupName)
                }
            }
            val matches = SettingsSearchMatcher.search(query, index, limit = index.size).mapTo(HashSet()) { it.key }
            val relatedGroups = rows.filterIsInstance<Row.Member>().filter { it.key in matches }.mapTo(HashSet()) { it.groupId }
            rows.filter { row -> row.key in matches || (row is Row.Group && row.group?.id in relatedGroups) }
        }
        adapter.submit(visible)
        refreshVisibleControls()
        create.isEnabled = !working
        importButton.isEnabled = !working
        feedback.setText(
            if (working) R.string.plugin_groups_working
            else if (visible.isEmpty()) R.string.plugin_groups_no_matches
            else if (query.isNotBlank()) R.string.plugin_groups_clear_search_to_drag
            else R.string.plugin_groups_drag_hint
        )
        host.notifyPreparedSkinPositionChanged()
    }

    private fun canDrag(row: Row?): Boolean {
        if (closed || working || searchQuery.isNotBlank() || row == null) return false
        val customGroupCount = state?.groups?.size ?: 0
        return PluginGroupReorderRules.canDragRow(
            isCustomGroup = row is Row.Group && row.group != null,
            isMember = row is Row.Member,
            customGroupCount = customGroupCount
        )
    }

    private fun refreshVisibleControls() {
        for (i in 0 until list.childCount) {
            val holder = list.getChildViewHolder(list.getChildAt(i)) as Holder
            holder.updateAvailability(adapter.row(holder.bindingAdapterPosition))
        }
    }

    private fun previewMove(from: Int, to: Int): Boolean {
        val source = adapter.row(from) ?: return false
        if (adapter.row(to) == null || from == to) return false
        if (source is Row.Group) {
            val decision = PluginGroupReorderRules.resolveGroupMove(
                from = from,
                to = to,
                pointerY = lastTouchY,
                reversalThresholdPx = dp(24).toFloat(),
                previousSwap = groupSwapState,
                isCustomGroupAt = { idx -> (adapter.row(idx) as? Row.Group)?.group != null },
                keyAt = { idx -> adapter.row(idx)?.key },
                groupHeaderFor = adapter::groupHeaderFor,
                lastGroupPosition = adapter::lastGroupPosition
            ) ?: return false
            draggedRow = draggedRow ?: source
            groupSwapState = decision.nextState
            adapter.move(from, decision.landingIndex)
            dragMoved = true
            list.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            host.notifyPreparedSkinPositionChanged()
            return true
        }
        source as Row.Member
        val landing = PluginGroupReorderRules.resolveMemberMove(from, to) ?: return false
        draggedRow = draggedRow ?: source
        adapter.move(from, landing)
        dragMoved = true
        list.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        host.notifyPreparedSkinPositionChanged()
        return true
    }

    /** Computes the exact storage edit from the final visual row order at drop time. */
    private fun resolveEditAfterDrop(dragged: Row): PluginGroupEdit? {
        val groups = state?.groups.orEmpty()
        if (dragged is Row.Group) {
            val group = dragged.group ?: return null
            val start = groups.indexOfFirst { it.id == group.id }
            val end = adapter.positionAmongGroups(group.id)
            return if (start >= 0 && end >= 0 && start != end) PluginGroupEdit.ReorderGroup(group.id, end - start) else null
        }
        dragged as Row.Member
        val id = dragged.member.entry.pluginId
        val finalPos = adapter.indexOfKey(dragged.key)
        if (finalPos <= 0) return null
        val headerPos = adapter.groupHeaderFor(finalPos)
        val destinationGroup = (adapter.row(headerPos) as? Row.Group)?.group?.id
        val sectionMembers = adapter.membersUnderHeader(headerPos)
        if (destinationGroup != dragged.groupId) {
            if (destinationGroup == null) return PluginGroupEdit.MovePlugin(id, null)
            val idxInGroup = sectionMembers.indexOfFirst { it.member.entry.pluginId == id }
            val prev = sectionMembers.getOrNull(idxInGroup - 1)?.member?.entry?.pluginId
            val next = sectionMembers.getOrNull(idxInGroup + 1)?.member?.entry?.pluginId
            return when {
                prev != null -> PluginGroupEdit.MovePlugin(id, destinationGroup, anchorPluginId = prev, placeAfterAnchor = true)
                next != null -> PluginGroupEdit.MovePlugin(id, destinationGroup, anchorPluginId = next, placeAfterAnchor = false)
                else -> PluginGroupEdit.MovePlugin(id, destinationGroup)
            }
        }
        if (dragged.groupId == null) return null
        val storedMembers = groups.firstOrNull { it.id == dragged.groupId }?.pluginIds.orEmpty()
        val visibleBefore = storedMembers.filter { it in installedIds }
        val newVisibleIdx = sectionMembers.indexOfFirst { it.member.entry.pluginId == id }
        val anchorId = visibleBefore.getOrNull(newVisibleIdx) ?: return null
        val start = storedMembers.indexOf(id)
        val delta = storedMembers.indexOf(anchorId) - start
        return if (start >= 0 && delta != 0) {
            PluginGroupEdit.ReorderMember(dragged.groupId, id, delta)
        } else null
    }

    private fun submit(edit: PluginGroupEdit, retainDraggedOrder: Boolean = false) {
        if (closed || working) return
        working = true
        loadToken++
        if (retainDraggedOrder) {
            refreshVisibleControls()
            create.isEnabled = false
            importButton.isEnabled = false
            feedback.setText(R.string.plugin_groups_working)
        } else {
            render()
        }
        PluginManagementDialogController.editPluginGroups(host, edit) { success ->
            if (closed) return@editPluginGroups
            if (!success) {
                activity.toast(activity.getString(R.string.plugin_groups_edit_failed), Toast.LENGTH_LONG)
                render()
            }
            loadGroupState(afterEdit = true)
        }
    }

    private fun showMemberMenu(row: Row.Member, anchor: View) {
        if (working || closed) return
        val groups = state?.groups.orEmpty()
        showActionSheetModal(
            title = activity.getString(R.string.plugin_groups_move_to, row.member.name),
            subtitle = row.member.entry.pluginId,
            anchor = anchor
        ) { content, panel ->
            val id = row.member.entry.pluginId
            content.addView(menuActionRow(activity.getString(R.string.plugin_groups_create), accent = host.monetColors.primary) {
                promptName(null, it, panel, firstMemberId = id)
            }, matchWrap())
            groups.filter { it.id != row.groupId }.forEach { target ->
                content.addView(menuActionRow(target.name) {
                    panel.close { submit(PluginGroupEdit.MovePlugin(id, target.id)) }
                }, matchWrap(dp(2)))
            }
            if (row.groupId != null) {
                content.addView(menuActionRow(activity.getString(R.string.plugin_groups_ungrouped)) {
                    panel.close { submit(PluginGroupEdit.MovePlugin(id, null)) }
                }, matchWrap(dp(2)))
                val members = groups.firstOrNull { it.id == row.groupId }?.pluginIds.orEmpty()
                val visible = members.filter { it in installedIds }
                val position = visible.indexOf(id)
                addReorderActions(content, position, visible.size) { delta ->
                    val offset = members.indexOf(visible[position + delta]) - members.indexOf(id)
                    panel.close { submit(PluginGroupEdit.ReorderMember(row.groupId, id, offset)) }
                }
            }
        }
    }

    private fun showGroupMenu(group: PluginGroup, anchor: View) {
        if (working || closed) return
        val current = state ?: return
        val darkTheme = activity.resources.configuration.isUiInNightMode
        val dangerColor = DiagnosticStatusPalette.color(DiagnosticStatusTone.ACTION_REQUIRED, darkTheme)
        val membersById = current.installed.associateBy { it.entry.pluginId }
        val members = group.pluginIds.mapNotNull(membersById::get)
        val countText = activity.resources.getQuantityString(R.plurals.plugin_groups_count, members.size, members.size)
        showActionSheetModal(title = group.name, subtitle = countText, anchor = anchor) { content, panel ->
            content.addView(menuActionRow(activity.getString(R.string.plugin_groups_rename)) {
                promptName(group, it, panel)
            }, matchWrap())
            val position = current.groups.indexOf(group)
            addReorderActions(content, position, current.groups.size) { delta ->
                panel.close { submit(PluginGroupEdit.ReorderGroup(group.id, delta)) }
            }
            content.addView(menuActionRow(activity.getString(R.string.plugin_groups_export), enabled = members.isNotEmpty()) {
                panel.close { onExport(group) }
            }, matchWrap(dp(2)))
            for (action in PluginGroupBulkAction.entries) {
                val available = when (action) {
                    PluginGroupBulkAction.ENABLE -> members.any { !it.entry.enabled && !it.quarantined }
                    PluginGroupBulkAction.DISABLE -> members.any { it.entry.enabled }
                    PluginGroupBulkAction.UNINSTALL -> members.isNotEmpty()
                }
                if (available) {
                    val accent = if (action == PluginGroupBulkAction.UNINSTALL) dangerColor else null
                    content.addView(menuActionRow(activity.getString(action.label), accent = accent) {
                        confirmBulk(group, members, action, it, panel)
                    }, matchWrap(dp(2)))
                }
            }
            content.addView(menuActionRow(activity.getString(R.string.plugin_groups_dissolve), accent = dangerColor) {
                confirm(R.string.plugin_groups_dissolve, activity.getString(R.string.plugin_groups_dissolve_confirm, group.name), it, panel) {
                    panel.close { submit(PluginGroupEdit.Dissolve(group.id)) }
                }
            }, matchWrap(dp(2)))
        }
    }

    private fun addReorderActions(content: LinearLayout, position: Int, size: Int, move: (Int) -> Unit) {
        if (position > 0) {
            content.addView(menuActionRow(activity.getString(R.string.plugin_groups_move_up)) { move(-1) }, matchWrap(dp(2)))
        }
        if (position in 0 until size - 1) {
            content.addView(menuActionRow(activity.getString(R.string.plugin_groups_move_down)) { move(1) }, matchWrap(dp(2)))
        }
    }

    private fun confirmBulk(group: PluginGroup, members: List<PluginGroupMember>, action: PluginGroupBulkAction, anchor: View, panel: MenuPanel) {
        PluginManagementDialogController.confirmPluginGroupAction(
            host, group, members, action, anchor, panel.dialog, panel.bounds(),
            beforeApply = {
                if (closed || working) false else {
                    working = true
                    loadToken++
                    panel.close {}
                    render()
                    true
                }
            },
            onFinished = { loadGroupState(afterEdit = true) }
        )
    }

    private fun confirm(@StringRes label: Int, message: String, anchor: View, panel: MenuPanel, onConfirm: () -> Unit) {
        PluginInstallPreviewDialog.showConfirmAction(
            host = host, title = activity.getString(label), message = message,
            confirmLabel = activity.getString(label), cancelLabel = activity.getString(android.R.string.cancel),
            anchor = anchor, parentDialog = panel.dialog, coverBounds = panel.bounds(),
            onConfirm = onConfirm, onCancel = {}
        )
    }

    private fun promptName(group: PluginGroup?, anchor: View, parent: MenuPanel? = null, firstMemberId: String? = null) {
        if (working || closed) return
        if (host.currentActiveDialog() !== parent?.dialog || activity.isFinishing || activity.isDestroyed) return
        val darkTheme = activity.resources.configuration.isUiInNightMode
        val titleRes = if (group == null) R.string.plugin_groups_create else R.string.plugin_groups_rename
        val dialog = Dialog(activity)
        val container = createStandardModalContainer()
        var closing = false
        fun close(after: () -> Unit = {}) {
            if (closing) return
            closing = true
            host.dismissModal(dialog, container) {
                if (host.currentActiveDialog() === dialog) host.onActiveDialogChanged(parent?.dialog?.takeIf { it.isShowing })
                if (!closed) after()
            }
        }
        val panel = MenuPanel(dialog, container, ::close)

        container.addView(TextView(activity).apply {
            text = activity.getString(titleRes)
            textSize = 19f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(activity.getColor(R.color.colorTextGray))
            ViewCompat.setAccessibilityHeading(this, true)
        }, matchWrap())

        val errorView = TextView(activity).apply {
            textSize = 12f
            setTextColor(DiagnosticStatusPalette.color(DiagnosticStatusTone.ACTION_REQUIRED, darkTheme))
            visibility = View.GONE
            setPaddingRelative(dp(4), dp(6), dp(4), 0)
        }

        lateinit var submitAction: () -> Unit
        val input = EditText(activity).apply {
            hint = activity.getString(R.string.plugin_groups_name)
            contentDescription = activity.getString(R.string.plugin_groups_name)
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_DONE
            textSize = 15f
            minimumHeight = dp(48)
            setPaddingRelative(dp(14), dp(12), dp(14), dp(12))
            setTextColor(activity.getColor(R.color.colorTextDark))
            setHintTextColor(ColorUtils.setAlphaComponent(activity.getColor(R.color.colorTextGray), 0x88))
            filters = arrayOf(InputFilter.LengthFilter(PluginGroupStore.MAX_NAME_LENGTH))
            if (group != null) {
                setText(group.name)
                setSelection(text.length)
            }
            doAfterTextChanged {
                if (errorView.visibility == View.VISIBLE && !it.isNullOrBlank()) {
                    errorView.visibility = View.GONE
                }
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    submitAction()
                    true
                } else false
            }
        }
        submitAction = {
            val name = input.text.toString().trim()
            if (name.isBlank()) {
                errorView.setText(R.string.plugin_groups_name_required)
                errorView.visibility = View.VISIBLE
            } else {
                errorView.visibility = View.GONE
                panel.close {
                    val edit = if (group == null) PluginGroupEdit.Create(name, firstMemberId) else PluginGroupEdit.Rename(group.id, name)
                    if (parent == null) submit(edit) else parent.close { submit(edit) }
                }
            }
        }

        container.addView(input, matchWrap(dp(16)))
        container.addView(errorView, matchWrap())

        val buttonRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            addView(modalActionButton(activity.getString(android.R.string.cancel), filled = false) { close() })
            addView(
                modalActionButton(activity.getString(R.string.plugin_groups_save), filled = true) { submitAction() },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(8)
                }
            )
        }
        container.addView(buttonRow, matchWrap(dp(20)))

        menus.add(dialog)
        host.onActiveDialogChanged(dialog)
        host.presentModal(
            dialog = dialog,
            container = container,
            anchor = anchor,
            coverBounds = parent?.bounds(),
            onDismissCleanup = {
                menus.remove(dialog)
                if (host.currentActiveDialog() === dialog) host.onActiveDialogChanged(parent?.dialog?.takeIf { it.isShowing })
            },
            onRequestDismiss = { close() }
        )
    }

    private class MenuPanel(val dialog: Dialog, val container: BoundedModalContainer, val close: (() -> Unit) -> Unit) {
        fun bounds() = ModalPresenter.surfaceBounds(dialog, container)
    }

    private fun showActionSheetModal(
        title: String,
        subtitle: String?,
        anchor: View,
        parent: MenuPanel? = null,
        build: (LinearLayout, MenuPanel) -> Unit
    ) {
        if (closed || host.currentActiveDialog() !== parent?.dialog || activity.isFinishing || activity.isDestroyed) return
        val dialog = Dialog(activity)
        val (_, height) = activity.usableWindowSizePx()
        val density = activity.resources.displayMetrics.density
        val container = createStandardModalContainer()
        var closing = false
        fun close(after: () -> Unit = {}) {
            if (closing) return
            closing = true
            host.dismissModal(dialog, container) {
                if (host.currentActiveDialog() === dialog) host.onActiveDialogChanged(parent?.dialog?.takeIf { it.isShowing })
                if (!closed) after()
            }
        }
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        build(content, MenuPanel(dialog, container, ::close))

        container.addView(TextView(activity).apply {
            text = title
            textSize = 19f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(activity.getColor(R.color.colorTextGray))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            ViewCompat.setAccessibilityHeading(this, true)
        }, matchWrap())
        if (!subtitle.isNullOrBlank()) {
            container.addView(TextView(activity).apply {
                text = subtitle
                textSize = 12.5f
                alpha = 0.72f
                setTextColor(activity.getColor(R.color.colorTextDark))
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }, matchWrap(dp(4)))
        }
        val scroll = com.Bilibili_Innocent_Lab.xposedmodule.ui.widget.MaxHeightScrollView(
            activity, AdaptiveWindowLayout.modalScrollMaxHeightPx(height, density, 440, .54f)
        ).apply {
            clipToPadding = false
            addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        container.addView(scroll, matchWrap(dp(12)))

        val buttonRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            addView(modalActionButton(activity.getString(android.R.string.cancel), filled = false) { close() })
        }
        container.addView(buttonRow, matchWrap(dp(12)))

        menus.add(dialog)
        host.onActiveDialogChanged(dialog)
        host.presentModal(
            dialog = dialog,
            container = container,
            anchor = anchor,
            coverBounds = parent?.bounds(),
            onDismissCleanup = {
                menus.remove(dialog)
                if (host.currentActiveDialog() === dialog) host.onActiveDialogChanged(parent?.dialog?.takeIf { it.isShowing })
            },
            onRequestDismiss = { close() }
        )
    }

    private fun createStandardModalContainer(): BoundedModalContainer {
        val (width, _) = activity.usableWindowSizePx()
        val density = activity.resources.displayMetrics.density
        return BoundedModalContainer(activity, AdaptiveWindowLayout.modalMaxWidthPx(width, density)).apply {
            orientation = LinearLayout.VERTICAL
            minimumWidth = dp(300)
            clipChildren = false
            clipToPadding = false
            setPadding(dp(22), dp(24), dp(22), dp(18))
            background = host.skinModalBackground(host.monetColors.surface)
            elevation = if (host.isLiquidSkinEffective || host.isMaterialYouSkinEffective) 0f else 12 * density
            scaleX = 0.85f
            scaleY = 0.85f
            alpha = 0f
        }
    }

    private fun menuActionRow(
        label: String,
        accent: Int? = null,
        enabled: Boolean = true,
        onClick: (View) -> Unit
    ): TextView = TextView(activity).apply {
        text = label
        textSize = 15f
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        minimumHeight = dp(48)
        setPaddingRelative(dp(14), dp(12), dp(14), dp(12))
        setTextColor(accent ?: activity.getColor(R.color.colorTextDark))
        if (accent != null) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        background = activity.skinSelfRippleBackground(14f)
        isEnabled = enabled
        alpha = if (enabled) 1f else 0.42f
        isClickable = enabled
        isFocusable = enabled
        setOnClickListener { if (isEnabled) onClick(it) }
    }

    private fun modalActionButton(label: String, filled: Boolean, onClick: (View) -> Unit): TextView = TextView(activity).apply {
        text = label
        textSize = 14f
        gravity = Gravity.CENTER
        minHeight = dp(44)
        setPadding(dp(18), dp(10), dp(18), dp(10))
        setTextColor(if (filled) host.monetColors.onPrimary else activity.getColor(R.color.colorTextGray))
        if (filled) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        foreground = activity.skinSelfRippleBackground(20f)
        host.skinActionButton(this, filled, 20f)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick(it) }
    }

    private fun toolbarActionButton(@StringRes label: Int, filled: Boolean = false, onClick: (View) -> Unit) = TextView(activity).apply {
        text = activity.getString(label)
        textSize = 14f
        gravity = Gravity.CENTER
        minHeight = dp(44)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        setTextColor(if (filled) host.monetColors.onPrimary else activity.getColor(R.color.colorTextGray))
        if (filled) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        foreground = activity.skinSelfRippleBackground(14f)
        host.skinActionButton(this, filled, 14f)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick(it) }
    }

    private sealed interface Row {
        val key: String
        data class Group(val group: PluginGroup?, val name: String, val count: Int) : Row {
            override val key = "group:${group?.id.orEmpty()}"
        }
        data class Member(val member: PluginGroupMember, val groupId: String?, val groupName: String) : Row {
            override val key = "plugin:${member.entry.pluginId}"
        }
    }

    private inner class RowsAdapter : RecyclerView.Adapter<Holder>() {
        private val rows = ArrayList<Row>()
        fun row(position: Int): Row? = rows.getOrNull(position)
        fun indexOfKey(key: String): Int = rows.indexOfFirst { it.key == key }
        fun submit(next: List<Row>) {
            if (rows == next) return
            val updates = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize() = rows.size
                override fun getNewListSize() = next.size
                override fun areItemsTheSame(old: Int, new: Int) = rows[old].key == next[new].key
                override fun areContentsTheSame(old: Int, new: Int) = rows[old] == next[new]
            })
            rows.clear()
            rows.addAll(next)
            updates.dispatchUpdatesTo(this)
        }
        fun move(from: Int, to: Int) {
            rows.add(to, rows.removeAt(from))
            notifyItemMoved(from, to)
        }
        fun groupHeaderFor(position: Int): Int {
            for (index in position downTo 0) {
                if (rows.getOrNull(index) is Row.Group) return index
            }
            return -1
        }
        fun lastGroupPosition(header: Int): Int {
            var end = header
            while (row(end + 1) is Row.Member) end++
            return end
        }
        fun membersUnderHeader(header: Int): List<Row.Member> {
            val result = ArrayList<Row.Member>()
            var idx = header + 1
            while (idx < rows.size) {
                val item = rows[idx]
                if (item is Row.Member) result.add(item) else break
                idx++
            }
            return result
        }
        fun foldMembersUnder(headerPos: Int): List<Row.Member> {
            val end = lastGroupPosition(headerPos)
            val count = end - headerPos
            if (count <= 0) return emptyList()
            val removed = ArrayList<Row.Member>(count)
            repeat(count) {
                removed.add(rows.removeAt(headerPos + 1) as Row.Member)
            }
            notifyItemRangeRemoved(headerPos + 1, count)
            return removed
        }
        fun insertMembersAfterGroup(groupKey: String, members: List<Row.Member>) {
            if (members.isEmpty()) return
            val headerPos = indexOfKey(groupKey)
            if (headerPos < 0) return
            rows.addAll(headerPos + 1, members)
            notifyItemRangeInserted(headerPos + 1, members.size)
        }
        fun positionAmongGroups(id: String): Int = rows.asSequence().filterIsInstance<Row.Group>()
            .filter { it.group != null }.indexOfFirst { it.group?.id == id }
        override fun getItemCount() = rows.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder()
        override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(rows[position], position)
        override fun onViewRecycled(holder: Holder) {
            reorderMotion.cancel(holder.itemView)
            super.onViewRecycled(holder)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private inner class Holder : RecyclerView.ViewHolder(LinearLayout(activity)) {
        private val rowView = itemView as LinearLayout
        private val folderIcon = ImageView(activity).apply {
            setImageResource(R.drawable.ic_plugin_group_folder)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val title = TextView(activity).apply {
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(activity.getColor(R.color.colorTextGray))
        }
        private val subtitle = TextView(activity).apply {
            textSize = 12f
            alpha = 0.72f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(activity.getColor(R.color.colorTextDark))
        }
        private val handle = ImageView(activity).apply {
            id = R.id.plugin_groups_drag_handle
            setImageResource(R.drawable.ic_drag_handle)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            imageTintList = ColorStateList.valueOf(activity.getColor(R.color.colorTextGray))
            alpha = 0.72f
            setPadding(dp(12), dp(12), dp(12), dp(12))
            tag = ElasticInteractionController.EXCLUDED_TAG
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val action = TextView(activity).apply {
            id = R.id.plugin_groups_row_action
            gravity = Gravity.CENTER
            textSize = 13f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            minWidth = dp(48)
            setPadding(dp(10), 0, dp(10), 0)
            setTextColor(host.monetColors.primary)
            background = activity.skinSelfRippleBackground(12f)
        }
        init {
            rowView.orientation = LinearLayout.HORIZONTAL
            rowView.gravity = Gravity.CENTER_VERTICAL
            rowView.minimumHeight = dp(58)
            rowView.clipChildren = false
            rowView.clipToPadding = false
            rowView.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            }
            rowView.addView(folderIcon, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(10) })
            rowView.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                clipToPadding = false
                addView(title, matchWrap())
                addView(subtitle, matchWrap(dp(2)))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            rowView.addView(action, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)))
            rowView.addView(handle, LinearLayout.LayoutParams(dp(48), dp(48)))
            rowView.foreground = activity.skinSelfRippleBackground(14f)

            // Instant drag when touching the handle — fold own group members so neighbors yield smoothly on every swap.
            handle.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    val pos = bindingAdapterPosition
                    val row = adapter.row(pos)
                    if (pos >= 0 && row != null && canDrag(row) && !inDrag && !working) {
                        activity.clearPreparedElasticInteractions()
                        dragCancelled = false
                        dragMoved = false
                        draggedRow = row
                        handleKey = row.key
                        groupSwapState = PluginGroupReorderRules.GroupSwapState()
                        if (row is Row.Group) {
                            foldedGroupKey = row.key
                            foldedGroupMembers = adapter.foldMembersUnder(pos)
                        } else {
                            foldedGroupKey = null
                            foldedGroupMembers = emptyList()
                        }
                        dragHelper.startDrag(this)
                        if (!reorder.isDragging) {
                            val keyToRestore = foldedGroupKey
                            val membersToRestore = foldedGroupMembers
                            foldedGroupKey = null
                            foldedGroupMembers = emptyList()
                            draggedRow = null
                            handleKey = null
                            if (keyToRestore != null && membersToRestore.isNotEmpty()) {
                                adapter.insertMembersAfterGroup(keyToRestore, membersToRestore)
                            }
                            return@setOnTouchListener false
                        }
                        return@setOnTouchListener true
                    }
                }
                false
            }
        }
        fun dragKeyAt(x: Float, y: Float): String? {
            if (handle.visibility != View.VISIBLE || x < handle.left || x >= handle.right ||
                y < handle.top || y >= handle.bottom) return null
            return adapter.row(bindingAdapterPosition)?.key
        }

        fun bind(row: Row, position: Int) {
            val group = row as? Row.Group
            val member = (row as? Row.Member)?.member
            val isGroup = group != null
            folderIcon.isVisible = isGroup
            if (isGroup) {
                folderIcon.imageTintList = ColorStateList.valueOf(
                    if (group.group != null) host.monetColors.primary
                    else ColorUtils.setAlphaComponent(activity.getColor(R.color.colorTextGray), 0xA8)
                )
            }
            title.text = group?.name ?: member?.name.orEmpty()
            subtitle.text = if (isGroup) {
                activity.resources.getQuantityString(R.plurals.plugin_groups_count, group.count, group.count)
            } else {
                member?.entry?.pluginId.orEmpty()
            }
            ViewCompat.setAccessibilityHeading(rowView, isGroup)
            ViewCompat.setScreenReaderFocusable(rowView, true)
            val params = (rowView.layoutParams as RecyclerView.LayoutParams).apply {
                marginStart = if (isGroup) 0 else dp(12)
                topMargin = if (isGroup && position > 0) dp(10) else dp(6)
            }
            rowView.layoutParams = params
            rowView.setPaddingRelative(dp(14), dp(8), dp(6), dp(8))
            val radius = if (isGroup) 15f else 13f
            rowView.background = host.skinCardBackground(
                if (isGroup) host.monetColors.surfaceVariant else host.monetColors.surface,
                radius
            )
            action.setText(if (isGroup) R.string.plugin_groups_manage_row else R.string.plugin_groups_move_row)
            action.contentDescription = activity.getString(
                if (isGroup) R.string.plugin_groups_manage_named else R.string.plugin_groups_move_named,
                title.text
            )
            val hasMenu = row is Row.Member || row is Row.Group && row.group != null
            if (hasMenu) {
                ViewCompat.setAccessibilityDelegate(rowView, null)
                rowView.foreground = activity.skinSelfRippleBackground(radius)
                val open = View.OnClickListener { source ->
                    // A disappearing holder can remain attached until RecyclerView finishes its remove animation.
                    val current = adapter.row(bindingAdapterPosition) ?: return@OnClickListener
                    if (current.key != row.key || closed || working) return@OnClickListener
                    when (current) {
                        is Row.Group -> current.group?.let { showGroupMenu(it, source) }
                        is Row.Member -> showMemberMenu(current, source)
                    }
                }
                action.setOnClickListener(open)
                rowView.setOnClickListener(open)
            } else {
                action.setOnClickListener(null)
                rowView.setOnClickListener(null)
                activity.enablePassiveElasticCard(rowView, radius)
            }
            updateAvailability(row)
        }

        fun updateAvailability(row: Row?) {
            val hasMenu = row is Row.Member || row is Row.Group && row.group != null
            handle.visibility = if (canDrag(row)) View.VISIBLE else View.INVISIBLE
            action.visibility = if (hasMenu) View.VISIBLE else View.INVISIBLE
            action.isClickable = hasMenu && !closed && !working
            action.isFocusable = action.isClickable
            if (hasMenu) {
                rowView.isClickable = action.isClickable
                rowView.isFocusable = action.isClickable
            } else {
                rowView.isClickable = true
                rowView.isFocusable = false
            }
        }
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()
    private fun matchWrap(top: Int = 0) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = top
        }
}
