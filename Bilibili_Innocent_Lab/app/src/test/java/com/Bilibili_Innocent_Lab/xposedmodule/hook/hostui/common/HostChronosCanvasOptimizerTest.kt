// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.TextPaint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostChronosCanvasOptimizerTest {

    private class FakeTextPaint : TextPaint() {
        var fakeTextSize: Float = 42f
        var fakeTypeface: Typeface? = null
        var fakeBold: Boolean = false
        var fakeStrokeWidth: Float = 2f
        var fakeStyle: Style = Style.FILL
        var fakeColor: Int = 0
        var fakeScaleX: Float = 1f
        var fakeSkewX: Float = 0f
        var fakeLetterSpacing: Float = 0f
        var fakeAlign: Align = Align.LEFT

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

    private data class RectSnapshot(val left: Int, val top: Int, val right: Int, val bottom: Int)
    private data class DirectDrawRecord(val text: String, val x: Float, val y: Float, val style: Paint.Style, val color: Int)
    private data class LayoutBuildRecord(val text: String, val paint: TextPaint, val width: Int, val alignment: Layout.Alignment)

    private class FakeLayoutBackend(
        private val baselineForText: (String) -> Int = { 40 },
        private val heightForText: (String) -> Int = { 52 },
        private val widthForText: (String, Int) -> Int = { text, width ->
            minOf(width, text.length * 24)
        }
    ) : HostChronosCanvasOptimizer.LayoutBackend {
        val builds = mutableListOf<LayoutBuildRecord>()
        val drawnTokens = mutableListOf<Any>()

        override fun build(
            text: String,
            paint: TextPaint,
            width: Int,
            alignment: Layout.Alignment
        ): HostChronosCanvasOptimizer.BuiltLayout {
            val rec = LayoutBuildRecord(text, paint, width, alignment)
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
                    maxLineWidth = maxLineWidth
                )
            )
        }

        override fun draw(token: Any, canvas: Canvas) {
            drawnTokens.add(token)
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
    fun `trimTrailingNewline strips at most one trailing LF`() {
        assertEquals("hello", HostChronosCanvasOptimizer.trimTrailingNewline("hello\n"))
        assertEquals("hello\n", HostChronosCanvasOptimizer.trimTrailingNewline("hello\n\n"))
        assertEquals("a\nb", HostChronosCanvasOptimizer.trimTrailingNewline("a\nb"))
        assertEquals("", HostChronosCanvasOptimizer.trimTrailingNewline("\n"))
        assertEquals("", HostChronosCanvasOptimizer.trimTrailingNewline(""))
    }

    @Test
    fun `classifySimpleSingleLineScript separates buckets and rejects complex text`() {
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
        assertNull(HostChronosCanvasOptimizer.classifySimpleSingleLineScript("trailing ideographic\u3000"))
        assertNull(HostChronosCanvasOptimizer.classifySimpleSingleLineScript("line1\nline2"))
        assertNull(HostChronosCanvasOptimizer.classifySimpleSingleLineScript("tab\there"))
        assertNull(HostChronosCanvasOptimizer.classifySimpleSingleLineScript("emoji \uD83D\uDE02"))
        assertNull(HostChronosCanvasOptimizer.classifySimpleSingleLineScript("こんにちは"))
        assertNull(HostChronosCanvasOptimizer.classifySimpleSingleLineScript("مرحبا"))
    }

    @Test
    fun `danmaku measureH rasterizeH stroke and fill reuse fast single-line cache with one calibration`() {
        var measureCalls = 0
        var lastRect: RectSnapshot? = null
        val draws = mutableListOf<DirectDrawRecord>()
        val backend = FakeLayoutBackend(baselineForText = { 38 }, heightForText = { 50 })
        var lastMatrixArgs: List<Float>? = null
        val optimizer = HostChronosCanvasOptimizer(
            textMeasurer = { _, text ->
                measureCalls++
                text.length * 20.4f
            },
            fakeBoldReader = { (it as FakeTextPaint).fakeBold },
            layoutBackend = backend,
            directTextDrawer = { _, text, x, y, paint ->
                val fp = paint as FakeTextPaint
                draws.add(DirectDrawRecord(text, x, y, fp.fakeStyle, fp.fakeColor))
            },
            rectWriter = { _, l, t, r, b -> lastRect = RectSnapshot(l, t, r, b) },
            drawMatrixApplier = { _, _, _, tx, ty, hw, hh -> lastMatrixArgs = listOf(tx, ty, hw, hh) }
        )

        val paint = FakeTextPaint()
        val canvas = FakeCanvas()
        val f = fieldsOf(paint, canvas)

        // Simulate Bilibili DFM_WORKER pattern for 2 danmakus:
        // measureH(ref + body) -> rasterizeH(ref + body) -> strokeText(body) -> fillText(body)
        assertNotNull(optimizer.measureText("弹", f))
        assertEquals(RectSnapshot(0, 38, 21, -12), lastRect)
        assertNotNull(optimizer.measureText("前方高能", f))
        assertEquals(RectSnapshot(0, 38, 82, -12), lastRect)

        // rasterizeH measures ref again + body again, then stroke & fill with different colors.
        assertNotNull(optimizer.measureText("弹", f))
        assertNotNull(optimizer.measureText("前方高能", f))
        val fColorChanged = fieldsOf(paint, canvas, fillColor = 0xFFFF0000.toInt(), strokeColor = 0xFF111111.toInt())
        assertTrue(optimizer.drawText("前方高能", 5f, 10f, true, fColorChanged))
        assertTrue(optimizer.drawText("前方高能", 5f, 10f, false, fColorChanged))

        // Only 1 StaticLayout calibration ("弹") and only 2 measureText calls total (instead of 8 StaticLayouts!).
        assertEquals(1, backend.builds.size)
        assertEquals("弹", backend.builds[0].text)
        assertEquals(2, measureCalls)
        assertEquals(2, draws.size)
        assertEquals(DirectDrawRecord("前方高能", 0f, 38f, Paint.Style.STROKE, 0xFF111111.toInt()), draws[0])
        assertEquals(DirectDrawRecord("前方高能", 0f, 38f, Paint.Style.FILL, 0xFFFF0000.toInt()), draws[1])
        assertEquals(2, canvas.saves)
        assertEquals(2, canvas.restores)
        assertEquals(listOf(5f, 10f + 38f - 80f, 300f, 40f), lastMatrixArgs)
        assertTrue(backend.drawnTokens.isEmpty())
    }

    @Test
    fun `wrapping maxWidth or complex text falls back to StaticLayout backend and caches across draws`() {
        val backend = FakeLayoutBackend(
            baselineForText = { 36 },
            heightForText = { 96 },
            widthForText = { text, _ -> if (text.contains('\n')) 120 else 300 }
        )
        val draws = mutableListOf<DirectDrawRecord>()
        val optimizer = HostChronosCanvasOptimizer(
            textMeasurer = { _, text -> text.length * 40f },
            fakeBoldReader = { (it as FakeTextPaint).fakeBold },
            layoutBackend = backend,
            directTextDrawer = { _, text, x, y, paint ->
                val fp = paint as FakeTextPaint
                draws.add(DirectDrawRecord(text, x, y, fp.fakeStyle, fp.fakeColor))
            },
            rectWriter = { _, _, _, _, _ -> },
            drawMatrixApplier = { _, _, _, _, _, _, _ -> }
        )

        val paint = FakeTextPaint()
        val canvas = FakeCanvas()

        // 1) Multi-line with ALIGN_NORMAL: skips Pass 2 (only 1 build!), cached for draw.
        val normalFields = fieldsOf(paint, canvas, maxWidth = 0f, alignment = Layout.Alignment.ALIGN_NORMAL)
        assertNotNull(optimizer.measureText("line1\nline2", normalFields))
        assertEquals(1, backend.builds.size)
        assertTrue(optimizer.drawText("line1\nline2", 0f, 0f, false, normalFields))
        assertEquals(1, backend.builds.size)
        assertEquals(1, backend.drawnTokens.size)
        assertTrue(draws.isEmpty())

        // 2) Multi-line with ALIGN_CENTER and Int.MAX_VALUE initial width: needs Pass 2 (tight width=120), then cached!
        val centerFields = fieldsOf(paint, canvas, maxWidth = 0f, alignment = Layout.Alignment.ALIGN_CENTER)
        assertNotNull(optimizer.measureText("line1\nline2", centerFields))
        assertEquals(3, backend.builds.size) // +2 (pass 1 + pass 2)
        assertEquals(120, backend.builds.last().width)
        assertTrue(optimizer.drawText("line1\nline2", 0f, 0f, true, centerFields))
        assertTrue(optimizer.drawText("line1\nline2", 0f, 0f, false, centerFields))
        assertEquals(3, backend.builds.size) // 0 additional builds on stroke + fill!
        assertEquals(3, backend.drawnTokens.size)

        // 3) Single-line CJK exceeding maxWidth wraps -> falls back to StaticLayout backend.
        val wrappedFields = fieldsOf(paint, canvas, maxWidth = 100f, alignment = Layout.Alignment.ALIGN_NORMAL)
        assertNotNull(optimizer.measureText("这是一条超宽需要换行的弹幕", wrappedFields))
        assertEquals(4, backend.builds.size)
        assertTrue(optimizer.drawText("这是一条超宽需要换行的弹幕", 0f, 0f, false, wrappedFields))
        assertEquals(4, backend.drawnTokens.size)

        // 4) Drawing cached complex entry with a DIFFERENT TextPaint instance rebinds safely to the new paint.
        val paint2 = FakeTextPaint()
        val centerFields2 = fieldsOf(paint2, canvas, maxWidth = 0f, alignment = Layout.Alignment.ALIGN_CENTER)
        assertTrue(optimizer.drawText("line1\nline2", 0f, 0f, false, centerFields2))
        assertEquals(5, backend.builds.size)
        assertTrue(backend.builds.last().paint === paint2)
    }

    @Test
    fun `paint font changes miss cache and LRU stays bounded at max entries`() {
        var measureCalls = 0
        val backend = FakeLayoutBackend()
        val optimizer = HostChronosCanvasOptimizer(
            textMeasurer = { paint, text ->
                measureCalls++
                text.length * paint.textSize * 0.5f
            },
            fakeBoldReader = { (it as FakeTextPaint).fakeBold },
            layoutBackend = backend,
            rectWriter = { _, _, _, _, _ -> },
            drawMatrixApplier = { _, _, _, _, _, _, _ -> }
        )

        val paint = FakeTextPaint().apply { fakeTextSize = 40f }
        assertNotNull(optimizer.measureText("233", fieldsOf(paint)))
        assertEquals(1, measureCalls)

        paint.fakeTextSize = 50f
        assertNotNull(optimizer.measureText("233", fieldsOf(paint)))
        assertEquals(2, measureCalls)

        paint.fakeBold = true
        assertNotNull(optimizer.measureText("233", fieldsOf(paint)))
        assertEquals(3, measureCalls)
        assertEquals(3, optimizer.currentThreadMetricCacheSize())

        for (i in 0 until HostChronosCanvasOptimizer.MAX_TEXT_CACHE_ENTRIES + 50) {
            optimizer.measureText("dm_$i", fieldsOf(paint))
        }
        assertEquals(HostChronosCanvasOptimizer.MAX_TEXT_CACHE_ENTRIES, optimizer.currentThreadCacheSize())
    }

    @Test
    fun `flipped translate Y and single-line drawX match host math exactly`() {
        assertEquals(10f + 40f - 100f, HostChronosCanvasOptimizer.computeFlippedTranslateY(10f, 40, 100), 0.0001f)
        assertEquals(0f, HostChronosCanvasOptimizer.computeSingleLineDrawX(Layout.Alignment.ALIGN_NORMAL, 124, 123.4f), 0.0001f)
        assertEquals(0f, HostChronosCanvasOptimizer.computeSingleLineDrawX(Layout.Alignment.ALIGN_CENTER, 124, 123.4f), 0.0001f)
        assertEquals(0.6f, HostChronosCanvasOptimizer.computeSingleLineDrawX(Layout.Alignment.ALIGN_OPPOSITE, 124, 123.4f), 0.001f)
    }

    @Test
    fun `drawText short-circuits invalid bitmap and zero-width stroke before touching canvas`() {
        val canvas = FakeCanvas()
        val paint = FakeTextPaint().apply { fakeStrokeWidth = 0f }
        val optimizer = HostChronosCanvasOptimizer()

        assertTrue(optimizer.drawText("弹幕", 0f, 0f, false, fieldsOf(paint, canvas, bitmap = null)))
        assertEquals(0, canvas.saves)

        assertTrue(optimizer.drawText("弹幕", 0f, 0f, true, fieldsOf(paint, canvas, bitmap = Any())))
        assertEquals(0, canvas.saves)
    }

    @Test
    fun `incompatible paint flags fall back cleanly to host implementation`() {
        val canvas = FakeCanvas()
        val paint = FakeTextPaint().apply { fakeLetterSpacing = 0.2f }
        val optimizer = HostChronosCanvasOptimizer()
        val f = fieldsOf(paint, canvas)
        assertNull(optimizer.measureText("前方高能", f))
        assertFalse(optimizer.drawText("前方高能", 0f, 0f, false, f))
    }
}
