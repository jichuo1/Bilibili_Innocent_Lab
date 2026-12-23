// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.theme

import android.app.WallpaperColors
import android.content.Context
import android.graphics.Color
import androidx.annotation.WorkerThread
import androidx.core.content.edit
import com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.MaterialColorSource
import com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.MaterialColorSourceStore
import com.lumen.coacervation.engine.background.LiquidBackgroundStore
import com.lumen.coacervation.engine.model.LumenPalette
import kotlin.math.roundToInt

internal data class ModulePaletteSource(
    val mode: MaterialColorSource,
    val imageHash: String? = null,
    val imageSeed: Int? = null
)

/** One derived swatch for the verified image installed by Lumen. Never reads the original external URI. */
internal object ModuleBackgroundSeed {
    private const val CACHE = "module_background_seed_v1"
    private const val HASH = "asset_sha256"
    private const val SEED = "argb"
    private const val SAMPLE_EDGE = 112
    // A fixed neutral backing keeps transparent images independent of the current dynamic palette.
    private val samplePalette = LumenPalette(
        primary = Color.GRAY, onPrimary = Color.WHITE, secondary = Color.GRAY, tertiary = Color.GRAY,
        surface = Color.WHITE, background = Color.WHITE, surfaceVariant = Color.WHITE,
        textPrimary = Color.BLACK, textSecondary = Color.GRAY
    )

    fun selection(context: Context): ModulePaletteSource {
        val mode = MaterialColorSourceStore.read(context)
        if (mode == MaterialColorSource.SYSTEM) return ModulePaletteSource(mode)
        val hash = currentImage(context)?.assetSha256 ?: return ModulePaletteSource(mode)
        return ModulePaletteSource(mode, hash, cached(context, hash))
    }

    private fun currentImage(context: Context) = runCatching {
        LiquidBackgroundStore.read(context).takeIf { it.assetPresent }?.config
    }.getOrNull()

    private fun cached(context: Context, hash: String): Int? = runCatching {
        // Read both fields from one generation, even if a worker publishes a new swatch.
        val values = context.getSharedPreferences(CACHE, Context.MODE_PRIVATE).all
        if (values[HASH] == hash) values[SEED] as? Int else null
    }.getOrNull()

    @WorkerThread
    @Synchronized
    fun prepare(context: Context): Int? = runCatching { prepareVerified(context) }.getOrNull()

    private fun prepareVerified(context: Context): Int? {
        val config = currentImage(context) ?: return null
        val hash = config.assetSha256 ?: return null
        cached(context, hash)?.let { return it }
        val width = config.normalizedWidth ?: return null
        val height = config.normalizedHeight ?: return null
        val scale = minOf(1.0, SAMPLE_EDGE.toDouble() / maxOf(width, height))
        val bitmap = LiquidBackgroundStore.decodePreview(
            context, config,
            (width * scale).roundToInt().coerceAtLeast(1),
            (height * scale).roundToInt().coerceAtLeast(1),
            samplePalette
        ) ?: return null
        val seed = try {
            WallpaperColors.fromBitmap(bitmap).primaryColor.toArgb()
        } finally {
            bitmap.recycle()
        }
        if (currentImage(context)?.assetSha256 != hash) return null
        context.getSharedPreferences(CACHE, Context.MODE_PRIVATE).edit {
            putString(HASH, hash)
            putInt(SEED, seed)
        }
        return seed
    }
}
