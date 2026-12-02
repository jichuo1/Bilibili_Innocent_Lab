package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.util.TypedValue
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.UiController
import androidx.test.espresso.ViewAction
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.click as espressoClick
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.RootMatchers.withDecorView
import androidx.test.espresso.matcher.ViewMatchers.hasDescendant
import androidx.test.espresso.matcher.ViewMatchers.isEnabled
import androidx.test.espresso.matcher.ViewMatchers.isChecked
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.isClickable
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withHint
import androidx.test.espresso.matcher.ViewMatchers.withTagValue
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.filters.SdkSuppress
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginRepository
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.group.PluginGroup
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.group.PluginGroupArchive
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.group.PluginGroupStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallOptions
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui.PluginInstallPreviewDialog
import com.Bilibili_Innocent_Lab.xposedmodule.settings.modulePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.RemoteHookConfigContract
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsConsentStore
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsDecision
import com.bilab.plugin.api.model.PluginPermission
import org.hamcrest.Description
import org.hamcrest.Matcher
import org.hamcrest.TypeSafeMatcher
import org.hamcrest.Matchers.allOf
import org.hamcrest.Matchers.equalTo
import org.hamcrest.Matchers.not
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class PluginGroupLayoutInstrumentedTest {
    @Test
    fun installedGroupAndKeywordSearchStayInsideTheViewport() = withEmptyStore { context, repo, groups ->
        for ((id, name) in fixtures) {
            repo.installWithPolicy(bundle(id, name), hostVersionCode = 0L,
                options = PluginInstallOptions(enableOnInstall = false)).getOrThrow()
        }
        val group = groups.importGroup(groupName, fixtures.map { it.first })
        val alternateGroup = groups.create(alternateGroupName)

        ActivityScenario.launch(PluginManagerActivity::class.java).use { scenario ->
            step(scenario, "The installed group did not appear") { root ->
                val pageTitle = visibleText(root, root.context.getString(R.string.plugin_manager_title))
                    ?: return@step false
                val titleLayout = pageTitle.layout ?: return@step false
                assertTrue("Plugin manager title is truncated",
                    (0 until titleLayout.lineCount).all { titleLayout.getEllipsisCount(it) == 0 })
                val groupHeading = visibleText(root, groupName) ?: return@step false
                assertFits(root, groupHeading)
                click(groupHeading)
                true
            }
            step(scenario, "The expanded group did not show both members") { root ->
                val first = visibleText(root, fixtures.first().second) ?: return@step false
                val second = visibleText(root, fixtures.last().second) ?: return@step false
                assertFits(root, first)
                assertFits(root, second)
                true
            }
            capture(context, "plugin-group-folder.png")
            step(scenario, "Group management entry did not appear") { root ->
                val entry = root.findViewById<View>(R.id.plugin_groups_entry)?.takeIf { it.isShown }
                    ?: return@step false
                assertFits(root, entry)
                val permissions = root.findViewById<View>(R.id.plugin_permission_center_entry)
                    ?: return@step false
                val groupImages = descendants(entry).filterIsInstance<ImageView>().toList()
                val permissionImages = descendants(permissions).filterIsInstance<ImageView>().toList()
                assertEquals(2, groupImages.size)
                assertEquals(groupImages.size, permissionImages.size)
                groupImages.zip(permissionImages).forEach { (groupImage, permissionImage) ->
                    assertTrue(groupImage.drawable != null)
                    assertEquals(permissionImage.width, groupImage.width)
                    assertEquals(permissionImage.height, groupImage.height)
                    assertEquals(IntArray(2).also(permissionImage::getLocationOnScreen)[0],
                        IntArray(2).also(groupImage::getLocationOnScreen)[0])
                    assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, groupImage.importantForAccessibility)
                }
                click(entry)
                true
            }
            step(scenario, "Group search did not lay out") { root ->
                val group = root.findViewById<View>(R.id.plugin_groups_content)?.takeIf { it.height > 0 }
                    ?: return@step false
                val search = root.findViewById<EditText>(R.id.plugin_groups_search)?.takeIf { it.isShown }
                    ?: return@step false
                val top = IntArray(2).also(group::getLocationOnScreen)[1]
                val windowTop = IntArray(2).also(root::getLocationOnScreen)[1]
                assertTrue("Group page must begin below the toolbar",
                    top - windowTop in 0..(140 * root.resources.displayMetrics.density).toInt())
                assertFits(root, search)
                assertEquals(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f,
                    search.resources.displayMetrics), search.textSize, 0.5f)
                search.setText("Adapter")
                true
            }
            step(scenario, "Keyword search did not expose the matching plugin") { root ->
                val content = root.findViewById<View>(R.id.plugin_groups_content) ?: return@step false
                val match = visibleText(content, fixtures.last().second) ?: return@step false
                assertFits(root, match)
                visibleText(content, fixtures.first().second) == null
            }
            capture(context, "plugin-group-search.png")
            scenario.recreate()
            step(scenario, "Recreating the group page lost its search or filter") { root ->
                val page = root.findViewById<View>(R.id.plugin_groups_content)?.takeIf { it.isShown } ?: return@step false
                val search = page.findViewById<EditText>(R.id.plugin_groups_search) ?: return@step false
                search.text.toString() == "Adapter" && visibleText(page, fixtures.last().second) != null &&
                    visibleText(page, fixtures.first().second) == null
            }
            step(scenario, "Group search did not clear") { root ->
                val search = root.findViewById<EditText>(R.id.plugin_groups_search) ?: return@step false
                search.setText("")
                true
            }
            dragPlugin(scenario, alternateGroupName, groupName)
            waitFor("Dragging a folder did not move the group as a unit") {
                val saved = groups.readGroups()
                saved.map { it.id } == listOf(alternateGroup.id, group.id) &&
                    saved.last().pluginIds == group.pluginIds
            }
            dragPlugin(scenario, alternateGroupName, groupName)
            waitFor("The original folder order was not restored") {
                groups.readGroups().map { it.id } == listOf(group.id, alternateGroup.id)
            }
            dragPlugin(scenario, fixtures.first().second, fixtures.last().second, cancel = true)
            step(scenario, "A cancelled drag did not restore the original rows") { root ->
                val content = root.findViewById<View>(R.id.plugin_groups_content) ?: return@step false
                val first = visibleText(content, fixtures.first().second) ?: return@step false
                val last = visibleText(content, fixtures.last().second) ?: return@step false
                val list = generateSequence<View>(first) { it.parent as? View }
                    .filterIsInstance<RecyclerView>().firstOrNull() ?: return@step false
                val firstIndex = list.findContainingViewHolder(first)?.bindingAdapterPosition ?: return@step false
                val lastIndex = list.findContainingViewHolder(last)?.bindingAdapterPosition ?: return@step false
                firstIndex >= 0 && firstIndex < lastIndex && list.itemAnimator?.isRunning != true
            }
            assertEquals(group.pluginIds, groups.readGroups().first { it.id == group.id }.pluginIds)
            dragPlugin(scenario, fixtures.first().second, fixtures.last().second)
            val ids = fixtures.map { it.first }
            waitFor("The two plugins did not reorder") {
                groups.readGroups().first { it.id == group.id }.pluginIds == ids.reversed()
            }
            dragPlugin(scenario, fixtures.first().second, alternateGroupName)
            waitFor("The plugin did not move to the other group") {
                groups.readGroups().first { it.id == alternateGroup.id }.pluginIds == listOf(ids.first())
            }
            dragPlugin(scenario, fixtures.first().second, fixtures.last().second)
            waitFor("The plugin did not return before the target member") {
                val saved = groups.readGroups()
                saved.first { it.id == group.id }.pluginIds == ids &&
                    saved.first { it.id == alternateGroup.id }.pluginIds.isEmpty()
            }
            lateinit var ungroupedLabel: String
            lateinit var uninstallLabel: String
            scenario.onActivity {
                ungroupedLabel = it.getString(R.string.plugin_groups_ungrouped)
                uninstallLabel = it.getString(R.string.plugin_groups_uninstall_all)
            }
            dragPlugin(scenario, fixtures.first().second, ungroupedLabel)
            waitFor("The plugin did not move out of the group") {
                groups.readGroups().all { ids.first() !in it.pluginIds }
            }
            step(scenario, "The group manager did not finish refreshing after the move") { root ->
                val content = root.findViewById<View>(R.id.plugin_groups_content) ?: return@step false
                visibleText(content, root.context.getString(R.string.plugin_groups_working)) == null
            }
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            var opening = false
            step(scenario, "The installed group did not expose its uninstall action") { root ->
                if (root.findViewById<View>(R.id.plugin_groups_content)?.isShown == true) return@step false
                val heading = visibleText(root, groupName) ?: return@step false
                val folder = generateSequence<View>(heading) { it.parent as? View }.drop(3).firstOrNull()
                    ?: return@step false
                val uninstall = folder.findViewById<View>(R.id.plugin_groups_folder_uninstall)?.takeIf { it.isShown }
                if (uninstall == null) {
                    if (opening) return@step false
                    click(heading)
                    opening = true
                    return@step false
                }
                if (visibleText(folder, fixtures.last().second) == null ||
                    visibleText(folder, fixtures.first().second) != null
                ) return@step false
                assertFits(root, uninstall)
                click(uninstall)
                true
            }
            dialogView(allOf(withText(uninstallLabel), isClickable())).perform(settledPanelClick)
            waitFor("Group uninstall did not remove only its current member") {
                repo.exportIndexDocument().entries.map { it.pluginId } == listOf(ids.first()) &&
                    groups.readGroups().all { it.pluginIds.isEmpty() }
            }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun reviewAppliesBulkAndIndividualEnableChoices() = withEmptyStore { context, repo, groups ->
        val workingDir = File(context.cacheDir, "plugin-group-layout-${SystemClock.elapsedRealtime()}").apply {
            check(mkdir())
        }
        try {
            val source = PluginRepository(File(workingDir, "source"))
            for ((id, name) in fixtures) {
                source.installWithPolicy(bundle(id, name), hostVersionCode = 0L,
                    options = PluginInstallOptions(enableOnInstall = false)).getOrThrow()
            }
            val ids = fixtures.map { it.first }
            val resolver = context.contentResolver
            val downloads = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val archive = checkNotNull(resolver.insert(downloads, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "${workingDir.name}.bilgroup")
                put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
            try {
                checkNotNull(resolver.openOutputStream(archive)).use {
                    PluginGroupArchive.export(PluginGroup("fixture", groupName, ids), source, it)
                }
                ActivityScenario.launch(PluginManagerActivity::class.java).use { scenario ->
                    lateinit var permission: String
                    lateinit var memberCount: String
                    lateinit var resultTitle: String
                    scenario.onActivity {
                        permission = PluginInstallPreviewDialog.permissionLabel(it, PluginPermission.L0_DATA_ONLY)
                        memberCount = it.getString(R.string.plugin_group_review_summary, ids.size, ids.size)
                        resultTitle = it.getString(R.string.plugin_group_import_result_title)
                        it.handleGroupImport(archive)
                    }
                    waitFor("The group installation review did not finish loading") {
                        runCatching { memberSwitch(ids.first()).check(matches(not(isChecked()))) }.isSuccess
                    }
                    dialogView(withText(memberCount)).check(matches(isDisplayed()))
                    val grantedLabels = ArrayList<View>()
                    dialogView(withId(R.id.plugin_group_review)).check { view, _ ->
                        grantedLabels += descendants(checkNotNull(view)).filter(withText(permission)::matches).toList()
                    }
                    assertEquals(2, grantedLabels.size)
                    dialogView(withId(R.id.plugin_group_enable_all)).perform(settledPanelClick)
                    ids.forEach { memberSwitch(it).check(matches(isChecked())) }
                    dialogView(withId(R.id.plugin_group_disable_all)).perform(settledPanelClick)
                    ids.forEach { memberSwitch(it).check(matches(not(isChecked()))) }
                    memberSwitch(ids.first()).perform(scrollTo(), settledPanelClick)
                    dialogView(withText(memberCount)).perform(scrollTo())
                    capture(context, "plugin-group-install.png")
                    dialogView(withId(R.id.plugin_group_confirm_install)).perform(settledPanelClick)

                    waitFor("The installed group was not committed") {
                        groups.readGroups().singleOrNull()?.pluginIds == ids
                    }
                    waitFor("The group installation report did not appear") {
                        runCatching {
                            dialogView(withText(resultTitle)).check(matches(isDisplayed()))
                        }.isSuccess
                    }
                    fixtures.forEach { (_, name) ->
                        dialogView(withText(name)).check(matches(isDisplayed()))
                    }
                    val byId = repo.exportIndexDocument().entries.associateBy { it.pluginId }
                    assertEquals(ids.toSet(), byId.keys)
                    assertTrue(byId.getValue(ids.first()).enabled)
                    assertFalse(byId.getValue(ids.last()).enabled)
                }
            } finally {
                resolver.delete(archive, null, null)
            }
        } finally {
            workingDir.deleteRecursively()
        }
    }

    @Test
    fun closingRenameRestoresTheGroupMenuAndAllowsAnotherEdit() = withEmptyStore { _, _, groups ->
        val group = groups.create(groupName)
        ActivityScenario.launch(PluginManagerActivity::class.java).use { scenario ->
            step(scenario, "Group management entry did not appear") { root ->
                val entry = root.findViewById<View>(R.id.plugin_groups_entry)?.takeIf { it.isShown }
                    ?: return@step false
                click(entry)
                true
            }
            step(scenario, "The group to edit did not appear") { root ->
                val page = root.findViewById<View>(R.id.plugin_groups_content) ?: return@step false
                val row = visibleText(page, groupName) ?: return@step false
                if (!acceptsPanelTouch(row)) return@step false
                click(row)
                true
            }
            fun renameButton() = dialogView(allOf(withText(R.string.plugin_groups_rename), isClickable()))
            fun nameField() = dialogView(withHint(R.string.plugin_groups_name)).perform(awaitSettledPanel)
            renameButton().perform(settledPanelClick)
            nameField().check(matches(withText(groupName))).perform(closeSoftKeyboard())
            pressBack()
            waitFor("Back did not restore the underlying group menu") {
                runCatching { renameButton().check(matches(isDisplayed())) }.isSuccess
            }
            assertEquals(groupName, groups.readGroups().single { it.id == group.id }.name)
            renameButton().perform(settledPanelClick)
            nameField().perform(replaceText(alternateGroupName), closeSoftKeyboard())
            dialogView(allOf(withText(R.string.plugin_groups_save), isClickable())).perform(settledPanelClick)
            step(scenario, "The group list did not reflect the saved edit") { root ->
                val page = root.findViewById<View>(R.id.plugin_groups_content) ?: return@step false
                root.hasWindowFocus() && visibleText(page, alternateGroupName) != null
            }
            assertEquals(alternateGroupName, groups.readGroups().single { it.id == group.id }.name)
        }
    }

    @Test
    fun moveMenuCanCreateTheFirstGroupAndReorderVisibleMembers() = withEmptyStore { _, repo, groups ->
        for ((id, name) in fixtures) {
            repo.installWithPolicy(bundle(id, name), hostVersionCode = 0L,
                options = PluginInstallOptions(enableOnInstall = false)).getOrThrow()
        }
        val (firstId, firstName) = fixtures.first()
        val secondId = fixtures.last().first
        fun openMemberMenu(scenario: ActivityScenario<PluginManagerActivity>) {
            step(scenario, "Group management entry unavailable") { root ->
                val entry = root.findViewById<View>(R.id.plugin_groups_entry)?.takeIf { it.isShown } ?: return@step false
                click(entry)
                true
            }
            step(scenario, "Ungrouped or installed member unavailable") { root ->
                val page = root.findViewById<View>(R.id.plugin_groups_content)?.takeIf { it.isShown } ?: return@step false
                val member = visibleText(page, firstName) ?: return@step false
                if (!acceptsPanelTouch(member)) return@step false
                click(member)
                true
            }
        }
        ActivityScenario.launch(PluginManagerActivity::class.java).use { scenario ->
            openMemberMenu(scenario)
            dialogView(allOf(withText(R.string.plugin_groups_create), isClickable())).perform(settledPanelClick)
            dialogView(withHint(R.string.plugin_groups_name)).perform(awaitSettledPanel, replaceText(groupName), closeSoftKeyboard())
            dialogView(allOf(withText(R.string.plugin_groups_save), isClickable())).perform(settledPanelClick)
            waitFor("Creating a destination did not move the member") {
                groups.readGroups().singleOrNull()?.let { it.name == groupName && it.pluginIds == listOf(firstId) } == true
            }
        }
        val group = groups.readGroups().single()
        val missingId = "com.bilab.test.groups.uninstalled"
        assertTrue(groups.movePlugin(missingId, group.id))
        assertTrue(groups.movePlugin(secondId, group.id))
        ActivityScenario.launch(PluginManagerActivity::class.java).use { scenario ->
            openMemberMenu(scenario)
            dialogView(allOf(withText(R.string.plugin_groups_move_down), isClickable())).perform(settledPanelClick)
            step(scenario, "The move menu did not close after clicking Move down") { it.hasWindowFocus() }
            waitFor("The dismissed move action did not update the stored group") {
                groups.readGroups().single().pluginIds != listOf(firstId, missingId, secondId)
            }
            assertEquals(listOf(missingId, secondId, firstId), groups.readGroups().single().pluginIds)
        }
    }

    private fun acceptsPanelTouch(view: View): Boolean = view.hasWindowFocus() && view.isLaidOut &&
        generateSequence(view) { it.parent as? View }.none {
            (it is IconAnchoredMotionLayer && it.blockInteraction) ||
                (it is BoundedModalContainer && (it.alpha != 1f || it.scaleX != 1f || it.scaleY != 1f))
        }

    private val awaitSettledPanel = object : ViewAction {
        override fun getConstraints() = isEnabled()
        override fun getDescription() = "Wait until the foreground panel accepts input"
        override fun perform(uiController: UiController, view: View) {
            val deadline = SystemClock.elapsedRealtime() + 12_000L
            while (!acceptsPanelTouch(view)) {
                check(view.isAttachedToWindow && SystemClock.elapsedRealtime() < deadline) {
                    "The control did not settle into an interactive panel"
                }
                uiController.loopMainThreadForAtLeast(16L)
            }
        }
    }

    private val settledPanelClick = object : ViewAction {
        private val tap = espressoClick()
        override fun getConstraints() = isEnabled()
        override fun getDescription() = "Tap once after the anchored panel accepts touch"
        override fun perform(uiController: UiController, view: View) {
            awaitSettledPanel.perform(uiController, view)
            check(tap.constraints.matches(view)) { "The settled control is outside the tappable viewport" }
            tap.perform(uiController, view)
        }
    }

    private val focusedWindow = object : TypeSafeMatcher<View>() {
        override fun matchesSafely(view: View) = view.hasWindowFocus()
        override fun describeTo(description: Description) { description.appendText("window with input focus") }
    }

    private fun dialogView(target: Matcher<View>) = onView(target).inRoot(
        allOf(isDialog(), withDecorView(allOf(focusedWindow, hasDescendant(target))))
    )

    private fun memberSwitch(id: String) = dialogView(
        allOf(withId(R.id.plugin_group_member_enabled), withTagValue(equalTo<Any>(id)))
    )

    private fun withEmptyStore(action: (Context, PluginRepository, PluginGroupStore) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue("Requires a dedicated emulator",
            InstrumentationRegistry.getArguments().getString("allowIsolatedSettingsWrites") == "true" &&
                Build.HARDWARE in setOf("ranchu", "goldfish"))
        val context = instrumentation.targetContext
        val repo = PluginRepository.fromContext(context)
        val groups = PluginGroupStore.fromContext(context)
        assumeTrue("Requires an empty plugin store", repo.exportIndexDocument().entries.isEmpty() && groups.readGroups().isEmpty())
        val preferences = context.getSharedPreferences(UserTermsConsentStore.PREF_FILE, Context.MODE_PRIVATE)
        val before = preferences.all.filterKeys { it in consentKeys }
        val modulePreferences = context.modulePreferences()
        val digestKey = RemoteHookConfigContract.KEY_PLUGIN_INDEX_DIGEST
        val digestBefore = modulePreferences.getString(digestKey, null)
        try {
            if (!UserTermsConsentStore.readOrInitialize(context).isAuthorized) {
                assertTrue(UserTermsConsentStore.writeDecision(context, UserTermsDecision.ACCEPTED))
            }
            action(context, repo, groups)
        } finally {
            groups.readGroups().filter { it.name == groupName || it.name == alternateGroupName }.forEach { groups.remove(it.id) }
            fixtures.forEach { (id, _) ->
                if (repo.exportIndexDocument().entries.any { it.pluginId == id }) repo.uninstall(id)
            }
            assertTrue(modulePreferences.edit().putString(digestKey, digestBefore).commit())
            val restore = preferences.edit()
            for (key in consentKeys) when (val value = before[key]) {
                is String -> restore.putString(key, value)
                is Boolean -> restore.putBoolean(key, value)
                is Int -> restore.putInt(key, value)
                is Long -> restore.putLong(key, value)
                else -> restore.remove(key)
            }
            assertTrue(restore.commit())
        }
    }

    private fun step(scenario: ActivityScenario<PluginManagerActivity>, message: String, action: (View) -> Boolean) {
        waitFor(message) {
            var complete = false
            scenario.onActivity { complete = action(it.window.decorView) }
            complete
        }
    }

    private fun waitFor(message: String, action: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 12_000L
        do {
            if (action()) return
            SystemClock.sleep(50L)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError(message)
    }

    private fun dragPlugin(scenario: ActivityScenario<PluginManagerActivity>, plugin: String,
        destination: String, cancel: Boolean = false) {
        lateinit var start: PointF
        var endY = 0f
        step(scenario, "Drag handles did not lay out for $plugin and $destination") { root ->
            val content = root.findViewById<View>(R.id.plugin_groups_content) ?: return@step false
            if (visibleText(content, root.context.getString(R.string.plugin_groups_working)) != null) return@step false
            val source = visibleText(content, plugin) ?: return@step false
            val target = visibleText(content, destination) ?: return@step false
            val list = generateSequence<View>(source) { it.parent as? View }
                .filterIsInstance<RecyclerView>().firstOrNull() ?: return@step false
            if (list.isLayoutRequested || list.isComputingLayout || list.itemAnimator?.isRunning == true) return@step false
            val handle = generateSequence<View>(source) { it.parent as? View }
                .mapNotNull { it.findViewById<View>(R.id.plugin_groups_drag_handle) }.firstOrNull()
                ?: return@step false
            val sourceBounds = Rect()
            val targetBounds = Rect()
            if (!handle.isShown || !handle.getGlobalVisibleRect(sourceBounds) ||
                !(target.parent?.parent as? View ?: target).getGlobalVisibleRect(targetBounds)
            ) return@step false
            start = PointF(sourceBounds.exactCenterX(), sourceBounds.exactCenterY())
            val direction = if (targetBounds.exactCenterY() >= start.y) 1 else -1
            endY = targetBounds.exactCenterY() + direction * targetBounds.height() / 4f
            true
        }
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, y: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, start.x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try {
                assertTrue(automation.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
        }
        send(MotionEvent.ACTION_DOWN, start.y)
        SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 150L)
        for (move in 1..16) {
            send(MotionEvent.ACTION_MOVE, start.y + (endY - start.y) * move / 16f)
            SystemClock.sleep(25L)
        }
        send(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, endY)
    }

    private fun visibleText(root: View, value: String): TextView? = descendants(root)
        .filterIsInstance<TextView>().firstOrNull { it.isShown && it.text.toString().contains(value) }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) {
            for (position in 0 until view.childCount) yieldAll(descendants(view.getChildAt(position)))
        }
    }

    private fun click(view: View) {
        val target = generateSequence(view) { it.parent as? View }.first { it.isClickable && it.isEnabled }
        assertTrue(target.performClick())
    }

    private fun assertFits(root: View, view: View) {
        val outer = IntArray(2).also(root::getLocationOnScreen)
        val inner = IntArray(2).also(view::getLocationOnScreen)
        assertTrue("View is outside the horizontal viewport",
            view.width > 0 && inner[0] >= outer[0] && inner[0] + view.width <= outer[0] + root.width)
    }

    private fun capture(context: Context, fileName: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        SystemClock.sleep(360L)
        instrumentation.waitForIdleSync()
        val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        File(context.cacheDir, fileName).outputStream().use {
            assertTrue(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        screenshot.recycle()
    }

    private fun bundle(id: String, name: String): ByteArray = ByteArrayOutputStream().also { output ->
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry(BilpPackageVerifier.ENTRY_MANIFEST))
            zip.write("""
                {"id":"$id","versionCode":1,"versionName":"1.0","displayName":"$name",
                 "tier":"DECLARATIVE_BUNDLE","minApiLevel":1,"maxApiLevel":1,
                 "minHostVersionCode":0,"permissions":["L0_DATA_ONLY"]}
            """.trimIndent().toByteArray())
            zip.closeEntry()
        }
    }.toByteArray()

    private companion object {
        const val groupName = "Playback Layout Suite"
        const val alternateGroupName = "Alternate Layout Suite"
        val fixtures = listOf(
            "com.bilab.test.groups.audio" to "Audio Layout Fixture",
            "com.bilab.test.groups.frame" to "Frame Adapter Fixture"
        )
        val consentKeys = with(UserTermsConsentStore) {
            listOf(KEY_DECISION, KEY_TERMS_VERSION, KEY_CONSENT_REVISION, KEY_PENDING_ACCEPTANCE,
                KEY_PENDING_TERMS_VERSION, KEY_PENDING_REVISION, KEY_PENDING_PREVIOUS_DECISION)
        }
    }
}
