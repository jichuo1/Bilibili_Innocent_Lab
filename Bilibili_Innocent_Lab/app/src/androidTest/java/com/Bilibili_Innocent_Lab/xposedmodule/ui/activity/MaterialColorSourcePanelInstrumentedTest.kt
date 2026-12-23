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
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.graphics.drawable.toBitmap
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withParent
import androidx.test.espresso.matcher.ViewMatchers.isSelected
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.MaterialColorSource
import com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.MaterialColorSourceStore
import com.Bilibili_Innocent_Lab.xposedmodule.settings.modulePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsConsentStore
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsDecision
import org.hamcrest.Matchers.not
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class MaterialColorSourcePanelInstrumentedTest {
    @Test fun appearanceEntryRestoresTheSelectedSourceAndShowsFamilyCredits() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("allowIsolatedSettingsWrites") == "true" &&
            Build.HARDWARE in setOf("ranchu", "goldfish"))
        val context = instrumentation.targetContext
        val preferences = context.modulePreferences()
        val previousSource = preferences.getString(MaterialColorSourceStore.PREF_KEY, null)
        val consent = context.getSharedPreferences(UserTermsConsentStore.PREF_FILE, Context.MODE_PRIVATE)
        val consentKeys = with(UserTermsConsentStore) {
            listOf(KEY_DECISION, KEY_TERMS_VERSION, KEY_CONSENT_REVISION, KEY_PENDING_ACCEPTANCE,
                KEY_PENDING_TERMS_VERSION, KEY_PENDING_REVISION, KEY_PENDING_PREVIOUS_DECISION)
        }
        val originalConsent = consent.all.filterKeys { it in consentKeys }
        try {
            if (!UserTermsConsentStore.readOrInitialize(context).isAuthorized) {
                assertTrue(UserTermsConsentStore.writeDecision(context, UserTermsDecision.ACCEPTED))
            }
            assertTrue(MaterialColorSourceStore.write(context, MaterialColorSource.SYSTEM))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val options = mapOf(
                    MaterialColorSource.SYSTEM to R.string.material_color_source_system,
                    MaterialColorSource.IMAGE to R.string.material_color_source_image,
                    MaterialColorSource.MIXED to R.string.material_color_source_mixed
                )
                var previousActivity: MainActivity? = null
                for (next in listOf(MaterialColorSource.IMAGE, MaterialColorSource.MIXED, MaterialColorSource.SYSTEM)) {
                    val current = MaterialColorSourceStore.read(context)
                    val activity = openAppearanceEntry(scenario, previousActivity)
                    if (previousActivity == null) {
                        scenario.onActivity {
                            assertCreditIcon(it, R.string.about_module, R.drawable.ic_meguviz_hook)
                            assertCreditIcon(it, R.string.about_module_extension, R.drawable.ic_meguviz_ref)
                        }
                    }
                    for ((source, label) in options) {
                        val selected = withParent(isSelected())
                        onView(withText(label)).inRoot(isDialog())
                            .check(matches(if (source == current) selected else not(selected)))
                    }
                    onView(withText(options.getValue(next))).inRoot(isDialog()).perform(click())
                    waitUntil { MaterialColorSourceStore.read(context) == next }
                    previousActivity = activity
                }
                openAppearanceEntry(scenario, previousActivity)
                onView(withText(R.string.material_color_source_system)).inRoot(isDialog())
                    .check(matches(withParent(isSelected())))
                // A queued choice can arrive while the closing animation still owns the window.
                scenario.onActivity { activity ->
                    val root = requireNotNull(activity.activeConfirmDialog?.window?.decorView) as ViewGroup
                    val labels = root.descendants.filterIsInstance<TextView>()
                    val close = labels.single { it.text == activity.getString(R.string.dialog_close) }
                    val image = labels.single { it.text == activity.getString(R.string.material_color_source_image) }
                    assertTrue(close.performClick())
                    assertTrue((image.parent as ViewGroup).performClick())
                }
                waitUntil {
                    var closed = false
                    scenario.onActivity { closed = it.activeConfirmDialog?.isShowing != true }
                    closed
                }
                assertEquals(MaterialColorSource.SYSTEM, MaterialColorSourceStore.read(context))
            }
        } finally {
            assertTrue(preferences.edit().putString(MaterialColorSourceStore.PREF_KEY, previousSource).commit())
            val restore = consent.edit()
            for (key in consentKeys) when (val value = originalConsent[key]) {
                is String -> restore.putString(key, value)
                is Int -> restore.putInt(key, value)
                is Long -> restore.putLong(key, value)
                is Boolean -> restore.putBoolean(key, value)
                else -> restore.remove(key)
            }
            assertTrue(restore.commit())
        }
    }

    private fun openAppearanceEntry(scenario: ActivityScenario<MainActivity>, previous: MainActivity?): MainActivity {
        var current: MainActivity? = null
        val revealed = CountDownLatch(1)
        waitUntil {
            scenario.onActivity { activity ->
                if (activity === previous || activity.settingsHome == null || !activity.hasWindowFocus()) return@onActivity
                activity.settingsHome?.ensurePage(4)
                val target = activity.collectSettingsSearchTargets().single {
                    RuntimeSettingsNavigationCatalog.MATERIAL_COLOR_SOURCE in it.settingIds
                }
                current = activity
                activity.revealSettingsSearchTarget(target) {
                    if (target.view.isShown && target.view.performClick()) revealed.countDown()
                }
            }
            current != null
        }
        assertTrue("The appearance entry did not open its panel", revealed.await(12, TimeUnit.SECONDS))
        return checkNotNull(current)
    }

    private fun assertCreditIcon(activity: MainActivity, textRes: Int, iconRes: Int) {
        val root = activity.window.decorView as ViewGroup
        val label = root.descendants.filterIsInstance<TextView>().single { it.text.toString() == activity.getString(textRes) }
        val image = (label.parent as ViewGroup).children.filterIsInstance<ImageView>().single()
        val actual = image.drawable.toBitmap(72, 72)
        val expected = requireNotNull(activity.getDrawable(iconRes)).toBitmap(72, 72)
        try {
            assertTrue("Wrong icon beside ${label.text}", expected.sameAs(actual))
        } finally {
            actual.recycle()
            expected.recycle()
        }
    }

    private fun waitUntil(check: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 12_000L
        do {
            if (check()) return
            SystemClock.sleep(50L)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("The palette preference or recreated settings page did not become ready")
    }
}
