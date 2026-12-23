// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.theme

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.MaterialColorSource
import com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.MaterialColorSourceStore
import com.kyant.m3color.blend.Blend
import com.lumen.coacervation.engine.background.LiquidBackgroundImportResult
import com.lumen.coacervation.engine.background.LiquidBackgroundStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ModuleBackgroundSeedInstrumentedTest {
    @Test
    fun importedImageAndMixedSeedsTrackReplacementMissingFilesAndAutomaticBackground() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val prefix = "background_seed_test_${UUID.randomUUID()}_"
        val dir = File(base.cacheDir, prefix).apply { check(mkdir()) }
        val names = mutableSetOf<String>()
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = dir
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                base.getSharedPreferences((prefix + name).also(names::add), mode)
        }
        fun importImage(color: Int) {
            val image = File(dir, "input.png")
            val bitmap = Bitmap.createBitmap(360, 72, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(color)
                image.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
            assertTrue(LiquidBackgroundStore.importFromUri(context, Uri.fromFile(image)) is LiquidBackgroundImportResult.Success)
        }
        try {
            assertEquals(ModulePaletteSource(MaterialColorSource.SYSTEM), ModuleBackgroundSeed.selection(context))
            val blue = Color.BLUE
            assertTrue(MaterialColorSourceStore.write(context, MaterialColorSource.IMAGE))
            assertNull(ModuleBackgroundSeed.prepare(context))
            assertEquals(blue, MonetSeedPolicy.forSource(MaterialColorSource.IMAGE, null) { blue })

            importImage(Color.RED)
            val red = requireNotNull(ModuleBackgroundSeed.prepare(context))
            assertTrue(Color.red(red) > Color.blue(red))
            val first = ModuleBackgroundSeed.selection(context)
            assertEquals(red, first.imageSeed)
            assertEquals(red, MonetSeedPolicy.forSource(first.mode, first.imageSeed) { error("Queried system in image mode") })
            assertTrue(MaterialColorSourceStore.write(context, MaterialColorSource.MIXED))
            val mixed = ModuleBackgroundSeed.selection(context)
            val blend = MonetSeedPolicy.forSource(mixed.mode, mixed.imageSeed) { blue }
            assertEquals(Blend.cam16Ucs(blue, red, 0.5), blend)
            assertNotEquals(blue, blend)
            assertNotEquals(red, blend)
            assertEquals(red, MonetSeedPolicy.forSource(mixed.mode, mixed.imageSeed) { null })

            importImage(Color.GREEN)
            val second = ModuleBackgroundSeed.selection(context)
            assertNotEquals(first.imageHash, second.imageHash)
            assertNull(second.imageSeed)
            val green = requireNotNull(ModuleBackgroundSeed.prepare(context))
            assertTrue(Color.green(green) > Color.red(green))
            assertEquals(green, ModuleBackgroundSeed.selection(context).imageSeed)
            assertTrue(dir.walkTopDown().single { it.isFile && it.extension == "img" }.delete())
            assertNull(ModuleBackgroundSeed.selection(context).imageSeed)
            assertNull(ModuleBackgroundSeed.prepare(context))
            assertTrue(LiquidBackgroundStore.restoreAutomatic(context))
            assertEquals(ModulePaletteSource(MaterialColorSource.MIXED), ModuleBackgroundSeed.selection(context))
        } finally {
            names.forEach { base.deleteSharedPreferences(it) }
            dir.deleteRecursively()
        }
    }
}
