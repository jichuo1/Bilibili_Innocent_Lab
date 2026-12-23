// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsConsentStore
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsDecision
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui.PluginManagementDialogController
import com.lumen.coacervation.engine.motion.modal.IconAnchoredMotionLayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PluginManagerQuarantineInstrumentedTest {
    @Test fun dedicatedManagerExpandsAndCollapsesTheEmptyQuarantineSection() {
        withAuthorizedSettings {
            ActivityScenario.launch(PluginManagerActivity::class.java).use { scenario ->
                val deadline = SystemClock.elapsedRealtime() + 12_000L
                var phase = 0
                while (phase < 3 && SystemClock.elapsedRealtime() < deadline) {
                    scenario.onActivity { activity ->
                        val root = activity.window.decorView
                        val texts = descendants(root).filterIsInstance<TextView>().toList()
                        val entry = descendants(root).firstOrNull { view ->
                            view.isShown && view.isClickable &&
                                PanelCopy.entries.any { it.title == view.contentDescription?.toString() }
                        } ?: return@onActivity
                        val copy = PanelCopy.entries.single { it.title == entry.contentDescription.toString() }
                        val empty = texts.single { it.text.toString() == copy.empty }
                        when (phase) {
                            0 -> {
                                assertEquals(copy.collapsed, ViewCompat.getStateDescription(entry)?.toString())
                                assertFalse(empty.isShown)
                                assertTrue(entry.performClick())
                                phase++
                            }
                            1 -> if (empty.isShown) {
                                assertEquals(copy.expanded, ViewCompat.getStateDescription(entry)?.toString())
                                assertTrue(entry.performClick())
                                phase++
                            }
                            2 -> if (!empty.isShown) {
                                assertEquals(copy.collapsed, ViewCompat.getStateDescription(entry)?.toString())
                                phase++
                            }
                        }
                    }
                    if (phase < 3) SystemClock.sleep(50L)
                }
                assertEquals("Quarantine disclosure did not finish opening and closing", 3, phase)
            }
        }
    }

    @Test fun diagnosticsManageButtonMorphsToPanelAndBack() = withAuthorizedSettings {
        assumeTrue("Animated transition requires enabled system animators", ValueAnimator.areAnimatorsEnabled())
        ActivityScenario.launch(DiagnosticsActivity::class.java).use { scenario ->
            fun await(condition: (DiagnosticsActivity) -> Boolean) {
                val deadline = SystemClock.elapsedRealtime() + 12_000L
                do {
                    var ready = false
                    scenario.onActivity { ready = condition(it) }
                    if (ready) return
                    SystemClock.sleep(40L)
                } while (SystemClock.elapsedRealtime() < deadline)
                throw AssertionError("Diagnostics plugin panel did not reach the expected state")
            }
            for (useBack in listOf(false, true)) {
                await { activity ->
                    val label = PluginManagementDialogController.entryCardButtonLabel(activity)
                    val button = descendants(activity.window.decorView).filterIsInstance<TextView>()
                        .firstOrNull { it.text == label && it.isClickable && it.isLaidOut } ?: return@await false
                    button.requestRectangleOnScreen(Rect(0, 0, button.width, button.height), true)
                    modalViewBounds(button) != null && button.performClick()
                }
                await { activity ->
                    val dialog = activity.activeDialog ?: return@await false
                    val decor = dialog.window?.decorView ?: return@await false
                    val layer = descendants(decor).filterIsInstance<IconAnchoredMotionLayer>().singleOrNull()
                        ?: return@await false
                    if (!dialog.isShowing || !layer.isLaidOut || layer.blockInteraction) return@await false
                    if (useBack) {
                        dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
                        dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
                    } else {
                        val close = descendants(layer).filterIsInstance<TextView>()
                            .single { it.isClickable && it.text == activity.getString(R.string.dialog_close) }
                        assertTrue(close.performClick())
                    }
                    assertTrue("Panel must collapse through its anchored motion", layer.blockInteraction)
                    true
                }
                await { it.activeDialog == null && it.hasWindowFocus() }
            }
        }
    }

    private fun withAuthorizedSettings(block: () -> Unit) {
        assumeTrue("Requires an isolated emulator for plugin UI tests",
            InstrumentationRegistry.getArguments().getString("allowIsolatedSettingsWrites") == "true" &&
                Build.HARDWARE in setOf("ranchu", "goldfish"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = context.getSharedPreferences(UserTermsConsentStore.PREF_FILE, Context.MODE_PRIVATE)
        val before = preferences.all
        try {
            if (!UserTermsConsentStore.readOrInitialize(context).isAuthorized) {
                assertTrue(UserTermsConsentStore.writeDecision(context, UserTermsDecision.ACCEPTED))
            }
            block()
        } finally {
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

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    private enum class PanelCopy(val title: String, val empty: String, val expanded: String, val collapsed: String) {
        SIMPLIFIED("隔离管理（0）", "当前没有隔离中的插件", "已展开", "已折叠"),
        TRADITIONAL("隔離管理（0）", "目前沒有隔離中的外掛程式", "已展開", "已摺疊"),
        ENGLISH("Quarantine Management (0)", "No plugins are currently quarantined", "Expanded", "Collapsed")
    }

    private companion object {
        val consentKeys = with(UserTermsConsentStore) {
            listOf(KEY_DECISION, KEY_TERMS_VERSION, KEY_CONSENT_REVISION, KEY_PENDING_ACCEPTANCE,
                KEY_PENDING_TERMS_VERSION, KEY_PENDING_REVISION, KEY_PENDING_PREVIOUS_DECISION)
        }
    }
}
