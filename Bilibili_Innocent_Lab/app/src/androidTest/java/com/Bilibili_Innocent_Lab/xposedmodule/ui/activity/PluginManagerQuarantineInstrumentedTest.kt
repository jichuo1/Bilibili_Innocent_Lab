package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsConsentStore
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PluginManagerQuarantineInstrumentedTest {
    @Test fun dedicatedManagerExpandsAndCollapsesTheEmptyQuarantineSection() {
        assumeTrue("Requires an isolated emulator with an empty plugin repository",
            InstrumentationRegistry.getArguments().getString("allowIsolatedSettingsWrites") == "true" &&
                Build.HARDWARE in setOf("ranchu", "goldfish"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = context.getSharedPreferences(UserTermsConsentStore.PREF_FILE, Context.MODE_PRIVATE)
        val before = preferences.all
        try {
            if (!UserTermsConsentStore.readOrInitialize(context).isAuthorized) {
                assertTrue(UserTermsConsentStore.writeDecision(context, UserTermsDecision.ACCEPTED))
            }
            ActivityScenario.launch(PluginManagerActivity::class.java).use { scenario ->
                val deadline = SystemClock.elapsedRealtime() + 12_000L
                var checked = false
                while (!checked && SystemClock.elapsedRealtime() < deadline) {
                    scenario.onActivity { activity ->
                        val root = activity.window.decorView
                        val texts = descendants(root).filterIsInstance<TextView>().toList()
                        val entry = texts.firstOrNull { view ->
                            view.isShown && PanelCopy.entries.any { it.title == view.contentDescription?.toString() }
                        } ?: return@onActivity
                        val copy = PanelCopy.entries.single { it.title == entry.contentDescription.toString() }
                        val empty = texts.single { it.text.toString() == copy.empty }
                        assertEquals(copy.collapsed, ViewCompat.getStateDescription(entry)?.toString())
                        assertFalse(empty.isShown)
                        assertTrue(entry.performClick())
                        assertEquals(copy.expanded, ViewCompat.getStateDescription(entry)?.toString())
                        assertTrue(empty.isShown)
                        assertTrue(entry.performClick())
                        assertEquals(copy.collapsed, ViewCompat.getStateDescription(entry)?.toString())
                        assertFalse(empty.isShown)
                        checked = true
                    }
                    if (!checked) SystemClock.sleep(50L)
                }
                assertTrue("The empty quarantine management entry did not appear", checked)
            }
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
