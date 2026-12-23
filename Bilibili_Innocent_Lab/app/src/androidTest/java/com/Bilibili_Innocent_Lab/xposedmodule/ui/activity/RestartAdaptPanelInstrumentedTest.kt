// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.app.Dialog
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptCacheStore
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.NoRootSupportStore
import com.Bilibili_Innocent_Lab.xposedmodule.settings.modulePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsConsentStore
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsDecision
import com.lumen.coacervation.engine.motion.modal.IconAnchoredMotionLayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RestartAdaptPanelInstrumentedTest {
    @Test fun reAdaptConfirmationReturnsToTheSameRestartPanelWithoutClearingTheCache() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("allowIsolatedSettingsWrites") == "true" &&
            Build.HARDWARE in setOf("ranchu", "goldfish"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val terms = context.getSharedPreferences(UserTermsConsentStore.PREF_FILE, Context.MODE_PRIVATE)
        val consent = terms.all
        val reset = context.modulePreferences().getLong(AdaptCacheStore.KEY_RESET_TS, 0L)
        val revision = NoRootSupportStore.adapterResetRevision(context)
        try {
            if (!UserTermsConsentStore.readOrInitialize(context).isAuthorized) {
                assertTrue(UserTermsConsentStore.writeDecision(context, UserTermsDecision.ACCEPTED))
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                fun await(description: String, check: (MainActivity) -> Boolean) {
                    val deadline = SystemClock.uptimeMillis() + 15_000L
                    do {
                        var done = false
                        scenario.onActivity { done = check(it) }
                        if (done) return
                        SystemClock.sleep(50L)
                    } while (SystemClock.uptimeMillis() < deadline)
                    throw AssertionError(description)
                }
                await("Toolbar restart button did not open") { activity ->
                    (activity.window.decorView as ViewGroup).descendants.firstOrNull {
                        it.isShown && it.isClickable && it.contentDescription == activity.getString(R.string.restart_bilibili)
                    }?.performClick() == true
                }
                lateinit var parent: Dialog
                scenario.onActivity { parent = requireNotNull(it.activeConfirmDialog) }
                for (back in listOf(false, true)) {
                    await("Re-adapt entry did not open from the restart panel") { activity ->
                        val root = parent.window?.decorView as? ViewGroup ?: return@await false
                        if (activity.activeConfirmDialog !== parent || !root.hasWindowFocus()) return@await false
                        val action = root.descendants.filterIsInstance<TextView>().firstOrNull {
                            it.isShown && it.isEnabled && it.text == activity.getString(R.string.adapt_manual)
                        } ?: return@await false
                        val routes = action.parent as ViewGroup
                        val shizuku = routes.children.filterIsInstance<TextView>()
                            .single { it.text == activity.getString(R.string.shizuku_restart_button) }
                        assertTrue(routes.indexOfChild(action) > routes.indexOfChild(shizuku))
                        action.requestRectangleOnScreen(Rect(0, 0, action.width, action.height), true)
                        modalViewBounds(action) != null && action.performClick()
                    }
                    await("Re-adapt confirmation did not finish expanding") { activity ->
                        val child = activity.activeConfirmDialog?.takeUnless { it === parent } ?: return@await false
                        val root = child.window?.decorView as? ViewGroup ?: return@await false
                        val layer = root.descendants.filterIsInstance<IconAnchoredMotionLayer>().singleOrNull()
                            ?: return@await false
                        if (layer.blockInteraction || !root.hasWindowFocus() || !layer.isLaidOut) return@await false
                        val texts = layer.descendants.filterIsInstance<TextView>().toList()
                        assertTrue(texts.any { it.text == activity.getString(R.string.adapt_clear_confirm_title) })
                        assertTrue(texts.any { it.text == activity.getString(R.string.adapt_clear_confirm_summary) &&
                            it.getGlobalVisibleRect(Rect()) })
                        assertTrue(parent.isShowing)
                        if (back) {
                            child.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
                            child.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
                        } else {
                            assertTrue(texts.single { it.text == activity.getString(R.string.dialog_cancel) }.performClick())
                        }
                        true
                    }
                    await("The original restart panel did not regain focus") { activity ->
                        activity.activeConfirmDialog === parent && parent.window?.decorView?.hasWindowFocus() == true
                    }
                    assertEquals(reset, context.modulePreferences().getLong(AdaptCacheStore.KEY_RESET_TS, 0L))
                    assertEquals(revision, NoRootSupportStore.adapterResetRevision(context))
                }
            }
        } finally {
            val restore = terms.edit()
            with(UserTermsConsentStore) {
                for (key in listOf(KEY_DECISION, KEY_TERMS_VERSION, KEY_CONSENT_REVISION, KEY_PENDING_ACCEPTANCE,
                    KEY_PENDING_TERMS_VERSION, KEY_PENDING_REVISION, KEY_PENDING_PREVIOUS_DECISION)) {
                    when (val value = consent[key]) {
                        is String -> restore.putString(key, value)
                        is Int -> restore.putInt(key, value)
                        is Long -> restore.putLong(key, value)
                        is Boolean -> restore.putBoolean(key, value)
                        else -> restore.remove(key)
                    }
                }
            }
            assertTrue(restore.commit())
        }
    }
}
