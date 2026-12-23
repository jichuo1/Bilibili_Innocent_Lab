// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.content.Context
import android.app.Dialog
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.UiController
import androidx.test.espresso.ViewAction
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.isEnabled
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.BuiltInCommentRule
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.store.CommentClassifierModelStore
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.SettingsCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.settings.modulePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsConsentStore
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class CommentFishMethodInstrumentedTest {
    @Test
    fun installedMethodsAreExclusiveAndDownloadReturnsToTheChooser() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assumeTrue(InstrumentationRegistry.getArguments().getString("allowIsolatedSettingsWrites") == "true" &&
            Build.HARDWARE in setOf("ranchu", "goldfish"))
        val store = CommentClassifierModelStore.fromContext(context)
        assumeTrue("Requires an empty model store", store.listInstalledRecords().isEmpty())
        val mode = FeaturePreferences.COMMENT_FISH_ENGINE_MODE
        val rule = FeaturePreferences.COMMENT_FISH_BUILT_IN_RULE
        val preferences = context.modulePreferences()
        val originals = listOf(mode, rule).associateWith { preferences.getString(it, null) }
        val filter = FeaturePreferences.COMMENT_FISH_FILTER_ENABLED
        val strong = FeaturePreferences.COMMENT_FISH_STRONG_MODE
        val originalFlags = listOf(filter, strong).associateWith { preferences.all[it] as? Boolean }
        val consent = context.getSharedPreferences(UserTermsConsentStore.PREF_FILE, Context.MODE_PRIVATE)
        val consentKeys = with(UserTermsConsentStore) {
            listOf(KEY_DECISION, KEY_TERMS_VERSION, KEY_CONSENT_REVISION, KEY_PENDING_ACCEPTANCE,
                KEY_PENDING_TERMS_VERSION, KEY_PENDING_REVISION, KEY_PENDING_PREVIOUS_DECISION)
        }
        val consentBefore = consent.all
        val fixtureName = "Local model layout fixture"
        var fixtureId: String? = null

        try {
            if (!UserTermsConsentStore.readOrInitialize(context).isAuthorized) {
                assertTrue(UserTermsConsentStore.writeDecision(context, UserTermsDecision.ACCEPTED))
            }
            assertTrue(preferences.edit().putString(mode, "rules").putString(rule, BuiltInCommentRule.LEGACY.id)
                .putBoolean(filter, true).putBoolean(strong, true).commit())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                fun checkSearch() = await {
                    scenario.onActivity { activity ->
                        val ids = setOf(SettingsCatalog.ID_COMMENT_FISH_ENGINE_MODE, SettingsCatalog.ID_COMMENT_FISH_BUILT_IN_RULE)
                        val indexed = activity.collectSettingsSearchTargets().filter { target -> target.settingIds.any(ids::contains) }
                        assertEquals(ids, indexed.flatMap { target -> target.settingIds }.filter(ids::contains).toSet())
                        val terms = activity.getString(R.string.comment_fish_built_in_rule)
                        val matches = SettingsSearchMatcher.search(terms, indexed.map { it.item })
                        assertEquals(listOf(activity.getString(R.string.comment_fish_method)), matches.map { it.title })
                    }
                }
                checkSearch()
                scenario.onActivity { it.settingsHome?.ensurePage(1) }
                checkSearch()

                lateinit var legacy: String
                lateinit var ojinjin: String
                lateinit var methodEntry: View
                val revealed = java.util.concurrent.CountDownLatch(1)
                scenario.onActivity { activity ->
                    legacy = activity.getString(R.string.comment_fish_built_in_legacy)
                    ojinjin = activity.getString(R.string.comment_fish_built_in_ojinjin)
                    val target = activity.collectSettingsSearchTargets().single {
                        SettingsCatalog.ID_COMMENT_FISH_ENGINE_MODE in it.settingIds
                    }
                    methodEntry = target.view
                    activity.revealSettingsSearchTarget(target) { revealed.countDown() }
                }
                assertTrue("Method entry must be visible before opening the anchored panel",
                    revealed.await(12, java.util.concurrent.TimeUnit.SECONDS))
                fun open() = scenario.onActivity {
                    assertTrue(methodEntry.isShown && methodEntry.performClick())
                }

                open()
                awaitChoices(listOf(legacy, ojinjin), legacy)
                capture("comment-method-rules.png")
                pressBack()

                val record = modelZip().inputStream().use { store.importCustomModelZip(it, fixtureName) }
                fixtureId = record.id
                open()
                val installedChoices = listOf(legacy, ojinjin, fixtureName)
                awaitChoices(installedChoices, legacy)
                fun checkStrong(enabled: Boolean) = await {
                    scenario.onActivity { activity ->
                        val state = requireNotNull(activity.settingStore).state(SettingsCatalog.ID_COMMENT_FISH_STRONG_MODE)
                        assertEquals(enabled, state.enabled)
                        assertTrue(state.checked)
                    }
                }
                checkStrong(true)
                choose(fixtureName)
                checkStrong(false)
                assertEquals(record.id, preferences.getString(mode, null))
                assertEquals(BuiltInCommentRule.LEGACY.id, preferences.getString(rule, null))

                open()
                awaitChoices(installedChoices, fixtureName)
                capture("comment-method-model-selected.png")
                choose(ojinjin)
                checkStrong(true)
                assertEquals("rules", preferences.getString(mode, null))
                assertEquals(BuiltInCommentRule.OJINJIN.id, preferences.getString(rule, null))

                open()
                awaitChoices(installedChoices, ojinjin)
                onView(withId(R.id.comment_fish_method_more)).inRoot(isDialog()).perform(activate { it })
                await { onView(withId(R.id.comment_fish_model_download_panel)).inRoot(isDialog()).check(matches(isDisplayed())) }
                capture("comment-method-download.png")
                pressBack()
                awaitChoices(installedChoices, ojinjin)

                lateinit var chooser: Dialog
                scenario.onActivity { chooser = requireNotNull(it.activeConfirmDialog) }
                onView(withId(R.id.comment_fish_method_more)).inRoot(isDialog()).perform(activate { it })
                await { onView(withId(R.id.comment_fish_model_download_panel)).inRoot(isDialog()).check(matches(isDisplayed())) }
                scenario.onActivity { activity ->
                    val download = requireNotNull(activity.activeConfirmDialog)
                    assertTrue(download !== chooser && chooser.isShowing && download.isShowing)
                    activity.showAppLanguageDialog()
                    assertFalse("Covered chooser and its scrim survived replacement", chooser.isShowing)
                    assertFalse("Download panel survived replacement", download.isShowing)
                    assertTrue(requireNotNull(activity.activeConfirmDialog).isShowing)
                }
                pressBack()
                await { scenario.onActivity { assertNull(it.activeConfirmDialog) } }
            }
        } finally {
            fixtureId?.let(store::deleteModel)
            val restore = preferences.edit()
            originals.forEach { (key, value) -> restore.putString(key, value) }
            originalFlags.forEach { (key, value) -> if (value == null) restore.remove(key) else restore.putBoolean(key, value) }
            assertTrue(restore.commit())
            val restoreConsent = consent.edit()
            for (key in consentKeys) when (val value = consentBefore[key]) {
                is String -> restoreConsent.putString(key, value)
                is Boolean -> restoreConsent.putBoolean(key, value)
                is Long -> restoreConsent.putLong(key, value)
                is Int -> restoreConsent.putInt(key, value)
                else -> restoreConsent.remove(key)
            }
            assertTrue(restoreConsent.commit())
        }
    }

    private fun panel() = onView(withId(R.id.comment_fish_method_panel)).inRoot(isDialog())

    private fun awaitChoices(expected: List<String>, selected: String) = await {
        panel().check { view, error ->
            if (error != null) throw error
            val rows = choices(requireNotNull(view))
            assertEquals(expected, rows.map(::rowLabel))
            assertEquals(listOf(selected), rows.filter { it.isSelected }.map(::rowLabel))
            assertTrue(rows.all { it.width > 0 && it.width <= view.width })
        }
    }

    private fun choose(label: String) = panel().perform(activate { root ->
        choices(root).single { rowLabel(it) == label }
    })

    private fun activate(resolve: (View) -> View) = object : ViewAction {
        override fun getConstraints() = isEnabled()
        override fun getDescription() = "Activate a comment detection control"
        override fun perform(uiController: UiController, view: View) {
            assertTrue(resolve(view).performClick())
            uiController.loopMainThreadUntilIdle()
        }
    }

    private fun choices(root: View): List<View> = descendants(root)
        .filter { it.id == R.id.comment_fish_method_option }.toList()

    private fun rowLabel(row: View): String = descendants(row).filterIsInstance<TextView>()
        .first { it.text.isNotBlank() }.text.toString()

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
        }
    }

    private fun await(check: () -> Unit) {
        val deadline = SystemClock.uptimeMillis() + 10_000L
        var failure: Throwable?
        do {
            failure = runCatching(check).exceptionOrNull()
            if (failure == null) return
            SystemClock.sleep(80L)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("The comment detection panel did not reach the expected state", failure)
    }

    private fun capture(name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        SystemClock.sleep(320L)
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        File(instrumentation.targetContext.cacheDir, name).outputStream().use {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        bitmap.recycle()
    }

    private fun modelZip(): ByteArray = ByteArrayOutputStream().also { output ->
        ZipOutputStream(output).use { zip ->
            for (name in listOf("model_int8.onnx", "vocab.txt")) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(byteArrayOf(1))
                zip.closeEntry()
            }
        }
    }.toByteArray()
}
