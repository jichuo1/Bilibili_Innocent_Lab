package com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui

import android.app.Dialog
import android.graphics.Typeface
import android.text.InputFilter
import android.text.TextUtils
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.ModalPresenter
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.group.PluginGroup
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.group.PluginGroupStore
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.AdaptiveWindowLayout
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.BoundedModalContainer
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.SettingsSearchItem
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.SettingsSearchMatcher
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.usableWindowSizePx
import com.lumen.coacervation.engine.controls.LumenReorderCallback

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
    var searchQuery = initialQuery
        private set
    private var handleKey: String? = null
    private val inDrag: Boolean get() = reorder.isDragging || dropEdit != null
    private var dropEdit: PluginGroupEdit? = null
    private var installedIds: Set<String> = emptySet()
    private val adapter = RowsAdapter()
    private val list = object : RecyclerView(activity) {
        private var ignoreUntilUp = false

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // Do not start another edit while the previous drop is settling or being saved.
                    ignoreUntilUp = inDrag || working
                    if (!ignoreUntilUp) {
                        handleKey = findChildViewUnder(event.x, event.y)?.let { child ->
                            val holder = getChildViewHolder(child) as? Holder
                            holder?.dragKeyAt(event.x - child.x, event.y - child.y)
                        }
                    }
                }
                MotionEvent.ACTION_CANCEL -> if (!ignoreUntilUp) dropEdit = null
            }
            return ignoreUntilUp || super.dispatchTouchEvent(event)
        }
    }.apply {
        layoutManager = LinearLayoutManager(activity)
        this.adapter = this@PluginGroupManagementPage.adapter
        clipChildren = false
        clipToPadding = false
        (itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dx != 0 || dy != 0) onScrollChanged(recyclerView)
            }
        })
    }
    private val create = button(R.string.plugin_groups_create, filled = true) { promptName(null, it) }
    private val importButton = button(R.string.plugin_groups_import) { if (!working) onImport() }
    private val feedback = TextView(activity).apply {
        setTextColor(activity.getColor(R.color.colorTextDark))
        textSize = 13f
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        setPadding(dp(4), dp(8), dp(4), dp(4))
    }
    private val reorder: LumenReorderCallback = LumenReorderCallback(
        canDrag = { position ->
            val row = adapter.row(position)
            row != null && row.key == handleKey && canDrag(row)
        },
        onMove = ::previewMove,
        onDrop = { position ->
            val edit = dropEdit
            dropEdit = null
            handleKey = null
            if (!closed) {
                if (position >= 0 && edit != null) submit(edit, retainDraggedOrder = true) else render()
            }
        }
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
            addView(importButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
        }
        root.addView(actions, matchWrap())
        root.addView(EditText(activity).apply {
            id = R.id.plugin_groups_search
            hint = activity.getString(R.string.plugin_groups_search)
            setSingleLine(true)
            textSize = 14f
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPaddingRelative(dp(14), dp(10), dp(14), dp(10))
            setTextColor(activity.getColor(R.color.colorTextDark))
            setHintTextColor(ColorUtils.setAlphaComponent(activity.getColor(R.color.colorTextGray), 0x99))
            setText(initialQuery)
            setSelection(text.length)
            doAfterTextChanged {
                searchQuery = it?.toString().orEmpty()
                if (!inDrag && !working) render()
            }
        }, matchWrap(dp(8)))
        root.addView(feedback, matchWrap())
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        dragHelper.attachToRecyclerView(list)
        host.stylePreparedSkinControls(root)
    }

    fun refresh() = loadGroupState()

    private fun loadGroupState(afterEdit: Boolean = false) {
        if (closed || inDrag || (working && !afterEdit)) return
        val token = ++loadToken
        if (state == null) feedback.setText(R.string.plugin_groups_loading)
        PluginManagementDialogController.loadGroupManagement(host) { result ->
            if (closed || loadToken != token || inDrag) return@loadGroupManagement
            if (afterEdit) working = false
            val loaded = result.getOrNull()
            if (loaded == null) {
                state = null
                adapter.submit(emptyList())
                create.isEnabled = false
                importButton.isEnabled = true
                feedback.setText(R.string.plugin_groups_load_failed)
            } else {
                state = loaded
                render()
            }
        }
    }

    fun close() {
        closed = true
        menus.toList().asReversed().forEach { it.dismiss() }
        menus.clear()
        loadToken++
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

    private fun canDrag(row: Row?): Boolean = !closed && !working && searchQuery.isBlank() &&
        (row is Row.Member || row is Row.Group && row.group != null)

    private fun refreshVisibleControls() {
        for (i in 0 until list.childCount) {
            val holder = list.getChildViewHolder(list.getChildAt(i)) as Holder
            holder.updateAvailability(adapter.row(holder.bindingAdapterPosition))
        }
    }

    private fun previewMove(from: Int, to: Int): Boolean {
        val source = adapter.row(from) ?: return false
        val target = adapter.row(to) ?: return false
        if (from == to) return false
        if (source is Row.Group) {
            if (target !is Row.Group || target.group == null) return false
            adapter.moveGroupBlock(from, to)
        } else {
            source as Row.Member
            if (target is Row.Member && target.groupId == null && source.groupId == null) return false
            if (target is Row.Group) {
                // Dropping on a folder name appends the plugin, just like the Move to action.
                val last = adapter.lastGroupPosition(to)
                val landing = if (from <= last) last else last + 1
                if (landing != from) adapter.move(from, landing)
            } else {
                adapter.move(from, to)
            }
        }
        dropEdit = editForFinalPosition(source, target, placeAfterAnchor = from < to)
        return true
    }

    private fun editForFinalPosition(source: Row, destination: Row, placeAfterAnchor: Boolean): PluginGroupEdit? {
        val groups = state?.groups.orEmpty()
        if (source is Row.Group) {
            val group = source.group ?: return null
            val start = groups.indexOf(group)
            val end = adapter.positionAmongGroups(group.id)
            return if (start >= 0 && end >= 0 && start != end) PluginGroupEdit.ReorderGroup(group.id, end - start) else null
        }
        source as Row.Member
        val id = source.member.entry.pluginId
        val destinationGroup = when (destination) {
            is Row.Group -> destination.group?.id
            is Row.Member -> destination.groupId
        }
        if (destinationGroup != source.groupId) {
            val anchor = (destination as? Row.Member)?.member?.entry?.pluginId
            return PluginGroupEdit.MovePlugin(id, destinationGroup, anchor?.takeIf { destinationGroup != null }, placeAfterAnchor)
        }
        if (source.groupId == null) return null
        val members = groups.firstOrNull { it.id == source.groupId }?.pluginIds.orEmpty()
        val visibleBefore = members.filter { it in installedIds }
        val end = adapter.positionAmongMembers(id, source.groupId)
        val anchor = visibleBefore.getOrNull(end) ?: return null
        val start = members.indexOf(id)
        val delta = members.indexOf(anchor) - start
        return if (start >= 0 && delta != 0) {
            PluginGroupEdit.ReorderMember(source.groupId, id, delta)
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
                Toast.makeText(activity, R.string.plugin_groups_edit_failed, Toast.LENGTH_LONG).show()
                render()
            }
            loadGroupState(afterEdit = true)
        }
    }

    private fun showMemberMenu(row: Row.Member, anchor: View) {
        if (working || closed) return
        val groups = state?.groups.orEmpty()
        val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        showDialog(activity.getString(R.string.plugin_groups_move_to, row.member.name), content, anchor) { panel ->
            val id = row.member.entry.pluginId
            content.addView(button(R.string.plugin_groups_create) { promptName(null, it, panel, firstMemberId = id) }, matchWrap(dp(6)))
            groups.filter { it.id != row.groupId }.forEach { target ->
                content.addView(button(target.name) { panel.close { submit(PluginGroupEdit.MovePlugin(id, target.id)) } }, matchWrap(dp(6)))
            }
            if (row.groupId != null) {
                content.addView(button(R.string.plugin_groups_ungrouped) {
                    panel.close { submit(PluginGroupEdit.MovePlugin(id, null)) }
                }, matchWrap(dp(6)))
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
        val membersById = current.installed.associateBy { it.entry.pluginId }
        val members = group.pluginIds.mapNotNull(membersById::get)
        val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        showDialog(group.name, content, anchor) { panel ->
            content.addView(button(R.string.plugin_groups_rename) { promptName(group, it, panel) }, matchWrap(dp(6)))
            val position = current.groups.indexOf(group)
            addReorderActions(content, position, current.groups.size) { delta ->
                panel.close { submit(PluginGroupEdit.ReorderGroup(group.id, delta)) }
            }
            content.addView(button(R.string.plugin_groups_export) { panel.close { onExport(group) } }.apply {
                isEnabled = members.isNotEmpty()
            }, matchWrap(dp(6)))
            for (action in PluginGroupBulkAction.entries) {
                val available = when (action) {
                    PluginGroupBulkAction.ENABLE -> members.any { !it.entry.enabled && !it.quarantined }
                    PluginGroupBulkAction.DISABLE -> members.any { it.entry.enabled }
                    PluginGroupBulkAction.UNINSTALL -> members.isNotEmpty()
                }
                if (available) {
                    content.addView(button(action.label) { confirmBulk(group, members, action, it, panel) }, matchWrap(dp(6)))
                }
            }
            content.addView(button(R.string.plugin_groups_dissolve) {
                confirm(R.string.plugin_groups_dissolve, activity.getString(R.string.plugin_groups_dissolve_confirm, group.name), it, panel) {
                    panel.close { submit(PluginGroupEdit.Dissolve(group.id)) }
                }
            }, matchWrap(dp(6)))
        }
    }

    private fun addReorderActions(content: LinearLayout, position: Int, size: Int, move: (Int) -> Unit) {
        if (position > 0) content.addView(button(R.string.plugin_groups_move_up) { move(-1) }, matchWrap(dp(6)))
        if (position in 0 until size - 1) content.addView(button(R.string.plugin_groups_move_down) { move(1) }, matchWrap(dp(6)))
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
        val title = if (group == null) R.string.plugin_groups_create else R.string.plugin_groups_rename
        val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        showDialog(activity.getString(title), content, anchor, parent) { panel ->
            val input = EditText(activity).apply {
                hint = activity.getString(R.string.plugin_groups_name)
                setSingleLine(true)
                filters = arrayOf(InputFilter.LengthFilter(PluginGroupStore.MAX_NAME_LENGTH))
                setText(group?.name)
            }
            content.addView(input, matchWrap(dp(8)))
            content.addView(button(R.string.plugin_groups_save, filled = true) {
                val name = input.text.toString().trim()
                if (name.isBlank()) input.error = activity.getString(R.string.plugin_groups_name_required)
                else panel.close {
                    val edit = if (group == null) PluginGroupEdit.Create(name, firstMemberId) else PluginGroupEdit.Rename(group.id, name)
                    if (parent == null) submit(edit) else parent.close { submit(edit) }
                }
            }, matchWrap(dp(8)))
        }
    }

    private class MenuPanel(val dialog: Dialog, val container: BoundedModalContainer, val close: (() -> Unit) -> Unit) {
        fun bounds() = ModalPresenter.surfaceBounds(dialog, container)
    }

    private fun showDialog(
        title: String,
        content: LinearLayout,
        anchor: View,
        parent: MenuPanel? = null,
        build: (MenuPanel) -> Unit
    ) {
        if (closed || host.currentActiveDialog() !== parent?.dialog || activity.isFinishing || activity.isDestroyed) return
        val dialog = Dialog(activity)
        val (width, height) = activity.usableWindowSizePx()
        val density = activity.resources.displayMetrics.density
        val container = BoundedModalContainer(activity, AdaptiveWindowLayout.modalMaxWidthPx(width, density)).apply {
            orientation = LinearLayout.VERTICAL
            background = host.skinModalBackground(host.monetColors.surface)
            setPadding(dp(18), dp(18), dp(18), dp(14))
            scaleX = .88f
            scaleY = .88f
            alpha = 0f
        }
        var closing = false
        fun close(after: () -> Unit = {}) {
            if (closing) return
            closing = true
            host.dismissModal(dialog, container) {
                if (host.currentActiveDialog() === dialog) host.onActiveDialogChanged(parent?.dialog?.takeIf { it.isShowing })
                if (!closed) after()
            }
        }
        build(MenuPanel(dialog, container, ::close))
        container.addView(TextView(activity).apply {
            text = title
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(activity.getColor(R.color.colorTextGray))
            ViewCompat.setAccessibilityHeading(this, true)
        }, matchWrap())
        val scroll = com.Bilibili_Innocent_Lab.xposedmodule.ui.widget.MaxHeightScrollView(
            activity, AdaptiveWindowLayout.modalScrollMaxHeightPx(height, density, 450, .56f)
        ).apply {
            clipToPadding = false
            addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        container.addView(scroll, matchWrap(dp(8)))
        container.addView(button(android.R.string.cancel) { close() }, matchWrap(dp(8)))
        menus.add(dialog)
        host.onActiveDialogChanged(dialog)
        host.presentModal(dialog, container, anchor = anchor, coverBounds = parent?.bounds(), onDismissCleanup = {
            menus.remove(dialog)
            if (host.currentActiveDialog() === dialog) host.onActiveDialogChanged(parent?.dialog?.takeIf { it.isShowing })
        }, onRequestDismiss = { close() })
    }

    private fun button(@StringRes label: Int, filled: Boolean = false, onClick: (View) -> Unit) =
        button(activity.getString(label), filled, onClick)

    private fun button(label: String, filled: Boolean = false, onClick: (View) -> Unit) = TextView(activity).apply {
        text = label
        textSize = 14f
        gravity = Gravity.CENTER
        minHeight = dp(48)
        setPadding(dp(10), dp(6), dp(10), dp(6))
        setTextColor(if (filled) host.monetColors.onPrimary else activity.getColor(R.color.colorTextGray))
        background = host.skinCardBackground(if (filled) host.monetColors.primary else host.monetColors.surfaceVariant, 14f)
        foreground = activity.skinSelfRippleBackground(14f)
        host.skinActionButton(this, filled, 14f)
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
        fun lastGroupPosition(header: Int): Int {
            var end = header
            while (row(end + 1) is Row.Member) end++
            return end
        }
        fun moveGroupBlock(from: Int, to: Int) {
            // Keep each header together with its children as the other folders move out of the way.
            val count = lastGroupPosition(from) - from + 1
            if (from < to) {
                val lastTarget = lastGroupPosition(to)
                repeat(count) { move(from, lastTarget) }
            } else {
                repeat(count) { offset -> move(from + offset, to + offset) }
            }
        }
        fun positionAmongGroups(id: String): Int = rows.asSequence().filterIsInstance<Row.Group>()
            .filter { it.group != null }.indexOfFirst { it.group?.id == id }
        fun positionAmongMembers(id: String, groupId: String): Int = rows.asSequence().filterIsInstance<Row.Member>()
            .filter { it.groupId == groupId }.indexOfFirst { it.member.entry.pluginId == id }
        override fun getItemCount() = rows.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder()
        override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(rows[position])
    }

    private inner class Holder : RecyclerView.ViewHolder(LinearLayout(activity)) {
        private val rowView = itemView as LinearLayout
        private val title = TextView(activity).apply {
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(activity.getColor(R.color.colorTextGray))
        }
        private val subtitle = TextView(activity).apply {
            textSize = 12f
            setTextColor(activity.getColor(R.color.colorTextDark))
        }
        private val handle = TextView(activity).apply {
            id = R.id.plugin_groups_drag_handle
            setText(R.string.plugin_groups_drag_handle)
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(host.monetColors.primary)
            tag = com.Bilibili_Innocent_Lab.xposedmodule.ui.interaction.ElasticInteractionController.EXCLUDED_TAG
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val action = TextView(activity).apply {
            id = R.id.plugin_groups_row_action
            gravity = Gravity.CENTER
            textSize = 13f
            minWidth = dp(48)
            setPadding(dp(6), 0, dp(6), 0)
            setTextColor(host.monetColors.primary)
            background = activity.skinSelfRippleBackground(12f)
        }
        init {
            rowView.orientation = LinearLayout.HORIZONTAL
            rowView.gravity = Gravity.CENTER_VERTICAL
            rowView.minimumHeight = dp(58)
            rowView.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            }
            rowView.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(title, matchWrap())
                addView(subtitle, matchWrap(dp(2)))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            rowView.addView(action, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)))
            rowView.addView(handle, LinearLayout.LayoutParams(dp(48), dp(48)))
            rowView.foreground = activity.skinSelfRippleBackground(14f)
        }
        fun dragKeyAt(x: Float, y: Float): String? {
            if (handle.visibility != View.VISIBLE || x < handle.left || x >= handle.right ||
                y < handle.top || y >= handle.bottom) return null
            return adapter.row(bindingAdapterPosition)?.key
        }

        fun bind(row: Row) {
            val group = row as? Row.Group
            val member = (row as? Row.Member)?.member
            title.text = group?.name ?: member?.name.orEmpty()
            subtitle.text = if (group != null) activity.resources.getQuantityString(R.plurals.plugin_groups_count, group.count, group.count)
                else member?.entry?.pluginId.orEmpty()
            ViewCompat.setAccessibilityHeading(rowView, group != null)
            ViewCompat.setScreenReaderFocusable(rowView, true)
            rowView.setPaddingRelative(dp(if (group != null) 14 else 26), dp(5), dp(6), dp(5))
            rowView.background = host.skinCardBackground(
                if (group != null) host.monetColors.surfaceVariant else host.monetColors.surface, 14f
            )
            action.setText(if (group != null) R.string.plugin_groups_manage_row else R.string.plugin_groups_move_row)
            action.contentDescription = activity.getString(
                if (group != null) R.string.plugin_groups_manage_named else R.string.plugin_groups_move_named,
                title.text
            )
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
            updateAvailability(row)
        }

        fun updateAvailability(row: Row?) {
            val hasMenu = row is Row.Member || row is Row.Group && row.group != null
            handle.visibility = if (canDrag(row)) View.VISIBLE else View.INVISIBLE
            action.visibility = if (hasMenu) View.VISIBLE else View.INVISIBLE
            action.isClickable = hasMenu && !closed && !working
            action.isFocusable = action.isClickable
            rowView.isClickable = action.isClickable
            rowView.isFocusable = rowView.isClickable
        }
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()
    private fun matchWrap(top: Int = 0) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = top
        }
}
