package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.animation.ValueAnimator
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.core.widget.NestedScrollView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.NoMatchingViewException
import androidx.test.espresso.UiController
import androidx.test.espresso.ViewAction
import androidx.test.espresso.ViewInteraction
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.Visibility
import androidx.test.espresso.matcher.ViewMatchers.isClickable
import androidx.test.espresso.matcher.ViewMatchers.isDescendantOfA
import androidx.test.espresso.matcher.ViewMatchers.isEnabled
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.espresso.matcher.ViewMatchers.withEffectiveVisibility
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginRepository
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallOptions
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui.PluginInstallPreviewDialog
import com.Bilibili_Innocent_Lab.xposedmodule.settings.modulePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.RemoteHookConfigContract
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsConsentStore
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsDecision
import com.bilab.plugin.api.model.PluginPermission
import com.lumen.coacervation.engine.motion.modal.IconAnchoredMotionLayer
import com.lumen.coacervation.engine.motion.pager.LumenPagePager
import org.hamcrest.Matcher
import org.hamcrest.Matchers.allOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class PluginPermissionCenterInstrumentedTest {
    @Test fun browsesPermissionsAndChangesTheGrantForAStoppedPlugin() {
        assumeTrue("Requires an isolated emulator with an empty plugin repository",
            InstrumentationRegistry.getArguments().getString("allowIsolatedSettingsWrites") == "true" &&
                Build.HARDWARE in setOf("ranchu", "goldfish"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repo = PluginRepository.fromContext(context)
        assumeTrue("Requires an empty plugin repository", repo.exportIndexDocument().entries.isEmpty())
        val fixtureId = "bilab.test.permissions.${UUID.randomUUID()}"
        val preferences = context.getSharedPreferences(UserTermsConsentStore.PREF_FILE, Context.MODE_PRIVATE)
        val before = preferences.all.filterKeys { it in consentKeys }
        val bridge = context.modulePreferences()
        val digestKey = RemoteHookConfigContract.KEY_PLUGIN_INDEX_DIGEST
        val digestBefore = bridge.getString(digestKey, null)
        var installed = false
        try {
            if (!UserTermsConsentStore.readOrInitialize(context).isAuthorized) {
                assertTrue(UserTermsConsentStore.writeDecision(context, UserTermsDecision.ACCEPTED))
            }
            val outcome = repo.installWithPolicy(buildPackage(fixtureId), hostVersionCode = 0L,
                options = PluginInstallOptions(enableOnInstall = false)).getOrThrow()
            installed = true
            assertFalse(outcome.enabledAfterAction)
            assertNull(repo.grantStore().grantFor(fixtureId))

            ActivityScenario.launch(PluginManagerActivity::class.java).use { scenario ->
                lateinit var filterPermission: String
                scenario.onActivity { activity ->
                    filterPermission = PluginInstallPreviewDialog.permissionLabel(activity, PluginPermission.L1_CONTENT_FILTER)
                }
                val entry = awaitVisible(withId(R.id.plugin_permission_center_entry))
                var managerScrollY = 0
                scenario.onActivity { activity ->
                    val view = activity.findViewById<View>(R.id.plugin_permission_center_entry)
                    view.requestRectangleOnScreen(Rect(0, 0, view.width, view.height), true)
                    assertTrue("The source row must be on screen for the return animation", view.getGlobalVisibleRect(Rect()))
                    managerScrollY = managerScroll(view).scrollY
                }
                entry.perform(activateControl)

                val inCenter = isDescendantOfA(withId(R.id.plugin_permission_center_content))
                awaitVisible(allOf(inCenter, withText(R.string.plugin_permission_browse_type))).perform(activateControl)
                awaitVisible(allOf(inCenter, withText(filterPermission))).perform(activateControl)
                awaitVisible(allOf(inCenter, withText(R.string.plugin_permission_not_granted)))
                awaitVisible(allOf(inCenter, withText(fixtureName))).perform(activateControl)
                awaitVisible(allOf(inCenter, withText(R.string.plugin_permission_authorize)))
                scenario.recreate()
                awaitVisible(allOf(inCenter, withText(R.string.plugin_permission_authorize)))
                awaitVisible(withContentDescription(R.string.plugin_manager_back)).perform(activateControl)
                awaitPageSettled(scenario)
                awaitVisible(allOf(inCenter, withText(R.string.plugin_permission_not_granted)))
                awaitVisible(allOf(inCenter, withText(fixtureName)))
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) {
                    pressBack()
                } else {
                    scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                }
                awaitVisible(allOf(inCenter, withText(R.string.plugin_permission_browse_plugin))).perform(activateControl)
                awaitVisible(allOf(inCenter, withText(fixtureName))).perform(activateControl)

                awaitVisible(allOf(inCenter, withText(R.string.plugin_permission_authorize))).perform(activateControl)
                assertNull(repo.grantStore().grantFor(fixtureId))
                confirm(R.string.plugin_permission_authorize)
                await("Permission center never saved the confirmed grant") { repo.grantStore().grantFor(fixtureId) != null }
                assertEquals(setOf(PluginPermission.L0_DATA_ONLY, PluginPermission.L1_CONTENT_FILTER),
                    repo.grantStore().grantFor(fixtureId)?.grantedPermissions)
                assertFalse(repo.exportIndexDocument().entries.single().enabled)

                awaitVisible(allOf(inCenter, withText(R.string.plugin_permission_revoke))).perform(activateControl)
                confirm(R.string.plugin_permission_revoke)
                await("Permission center never revoked the grant") { repo.grantStore().grantFor(fixtureId) == null }
                awaitVisible(allOf(inCenter, withText(R.string.plugin_permission_authorize)))
                val stopped = repo.exportIndexDocument().entries.single()
                assertEquals(outcome.packageSha256, stopped.packageSha256)
                assertFalse(stopped.enabled)
                assertNull(stopped.quarantineReason)
                assertNotNull(repo.installedPackageFile(fixtureId))
                assertEquals("", repo.currentRemoteDigest())

                awaitVisible(withContentDescription(R.string.plugin_manager_back)).perform(activateControl)
                awaitPageSettled(scenario)
                awaitVisible(allOf(inCenter, withText(R.string.plugin_permission_browse_plugin)))
                lateinit var exiting: PluginManagerActivity
                scenario.onActivity { activity ->
                    exiting = activity
                    val center = activity.findViewById<View>(R.id.plugin_permission_center_content)
                    val layer = generateSequence<View>(center) { it.parent as? View }
                        .filterIsInstance<IconAnchoredMotionLayer>().first()
                    assertTrue(layer.isShown)
                    activity.onBackPressedDispatcher.onBackPressed()
                    if (ValueAnimator.areAnimatorsEnabled()) {
                        assertTrue("The section must own its exit frame before recreation", layer.isShown && layer.blockInteraction)
                    }
                    // Request both operations on the same main-thread turn, before the next animation frame.
                    activity.recreate()
                }
                await("The exiting activity did not finish recreating") {
                    var destroyed = false
                    InstrumentationRegistry.getInstrumentation().runOnMainSync { destroyed = exiting.isDestroyed }
                    destroyed
                }
                awaitVisible(withId(R.id.plugin_permission_center_entry))
                await("Recreation during exit did not restore the manager viewport") {
                    var restored = false
                    scenario.onActivity { activity ->
                        val row = activity.findViewById<View>(R.id.plugin_permission_center_entry)
                        restored = activity !== exiting && row != null && row.isShown && row.getGlobalVisibleRect(Rect()) &&
                            managerScroll(row).scrollY == managerScrollY &&
                            !activity.findViewById<View>(R.id.plugin_permission_center_content).isShown
                    }
                    restored
                }
            }
        } finally {
            try {
                if (installed || repo.exportIndexDocument().entries.any { it.pluginId == fixtureId }) {
                    assertTrue(repo.uninstall(fixtureId))
                }
            } finally {
                restoreConsent(preferences, before)
                assertTrue(bridge.edit().putString(digestKey, digestBefore).commit())
            }
        }
    }

    private fun managerScroll(entry: View): NestedScrollView =
        generateSequence(entry) { it.parent as? View }.filterIsInstance<NestedScrollView>().first()

    private fun awaitPageSettled(scenario: ActivityScenario<PluginManagerActivity>) {
        await("The permission page transition did not settle") {
            var settled = false
            scenario.onActivity { activity ->
                val center = activity.findViewById<ViewGroup>(R.id.plugin_permission_center_content)
                settled = (center.getChildAt(0) as? LumenPagePager)?.isSettled == true
            }
            settled
        }
    }

    private fun confirm(label: Int) {
        val dialogAction = onView(allOf(withText(label), isClickable())).inRoot(isDialog())
        dialogAction.perform(activateControl)
    }

    private fun awaitVisible(matcher: Matcher<View>): ViewInteraction {
        val visible = withEffectiveVisibility(Visibility.VISIBLE)
        return onView(allOf(matcher, visible)).also { interaction ->
            await("Control did not appear: $matcher") {
                try {
                    interaction.check(matches(visible))
                    true
                } catch (_: NoMatchingViewException) {
                    false
                }
            }
        }
    }

    private val activateControl = object : ViewAction {
        override fun getConstraints(): Matcher<View> = isEnabled()
        override fun getDescription() = "Activate the visible permission control"
        override fun perform(uiController: UiController, view: View) {
            var target = view
            while (!target.isClickable && target.id != R.id.plugin_permission_center_content) {
                target = target.parent as? View ?: break
            }
            assertTrue("The permission control is not clickable", target.isShown && target.performClick())
        }
    }

    private fun await(detail: String, ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 12_000L
        do {
            if (ready()) return
            SystemClock.sleep(50L)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError(detail)
    }

    private fun buildPackage(pluginId: String): ByteArray = ByteArrayOutputStream().apply {
        ZipOutputStream(this).use { zip ->
            fun entry(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            entry(BilpPackageVerifier.ENTRY_MANIFEST, """
                {"id":"$pluginId","versionCode":1,"versionName":"1.0","displayName":"$fixtureName",
                 "tier":"DECLARATIVE_BUNDLE","minApiLevel":1,"maxApiLevel":1,
                 "minHostVersionCode":0,"permissions":["L1_CONTENT_FILTER"]}
            """.trimIndent())
            entry(BilpPackageVerifier.ENTRY_FILTER_RULES, """
                {"rulesetId":"permission-center-test","version":1,"rules":[
                    {"ruleId":"fixture-rule","surface":"FEED","keywords":["bilab_permission_center_fixture"]}
                ]}
            """.trimIndent())
        }
    }.toByteArray()

    private fun restoreConsent(preferences: SharedPreferences, before: Map<String, *>) {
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

    private companion object {
        const val fixtureName = "Permission Center Test Fixture"
        val consentKeys = with(UserTermsConsentStore) {
            listOf(KEY_DECISION, KEY_TERMS_VERSION, KEY_CONSENT_REVISION, KEY_PENDING_ACCEPTANCE,
                KEY_PENDING_TERMS_VERSION, KEY_PENDING_REVISION, KEY_PENDING_PREVIOUS_DECISION)
        }
    }
}
