// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.text.Layout
import android.text.TextPaint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf.chronos.HostChronosCanvasOptimizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.IdentityHashMap

class HostChronosCanvasOptimizerTest {

    private class FakeTextPaint : TextPaint() {
        var fakeTextSize: Float = 42f
        var fakeTypeface: Typeface? = null
        var fakeSystemTypeface: Boolean = true
        var fakeBold: Boolean = false
        var fakeStrokeWidth: Float = 2f
        var fakeStyle: Style = Style.FILL
        var fakeColor: Int = 0
        var fakeScaleX: Float = 1f
        var fakeSkewX: Float = 0f
        var fakeLetterSpacing: Float = 0f
        var fakeAlign: Align = Align.LEFT
        var fakeFlags: Int = 0
        var fakeHinting: Int = 0
        var fakeLocalesTag: String = "zh-CN"
        var fakeFontFeatureSettings: String? = null
        var fakeFontVariationSettings: String? = null
        var fakeHasShader: Boolean = false
        var fakeHasShadow: Boolean = false

        override fun getTextSize(): Float = fakeTextSize
        override fun getTypeface(): Typeface? = fakeTypeface
        override fun getStrokeWidth(): Float = fakeStrokeWidth
        override fun setStyle(style: Style) {
            fakeStyle = style
        }

        override fun setColor(color: Int) {
            fakeColor = color
        }

        override fun getTextScaleX(): Float = fakeScaleX
        override fun getTextSkewX(): Float = fakeSkewX
        override fun getLetterSpacing(): Float = fakeLetterSpacing
        override fun getTextAlign(): Align = fakeAlign
    }

    private object FakePaintInspector : HostChronosCanvasOptimizer.PaintInspector {
        override fun isCompatible(paint: TextPaint): Boolean {
            val fp = paint as FakeTextPaint
            return fp.fakeScaleX == 1.0f &&
                fp.fakeSkewX == 0.0f &&
                fp.fakeLetterSpacing == 0.0f &&
                fp.fakeAlign == Paint.Align.LEFT &&
                (fp.fakeFlags and HostChronosCanvasOptimizer.INCOMPATIBLE_PAINT_FLAGS) == 0 &&
                fp.fakeFontFeatureSettings.isNullOrEmpty() &&
                fp.fakeFontVariationSettings.isNullOrEmpty() &&
                !fp.fakeHasShader &&
                !fp.fakeHasShadow
        }

        override fun isFakeBold(paint: TextPaint): Boolean = (paint as FakeTextPaint).fakeBold
        override fun isSystemDefaultTypeface(typeface: Typeface?): Boolean = true
        override fun layoutFlags(paint: TextPaint): Int =
            (paint as FakeTextPaint).fakeFlags and HostChronosCanvasOptimizer.LAYOUT_AFFECTING_FLAGS

        override fun hinting(paint: TextPaint): Int = (paint as FakeTextPaint).fakeHinting
        override fun localesTag(paint: TextPaint): String = (paint as FakeTextPaint).fakeLocalesTag
    }

    private class ConfigurablePaintInspector(
        private val systemTypefacePredicate: (TextPaint) -> Boolean = { (it as FakeTextPaint).fakeSystemTypeface }
    ) : HostChronosCanvasOptimizer.PaintInspector {
        private var lastPaint: TextPaint? = null
        override fun isCompatible(paint: TextPaint): Boolean {
            lastPaint = paint
            return FakePaintInspector.isCompatible(paint)
        }

        override fun isFakeBold(paint: TextPaint): Boolean = FakePaintInspector.isFakeBold(paint)
        override fun isSystemDefaultTypeface(typeface: Typeface?): Boolean =
            lastPaint?.let(systemTypefacePredicate) ?: true

        override fun layoutFlags(paint: TextPaint): Int = FakePaintInspector.layoutFlags(paint)
        override fun hinting(paint: TextPaint): Int = FakePaintInspector.hinting(paint)
        override fun localesTag(paint: TextPaint): String = FakePaintInspector.localesTag(paint)
    }

    private class FakeCanvas(
        private val w: Int = 600,
        private val h: Int = 80
    ) : Canvas() {
        var saves = 0
        var restores = 0
        var setMatrixCalls = 0
        override fun getWidth(): Int = w
        override fun getHeight(): Int = h
        override fun save(): Int = ++saves
        override fun restore() {
            restores++
        }

        override fun restoreToCount(saveCount: Int) {
            restores++
        }

        override fun setMatrix(matrix: Matrix?) {
            setMatrixCalls++
        }
    }

    private data class RectSnapshot(val l: Int, val t: Int, val r: Int, val b: Int)

    private data class DirectDrawRecord(val text: String, val x: Float, val y: Float, val style: Paint.Style, val color: Int)
    private data class LayoutBuildRecord(val text: String, val width: Int, val alignment: Layout.Alignment)
    private data class LayoutDrawRecord(val token: Any, val style: Paint.Style, val color: Int)

    private class FakeLayoutBackend(
        private val baselineForText: (String) -> Int = { 40 },
        private val heightForText: (String) -> Int = { 52 },
        private val widthForText: (String, Int) -> Int = { text, width ->
            minOf(width, text.length * 24)
        },
        private val isAllLtrForText: (String) -> Boolean = { !HostChronosCanvasOptimizer.containsRtlOrBidiChar(it) }
    ) : HostChronosCanvasOptimizer.LayoutBackend {
        val builds = mutableListOf<LayoutBuildRecord>()
        val drawn = mutableListOf<LayoutDrawRecord>()

        override fun build(
            text: String,
            paint: TextPaint,
            width: Int,
            alignment: Layout.Alignment
        ): HostChronosCanvasOptimizer.BuiltLayout {
            val rec = LayoutBuildRecord(text, width, alignment)
            builds.add(rec)
            val maxLineWidth = widthForText(text, width)
            val lineCount = if (text.contains('\n')) 2 else 1
            return HostChronosCanvasOptimizer.BuiltLayout(
                token = rec,
                metrics = HostChronosCanvasOptimizer.LayoutMetrics(
                    width = width,
                    height = heightForText(text),
                    baseline = baselineForText(text),
                    lineCount = lineCount,
                    maxLineWidth = maxLineWidth,
                    isAllLtr = isAllLtrForText(text)
                )
            )
        }

        override fun draw(token: Any, canvas: Canvas, style: Paint.Style, color: Int, strokePaint: TextPaint) {
            drawn.add(LayoutDrawRecord(token, style, color))
        }
    }

    private fun fieldsOf(
        paint: TextPaint,
        canvas: Canvas = FakeCanvas(),
        maxWidth: Float = 0f,
        alignment: Layout.Alignment = Layout.Alignment.ALIGN_CENTER,
        fillColor: Int = 0xFFFFFFFF.toInt(),
        strokeColor: Int = 0xFF000000.toInt(),
        bitmap: Any? = Any()
    ) = HostChronosCanvasOptimizer.CanvasFields(
        bitmap = bitmap,
        canvas = canvas,
        paint = paint,
        matrix = Matrix(),
        clipPath = null,
        maxWidth = maxWidth,
        alignment = alignment,
        fillColor = fillColor,
        strokeColor = strokeColor
    )

    @Test
    fun `measureText returns independent Rect instances without aliasing overwrite`() {
        val backend = FakeLayoutBackend(baselineForText = { 38 }, heightForText = { 50 })
        val snapshots = IdentityHashMap<Rect, RectSnapshot>()
        val optimizer = HostChronosCanvasOptimizer(
            textMeasurer = { _, text -> text.length * 20.4f },
            paintInspector = FakePaintInspector,
            layoutBackend = backend,
            rectFactory = { l, t, r, b ->
                Rect().also { snapshots[it] = RectSnapshot(l, t, r, b) }
            },
            drawMatrixApplier = { _, _, _, _, _, _, _ -> }
        )
        val f = fieldsOf(FakeTextPaint())

        val r1 = optimizer.measureText("弹", f)
        val r2 = optimizer.measureText("前方高能", f)

        assertNotNull(r1)
        assertNotNull(r2)
        assertNotSame(r1, r2)
        assertEquals(RectSnapshot(0, 38, 21, -12), snapshots[r1])
        assertEquals(RectSnapshot(0, 38, 82, -12), snapshots[r2])
    }

    @Test
    fun `classifySimpleSingleLineScript rejects combining marks emoji punctuation and halfwidth kana or hangul`() {
        assertEquals(
            HostChronosCanvasOptimizer.ScriptBucket.ASCII_ONLY,
            HostChronosCanvasOptimizer.classifySimpleSingleLineScript("Never gonna give you up 233!")
        )
        assertEquals(
            HostChronosCanvasOptimizer.ScriptBucket.CJK_ONLY,
            HostChronosCanvasOptimizer.classifySimpleSingleLineScript("前方高能，名场面")
        )
        assertEquals(
            HostChronosCanvasOptimizer.ScriptBucket.CJK_AND_ASCII,
            HostChronosCanvasOptimizer.classifySimpleSingleLineScript("坏消息：被骗了233")
        )
        assertNull(HostChronosCanvasOptimizer.classifySimpleSingleLineScript(""))
        assertNull(HostChronosCanvasOptimizer.classifySimpleSingleLineScript("trailing space "))
        assertNull(HostChronosCanvasOptimizer.classifySimpleSingleLineScript("line1\nline2"))
        assertNull(HostChronosCanvasOptimizer.classifySimpleSingleLineScript("emoji \uD83D\uDE02"))
        assertNull(HostChronosCanvasOptimizer.classifySimpleSingleLineScript("こんにちは"))
        assertNull(HostChronosCanvasOptimizer.classifySimpleSingleLineScript("مرحبا"))
        // Explicitly rejected unsafe codepoints previously leaked into U+3000..303F and U+FF00..FFEF:
        assertNull(HostChronosCanvasOptimizer.classifySimpleSingleLineScript("声调\u302A"))
        assertNull(HostChronosCanvasOptimizer.classifySimpleSingleLineScript("波浪\u3030"))
        assertNull(HostChronosCanvasOptimizer.classifySimpleSingleLineScript("庵点\u303D"))
        assertNull(HostChronosCanvasOptimizer.classifySimpleSingleLineScript("\uFF71\uFF72")) // halfwidth katakana
        assertNull(HostChronosCanvasOptimizer.classifySimpleSingleLineScript("\uFF76\uFF9E")) // halfwidth combining voiced mark
        assertNull(HostChronosCanvasOptimizer.classifySimpleSingleLineScript("\uFFA1\uFFA2")) // halfwidth hangul
    }

    @Test
    fun `rtl text with ALIGN_NORMAL executes tight pass 2 instead of rendering at Int MAX_VALUE`() {
        val backend = FakeLayoutBackend(
            baselineForText = { 36 },
            heightForText = { 50 },
            widthForText = { _, _ -> 140 }
        )
        val optimizer = HostChronosCanvasOptimizer(
            textMeasurer = { _, text -> text.length * 24f },
            paintInspector = FakePaintInspector,
            layoutBackend = backend,
            rectFactory = { _, _, _, _ -> Rect() },
            drawMatrixApplier = { _, _, _, _, _, _, _ -> }
        )
        val paint = FakeTextPaint()
        val canvas = FakeCanvas()

        // LTR multi-line with ALIGN_NORMAL still skips Pass 2 (1 build).
        val normalFields = fieldsOf(paint, canvas, maxWidth = 0f, alignment = Layout.Alignment.ALIGN_NORMAL)
        assertNotNull(optimizer.measureText("line1\nline2", normalFields))
        assertEquals(1, backend.builds.size)
        assertEquals(Int.MAX_VALUE, backend.builds.last().width)

        // Arabic RTL with ALIGN_NORMAL MUST run Pass 2 to shrink width from Int.MAX_VALUE to 140!
        assertNotNull(optimizer.measureText("مرحبا بالعالم", normalFields))
        assertEquals(3, backend.builds.size)
        assertEquals(Int.MAX_VALUE, backend.builds[1].width)
        assertEquals(140, backend.builds[2].width)
        assertTrue(optimizer.drawText("مرحبا بالعالم", 0f, 0f, false, normalFields))
        assertEquals(140, (backend.drawn.last().token as LayoutBuildRecord).width)
    }

    @Test
    fun `custom non-system font bypasses single-char calibration and uses StaticLayout cache`() {
        var directMeasureCalls = 0
        val backend = FakeLayoutBackend()
        val optimizer = HostChronosCanvasOptimizer(
            textMeasurer = { _, _ ->
                directMeasureCalls++
                80f
            },
            paintInspector = ConfigurablePaintInspector(),
            layoutBackend = backend,
            rectFactory = { _, _, _, _ -> Rect() },
            drawMatrixApplier = { _, _, _, _, _, _, _ -> }
        )
        val customPaint = FakeTextPaint().apply { fakeSystemTypeface = false }
        val fields = fieldsOf(customPaint, alignment = Layout.Alignment.ALIGN_NORMAL)

        assertNotNull(optimizer.measureText("生僻字弹幕", fields))
        assertEquals(0, directMeasureCalls)
        assertEquals(1, backend.builds.size)
        assertEquals("生僻字弹幕", backend.builds[0].text)
        // Draw reuses cached StaticLayout without rebuilding.
        assertTrue(optimizer.drawText("生僻字弹幕", 0f, 0f, false, fields))
        assertEquals(1, backend.builds.size)
        assertEquals(1, backend.drawn.size)
    }

    @Test
    fun `paint attributes differentiate cache keys and incompatible paint falls back cleanly`() {
        var measureCalls = 0
        val backend = FakeLayoutBackend()
        val optimizer = HostChronosCanvasOptimizer(
            textMeasurer = { paint, text ->
                measureCalls++
                text.length * paint.textSize * 0.5f
            },
            paintInspector = FakePaintInspector,
            layoutBackend = backend,
            rectFactory = { _, _, _, _ -> Rect() },
            drawMatrixApplier = { _, _, _, _, _, _, _ -> }
        )

        val paint = FakeTextPaint().apply { fakeTextSize = 40f }
        assertNotNull(optimizer.measureText("弹幕", fieldsOf(paint)))
        assertEquals(1, measureCalls)

        // Changing textLocales MUST miss cache (CJK glyph/metric differences zh-CN vs ja-JP).
        paint.fakeLocalesTag = "ja-JP"
        assertNotNull(optimizer.measureText("弹幕", fieldsOf(paint)))
        assertEquals(2, measureCalls)

        // Changing layout-affecting flags (SUBPIXEL_TEXT_FLAG) MUST miss cache.
        paint.fakeFlags = Paint.SUBPIXEL_TEXT_FLAG
        assertNotNull(optimizer.measureText("弹幕", fieldsOf(paint)))
        assertEquals(3, measureCalls)

        // Changing hinting MUST miss cache.
        paint.fakeHinting = 1
        assertNotNull(optimizer.measureText("弹幕", fieldsOf(paint)))
        assertEquals(4, measureCalls)

        // Incompatible Paint properties MUST fall back cleanly to host implementation.
        for (mutator in listOf<(FakeTextPaint) -> Unit>(
            { it.fakeLetterSpacing = 0.2f },
            { it.fakeSkewX = -0.25f },
            { it.fakeFontFeatureSettings = "tnum" },
            { it.fakeFontVariationSettings = "'wght' 700" },
            { it.fakeFlags = Paint.UNDERLINE_TEXT_FLAG },
            { it.fakeFlags = Paint.STRIKE_THRU_TEXT_FLAG },
            { it.fakeHasShader = true },
            { it.fakeHasShadow = true }
        )) {
            val badPaint = FakeTextPaint().apply(mutator)
            val badFields = fieldsOf(badPaint)
            assertNull(optimizer.measureText("前方高能", badFields))
            assertFalse(optimizer.drawText("前方高能", 0f, 0f, false, badFields))
        }
    }

    @Test
    fun `cache invalidation on ChronosView release clears thread caches and LRU stays bounded`() {
        val backend = FakeLayoutBackend()
        val optimizer = HostChronosCanvasOptimizer(
            textMeasurer = { _, text -> text.length * 20f },
            paintInspector = FakePaintInspector,
            layoutBackend = backend,
            rectFactory = { _, _, _, _ -> Rect() },
            drawMatrixApplier = { _, _, _, _, _, _, _ -> }
        )
        val paint = FakeTextPaint()

        for (i in 0 until HostChronosCanvasOptimizer.MAX_TEXT_CACHE_ENTRIES + 40) {
            optimizer.measureText("dm_$i", fieldsOf(paint))
        }
        assertEquals(HostChronosCanvasOptimizer.MAX_TEXT_CACHE_ENTRIES, optimizer.currentThreadCacheSize())

        for (i in 0 until HostChronosCanvasOptimizer.MAX_LAYOUT_CACHE_ENTRIES + 20) {
            optimizer.measureText("line_$i\nwrap", fieldsOf(paint, alignment = Layout.Alignment.ALIGN_NORMAL))
        }
        assertEquals(HostChronosCanvasOptimizer.MAX_LAYOUT_CACHE_ENTRIES, optimizer.currentThreadLayoutCacheSize())

        // Cross-thread invalidation clears stale caches lazily on next access.
        optimizer.invalidateCaches()
        optimizer.measureText("fresh", fieldsOf(paint))
        assertEquals(1, optimizer.currentThreadCacheSize())
        assertEquals(0, optimizer.currentThreadLayoutCacheSize())

        optimizer.clearCurrentThreadState()
        assertEquals(0, optimizer.currentThreadCacheSize())
    }

    @Test
    fun `direct draw path passes stroke and fill styles with exact flipped matrix math`() {
        val draws = mutableListOf<DirectDrawRecord>()
        var lastMatrixArgs: List<Float>? = null
        val backend = FakeLayoutBackend(baselineForText = { 38 }, heightForText = { 50 })
        val optimizer = HostChronosCanvasOptimizer(
            textMeasurer = { _, text -> text.length * 20.4f },
            paintInspector = FakePaintInspector,
            layoutBackend = backend,
            directTextDrawer = { _, text, x, y, paint ->
                val fp = paint as FakeTextPaint
                draws.add(DirectDrawRecord(text, x, y, fp.fakeStyle, fp.fakeColor))
            },
            rectFactory = { _, _, _, _ -> Rect() },
            drawMatrixApplier = { _, _, _, tx, ty, hw, hh -> lastMatrixArgs = listOf(tx, ty, hw, hh) }
        )
        val paint = FakeTextPaint()
        val canvas = FakeCanvas()
        val f = fieldsOf(paint, canvas, fillColor = 0xFFFF0000.toInt(), strokeColor = 0xFF111111.toInt())

        assertTrue(optimizer.drawText("前方高能", 5f, 10f, true, f))
        assertTrue(optimizer.drawText("前方高能", 5f, 10f, false, f))
        assertEquals(2, draws.size)
        assertEquals(DirectDrawRecord("前方高能", 0f, 38f, Paint.Style.STROKE, 0xFF111111.toInt()), draws[0])
        assertEquals(DirectDrawRecord("前方高能", 0f, 38f, Paint.Style.FILL, 0xFFFF0000.toInt()), draws[1])
        assertEquals(listOf(5f, 10f + 38f - 80f, 300f, 40f), lastMatrixArgs)
    }
}
