// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.graphics.withSave
import java.lang.ref.WeakReference
import kotlin.math.ceil
import kotlin.math.min

/**
 * 优化宿主 `com.bilibili.cron.Canvas` 的弹幕/字幕文本测量与绘制路径（零画质/零排版偏差）：
 *
 * 宿主原生实现存在三个叠加热点（`CRON.DFM_WORKER` 约 47% CPU 耗时于此）：
 * 1. 每条弹幕在 `measureH` / `rasterizeH` / `drawHorizontalText` 中反复交替测量 `REFERENCE_CHARACTER`
 *    与弹幕正文，单槽 `this.staticLayout` 缓存命中率几乎为 0，且 `setPaint` 还会清空该单槽；
 * 2. 每次 `measureTextImpl` 未命中时均构造两次完整 `StaticLayout`（先用 `maxWidth` 量宽再丢弃重建）；
 * 3. 单行纯 ASCII / 基础中文弹幕完全不需要走 `StaticLayout` + `PrecomputedText` + `LineBreaker` 重路径。
 *
 * 本优化在线程局部无锁环境中提供：
 * - 单行标准 ASCII / 基础 CJK 文本的零 `StaticLayout` 快速测量与直接 `Canvas.drawText` 绘制，
 *   垂直基线与行高按 `(typeface, textSize, fakeBold, scriptBucket)` 用真实 `StaticLayout` 一次性标定，
 *   保持与 Android `fallbackLineSpacing` 完全一致；
 * - 256 项线程局部 LRU 缓存（按字号、字体、粗体、最大宽度、对齐方式建键），在 `measureH -> rasterizeH ->
 *   strokeText -> fillText` 及重复弹幕间零重建复用，不受 `setPaint` 清单槽影响；
 * - 复杂/多行/Emoji/换行文本走 `StaticLayout` 回退路径并消除可省略的二次重建，
 *   同时消除 `drawTextDirectly` 每次调用的 `Matrix.preScale + mapPoints` JNI 与 `ThreadLocalUtils` 闭包分配。
 */
internal class HostChronosCanvasOptimizer(
    private val textMeasurer: (TextPaint, String) -> Float = { paint, text -> paint.measureText(text) },
    private val fakeBoldReader: (TextPaint) -> Boolean = { it.isFakeBoldText },
    private val layoutBackend: LayoutBackend = DefaultStaticLayoutBackend,
    private val directTextDrawer: (Canvas, String, Float, Float, TextPaint) -> Unit =
        { canvas, text, x, y, paint -> canvas.drawText(text, x, y, paint) },
    private val rectWriter: (Rect, Int, Int, Int, Int) -> Unit = { rect, left, top, right, bottom ->
        rect.set(left, top, right, bottom)
    },
    private val drawMatrixApplier: (Canvas, Matrix, Matrix, Float, Float, Float, Float) -> Unit =
        ::applyDefaultDrawMatrix,
    private val onFirstFastMeasure: (() -> Unit)? = null,
    private val onFirstFastDraw: (() -> Unit)? = null
) {
    internal data class LayoutMetrics(
        val width: Int,
        val height: Int,
        val baseline: Int,
        val lineCount: Int,
        val maxLineWidth: Int
    ) {
        val descent: Int get() = height - baseline
    }

    internal data class BuiltLayout(
        val token: Any,
        val metrics: LayoutMetrics
    )

    internal interface LayoutBackend {
        fun build(text: String, paint: TextPaint, width: Int, alignment: Layout.Alignment): BuiltLayout
        fun draw(token: Any, canvas: Canvas)
    }

    internal data class CanvasFields(
        val bitmap: Any?,
        val canvas: Canvas,
        val paint: TextPaint,
        val matrix: Matrix,
        val clipPath: Path?,
        val maxWidth: Float,
        val alignment: Layout.Alignment,
        val fillColor: Int,
        val strokeColor: Int
    )

    internal enum class ScriptBucket(val calibrationText: String) {
        ASCII_ONLY("Ag"),
        CJK_ONLY("弹"),
        CJK_AND_ASCII("弹Ag")
    }

    private data class VerticalMetrics(
        val baseline: Int,
        val descent: Int
    )

    private class MetricKey(
        val typeface: Typeface?,
        val textSizeBits: Int,
        val fakeBold: Boolean,
        val bucket: ScriptBucket
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is MetricKey) return false
            return textSizeBits == other.textSizeBits &&
                fakeBold == other.fakeBold &&
                bucket == other.bucket &&
                (typeface === other.typeface || typeface == other.typeface)
        }

        override fun hashCode(): Int {
            var h = textSizeBits
            h = 31 * h + if (fakeBold) 1231 else 1237
            h = 31 * h + bucket.ordinal
            h = 31 * h + (typeface?.hashCode() ?: 0)
            return h
        }
    }

    private class TextCacheKey(
        val text: String,
        val typeface: Typeface?,
        val textSizeBits: Int,
        val fakeBold: Boolean,
        val effectiveMaxWidth: Int,
        val alignmentOrdinal: Int
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is TextCacheKey) return false
            return textSizeBits == other.textSizeBits &&
                fakeBold == other.fakeBold &&
                effectiveMaxWidth == other.effectiveMaxWidth &&
                alignmentOrdinal == other.alignmentOrdinal &&
                text == other.text &&
                (typeface === other.typeface || typeface == other.typeface)
        }

        override fun hashCode(): Int {
            var h = text.hashCode()
            h = 31 * h + textSizeBits
            h = 31 * h + if (fakeBold) 1231 else 1237
            h = 31 * h + effectiveMaxWidth
            h = 31 * h + alignmentOrdinal
            h = 31 * h + (typeface?.hashCode() ?: 0)
            return h
        }
    }

    private class CachedTextEntry(
        val isDirectSingleLine: Boolean,
        val advance: Float,
        val ceilWidth: Int,
        val baseline: Int,
        val descent: Int,
        var layoutToken: Any? = null,
        var layoutPaintRef: WeakReference<TextPaint>? = null
    )

    private class ThreadState {
        val rect = Rect()
        val matrix = Matrix()
        val path = Path()
        val verticalMetrics = LinkedHashMap<MetricKey, VerticalMetrics>(16, 0.75f, true)
        val textEntries = object : LinkedHashMap<TextCacheKey, CachedTextEntry>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TextCacheKey, CachedTextEntry>?): Boolean =
                size > MAX_TEXT_CACHE_ENTRIES
        }
    }

    private val threadState = ThreadLocal<ThreadState>()
    @Volatile private var reportedFastMeasure = false
    @Volatile private var reportedFastDraw = false

    private fun state(): ThreadState = threadState.get() ?: ThreadState().also { threadState.set(it) }

    /**
     * 替代 `com.bilibili.cron.Canvas.measureText(String)`。
     * 返回 null 表示交回宿主原实现（例如空串或异常 paint 变形参数）。
     */
    fun measureText(rawText: String?, fields: CanvasFields): Rect? {
        if (rawText == null) return null
        val text = trimTrailingNewline(rawText)
        if (text.isEmpty() || !isPaintCompatible(fields.paint)) return null

        val st = state()
        val effectiveMaxWidth = resolveEffectiveMaxWidth(fields.maxWidth)
        val entry = resolveOrComputeEntry(st, text, fields.paint, fields.maxWidth, effectiveMaxWidth, fields.alignment)
        rectWriter(st.rect, 0, entry.baseline, entry.ceilWidth, -entry.descent)
        if (!reportedFastMeasure) {
            reportedFastMeasure = true
            onFirstFastMeasure?.invoke()
        }
        return st.rect
    }

    /**
     * 替代 `com.bilibili.cron.Canvas.drawText(String, float, float, boolean)`（API 26+ 直绘路径）。
     * 返回 true 表示本次绘制已由优化路径完成，调用方应跳过原方法；返回 false 表示交回宿主原实现。
     */
    fun drawText(
        rawText: String?,
        x: Float,
        y: Float,
        isStroke: Boolean,
        fields: CanvasFields
    ): Boolean {
        if (fields.bitmap == null) return true
        val paint = fields.paint
        if (isStroke && paint.strokeWidth == 0f) return true
        if (rawText == null) return false
        val text = trimTrailingNewline(rawText)
        if (text.isEmpty() || !isPaintCompatible(paint)) return false

        val st = state()
        val effectiveMaxWidth = resolveEffectiveMaxWidth(fields.maxWidth)
        val entry = resolveOrComputeEntry(st, text, paint, fields.maxWidth, effectiveMaxWidth, fields.alignment)

        val canvas = fields.canvas
        val canvasWidth = canvas.width
        val canvasHeight = canvas.height
        canvas.withSave {
            val clipPath = fields.clipPath
            if (clipPath != null) {
                st.path.reset()
                st.path.addPath(clipPath, fields.matrix)
                clipPath(st.path)
            }

            // 等价于宿主先用 preScale(1, -1, w/2, h/2) 映射 (x, y + baseline) 再 preTranslate(pt[0], -pt[1])：
            // pt'[0] = x, -pt'[1] = -(h - (y + baseline)) = y + baseline - h。
            val halfW = canvasWidth * 0.5f
            val halfH = canvasHeight * 0.5f
            val translateY = computeFlippedTranslateY(y, entry.baseline, canvasHeight)
            drawMatrixApplier(this, st.matrix, fields.matrix, x, translateY, halfW, halfH)

            paint.style = if (isStroke) Paint.Style.STROKE else Paint.Style.FILL
            paint.color = if (isStroke) fields.strokeColor else fields.fillColor

            if (entry.isDirectSingleLine) {
                val drawX = computeSingleLineDrawX(fields.alignment, entry.ceilWidth, entry.advance)
                directTextDrawer(this, text, drawX, entry.baseline.toFloat(), paint)
            } else {
                val token = ensureLayoutBoundToPaint(entry, text, paint, fields.maxWidth, effectiveMaxWidth, fields.alignment)
                layoutBackend.draw(token, this)
            }
        }

        if (!reportedFastDraw) {
            reportedFastDraw = true
            onFirstFastDraw?.invoke()
        }
        return true
    }

    internal fun currentThreadCacheSize(): Int = threadState.get()?.textEntries?.size ?: 0

    internal fun currentThreadMetricCacheSize(): Int = threadState.get()?.verticalMetrics?.size ?: 0

    private fun resolveOrComputeEntry(
        st: ThreadState,
        text: String,
        paint: TextPaint,
        rawMaxWidth: Float,
        effectiveMaxWidth: Int,
        alignment: Layout.Alignment
    ): CachedTextEntry {
        val textSizeBits = java.lang.Float.floatToIntBits(paint.textSize)
        val typeface = paint.typeface
        val fakeBold = fakeBoldReader(paint)
        val key = TextCacheKey(
            text = text,
            typeface = typeface,
            textSizeBits = textSizeBits,
            fakeBold = fakeBold,
            effectiveMaxWidth = effectiveMaxWidth,
            alignmentOrdinal = alignment.ordinal
        )
        st.textEntries[key]?.let { return it }

        val bucket = classifySimpleSingleLineScript(text)
        if (bucket != null) {
            val advance = textMeasurer(paint, text)
            if (advance.isFinite() && advance >= 0f) {
                val ceilWidth = ceil(advance.toDouble()).toInt()
                if (rawMaxWidth <= 0f || ceilWidth <= effectiveMaxWidth) {
                    val metrics = resolveVerticalMetrics(st, paint, typeface, textSizeBits, fakeBold, bucket)
                    val entry = CachedTextEntry(
                        isDirectSingleLine = true,
                        advance = advance,
                        ceilWidth = ceilWidth,
                        baseline = metrics.baseline,
                        descent = metrics.descent
                    )
                    st.textEntries[key] = entry
                    return entry
                }
            }
        }

        val built = buildTightStaticLayout(text, paint, effectiveMaxWidth, alignment)
        val entry = CachedTextEntry(
            isDirectSingleLine = false,
            advance = built.metrics.maxLineWidth.toFloat(),
            ceilWidth = built.metrics.maxLineWidth,
            baseline = built.metrics.baseline,
            descent = built.metrics.descent,
            layoutToken = built.token,
            layoutPaintRef = WeakReference(paint)
        )
        st.textEntries[key] = entry
        return entry
    }

    private fun resolveVerticalMetrics(
        st: ThreadState,
        paint: TextPaint,
        typeface: Typeface?,
        textSizeBits: Int,
        fakeBold: Boolean,
        bucket: ScriptBucket
    ): VerticalMetrics {
        val key = MetricKey(typeface, textSizeBits, fakeBold, bucket)
        st.verticalMetrics[key]?.let { return it }
        val built = layoutBackend.build(bucket.calibrationText, paint, Int.MAX_VALUE, Layout.Alignment.ALIGN_NORMAL)
        val result = VerticalMetrics(baseline = built.metrics.baseline, descent = built.metrics.descent)
        if (st.verticalMetrics.size >= MAX_METRIC_CACHE_ENTRIES) {
            val eldest = st.verticalMetrics.keys.firstOrNull()
            if (eldest != null) st.verticalMetrics.remove(eldest)
        }
        st.verticalMetrics[key] = result
        return result
    }

    private fun ensureLayoutBoundToPaint(
        entry: CachedTextEntry,
        text: String,
        paint: TextPaint,
        rawMaxWidth: Float,
        effectiveMaxWidth: Int,
        alignment: Layout.Alignment
    ): Any {
        val existing = entry.layoutToken
        if (existing != null && entry.layoutPaintRef?.get() === paint) {
            return existing
        }
        val targetWidth = if (rawMaxWidth <= 0f || entry.ceilWidth <= effectiveMaxWidth) {
            entry.ceilWidth
        } else {
            effectiveMaxWidth
        }
        val rebuilt = layoutBackend.build(text, paint, targetWidth, alignment)
        entry.layoutToken = rebuilt.token
        entry.layoutPaintRef = WeakReference(paint)
        return rebuilt.token
    }

    private fun buildTightStaticLayout(
        text: String,
        paint: TextPaint,
        initialWidth: Int,
        alignment: Layout.Alignment
    ): BuiltLayout {
        val first = layoutBackend.build(text, paint, initialWidth, alignment)
        if (!needsSecondStaticLayoutPass(alignment, initialWidth, first.metrics.maxLineWidth)) {
            return first
        }
        return layoutBackend.build(text, paint, first.metrics.maxLineWidth, alignment)
    }

    companion object {
        internal const val MAX_TEXT_CACHE_ENTRIES = 256
        private const val MAX_METRIC_CACHE_ENTRIES = 64
        internal const val MAX_FAST_SINGLE_LINE_LENGTH = 256

        private object DefaultStaticLayoutBackend : LayoutBackend {
            override fun build(
                text: String,
                paint: TextPaint,
                width: Int,
                alignment: Layout.Alignment
            ): BuiltLayout {
                val layout = StaticLayout.Builder
                    .obtain(text, 0, text.length, paint, width.coerceAtLeast(0))
                    .setAlignment(alignment)
                    .setLineSpacing(0f, 1.0f)
                    .build()
                val lineCount = layout.lineCount
                var maxLineWidth = 0
                for (i in 0 until lineCount) {
                    val lineW = ceil(layout.getLineWidth(i).toDouble()).toInt()
                    if (lineW > maxLineWidth) maxLineWidth = lineW
                }
                val baseline = if (lineCount > 0) layout.getLineBaseline(0) else 0
                return BuiltLayout(
                    token = layout,
                    metrics = LayoutMetrics(
                        width = layout.width,
                        height = layout.height,
                        baseline = baseline,
                        lineCount = lineCount,
                        maxLineWidth = maxLineWidth
                    )
                )
            }

            override fun draw(token: Any, canvas: Canvas) {
                (token as StaticLayout).draw(canvas)
            }
        }

        internal fun trimTrailingNewline(text: String): String {
            val last = text.length - 1
            return if (last >= 0 && text[last] == '\n') text.substring(0, last) else text
        }

        internal fun resolveEffectiveMaxWidth(maxWidth: Float): Int {
            if (!maxWidth.isFinite() || maxWidth <= 0f) return Int.MAX_VALUE
            return min(Int.MAX_VALUE.toFloat(), maxWidth).toInt()
        }

        /**
         * 判断字符串是否严格属于「无换行、无尾随空白、仅标准 ASCII 与基础 CJK 汉字/标点」的单行快路径集合。
         * 含 Emoji/代理对、RTL、组合音标、制表符、日韩假名/谚文或超长串时返回 null，交回 `StaticLayout` 缓存路径。
         */
        internal fun classifySimpleSingleLineScript(text: String): ScriptBucket? {
            val len = text.length
            if (len == 0 || len > MAX_FAST_SINGLE_LINE_LENGTH) return null
            val lastChar = text[len - 1]
            if (lastChar <= ' ' || lastChar == '\u3000') return null

            var hasAscii = false
            var hasCjk = false
            for (i in 0 until len) {
                val c = text[i]
                when {
                    c in '\u0020'..'\u007E' -> hasAscii = true
                    c in '\u4E00'..'\u9FFF' ||
                        c in '\u3000'..'\u303F' ||
                        c in '\uFF00'..'\uFFEF' -> hasCjk = true
                    else -> return null
                }
            }
            return when {
                hasAscii && hasCjk -> ScriptBucket.CJK_AND_ASCII
                hasCjk -> ScriptBucket.CJK_ONLY
                hasAscii -> ScriptBucket.ASCII_ONLY
                else -> null
            }
        }

        internal fun needsSecondStaticLayoutPass(
            alignment: Layout.Alignment,
            initialWidth: Int,
            maxLineWidth: Int
        ): Boolean = alignment != Layout.Alignment.ALIGN_NORMAL && maxLineWidth != initialWidth

        internal fun computeFlippedTranslateY(y: Float, baseline: Int, canvasHeight: Int): Float =
            y + baseline.toFloat() - canvasHeight.toFloat()

        internal fun computeSingleLineDrawX(
            alignment: Layout.Alignment,
            ceilWidth: Int,
            advance: Float
        ): Float = when (alignment) {
            Layout.Alignment.ALIGN_OPPOSITE -> (ceilWidth.toFloat() - advance).coerceAtLeast(0f)
            Layout.Alignment.ALIGN_NORMAL,
            Layout.Alignment.ALIGN_CENTER -> 0f
        }

        private fun applyDefaultDrawMatrix(
            canvas: Canvas,
            scratchMatrix: Matrix,
            sourceMatrix: Matrix,
            tx: Float,
            ty: Float,
            halfW: Float,
            halfH: Float
        ) {
            scratchMatrix.reset()
            scratchMatrix.set(sourceMatrix)
            scratchMatrix.preTranslate(tx, ty)
            scratchMatrix.preScale(1.0f, -1.0f, halfW, halfH)
            canvas.setMatrix(scratchMatrix)
        }

        private fun isPaintCompatible(paint: TextPaint): Boolean =
            paint.textScaleX == 1.0f &&
                paint.textSkewX == 0.0f &&
                paint.letterSpacing == 0.0f &&
                paint.textAlign == Paint.Align.LEFT
    }
}
