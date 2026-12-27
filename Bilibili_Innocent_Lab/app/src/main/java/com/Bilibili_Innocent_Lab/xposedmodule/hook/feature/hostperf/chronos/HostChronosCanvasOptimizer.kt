// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf.chronos

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.graphics.withSave
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil
import kotlin.math.min

/**
 * 优化宿主 `com.bilibili.cron.Canvas` 的弹幕/字幕文本测量与绘制路径：
 *
 * - 每次 `measureText` 均返回独立 [Rect]，根除共享可变 `ThreadLocal` 对象的别名覆写；
 * - 仅在纯 ASCII / 基础安全 CJK（排除组合调号、Emoji 码位、半角假名与谚文）且使用系统标准字体时
 *   启用单行零 `StaticLayout` 测量与直绘，自定义精简字体自动走 `StaticLayout` 缓存路径，保证回退行高精确；
 * - 复杂/多行/RTL/自定义字体路径完整保留紧致 Pass 2（RTL + `ALIGN_NORMAL` 强制执行 Pass 2，避免右对齐至 `Int.MAX_VALUE`）；
 * - 缓存键覆盖 `typeface`、`textSize`、`fakeBold`、排版 `flags`、`hinting`、`textLocales`、
 *   `effectiveMaxWidth`、`alignment`，并对 `fontVariationSettings`/`fontFeatureSettings`/下划线/删除线/
 *   `shader`/`shadowLayer` 等非常规属性保守回退宿主原实现；
 * - `StaticLayout` 仅使用内部隔离的轻量 `TextPaint` 副本构建，不强引宿主 `Canvas.paint` / `Shader` /
 *   `View` / `Context`，且支持 `ChronosView.release()` 触发跨线程惰性缓存代次清空。
 */
internal class HostChronosCanvasOptimizer(
    private val textMeasurer: (TextPaint, String) -> Float = { paint, text -> paint.measureText(text) },
    private val paintInspector: PaintInspector = DefaultPaintInspector,
    private val layoutBackend: LayoutBackend = DefaultStaticLayoutBackend,
    private val directTextDrawer: (Canvas, String, Float, Float, TextPaint) -> Unit =
        { canvas, text, x, y, paint -> canvas.drawText(text, x, y, paint) },
    private val rectFactory: (Int, Int, Int, Int) -> Rect = { left, top, right, bottom ->
        Rect(left, top, right, bottom)
    },
    private val drawMatrixApplier: (Canvas, Matrix, Matrix, Float, Float, Float, Float) -> Unit =
        ::applyDefaultDrawMatrix,
    private val onFirstObserved: (() -> Unit)? = null,
    private val onFirstFastMeasure: (() -> Unit)? = null,
    private val onFirstFastDraw: (() -> Unit)? = null
) {
    internal interface PaintInspector {
        fun isCompatible(paint: TextPaint): Boolean
        fun isFakeBold(paint: TextPaint): Boolean
        fun isSystemDefaultTypeface(typeface: Typeface?): Boolean
        fun layoutFlags(paint: TextPaint): Int
        fun hinting(paint: TextPaint): Int
        fun localesTag(paint: TextPaint): String
    }

    internal data class LayoutMetrics(
        val width: Int,
        val height: Int,
        val baseline: Int,
        val lineCount: Int,
        val maxLineWidth: Int,
        val isAllLtr: Boolean = true
    ) {
        val descent: Int get() = height - baseline
    }

    internal data class BuiltLayout(
        val token: Any,
        val metrics: LayoutMetrics
    )

    internal interface LayoutBackend {
        fun build(text: String, paint: TextPaint, width: Int, alignment: Layout.Alignment): BuiltLayout
        fun draw(token: Any, canvas: Canvas, style: Paint.Style, color: Int, strokePaint: TextPaint)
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
        val layoutFlags: Int,
        val hinting: Int,
        val localesTag: String,
        val bucket: ScriptBucket
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is MetricKey) return false
            return textSizeBits == other.textSizeBits &&
                fakeBold == other.fakeBold &&
                layoutFlags == other.layoutFlags &&
                hinting == other.hinting &&
                bucket == other.bucket &&
                localesTag == other.localesTag &&
                (typeface === other.typeface || typeface == other.typeface)
        }

        override fun hashCode(): Int {
            var h = textSizeBits
            h = 31 * h + if (fakeBold) 1231 else 1237
            h = 31 * h + layoutFlags
            h = 31 * h + hinting
            h = 31 * h + bucket.ordinal
            h = 31 * h + localesTag.hashCode()
            h = 31 * h + (typeface?.hashCode() ?: 0)
            return h
        }
    }

    private class TextCacheKey(
        val text: String,
        val typeface: Typeface?,
        val textSizeBits: Int,
        val fakeBold: Boolean,
        val layoutFlags: Int,
        val hinting: Int,
        val localesTag: String,
        val effectiveMaxWidth: Int,
        val alignmentOrdinal: Int
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is TextCacheKey) return false
            return textSizeBits == other.textSizeBits &&
                fakeBold == other.fakeBold &&
                layoutFlags == other.layoutFlags &&
                hinting == other.hinting &&
                effectiveMaxWidth == other.effectiveMaxWidth &&
                alignmentOrdinal == other.alignmentOrdinal &&
                text == other.text &&
                localesTag == other.localesTag &&
                (typeface === other.typeface || typeface == other.typeface)
        }

        override fun hashCode(): Int {
            var h = text.hashCode()
            h = 31 * h + textSizeBits
            h = 31 * h + if (fakeBold) 1231 else 1237
            h = 31 * h + layoutFlags
            h = 31 * h + hinting
            h = 31 * h + effectiveMaxWidth
            h = 31 * h + alignmentOrdinal
            h = 31 * h + localesTag.hashCode()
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
        val layoutWidth: Int = ceilWidth
    )

    private class ThreadState(var generation: Long) {
        val matrix = Matrix()
        val path = Path()
        val verticalMetrics = LinkedHashMap<MetricKey, VerticalMetrics>(16, 0.75f, true)
        val textEntries = object : LinkedHashMap<TextCacheKey, CachedTextEntry>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TextCacheKey, CachedTextEntry>?): Boolean =
                size > MAX_TEXT_CACHE_ENTRIES
        }
        val layoutTokens = object : LinkedHashMap<TextCacheKey, Any>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TextCacheKey, Any>?): Boolean =
                size > MAX_LAYOUT_CACHE_ENTRIES
        }

        fun clearCaches(newGeneration: Long) {
            generation = newGeneration
            verticalMetrics.clear()
            textEntries.clear()
            layoutTokens.clear()
        }
    }

    private val threadState = ThreadLocal<ThreadState>()
    private val cacheGeneration = AtomicLong(0L)
    private val reportedObserved = AtomicBoolean(false)
    private val reportedFastMeasure = AtomicBoolean(false)
    private val reportedFastDraw = AtomicBoolean(false)

    private fun state(): ThreadState {
        val currentGen = cacheGeneration.get()
        val existing = threadState.get()
        if (existing != null) {
            if (existing.generation != currentGen) {
                existing.clearCaches(currentGen)
            }
            return existing
        }
        return ThreadState(currentGen).also { threadState.set(it) }
    }

    /** 跨线程触发缓存惰性清空（例如 `ChronosView.release()` 后释放自定义字体与 `StaticLayout` 缓存）。 */
    fun invalidateCaches() {
        cacheGeneration.incrementAndGet()
    }

    /** 主动清理当前线程的 `ThreadLocal` 槽位（供测试或工作线程退出时使用）。 */
    fun clearCurrentThreadState() {
        threadState.remove()
    }

    /**
     * 替代 `com.bilibili.cron.Canvas.measureText(String)`。
     * 返回 null 表示交回宿主原实现（例如空串或非常规 paint 变形/着色属性）。
     */
    fun measureText(rawText: String?, fields: CanvasFields): Rect? {
        markObserved()
        if (rawText == null) return null
        val text = trimTrailingNewline(rawText)
        if (text.isEmpty() || !paintInspector.isCompatible(fields.paint)) return null

        val st = state()
        val effectiveMaxWidth = resolveEffectiveMaxWidth(fields.maxWidth)
        val key = buildCacheKey(text, fields.paint, effectiveMaxWidth, fields.alignment)
        val entry = resolveOrComputeEntry(st, key, text, fields.paint, fields.maxWidth, effectiveMaxWidth, fields.alignment)
        val rect = rectFactory(0, entry.baseline, entry.ceilWidth, -entry.descent)
        if (reportedFastMeasure.compareAndSet(false, true)) {
            onFirstFastMeasure?.let { cb ->
                HostThreadGuard.run("host.chronos.canvas.first_measure") { cb() }
            }
        }
        return rect
    }

    /**
     * 替代 `com.bilibili.cron.Canvas.drawText(String, float, float, boolean)`。
     * 返回 true 表示本次绘制已由优化路径完成，调用方应跳过原方法；返回 false 表示交回宿主原实现。
     */
    fun drawText(
        rawText: String?,
        x: Float,
        y: Float,
        isStroke: Boolean,
        fields: CanvasFields
    ): Boolean {
        markObserved()
        if (fields.bitmap == null) return true
        val paint = fields.paint
        if (isStroke && paint.strokeWidth == 0f) return true
        if (rawText == null) return false
        val text = trimTrailingNewline(rawText)
        if (text.isEmpty() || !paintInspector.isCompatible(paint)) return false

        val st = state()
        val effectiveMaxWidth = resolveEffectiveMaxWidth(fields.maxWidth)
        val key = buildCacheKey(text, paint, effectiveMaxWidth, fields.alignment)
        val entry = resolveOrComputeEntry(st, key, text, paint, fields.maxWidth, effectiveMaxWidth, fields.alignment)

        val canvas = fields.canvas
        val canvasWidth = canvas.width
        val canvasHeight = canvas.height
        val style = if (isStroke) Paint.Style.STROKE else Paint.Style.FILL
        val color = if (isStroke) fields.strokeColor else fields.fillColor

        canvas.withSave {
            val clipPath = fields.clipPath
            if (clipPath != null) {
                st.path.reset()
                st.path.addPath(clipPath, fields.matrix)
                clipPath(st.path)
            }

            val halfW = canvasWidth * 0.5f
            val halfH = canvasHeight * 0.5f
            val translateY = computeFlippedTranslateY(y, entry.baseline, canvasHeight)
            drawMatrixApplier(this, st.matrix, fields.matrix, x, translateY, halfW, halfH)

            paint.style = style
            paint.color = color

            if (entry.isDirectSingleLine) {
                val drawX = computeSingleLineDrawX(fields.alignment, entry.ceilWidth, entry.advance)
                directTextDrawer(this, text, drawX, entry.baseline.toFloat(), paint)
            } else {
                val token = st.layoutTokens[key] ?: layoutBackend.build(
                    text,
                    paint,
                    entry.layoutWidth,
                    fields.alignment
                ).token.also { builtToken ->
                    st.layoutTokens[key] = builtToken
                }
                layoutBackend.draw(token, this, style, color, paint)
            }
        }

        if (reportedFastDraw.compareAndSet(false, true)) {
            onFirstFastDraw?.let { cb ->
                HostThreadGuard.run("host.chronos.canvas.first_draw") { cb() }
            }
        }
        return true
    }

    internal fun currentThreadCacheSize(): Int = threadState.get()?.textEntries?.size ?: 0

    internal fun currentThreadLayoutCacheSize(): Int = threadState.get()?.layoutTokens?.size ?: 0

    internal fun currentThreadMetricCacheSize(): Int = threadState.get()?.verticalMetrics?.size ?: 0

    private fun markObserved() {
        if (reportedObserved.compareAndSet(false, true)) {
            onFirstObserved?.let { cb ->
                HostThreadGuard.run("host.chronos.canvas.observed") { cb() }
            }
        }
    }

    private fun buildCacheKey(
        text: String,
        paint: TextPaint,
        effectiveMaxWidth: Int,
        alignment: Layout.Alignment
    ): TextCacheKey = TextCacheKey(
        text = text,
        typeface = paint.typeface,
        textSizeBits = java.lang.Float.floatToIntBits(paint.textSize),
        fakeBold = paintInspector.isFakeBold(paint),
        layoutFlags = paintInspector.layoutFlags(paint),
        hinting = paintInspector.hinting(paint),
        localesTag = paintInspector.localesTag(paint),
        effectiveMaxWidth = effectiveMaxWidth,
        alignmentOrdinal = alignment.ordinal
    )

    private fun resolveOrComputeEntry(
        st: ThreadState,
        key: TextCacheKey,
        text: String,
        paint: TextPaint,
        rawMaxWidth: Float,
        effectiveMaxWidth: Int,
        alignment: Layout.Alignment
    ): CachedTextEntry {
        st.textEntries[key]?.let { return it }

        // 仅系统标准字体允许走单字标定的直绘快路径；自定义精简字体走 StaticLayout 缓存，防止生僻字回退行高被裁切
        val bucket = if (paintInspector.isSystemDefaultTypeface(key.typeface)) {
            classifySimpleSingleLineScript(text)
        } else {
            null
        }
        if (bucket != null) {
            val advance = textMeasurer(paint, text)
            if (advance.isFinite() && advance >= 0f) {
                val ceilWidth = ceil(advance.toDouble()).toInt()
                if (rawMaxWidth <= 0f || ceilWidth <= effectiveMaxWidth) {
                    val metrics = resolveVerticalMetrics(st, paint, key, bucket)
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
            layoutWidth = built.metrics.width
        )
        st.textEntries[key] = entry
        st.layoutTokens[key] = built.token
        return entry
    }

    private fun resolveVerticalMetrics(
        st: ThreadState,
        paint: TextPaint,
        cacheKey: TextCacheKey,
        bucket: ScriptBucket
    ): VerticalMetrics {
        val metricKey = MetricKey(
            typeface = cacheKey.typeface,
            textSizeBits = cacheKey.textSizeBits,
            fakeBold = cacheKey.fakeBold,
            layoutFlags = cacheKey.layoutFlags,
            hinting = cacheKey.hinting,
            localesTag = cacheKey.localesTag,
            bucket = bucket
        )
        st.verticalMetrics[metricKey]?.let { return it }
        val built = layoutBackend.build(bucket.calibrationText, paint, Int.MAX_VALUE, Layout.Alignment.ALIGN_NORMAL)
        val result = VerticalMetrics(baseline = built.metrics.baseline, descent = built.metrics.descent)
        if (st.verticalMetrics.size >= MAX_METRIC_CACHE_ENTRIES) {
            val eldest = st.verticalMetrics.keys.firstOrNull()
            if (eldest != null) st.verticalMetrics.remove(eldest)
        }
        st.verticalMetrics[metricKey] = result
        return result
    }

    private fun buildTightStaticLayout(
        text: String,
        paint: TextPaint,
        initialWidth: Int,
        alignment: Layout.Alignment
    ): BuiltLayout {
        val first = layoutBackend.build(text, paint, initialWidth, alignment)
        val textAllLtr = first.metrics.isAllLtr && !containsRtlOrBidiChar(text)
        if (!needsSecondStaticLayoutPass(alignment, initialWidth, first.metrics.maxLineWidth, textAllLtr)) {
            return first
        }
        return layoutBackend.build(text, paint, first.metrics.maxLineWidth, alignment)
    }

    companion object {
        internal const val MAX_TEXT_CACHE_ENTRIES = 256
        internal const val MAX_LAYOUT_CACHE_ENTRIES = 64
        private const val MAX_METRIC_CACHE_ENTRIES = 64
        internal const val MAX_FAST_SINGLE_LINE_LENGTH = 256

        internal const val INCOMPATIBLE_PAINT_FLAGS =
            Paint.UNDERLINE_TEXT_FLAG or Paint.STRIKE_THRU_TEXT_FLAG

        internal const val LAYOUT_AFFECTING_FLAGS =
            Paint.SUBPIXEL_TEXT_FLAG or
                Paint.LINEAR_TEXT_FLAG or
                Paint.DEV_KERN_TEXT_FLAG or
                Paint.FAKE_BOLD_TEXT_FLAG or
                Paint.EMBEDDED_BITMAP_TEXT_FLAG

        private class IsolatedLayoutToken(
            val layout: StaticLayout,
            val isolatedPaint: TextPaint
        )

        private object DefaultPaintInspector : PaintInspector {
            override fun isCompatible(paint: TextPaint): Boolean {
                if (paint.textScaleX != 1.0f ||
                    paint.textSkewX != 0.0f ||
                    paint.letterSpacing != 0.0f ||
                    paint.textAlign != Paint.Align.LEFT
                ) {
                    return false
                }
                if ((paint.flags and INCOMPATIBLE_PAINT_FLAGS) != 0) return false
                if (!paint.fontFeatureSettings.isNullOrEmpty()) return false
                if (!paint.fontVariationSettings.isNullOrEmpty()) return false
                if (paint.shader != null || paint.maskFilter != null ||
                    paint.pathEffect != null || paint.colorFilter != null
                ) {
                    return false
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && paint.shadowLayerRadius > 0f) {
                    return false
                }
                return true
            }

            override fun isFakeBold(paint: TextPaint): Boolean = paint.isFakeBoldText

            override fun isSystemDefaultTypeface(typeface: Typeface?): Boolean =
                typeface == null ||
                    typeface === Typeface.DEFAULT ||
                    typeface === Typeface.DEFAULT_BOLD ||
                    typeface === Typeface.SANS_SERIF ||
                    typeface === Typeface.SERIF ||
                    typeface === Typeface.MONOSPACE

            override fun layoutFlags(paint: TextPaint): Int = paint.flags and LAYOUT_AFFECTING_FLAGS

            override fun hinting(paint: TextPaint): Int = paint.hinting

            override fun localesTag(paint: TextPaint): String = paint.textLocales.toLanguageTags()
        }

        private object DefaultStaticLayoutBackend : LayoutBackend {
            @SuppressLint("WrongConstant")
            override fun build(
                text: String,
                paint: TextPaint,
                width: Int,
                alignment: Layout.Alignment
            ): BuiltLayout {
                // 使用隔离的轻量 TextPaint 副本构造 StaticLayout，杜绝 Layout.mPaint 反向强引宿主 Canvas.paint/Shader
                val isolatedPaint = TextPaint().apply {
                    textSize = paint.textSize
                    typeface = paint.typeface
                    isFakeBoldText = paint.isFakeBoldText
                    flags = paint.flags and (LAYOUT_AFFECTING_FLAGS or Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
                    hinting = paint.hinting
                    textLocales = paint.textLocales
                }
                val layout = StaticLayout.Builder
                    .obtain(text, 0, text.length, isolatedPaint, width.coerceAtLeast(0))
                    .setAlignment(alignment)
                    .setLineSpacing(0f, 1.0f)
                    .build()
                val lineCount = layout.lineCount
                var maxLineWidth = 0
                var isAllLtr = true
                for (i in 0 until lineCount) {
                    val lineW = ceil(layout.getLineWidth(i).toDouble()).toInt()
                    if (lineW > maxLineWidth) maxLineWidth = lineW
                    if (layout.getParagraphDirection(i) != Layout.DIR_LEFT_TO_RIGHT) {
                        isAllLtr = false
                    }
                }
                val baseline = if (lineCount > 0) layout.getLineBaseline(0) else 0
                return BuiltLayout(
                    token = IsolatedLayoutToken(layout, isolatedPaint),
                    metrics = LayoutMetrics(
                        width = layout.width,
                        height = layout.height,
                        baseline = baseline,
                        lineCount = lineCount,
                        maxLineWidth = maxLineWidth,
                        isAllLtr = isAllLtr
                    )
                )
            }

            override fun draw(token: Any, canvas: Canvas, style: Paint.Style, color: Int, strokePaint: TextPaint) {
                val isolated = token as IsolatedLayoutToken
                val targetPaint = isolated.isolatedPaint
                targetPaint.style = style
                targetPaint.color = color
                targetPaint.isAntiAlias = strokePaint.isAntiAlias
                targetPaint.isDither = strokePaint.isDither
                if (style == Paint.Style.STROKE) {
                    targetPaint.strokeWidth = strokePaint.strokeWidth
                    targetPaint.strokeJoin = strokePaint.strokeJoin
                    targetPaint.strokeCap = strokePaint.strokeCap
                    targetPaint.strokeMiter = strokePaint.strokeMiter
                }
                isolated.layout.draw(canvas)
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
         * 判断字符串是否严格属于「无换行、无尾随空白、仅标准 ASCII 与安全基础 CJK 汉字/标点」的单行快路径集合。
         * 严格排除：Emoji/代理对、RTL/Bidi 控制符、组合音标/汉字调号（U+302A..302F）、Emoji 标点（U+3030/303D）、
         * 制表符、日文假名（含半角片假名 U+FF65..FF9F）、韩文谚文（含半角 U+FFA0..FFDC）或超长串。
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
                        c in '\u3000'..'\u3029' ||
                        c in '\uFF01'..'\uFF5E' -> hasCjk = true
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

        internal fun containsRtlOrBidiChar(text: String): Boolean {
            var i = 0
            val len = text.length
            while (i < len) {
                val c = text[i]
                if (c < '\u0590') {
                    i++
                    continue
                }
                val directionality = if (Character.isHighSurrogate(c) && i + 1 < len && Character.isLowSurrogate(text[i + 1])) {
                    val cp = Character.toCodePoint(c, text[i + 1])
                    i += 2
                    Character.getDirectionality(cp)
                } else {
                    i++
                    Character.getDirectionality(c)
                }
                when (directionality) {
                    Character.DIRECTIONALITY_RIGHT_TO_LEFT,
                    Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC,
                    Character.DIRECTIONALITY_RIGHT_TO_LEFT_EMBEDDING,
                    Character.DIRECTIONALITY_RIGHT_TO_LEFT_OVERRIDE,
                    Character.DIRECTIONALITY_RIGHT_TO_LEFT_ISOLATE,
                    Character.DIRECTIONALITY_FIRST_STRONG_ISOLATE -> return true
                }
            }
            return false
        }

        internal fun needsSecondStaticLayoutPass(
            alignment: Layout.Alignment,
            initialWidth: Int,
            maxLineWidth: Int,
            isAllLtr: Boolean = true
        ): Boolean = (alignment != Layout.Alignment.ALIGN_NORMAL || !isAllLtr) && maxLineWidth != initialWidth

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
    }
}
