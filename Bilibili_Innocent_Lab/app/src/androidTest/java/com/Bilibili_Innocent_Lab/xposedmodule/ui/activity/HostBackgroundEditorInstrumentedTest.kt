// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.LinearGradient
import android.graphics.Shader
import android.net.Uri
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.espresso.matcher.ViewMatchers.isClickable
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.settings.modulePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.background.HostBackgroundImages
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.background.HostBackgroundConfig
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.hamcrest.Matchers.allOf
import java.io.File

@RunWith(AndroidJUnit4::class)
class HostBackgroundEditorInstrumentedTest {
    @Test fun standardSelectionAndAnimatedDismissalPreserveTheDraft() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = context.modulePreferences()
        val original = prefs.getString(FeaturePreferences.HOST_BACKGROUND_PRESET, null)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var dialog: android.app.Dialog
            lateinit var selection: com.lumen.coacervation.engine.widget.LumenSlidingSelection
            var moved = false
            scenario.onActivity { activity ->
                val editor = HostBackgroundEditor(activity, activity.window.decorView) {}
                activity.hostBackgroundEditor = editor
                editor.show()
                dialog = requireNotNull(activity.activeConfirmDialog)
            }
            instrumentation.waitForIdleSync()
            fun descendants(view: View): Sequence<View> = sequence {
                yield(view)
                if (view is android.view.ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
            }
            scenario.onActivity {
                selection = descendants(dialog.window!!.decorView)
                    .filterIsInstance<com.lumen.coacervation.engine.widget.LumenSlidingSelection>().single()
                selection.setOnGeometryListener { _, _, _, _, _, _, _, _, moving -> if (moving) moved = true }
                val target = if (selection.selectedIndex == 1) 2 else 1
                selection.options.getChildAt(target).performClick()
                assertEquals(target, selection.selectedIndex)
                assertTrue(selection.options.getChildAt(target).isSelected)
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                assertTrue("The standard indicator must animate between options", moved)
                val cancel = descendants(dialog.window!!.decorView).filterIsInstance<android.widget.TextView>()
                    .single { it.text.toString() == context.getString(R.string.dialog_cancel) }
                cancel.performClick()
                assertTrue("Dismissal must keep the dialog alive for its exit frames", dialog.isShowing)
                assertNotNull("Preview resources must survive until dismissal", activity.hostBackgroundEditor)
            }
            val deadline = android.os.SystemClock.uptimeMillis() + 5000
            var finished = false
            while (!finished && android.os.SystemClock.uptimeMillis() < deadline) {
                instrumentation.waitForIdleSync()
                scenario.onActivity { finished = it.hostBackgroundEditor == null && !dialog.isShowing }
                if (!finished) android.os.SystemClock.sleep(20)
            }
            assertTrue("Animated dismissal must finish and release the editor", finished)
            assertEquals("Cancel must not save the draft", original, prefs.getString(FeaturePreferences.HOST_BACKGROUND_PRESET, null))
        }
    }

    /** 本机宿主切页验证，只有显式 verifyHost=true 才执行设备坐标操作。 */
    @Test fun backgroundContinuesAcrossHostScrollAndTabChanges() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("verifyHost") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = context.modulePreferences()
        val keys = listOf(FeaturePreferences.HOST_BACKGROUND_PRESET, FeaturePreferences.HOST_VIDEO_CARDS)
        val original = prefs.all.filterKeys { it in keys }
        fun shell(command: String) {
            instrumentation.uiAutomation.executeShellCommand(command).let { descriptor ->
                android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
            }
        }
        fun rootInput(arguments: String) {
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                // executeShellCommand 不解析 shell 引号；通过 stdin 给 root shell 传完整命令。
                val descriptors = instrumentation.uiAutomation.executeShellCommandRw("su -c sh")
                android.os.ParcelFileDescriptor.AutoCloseOutputStream(descriptors[1]).use {
                    it.write("id\ninput $arguments\nexit\n".toByteArray())
                }
                val output = android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptors[0]).bufferedReader().use { it.readText() }
                assertTrue("Root input shell did not start: $output", output.contains("uid=0(root)"))
            } else error("Optional host navigation QA requires API 31+")
        }
        fun capture(name: String): Pair<Int, Int> {
            val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
            // 热门为铺满宽度的单列卡片，取上方入口区；双列推荐取侧边留白。
            var backgroundHash = 0
            for (y in 500..1900 step 7) for (x in listOf(4, bitmap.width / 2, bitmap.width - 5)) {
                backgroundHash = 31 * backgroundHash + bitmap.getPixel(x, y)
            }
            var contentHash = 0
            for (y in 500..1600 step 100) for (x in 120..960 step 120) contentHash = 31 * contentHash + bitmap.getPixel(x, y)
            File(context.cacheDir, "host-background-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            return backgroundHash to contentHash
        }
        try {
            prefs.edit().putString(FeaturePreferences.HOST_BACKGROUND_PRESET, "starry")
                .putBoolean(FeaturePreferences.HOST_VIDEO_CARDS, true).commit()
            shell("am force-stop tv.danmaku.bili")
            shell("am start -W -n tv.danmaku.bili/.MainActivityV2")
            android.os.SystemClock.sleep(4000)
            // 坐标已按本机 1080×2340 的当前推荐页截图确认；先切页，避免滚动折叠顶栏后沿用坐标。
            rootInput("tap 440 320")
            android.os.SystemClock.sleep(4000)
            capture("hot-tab")
            rootInput("tap 294 320")
            android.os.SystemClock.sleep(1200)
            capture("recommend-return")
            // 首次滑动收起搜索栏，会改变列表边界；稳定后逐屏验证内容与世界背景一起移动。
            rootInput("swipe 540 1650 540 750 350")
            android.os.SystemClock.sleep(1200)
            var before = capture("scroll-before")
            for (screen in 1..8) {
                rootInput("swipe 540 1650 540 750 350")
                android.os.SystemClock.sleep(1200)
                val after = capture("scroll-after-$screen")
                assertNotEquals("The cards must actually scroll on screen $screen", before.second, after.second)
                assertNotEquals("Background must continue beyond the initial viewport on screen $screen", before.first, after.first)
                before = after
            }
            for (round in 1..3) {
                // 积累到较深的位置，再以高速反向手势触发子项重绑及顶栏展开。
                repeat(6) {
                    rootInput("swipe 540 1650 540 650 110")
                    android.os.SystemClock.sleep(300)
                }
                android.os.SystemClock.sleep(1200)
                val deep = capture("reverse-deep-$round")
                rootInput("swipe 540 550 540 1450 110")
                android.os.SystemClock.sleep(600)
                val reversed = capture("reverse-up-$round")
                assertNotEquals("Reverse gesture must move the feed in round $round", deep.second, reversed.second)
                assertNotEquals("Background must follow the fast upward gesture in round $round", deep.first, reversed.first)
            }
        } finally {
            prefs.edit().apply { keys.forEach { key -> when (val value = original[key]) {
                is String -> putString(key, value)
                is Boolean -> putBoolean(key, value)
                else -> remove(key)
            } } }.commit()
            shell("am force-stop tv.danmaku.bili")
            shell("am start -W -n tv.danmaku.bili/.MainActivityV2")
        }
    }

    private fun click() = object : androidx.test.espresso.ViewAction {
        override fun getConstraints() = androidx.test.espresso.matcher.ViewMatchers.isEnabled()
        override fun getDescription() = "Click background editor control"
        override fun perform(uiController: androidx.test.espresso.UiController, view: View) {
            generateSequence(view) { it.parent as? View }.first { it.isClickable }.performClick()
            uiController.loopMainThreadUntilIdle()
        }
    }

    @Test fun presetsCancelAndImageImportUseProductionEditor() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefs = context.modulePreferences()
        val keys = listOf(FeaturePreferences.HOST_BACKGROUND_PRESET, FeaturePreferences.HOST_BACKGROUND_ASSET,
            FeaturePreferences.HOST_BACKGROUND_BLUR, FeaturePreferences.HOST_BACKGROUND_SATURATION, FeaturePreferences.HOST_BACKGROUND_VEIL,
            FeaturePreferences.HOST_VIDEO_CARDS)
        val original = prefs.all.filterKeys { it in keys }
        val oldAsset = original[FeaturePreferences.HOST_BACKGROUND_ASSET] as? String
        val assetBackup = oldAsset?.takeIf(HostBackgroundConfig::validAsset)?.let {
            HostBackgroundImages.file(context, it).takeIf(File::isFile)?.copyTo(File(context.cacheDir, "host-background-old.png"), overwrite = true)
        }
        val verifyHost = InstrumentationRegistry.getArguments().getString("verifyHost") == "true"
        fun button(res: Int) = onView(allOf(withText(context.getString(res)), isClickable())).inRoot(isDialog())
        fun shell(command: String) {
            instrumentation.uiAutomation.executeShellCommand(command).let { descriptor ->
                android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
            }
        }
        fun captureHost(name: String) {
            shell("am force-stop tv.danmaku.bili")
            shell("am start -W -n tv.danmaku.bili/.MainActivityV2")
            android.os.SystemClock.sleep(3500)
            instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
                File(context.cacheDir, "host-background-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                if (name.startsWith("custom")) {
                    // 本机双列间的中央留白：测试图中段偏紫，回退极光偏绿，不能把回退误当图片成功。
                    val pixel = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
                    assertTrue("Custom image was not rendered in the host: ${Integer.toHexString(pixel)}",
                        android.graphics.Color.blue(pixel) > android.graphics.Color.green(pixel) + 10)
                }
                bitmap.recycle()
            }
        }
        val fixture = File(context.cacheDir, "host-background-fixture.png")
        val image = Bitmap.createBitmap(720, 1440, Bitmap.Config.ARGB_8888)
        Canvas(image).drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, 720f, 1440f,
            intArrayOf(0xff80c8c0.toInt(), 0xff967cbf.toInt(), 0xffefba91.toInt()), null, Shader.TileMode.CLAMP) })
        fixture.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                var saved = 0
                fun open() = scenario.onActivity { activity ->
                    HostBackgroundEditor(activity, activity.window.decorView) { saved++ }.also {
                        activity.hostBackgroundEditor = it; it.show()
                    }
                }
                open()
                button(R.string.host_background_sakura).perform(click())
                button(R.string.dialog_cancel).perform(click())
                assertEquals(original[FeaturePreferences.HOST_BACKGROUND_PRESET], prefs.all[FeaturePreferences.HOST_BACKGROUND_PRESET])
                for ((label, value) in listOf(R.string.host_background_aurora to "aurora", R.string.host_background_sakura to "sakura",
                    R.string.host_background_ocean to "ocean", R.string.host_background_sunset to "sunset", R.string.host_background_mist to "mist",
                    R.string.host_background_starry to "starry", R.string.host_background_nebula to "nebula", R.string.host_background_meteor to "meteor")) {
                    open()
                    button(label).perform(click())
                    button(R.string.dialog_confirm).perform(click())
                    assertEquals(value, prefs.getString(FeaturePreferences.HOST_BACKGROUND_PRESET, ""))
                }
                open()
                scenario.onActivity { it.hostBackgroundEditor!!.importImage(Uri.fromFile(fixture)) }
                // 同一 worker 的屏障确保导入、预览完成，避免固定长等待。
                context.let {
                    scenario.onActivity { activity -> activity.liquidBackgroundWorker.submit {}.get() }
                }
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity -> activity.liquidBackgroundWorker.submit {}.get() }
                instrumentation.waitForIdleSync()
                instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
                    File(context.cacheDir, "host-background-editor.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    bitmap.recycle()
                }
                button(R.string.dialog_confirm).perform(click())
                assertEquals("custom", prefs.getString(FeaturePreferences.HOST_BACKGROUND_PRESET, ""))
                assertTrue(prefs.getString(FeaturePreferences.HOST_BACKGROUND_ASSET, "").orEmpty().isNotEmpty())
                assertEquals(9, saved)
                if (verifyHost) {
                    captureHost("custom")
                    prefs.edit().putBoolean(FeaturePreferences.HOST_VIDEO_CARDS, false).commit()
                    captureHost("custom-without-cards")
                    prefs.edit().putBoolean(FeaturePreferences.HOST_VIDEO_CARDS, true)
                        .putString(FeaturePreferences.HOST_BACKGROUND_PRESET, "aurora").commit()
                    captureHost("aurora")
                    prefs.edit().putString(FeaturePreferences.HOST_BACKGROUND_PRESET, "sunset").commit()
                    captureHost("sunset")
                    for (preset in listOf("starry", "nebula", "meteor")) {
                        prefs.edit().putString(FeaturePreferences.HOST_BACKGROUND_PRESET, preset).commit()
                        captureHost(preset)
                    }
                }
            }
        } finally {
            val testAsset = prefs.getString(FeaturePreferences.HOST_BACKGROUND_ASSET, "").orEmpty()
            prefs.edit().apply {
                keys.forEach { key -> when (val value = original[key]) {
                    is String -> putString(key, value)
                    is Int -> putInt(key, value)
                    is Boolean -> putBoolean(key, value)
                    else -> remove(key)
                } }
            }.commit()
            if (testAsset != oldAsset && HostBackgroundConfig.validAsset(testAsset)) {
                context.revokeUriPermission(HostBackgroundImages.uri(testAsset), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                HostBackgroundImages.file(context, testAsset).delete()
            }
            // 保存测试图时生产清理器可能删除旧图，恢复原文件与 URI 授权。
            if (assetBackup != null) {
                assetBackup.copyTo(HostBackgroundImages.file(context, oldAsset), overwrite = true)
                assetBackup.delete()
                HostBackgroundImages.grant(context, oldAsset)
            }
            if (verifyHost) {
                shell("am force-stop tv.danmaku.bili")
                shell("am start -W -n tv.danmaku.bili/.MainActivityV2")
            }
            fixture.delete()
        }
    }
}
