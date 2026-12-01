package com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui

import android.app.Dialog
import android.graphics.Typeface
import android.text.InputFilter
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged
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
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.SettingsSearchItem
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.SettingsSearchMatcher
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.usableWindowSizePx
import com.lumen.coacervation.engine.motion.LumenAnimator
import com.lumen.coacervation.engine.motion.LumenEasing

internal data class PluginGroupMember(val entry: PluginIndexEntry, val name: String, val quarantined: Boolean)
internal data class PluginGroupManagementState(val groups: List<PluginGroup>, val installed: List<PluginGroupMember>)

internal sealed interface PluginGroupEdit {
    data class Create(val name: String) : PluginGroupEdit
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
    onScrollChanged: (View) -> Unit
) {
    private val activity = host.activity
    private var closed = false
    private var working = false
    private var loadToken = 0L
    private var state: PluginGroupManagementState? = null
    private var query = ""
    private var inDrag = false
    private var dropEdit: PluginGroupEdit? = null
    private var installedIds: Set<String> = emptySet()
    private val adapter = RowsAdapter()
    private val list = object : RecyclerView(activity) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_CANCEL && inDrag) dropEdit = null
            return super.dispatchTouchEvent(event)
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
    private val create = button(R.string.plugin_groups_create, filled = true) { promptName(null) }
    private val importButton = button(R.string.plugin_groups_import) { if (!working) onImport() }
    private val feedback = TextView(activity).apply {
        setTextColor(activity.getColor(R.color.colorTextDark))
        textSize = 13f
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        setPadding(dp(4), dp(8), dp(4), dp(4))
    }
    private val dragHelper = ItemTouchHelper(object : ItemTouchHelper.Callback() {
        override fun getMovementFlags(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int =
            makeMovementFlags(
                if (canDrag(adapter.row(viewHolder.bindingAdapterPosition))) ItemTouchHelper.UP or ItemTouchHelper.DOWN else 0,
                0
            )

        override fun isLongPressDragEnabled() = false

        override fun canDropOver(recyclerView: RecyclerView, current: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean {
            val source = adapter.row(current.bindingAdapterPosition) ?: return false
            val destination = adapter.row(target.bindingAdapterPosition) ?: return false
            return canMoveOver(source, destination)
        }

        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder
        ): Boolean {
            val from = viewHolder.bindingAdapterPosition
            val to = target.bindingAdapterPosition
            if (from == to || !inDrag) return false
            val source = adapter.row(from) ?: return false
            val destination = adapter.row(to) ?: return false
            if (!canMoveOver(source, destination)) return false
            adapter.move(from, to)
            dropEdit = editForFinalPosition(source, destination, placeAfterAnchor = from < to)
            return true
        }

        override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
            super.onSelectedChanged(viewHolder, actionState)
            if (viewHolder != null && actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                inDrag = true
                dropEdit = null
                viewHolder.itemView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                LumenAnimator.property(viewHolder.itemView).scaleX(1.02f).scaleY(1.02f)
                    .setDuration(120).setInterpolator(LumenEasing.emphasizedDecelerate()).start()
            }
        }

        override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, viewHolder)
            LumenAnimator.property(viewHolder.itemView).scaleX(1f).scaleY(1f)
                .setDuration(190).setInterpolator(LumenEasing.emphasizedDecelerate()).start()
            if (!inDrag) return
            inDrag = false
            val edit = dropEdit
            dropEdit = null
            list.post {
                if (!closed) {
                    if (edit != null) submit(edit, retainDraggedOrder = true) else render()
                }
            }
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit
    })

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
            setPaddingRelative(dp(14), dp(10), dp(14), dp(10))
            setTextColor(activity.getColor(R.color.colorTextGray))
            doAfterTextChanged {
                query = it?.toString().orEmpty().trim()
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
        val visible = if (query.isBlank()) rows else {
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

    private fun canDrag(row: Row?): Boolean = !closed && !working && query.isBlank() &&
        (row is Row.Member || row is Row.Group && row.group != null)

    private fun canMoveOver(source: Row, destination: Row): Boolean = when (source) {
        is Row.Group -> source.group != null && destination is Row.Group && destination.group != null
        is Row.Member -> destination is Row.Group || destination is Row.Member &&
            (source.groupId != destination.groupId || source.groupId != null)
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
        if (destination is Row.Group || source.groupId == null) return null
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

    private fun showMemberMenu(row: Row.Member) {
        if (working || closed) return
        val groups = state?.groups.orEmpty()
        val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        showDialog(activity.getString(R.string.plugin_groups_move_to, row.member.name), content) { close ->
            groups.filter { it.id != row.groupId }.forEach { target ->
                content.addView(button(target.name) { close { submit(PluginGroupEdit.MovePlugin(row.member.entry.pluginId, target.id)) } }, matchWrap(dp(6)))
            }
            if (row.groupId != null) {
                content.addView(button(R.string.plugin_groups_ungrouped) {
                    close { submit(PluginGroupEdit.MovePlugin(row.member.entry.pluginId, null)) }
                }, matchWrap(dp(6)))
                val members = groups.firstOrNull { it.id == row.groupId }?.pluginIds.orEmpty()
                val position = members.indexOf(row.member.entry.pluginId)
                addReorderActions(content, position, members.size) { delta ->
                    close { submit(PluginGroupEdit.ReorderMember(row.groupId, row.member.entry.pluginId, delta)) }
                }
            }
        }
    }

    private fun showGroupMenu(group: PluginGroup) {
        if (working || closed) return
        val current = state ?: return
        val membersById = current.installed.associateBy { it.entry.pluginId }
        val members = group.pluginIds.mapNotNull(membersById::get)
        val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        showDialog(group.name, content) { close ->
            content.addView(button(R.string.plugin_groups_rename) { close { promptName(group) } }, matchWrap(dp(6)))
            val position = current.groups.indexOf(group)
            addReorderActions(content, position, current.groups.size) { delta ->
                close { submit(PluginGroupEdit.ReorderGroup(group.id, delta)) }
            }
            content.addView(button(R.string.plugin_groups_export) { close { onExport(group) } }.apply {
                isEnabled = members.isNotEmpty()
            }, matchWrap(dp(6)))
            for (action in PluginGroupBulkAction.entries) {
                val available = when (action) {
                    PluginGroupBulkAction.ENABLE -> members.any { !it.entry.enabled && !it.quarantined }
                    PluginGroupBulkAction.DISABLE -> members.any { it.entry.enabled }
                    PluginGroupBulkAction.UNINSTALL -> members.isNotEmpty()
                }
                if (available) {
                    content.addView(button(action.label) { close { confirmBulk(group, members, action) } }, matchWrap(dp(6)))
                }
            }
            content.addView(button(R.string.plugin_groups_dissolve) {
                close {
                    confirm(R.string.plugin_groups_dissolve, activity.getString(R.string.plugin_groups_dissolve_confirm, group.name)) {
                        submit(PluginGroupEdit.Dissolve(group.id))
                    }
                }
            }, matchWrap(dp(6)))
        }
    }

    private fun addReorderActions(content: LinearLayout, position: Int, size: Int, move: (Int) -> Unit) {
        if (position > 0) content.addView(button(R.string.plugin_groups_move_up) { move(-1) }, matchWrap(dp(6)))
        if (position in 0 until size - 1) content.addView(button(R.string.plugin_groups_move_down) { move(1) }, matchWrap(dp(6)))
    }

    private fun confirmBulk(group: PluginGroup, members: List<PluginGroupMember>, action: PluginGroupBulkAction) {
        PluginManagementDialogController.confirmPluginGroupAction(
            host, group, members, action,
            beforeApply = {
                if (closed || working) false else {
                    working = true
                    loadToken++
                    render()
                    true
                }
            },
            onFinished = { loadGroupState(afterEdit = true) }
        )
    }

    private fun confirm(@StringRes label: Int, message: String, onConfirm: () -> Unit) {
        PluginInstallPreviewDialog.showConfirmAction(
            host = host, title = activity.getString(label), message = message,
            confirmLabel = activity.getString(label), cancelLabel = activity.getString(android.R.string.cancel),
            onConfirm = onConfirm, onCancel = {}
        )
    }

    private fun promptName(group: PluginGroup?) {
        if (working || closed) return
        val title = if (group == null) R.string.plugin_groups_create else R.string.plugin_groups_rename
        val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        showDialog(activity.getString(title), content) { close ->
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
                else close {
                    submit(if (group == null) PluginGroupEdit.Create(name) else PluginGroupEdit.Rename(group.id, name))
                }
            }, matchWrap(dp(8)))
        }
    }

    private fun showDialog(
        title: String,
        content: LinearLayout,
        build: ((() -> Unit) -> Unit) -> Unit
    ) {
        if (closed || host.currentActiveDialog() != null || activity.isFinishing || activity.isDestroyed) return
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
                if (host.currentActiveDialog() === dialog) host.onActiveDialogChanged(null)
                if (!closed) after()
            }
        }
        build { after -> close(after) }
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
        host.onActiveDialogChanged(dialog)
        host.presentModal(dialog, container, onDismissCleanup = {
            if (host.currentActiveDialog() === dialog) host.onActiveDialogChanged(null)
        }, onRequestDismiss = { close() })
    }

    private fun button(@StringRes label: Int, filled: Boolean = false, onClick: () -> Unit) =
        button(activity.getString(label), filled, onClick)

    private fun button(label: String, filled: Boolean = false, onClick: () -> Unit) = TextView(activity).apply {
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
        setOnClickListener { onClick() }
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
            rows.clear()
            rows.addAll(next)
            notifyDataSetChanged()
        }
        fun move(from: Int, to: Int) {
            rows.add(to, rows.removeAt(from))
            notifyItemMoved(from, to)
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
            setOnLongClickListener {
                if (!canDrag(adapter.row(bindingAdapterPosition))) return@setOnLongClickListener false
                dragHelper.startDrag(this@Holder)
                true
            }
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
            rowView.alpha = 1f
            rowView.scaleX = 1f
            rowView.scaleY = 1f
            handle.visibility = if (canDrag(row)) View.VISIBLE else View.INVISIBLE
            val open: (() -> Unit)? = when (row) {
                is Row.Group -> row.group?.let { folder -> { showGroupMenu(folder) } }
                is Row.Member -> { { showMemberMenu(row) } }
            }
            action.visibility = if (open != null) View.VISIBLE else View.INVISIBLE
            action.setText(if (group != null) R.string.plugin_groups_manage_row else R.string.plugin_groups_move_row)
            action.contentDescription = activity.getString(
                if (group != null) R.string.plugin_groups_manage_named else R.string.plugin_groups_move_named,
                title.text
            )
            action.setOnClickListener(open?.let { callback -> View.OnClickListener { callback() } })
            action.isClickable = open != null && !working
            action.isFocusable = action.isClickable
            rowView.setOnClickListener(open?.let { callback -> View.OnClickListener { callback() } })
            rowView.isClickable = open != null && !working
            rowView.isFocusable = rowView.isClickable
        }
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()
    private fun matchWrap(top: Int = 0) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = top
        }
}
