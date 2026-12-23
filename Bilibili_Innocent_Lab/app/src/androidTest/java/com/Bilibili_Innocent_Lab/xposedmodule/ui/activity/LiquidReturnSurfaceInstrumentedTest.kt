// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import androidx.core.widget.NestedScrollView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.pressBack
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsConsentStore
import com.Bilibili_Innocent_Lab.xposedmodule.settings.terms.UserTermsDecision
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.MainActivity.SettingsSearchSection
import com.lumen.coacervation.engine.LumenEngine
import com.lumen.coacervation.engine.background.LiquidBackgroundImportResult
import com.lumen.coacervation.engine.background.LiquidBackgroundMode
import com.lumen.coacervation.engine.background.LiquidBackgroundStore
import com.lumen.coacervation.engine.model.SkinId
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import com.lumen.coacervation.engine.liquid.LiquidMotionSurfaceFrameProvider

@SdkSuppress(minSdkVersion = 33)
@RunWith(AndroidJUnit4::class)
class LiquidReturnSurfaceInstrumentedTest {
    @Test fun tallAppearanceCardKeepsItsPixelsAcrossDialogsAndActivities() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assumeTrue(InstrumentationRegistry.getArguments().getString("allowIsolatedSettingsWrites") == "true" &&
            Build.HARDWARE in setOf("ranchu", "goldfish"))
        assumeTrue(LiquidBackgroundStore.read(context).config.mode == LiquidBackgroundMode.AUTOMATIC)
        val originalSkin = LumenEngine.requestedMaterial(context)
        val originalCapture = LumenEngine.isRealtimeCaptureEnabled(context)
        val terms = context.getSharedPreferences(UserTermsConsentStore.PREF_FILE, Context.MODE_PRIVATE)
        val oldConsent = terms.all
        val image = File.createTempFile("liquid-return-", ".png", context.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
            try {
                val paint = Paint().apply {
                    shader = LinearGradient(0f, 0f, bitmap.width.toFloat(), 0f,
                        Color.rgb(224, 229, 214), Color.rgb(88, 173, 186), Shader.TileMode.CLAMP)
                }
                Canvas(bitmap).drawPaint(paint)
                image.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
            assertTrue(LiquidBackgroundStore.importFromUri(context, Uri.fromFile(image)) is LiquidBackgroundImportResult.Success)
            assertTrue(UserTermsConsentStore.writeDecision(context, UserTermsDecision.ACCEPTED))
            assertTrue(LumenEngine.selectMaterial(context, SkinId.LIQUID, true))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val revealed = CountDownLatch(1)
                lateinit var entry: View
                scenario.onActivity { activity ->
                    activity.settingsHome!!.ensurePage(4)
                    val target = activity.collectSettingsSearchTargets().single {
                        RuntimeSettingsNavigationCatalog.MATERIAL_COLOR_SOURCE in it.settingIds
                    }
                    entry = target.view
                    activity.revealSettingsSearchTarget(target) { revealed.countDown() }
                }
                assertTrue(revealed.await(15, TimeUnit.SECONDS))
                val area = Rect()
                lateinit var scroll: NestedScrollView
                var returnY = 0
                scenario.onActivity { activity ->
                    assertEquals(SkinId.LIQUID, activity.currentSkinDiagnostics()?.effectiveSkin)
                    scroll = generateSequence(entry.parent) { it.parent }.filterIsInstance<NestedScrollView>().first()
                    returnY = scroll.scrollY
                    val card = activity.appearanceContent!!.parent as View
                    assertTrue(card.getGlobalVisibleRect(area))
                    val margin = (6 * activity.resources.displayMetrics.density).toInt()
                    area.inset(margin, 0)
                    area.top = maxOf(area.top, card.rootView.height / 5)
                    area.bottom = minOf(area.bottom, card.rootView.height * 4 / 5)
                }
                fun profile(label: String): List<Int> {
                    SystemClock.sleep(800)
                    val frame = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                    try {
                        if (InstrumentationRegistry.getArguments().getString("captureReturnFrames") == "true") {
                            File(context.cacheDir, "surface-return-$label.png").outputStream().use {
                                assertTrue(frame.compress(Bitmap.CompressFormat.PNG, 100, it))
                            }
                        }
                        // The imported gradient is constant vertically along this text-free strip.
                        return (area.top until area.bottom - 12 step 12).map { y ->
                            (0 until 12).map { dy -> Color.green(frame.getPixel(area.left, y + dy)) }.sorted()[6]
                        }
                    } finally {
                        frame.recycle()
                    }
                }
                val before = profile("before")
                assertTrue(before.size > 20)
                val frame = RectF()
                val painted = RectF()
                var sawPartialFrame = false
                var mismatch: String? = null
                repeat(3) { index ->
                    scenario.onActivity {
                        scroll.scrollTo(0, (returnY - scroll.height / 3).coerceAtLeast(0))
                    }
                    SystemClock.sleep(350)
                    scenario.onActivity { it.showMaterialColorSourceDialog(entry) }
                    SystemClock.sleep(650)
                    // A parent can finish a pending scroll restore while a child window has focus.
                    scenario.onActivity { scroll.scrollTo(0, returnY) }
                    pressBack()
                    SystemClock.sleep(650)
                    lateinit var observer: ViewTreeObserver
                    lateinit var sampling: ViewTreeObserver.OnDrawListener
                    scenario.onActivity { activity ->
                        val card = activity.appearanceContent!!.parent as View
                        assertTrue("The animated card must report its capture mask to Lumen",
                            card is LiquidMotionSurfaceFrameProvider)
                        val provider = card as LiquidMotionSurfaceFrameProvider
                        observer = card.viewTreeObserver
                        sampling = ViewTreeObserver.OnDrawListener {
                            painted.set(card.background.bounds)
                            provider.copyLiquidMotionBounds(frame)
                            if (frame != painted) mismatch = "drawable=$painted, capture=$frame"
                            if (painted.height() > 0f && painted.height() < card.height &&
                                painted.width() == card.width.toFloat()) sawPartialFrame = true
                        }
                        observer.addOnDrawListener(sampling)
                        activity.toggleSecondaryMenu(SettingsSearchSection.APPEARANCE)
                    }
                    SystemClock.sleep(80)
                    scenario.onActivity { it.toggleSecondaryMenu(SettingsSearchSection.APPEARANCE) }
                    SystemClock.sleep(800)
                    scenario.onActivity {
                        if (observer.isAlive) observer.removeOnDrawListener(sampling)
                        scroll.scrollTo(0, returnY)
                    }
                    scenario.onActivity { it.launchPluginManager() }
                    SystemClock.sleep(800)
                    pressBack()
                    val after = profile(index.toString())
                    val darkBands = before.zip(after) { first, last -> first - last > 12 }
                    assertTrue("Return $index darkened consecutive bands: $before -> $after",
                        darkBands.windowed(3).none { band -> band.all { it } })
                }
                assertTrue("The live reveal never exposed an intermediate material boundary", sawPartialFrame)
                assertTrue("Lumen received stale card bounds: $mismatch", mismatch == null)
            }
        } finally {
            LumenEngine.selectMaterial(context, originalSkin, originalCapture)
            LiquidBackgroundStore.restoreAutomatic(context)
            image.delete()
            val edit = terms.edit()
            with(UserTermsConsentStore) {
                for (key in listOf(KEY_DECISION, KEY_TERMS_VERSION, KEY_CONSENT_REVISION, KEY_PENDING_ACCEPTANCE,
                    KEY_PENDING_TERMS_VERSION, KEY_PENDING_REVISION, KEY_PENDING_PREVIOUS_DECISION)) {
                    when (val value = oldConsent[key]) {
                        is String -> edit.putString(key, value)
                        is Int -> edit.putInt(key, value)
                        is Long -> edit.putLong(key, value)
                        is Boolean -> edit.putBoolean(key, value)
                        else -> edit.remove(key)
                    }
                }
            }
            assertTrue(edit.commit())
        }
    }
}
