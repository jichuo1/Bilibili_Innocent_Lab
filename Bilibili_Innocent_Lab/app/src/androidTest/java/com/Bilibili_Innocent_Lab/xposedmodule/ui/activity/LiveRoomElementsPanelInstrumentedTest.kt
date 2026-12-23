// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.CompoundButton
import androidx.core.view.descendants
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.LiveRoomElement
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.SettingsCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.settings.modulePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsConsentStore
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsDecision
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LiveRoomElementsPanelInstrumentedTest {
    @Test fun disabledPickerRetainsItsSavedSelectionAndCancelDiscardsEdits() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("allowIsolatedSettingsWrites") == "true" &&
            Build.HARDWARE in setOf("ranchu", "goldfish"))
        val context = instrumentation.targetContext
        val prefs = context.modulePreferences()
        val enabled = FeaturePreferences.LIVE_ROOM_ELEMENTS_ENABLED
        val hidden = FeaturePreferences.LIVE_ROOM_ELEMENTS_HIDDEN
        val before = prefs.all
        val terms = context.getSharedPreferences(UserTermsConsentStore.PREF_FILE, Context.MODE_PRIVATE)
        val originalConsent = terms.all
        try {
            if (!UserTermsConsentStore.readOrInitialize(context).isAuthorized) {
                assertTrue(UserTermsConsentStore.writeDecision(context, UserTermsDecision.ACCEPTED))
            }
            assertTrue(prefs.edit().remove(enabled).remove(hidden).commit())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                awaitWindow(scenario) { it.settingsHome != null && it.hasWindowFocus() }
                lateinit var master: CompoundButton
                lateinit var picker: View
                val revealed = CountDownLatch(1)
                scenario.onActivity { activity ->
                    activity.settingsHome!!.ensurePage(2)
                    val targets = activity.collectSettingsSearchTargets()
                    val toggle = targets.single { SettingsCatalog.ID_LIVE_ROOM_ELEMENTS_ENABLED in it.settingIds }
                    val editor = targets.single { SettingsCatalog.ID_LIVE_ROOM_ELEMENTS_HIDDEN in it.settingIds }
                    val matches = SettingsSearchMatcher.search(activity.getString(R.string.live_room_element_shopping_cart),
                        targets.map { it.item })
                    assertTrue(matches.any { it.key == editor.item.key })
                    master = toggle.view as CompoundButton
                    picker = editor.view
                    activity.revealSettingsSearchTarget(editor) { revealed.countDown() }
                }
                assertTrue(revealed.await(15, TimeUnit.SECONDS))
                scenario.onActivity { activity ->
                    assertFalse(master.isChecked)
                    val layout = requireNotNull(master.layout)
                    assertTrue((0 until layout.lineCount).all { layout.getEllipsisCount(it) == 0 })
                    assertFalse(picker.isEnabled)
                    assertFalse(picker.isFocusable)
                    picker.performClick()
                    assertNull(activity.activeConfirmDialog)
                    val disabledAlpha = picker.alpha
                    master.performClick()
                    assertTrue(picker.isEnabled && picker.alpha > disabledAlpha)
                    assertTrue(picker.performClick())
                }
                onView(withText(R.string.live_room_element_like_count)).inRoot(isDialog()).perform(click())
                scenario.onActivity { activity ->
                    val root = activity.activeConfirmDialog!!.window!!.decorView as ViewGroup
                    assertEquals(LiveRoomElement.entries.size, root.descendants.filterIsInstance<CheckBox>().count())
                }
                onView(withText(R.string.live_room_elements_save)).inRoot(isDialog()).perform(click())
                awaitWindow(scenario) { it.activeConfirmDialog == null && it.hasWindowFocus() }
                scenario.onActivity {
                    assertEquals("like_count", prefs.getString(hidden, null))
                    master.performClick()
                    assertFalse(picker.isEnabled)
                    assertEquals("like_count", prefs.getString(hidden, null))
                    master.performClick()
                    assertTrue(picker.performClick())
                }
                onView(withText(R.string.live_room_element_like_count)).inRoot(isDialog()).check { view, error ->
                    if (error != null) throw error
                    assertTrue((view as CheckBox).isChecked)
                }.perform(click())
                onView(withText(R.string.dialog_cancel)).inRoot(isDialog()).perform(click())
                awaitWindow(scenario) { it.activeConfirmDialog == null && it.hasWindowFocus() }
                assertEquals("like_count", prefs.getString(hidden, null))
            }
        } finally {
            val restore = prefs.edit().putString(hidden, before[hidden] as? String)
            val flag = before[enabled] as? Boolean
            if (flag == null) restore.remove(enabled) else restore.putBoolean(enabled, flag)
            assertTrue(restore.commit())
            val consent = terms.edit()
            with(UserTermsConsentStore) {
                for (key in listOf(KEY_DECISION, KEY_TERMS_VERSION, KEY_CONSENT_REVISION, KEY_PENDING_ACCEPTANCE,
                    KEY_PENDING_TERMS_VERSION, KEY_PENDING_REVISION, KEY_PENDING_PREVIOUS_DECISION)) {
                    when (val value = originalConsent[key]) {
                        is String -> consent.putString(key, value)
                        is Boolean -> consent.putBoolean(key, value)
                        is Int -> consent.putInt(key, value)
                        is Long -> consent.putLong(key, value)
                        else -> consent.remove(key)
                    }
                }
            }
            assertTrue(consent.commit())
        }
    }

    private fun awaitWindow(scenario: ActivityScenario<MainActivity>, ready: (MainActivity) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 12_000L
        do {
            var settled = false
            scenario.onActivity { settled = ready(it) }
            if (settled) return
            SystemClock.sleep(40)
        } while (SystemClock.elapsedRealtime() < deadline)
        fail("The settings window did not reach its expected state")
    }
}
