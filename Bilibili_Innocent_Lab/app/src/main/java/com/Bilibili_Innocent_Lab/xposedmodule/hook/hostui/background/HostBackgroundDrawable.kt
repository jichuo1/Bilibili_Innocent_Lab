// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.background

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.SystemClock
import androidx.core.graphics.ColorUtils
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostSceneBackground
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import java.lang.ref.WeakReference

/** 内置预设使用连续世界坐标；自定义图片保持原有缩放与遮罩缓存。 */
internal class HostBackgroundDrawable(
    private val config: HostBackgroundConfig,
    var night: Boolean = false,
    private val image: Bitmap? = null,
    private val cacheEnabled: Boolean = true
) : Drawable(), HostSceneBackground {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var base: Shader? = null
    private var glow: Shader? = null
    private var accent: Shader? = null
    private val scene = if (config.preset != HostBackgroundPreset.CUSTOM && config.preset != HostBackgroundPreset.OFF) {
        val owner = WeakReference(this)
        HostBackgroundScene(
            config = config,
            invalidate = { HostThreadGuard.run("host.background.drawable.invalidate") { owner.get()?.invalidateSelf() } },
            isOnscreen = { owner.get()?.let { it.isVisible && it.callback != null } == true }
        )
    } else null
    internal var scrollOffset = 0L
        set(value) { if (field != value) { field = value; invalidateSelf() } }
    private val destination = RectF()
    private var shaderNight: Boolean? = null
    private var drawableAlpha = 255
    private var key: HostBackgroundRasterCache.Key? = null
    private var raster: Bitmap? = null
    internal val isRasterReady get() = scene?.isReady ?: (raster != null)
    /** 云母借用独立的静态背景配方，忽略页面滚动和已发布 Drawable 的可变绘制状态。 */
    private var staticMicaSource: MicaSource? = null
    internal fun micaSource(): MicaSource = staticMicaSource?.takeIf { it.night == night }
        ?: MicaSource(config, night, image).also { staticMicaSource = it }

    internal data class MicaSource(val config: HostBackgroundConfig, val night: Boolean, val image: Bitmap?) {
        fun snapshot(width: Int, height: Int): Bitmap {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                HostBackgroundDrawable(config, night, image, cacheEnabled = false).apply {
                    setBounds(0, 0, width, height)
                    draw(Canvas(bitmap))
                }
                return bitmap
            } catch (failure: Throwable) { bitmap.recycle(); throw failure }
        }
    }
    /** Scene inputs that can change independently of the feed's own invalidation. */
    override val samplingState: Long
        get() {
            var state = scrollOffset * 31 + if (night) 1L else 0L
            state = state * 31 + drawableAlpha
            state = state * 31 + System.identityHashCode(paint.colorFilter)
            state = state * 31 + System.identityHashCode(raster)
            // 场景背景每发布一个 tile 就推进版本：采样方据此重新取样，而不是只看「全部就绪」布尔。
            return state * 31 + (scene?.contentVersion ?: if (raster != null) 1L else 0L)
        }
    private var requestScheduled = false
    private var requestedKey: HostBackgroundRasterCache.Key? = null
    // scheduleSelf 投递到宿主 View 调度器，必须保持同一 guarded 实例才能由 unscheduleSelf 撤销。
    private val cacheRequest: Runnable = HostThreadGuard.runnable("host.background.drawable.cache") { requestRaster() }
    private fun requestRaster() {
        requestScheduled = false
        val current = key ?: return
        if (requestedKey == current) return
        requestedKey = current
        val owner = WeakReference(this)
        val accepted = HostBackgroundRasterCache.request(current, { owner.get()?.key == current }) { bitmap ->
            owner.get()?.takeIf { it.key == current }?.let { drawable ->
                drawable.raster = bitmap
                if (bitmap != null) drawable.invalidateSelf()
            }
        }
        if (!accepted && key == current) {
            requestedKey = null
            if (callback != null) {
                requestScheduled = true
                scheduleSelf(cacheRequest, SystemClock.uptimeMillis() + 150)
            }
        }
    }

    override fun onBoundsChange(bounds: Rect) = HostThreadGuard.run("host.background.drawable.bounds") { rebuild() }

    private fun rebuild() {
        if (scene != null) { shaderNight = night; return }
        unscheduleSelf(cacheRequest)
        requestScheduled = false
        requestedKey = null
        raster = null
        val opaqueImage = config.preset == HostBackgroundPreset.CUSTOM && image != null && !image.hasAlpha()
        key = if (cacheEnabled && opaqueImage) {
            // 只合成源图遮罩，保留原来的 GPU 缩放取样；尺寸动画也可复用。
            HostBackgroundRasterCache.Key(config, night, image.width, image.height, image)
        } else if (cacheEnabled && image == null && bounds.left == 0 && bounds.top == 0 && bounds.width() > 0 && bounds.height() > 0 &&
            bounds.width().toLong() * bounds.height() <= 4_000_000) {
            HostBackgroundRasterCache.Key(config, night, bounds.width(), bounds.height(), image)
        } else null
        key?.let { raster = HostBackgroundRasterCache.get(it) }
        shaderNight = night
        val colors = when (config.preset) {
            HostBackgroundPreset.SAKURA -> intArrayOf(0xfffbe8ee.toInt(), 0xffe8e9fc.toInt(), 0xffedb8d5.toInt())
            HostBackgroundPreset.OCEAN -> intArrayOf(0xffe4f3fa.toInt(), 0xffe3eafb.toInt(), 0xff8bd7d8.toInt())
            HostBackgroundPreset.SUNSET -> intArrayOf(0xffffeddf.toInt(), 0xfff3e6f7.toInt(), 0xffffbb9c.toInt())
            HostBackgroundPreset.MIST -> intArrayOf(0xffedf1ee.toInt(), 0xffe2e8ed.toInt(), 0xffb5c9be.toInt())
            HostBackgroundPreset.STARRY -> intArrayOf(0xff02030b.toInt(), 0xff090f25.toInt(), 0xff122756.toInt())
            HostBackgroundPreset.NEBULA -> intArrayOf(0xff03020c.toInt(), 0xff10051e.toInt(), 0xff26114c.toInt())
            HostBackgroundPreset.METEOR -> intArrayOf(0xff02040d.toInt(), 0xff070d22.toInt(), 0xff102a4a.toInt())
            else -> intArrayOf(0xffe8f3f1.toInt(), 0xffeae7fa.toInt(), 0xffa8d8cc.toInt())
        }
        if (night && !config.preset.isCelestial) for (i in colors.indices) colors[i] = ColorUtils.blendARGB(colors[i], 0xff10121b.toInt(), .86f)
        val w = bounds.width().toFloat().coerceAtLeast(1f)
        val h = bounds.height().toFloat().coerceAtLeast(1f)
        base = LinearGradient(0f, 0f, w, h, colors[0], colors[1], Shader.TileMode.CLAMP)
        glow = RadialGradient(w * .05f, h * .26f, maxOf(w, h) * .65f,
            colors[2], Color.TRANSPARENT, Shader.TileMode.CLAMP)
        accent = RadialGradient(w * .95f, h * .78f, maxOf(w, h) * .52f,
            ColorUtils.setAlphaComponent(colors[1], 180), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        image?.let {
            val scale = maxOf(w / it.width, h / it.height)
            val dx = (w - it.width * scale) / 2
            val dy = (h - it.height * scale) / 2
            destination.set(dx, dy, dx + it.width * scale, dy + it.height * scale)
            destination.offset(bounds.left.toFloat(), bounds.top.toFloat())
        }
    }

    override fun draw(canvas: Canvas) {
        HostThreadGuard.run("host.background.drawable.draw") {
            scene?.let {
                // 只有离屏精确生成（cacheEnabled = false，运行在工作线程）才就地同步生成；软件 Canvas 的交互绘制
                // （例如主线程上的 Picture 采样录制）不再阻塞：缺失的 tile 画降级底色，就绪后推进版本并刷新。
                it.draw(canvas, bounds, scrollOffset, night, drawableAlpha, paint.colorFilter,
                    synchronous = !cacheEnabled)
                return@run
            }
            if (shaderNight != night) rebuild()
            if (drawableAlpha == 0) return@run
            paint.alpha = drawableAlpha
            if (canvas.isHardwareAccelerated && drawableAlpha == 255 && paint.colorFilter == null) {
                raster?.let {
                    paint.shader = null
                    if (config.preset == HostBackgroundPreset.CUSTOM && image != null) canvas.drawBitmap(it, null, destination, paint)
                    else canvas.drawBitmap(it, bounds.left.toFloat(), bounds.top.toFloat(), paint)
                    return@run
                }
                if (key != null && requestedKey != key && !requestScheduled && callback != null) {
                    requestScheduled = true
                    scheduleSelf(cacheRequest, SystemClock.uptimeMillis() + 150)
                }
            }
            // 只有完全不透明且没有淡出/滤镜时，图片才确定覆盖底色。
            if (config.preset != HostBackgroundPreset.CUSTOM || image == null || image.hasAlpha() ||
                drawableAlpha != 255 || paint.colorFilter != null) {
                paint.shader = base
                canvas.drawRect(bounds, paint)
            }
            if (config.preset == HostBackgroundPreset.CUSTOM && image != null) {
                paint.shader = null
                canvas.drawBitmap(image, null, destination, paint)
            } else {
                paint.shader = glow
                canvas.drawRect(bounds, paint)
                paint.shader = accent
                canvas.drawRect(bounds, paint)
            }
            paint.shader = null
            if (config.veil == 0) return@run
            val veilColor = if (config.preset.isCelestial) Color.BLACK else if (night) 0xff10121b.toInt() else Color.WHITE
            paint.color = ColorUtils.setAlphaComponent(veilColor,
                (config.veil * drawableAlpha / 100).coerceIn(0, 255))
            canvas.drawRect(bounds, paint)
        }
    }

    override fun setAlpha(alpha: Int) { drawableAlpha = alpha.coerceIn(0, 255); invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}
