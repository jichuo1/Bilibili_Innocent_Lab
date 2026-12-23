// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.meguviz

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.ui.interaction.ElasticInteractionController
import com.Bilibili_Innocent_Lab.xposedmodule.ui.skin.activity.SkinnedActivity
import com.Bilibili_Innocent_Lab.xposedmodule.ui.view.ExpandingSkinCard
import com.Bilibili_Innocent_Lab.xposedmodule.ui.view.MaterialSwitch
import com.lumen.coacervation.engine.model.LumenPalette
import com.lumen.coacervation.engine.widget.LumenSegmentScrubBar
import com.lumen.coacervation.engine.widget.LumenSlider
import com.lumen.coacervation.engine.widget.LumenSliderAppearance
import com.lumen.coacervation.engine.widget.LumenSliderOptions
import com.lumen.coacervation.engine.widget.LumenSliderRange
import com.lumen.coacervation.engine.widget.LumenSliderShape
import com.lumen.coacervation.engine.widget.LumenSliderSlideListener
import io.github.jichuo1.meguviz.android.extensions.textColor
import io.github.jichuo1.meguviz.android.extensions.toPx
import io.github.jichuo1.meguviz.ui.ComponentType
import io.github.jichuo1.meguviz.ui.ParentPolicy
import io.github.jichuo1.meguviz.ui.UiSession
import io.github.jichuo1.meguviz.ui.UiDsl
import io.github.jichuo1.meguviz.ui.ViewFactory
import io.github.jichuo1.meguviz.ui.ViewKey
import io.github.jichuo1.meguviz.ui.ViewRef
import io.github.jichuo1.meguviz.ui.android.AndroidUiBinding

internal typealias LinearSettingsScope = SettingsScope<LinearLayout, LinearLayout.LayoutParams>
internal typealias FrameSettingsScope = SettingsScope<FrameLayout, FrameLayout.LayoutParams>

/** Stateless factory descriptors can be shared. Views, contexts and keys are supplied by each mount. */
private class SettingsWidget<V : View>(clazz: Class<V>, val factory: ViewFactory<V>) {
    val type = ComponentType(clazz.name, clazz)
}

private val textWidget = SettingsWidget(TextView::class.java) { TextView(it.context) }
private val imageWidget = SettingsWidget(ImageView::class.java) { ImageView(it.context) }
private val spaceWidget = SettingsWidget(Space::class.java) { Space(it.context) }
private val viewWidget = SettingsWidget(View::class.java) { View(it.context) }
private val switchWidget = SettingsWidget(MaterialSwitch::class.java) { MaterialSwitch(it.context, null) }
private val scrubWidget = SettingsWidget(LumenSegmentScrubBar::class.java) { LumenSegmentScrubBar(it.context, null) }
private val lumenSliderWidget = SettingsWidget(LumenSlider::class.java) { LumenSlider(it.context) }
private val linearWidget = SettingsWidget(LinearLayout::class.java) { LinearLayout(it.context) }
private val expandingCardWidget = SettingsWidget(ExpandingSkinCard::class.java) { ExpandingSkinCard(it.context) }
private val frameWidget = SettingsWidget(FrameLayout::class.java) { FrameLayout(it.context) }
private val scrollWidget = SettingsWidget(NestedScrollView::class.java) { NestedScrollView(it.context) }

private object LinearPolicy : ParentPolicy<LinearLayout, LinearLayout.LayoutParams>
private object FramePolicy : ParentPolicy<FrameLayout, FrameLayout.LayoutParams>
private object ScrollPolicy : ParentPolicy<NestedScrollView, FrameLayout.LayoutParams>

/** BIL constructors and typed parent parameters; business and visual ownership stay in the app. */
@UiDsl
internal class SettingsScope<P : ViewGroup, LP : ViewGroup.LayoutParams>(
    private val session: UiSession,
    private val parent: P,
    private val policy: ParentPolicy<P, LP>,
    private val createParams: (Int, Int) -> LP
) {
    val context: Context get() = session.environment.context
    val Int.dp: Int get() = toPx(context)
    val Float.dp: Float get() = toPx(context)
    fun stringResource(id: Int, vararg arguments: Any): String =
        if (arguments.isEmpty()) context.getString(id) else context.getString(id, *arguments)
    fun colorResource(id: Int): Int = context.getColor(id)
    fun stateColorResource(id: Int): ColorStateList = context.getColorStateList(id)

    fun params(
        width: Int = ViewGroup.LayoutParams.WRAP_CONTENT,
        height: Int = ViewGroup.LayoutParams.WRAP_CONTENT,
        matchParent: Boolean = false,
        widthMatchParent: Boolean = false,
        heightMatchParent: Boolean = false,
        configure: LP.() -> Unit = {}
    ): LP = createParams(
        if (matchParent || widthMatchParent) ViewGroup.LayoutParams.MATCH_PARENT else width,
        if (matchParent || heightMatchParent) ViewGroup.LayoutParams.MATCH_PARENT else height
    ).apply(configure)

    private fun <V : View> createRef(key: String, lparams: LP, widget: SettingsWidget<V>, init: V.() -> Unit): ViewRef<V> =
        session.mount(parent, policy, ViewKey(key), widget.type, lparams, widget.factory, init)

    private fun <V : View> create(key: String, lparams: LP, widget: SettingsWidget<V>, init: V.() -> Unit): V =
        createRef(key, lparams, widget, init).get()

    private fun releaseFailed(ref: ViewRef<*>, failure: Throwable): Nothing {
        try { session.release(ref) } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
        throw failure
    }

    fun textView(key: String, lparams: LP = params(), init: TextView.() -> Unit = {}): TextView =
        create(key, lparams, textWidget, init)

    fun textViewAction(
        key: String,
        lparams: LP,
        init: TextView.() -> Unit,
        action: (ViewRef<TextView>, TextView) -> Unit
    ) {
        val ref = createRef(key, lparams, textWidget, init)
        try { session.click(ref) { action(ref, it) } }
        catch (failure: Throwable) { releaseFailed(ref, failure) }
    }

    fun imageView(key: String, lparams: LP = params(), init: ImageView.() -> Unit = {}): ImageView =
        create(key, lparams, imageWidget, init)

    fun space(key: String, lparams: LP = params(), init: Space.() -> Unit = {}): Space =
        create(key, lparams, spaceWidget, init)

    fun view(key: String, lparams: LP = params(), init: View.() -> Unit = {}): View =
        create(key, lparams, viewWidget, init)

    fun materialSwitch(key: String, lparams: LP = params(), init: MaterialSwitch.() -> Unit = {}): MaterialSwitch {
        val ref = createRef(key, lparams, switchWidget, init)
        val view = ref.get()
        session.onRelease(ref) { view.unbindModel() }
        try { view.finishModelBinding() } catch (failure: Throwable) { releaseFailed(ref, failure) }
        return view
    }

    fun logSegmentScrubBar(key: String, lparams: LP = params(), init: LumenSegmentScrubBar.() -> Unit = {}): LumenSegmentScrubBar =
        create(key, lparams, scrubWidget, init)

    fun lumenSlider(key: String, lparams: LP = params(), init: LumenSlider.() -> Unit = {}): LumenSlider {
        val ref = createRef(key, lparams, lumenSliderWidget, init)
        val view = ref.get()
        session.onRelease(ref) { view.dispose() }
        return view
    }

    fun linearLayout(key: String, lparams: LP = params(), init: LinearLayout.() -> Unit = {}, content: LinearSettingsScope.() -> Unit = {}): LinearLayout =
        linearContent(createRef(key, lparams, linearWidget, init), content)

    fun expandingCard(key: String, lparams: LP, init: ExpandingSkinCard.() -> Unit, content: LinearSettingsScope.() -> Unit): LinearLayout =
        linearContent(createRef(key, lparams, expandingCardWidget, init), content)

    private fun <V : LinearLayout> linearContent(ref: ViewRef<V>, content: LinearSettingsScope.() -> Unit): LinearLayout {
        val view: LinearLayout = ref.get()
        try {
            SettingsScope(session, view, LinearPolicy) { width, height -> LinearLayout.LayoutParams(width, height) }.content()
        } catch (failure: Throwable) { releaseFailed(ref, failure) }
        return view
    }

    fun frameLayout(key: String, lparams: LP = params(), init: FrameLayout.() -> Unit = {}, content: FrameSettingsScope.() -> Unit = {}): FrameLayout {
        val ref = createRef(key, lparams, frameWidget, init)
        val view = ref.get()
        try {
            SettingsScope(session, view, FramePolicy) { width, height -> FrameLayout.LayoutParams(width, height) }.content()
        } catch (failure: Throwable) { releaseFailed(ref, failure) }
        return view
    }

    fun nestedScrollView(key: String, lparams: LP = params(), init: NestedScrollView.() -> Unit = {}, content: SettingsScope<NestedScrollView, FrameLayout.LayoutParams>.() -> Unit = {}): NestedScrollView {
        val ref = createRef(key, lparams, scrollWidget, init)
        val view = ref.get()
        try {
            SettingsScope(session, view, ScrollPolicy) { width, height -> FrameLayout.LayoutParams(width, height) }.content()
        } catch (failure: Throwable) { releaseFailed(ref, failure) }
        return view
    }

    fun component(content: SettingsScope<P, LP>.() -> Unit) = content()
}

/** 声明式说明文本行，复用设置页 12sp 次级文字与 6f 行距排版。 */
internal fun LinearSettingsScope.tipText(
    key: String,
    text: CharSequence,
    lparams: LinearLayout.LayoutParams = params(widthMatchParent = true),
    init: TextView.() -> Unit = {}
): TextView = textView(key = key, lparams = lparams) {
    alpha = 0.6f
    setLineSpacing(6f, 1f)
    this.text = text
    textColor = colorResource(R.color.colorTextDark)
    textSize = 12f
    init()
}

/** 声明式开关行及其可选说明文本，消除 `*Sections.kt` 重复样板。 */
internal fun LinearSettingsScope.switchRow(
    key: String,
    title: CharSequence,
    summary: CharSequence? = null,
    lparams: LinearLayout.LayoutParams = params(widthMatchParent = true) {
        topMargin = 12.dp
        bottomMargin = 5.dp
    },
    summaryTopMarginDp: Int = 0,
    onTip: (TextView) -> Unit = {},
    bind: MaterialSwitch.() -> Unit
): MaterialSwitch {
    val toggle = materialSwitch(key = key, lparams = lparams) {
        text = title
        isAllCaps = false
        textColor = colorResource(R.color.colorTextGray)
        textSize = 15f
        bind()
    }
    if (summary != null) {
        tipText(
            key = "$key:tip",
            text = summary,
            lparams = params(widthMatchParent = true) {
                if (summaryTopMarginDp != 0) topMargin = summaryTopMarginDp.dp
            },
            init = onTip
        )
    }
    return toggle
}

/** 声明式可点操作行（带可选副标题与点击事件）。 */
internal fun LinearSettingsScope.actionRow(
    key: String,
    title: CharSequence,
    summary: CharSequence? = null,
    lparams: LinearLayout.LayoutParams = params(widthMatchParent = true) {
        topMargin = 12.dp
    },
    backgroundDrawable: Drawable? = null,
    init: TextView.() -> Unit = {},
    onClick: (View) -> Unit
): TextView = textView(key = key, lparams = lparams) {
    text = if (summary.isNullOrEmpty()) title else "$title\n$summary"
    textColor = colorResource(R.color.colorTextGray)
    textSize = 15f
    setPadding(12.dp, 10.dp, 12.dp, 10.dp)
    if (backgroundDrawable != null) background = backgroundDrawable
    isClickable = true
    isFocusable = true
    init()
    setOnClickListener(onClick)
}

/** 声明式双行摘要可点行与下方辅助说明行。 */
internal fun LinearSettingsScope.summaryRow(
    key: String,
    title: CharSequence,
    summary: CharSequence,
    helperText: CharSequence? = null,
    lparams: LinearLayout.LayoutParams = params(widthMatchParent = true) {
        topMargin = 12.dp
    },
    backgroundDrawable: Drawable? = null,
    helperInit: TextView.() -> Unit = {},
    init: TextView.() -> Unit = {},
    onClick: (View) -> Unit
): TextView {
    val view = actionRow(
        key = key,
        title = title,
        summary = summary,
        lparams = lparams,
        backgroundDrawable = backgroundDrawable,
        init = {
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(5f, 1f)
            init()
        },
        onClick = onClick
    )
    if (!helperText.isNullOrEmpty()) {
        tipText(key = "$key:tip", text = helperText, init = helperInit)
    }
    return view
}

/** 声明式分段滑动选择器行（可选标题、协作弹性防抢占 scrub bar 与下方档位说明）。 */
internal fun LinearSettingsScope.segmentScrubRow(
    key: String,
    label: CharSequence? = null,
    description: CharSequence? = null,
    descriptionInit: TextView.() -> Unit = {},
    init: LumenSegmentScrubBar.() -> Unit
): LumenSegmentScrubBar {
    if (!label.isNullOrEmpty()) {
        textView(
            key = "$key:label",
            lparams = params(widthMatchParent = true) {
                topMargin = 12.dp
                bottomMargin = 6.dp
            }
        ) {
            alpha = 0.85f
            isSingleLine = true
            text = label
            textColor = colorResource(R.color.colorTextGray)
            textSize = 13f
        }
    }
    val bar = logSegmentScrubBar(key = key, lparams = params(widthMatchParent = true)) {
        tag = ElasticInteractionController.COOPERATIVE_TAG
        onVisualMovement = { changed ->
            (context as? SkinnedActivity)?.notifyPreparedSkinSurfaceTransformChanged(changed)
        }
        init()
    }
    if (!description.isNullOrEmpty()) {
        tipText(
            key = "$key:desc",
            text = description,
            lparams = params(widthMatchParent = true) {
                topMargin = 6.dp
            },
            init = descriptionInit
        )
    }
    return bar
}

/** 声明式滑块行（标题、柔光/Liquid 连续胶囊滑块与可选数值变化/提交回调）。 */
internal fun LinearSettingsScope.sliderRow(
    key: String,
    title: CharSequence,
    from: Float = 0f,
    to: Float,
    value: Float,
    options: LumenSliderOptions = LumenSliderOptions(
        shape = LumenSliderShape.CAPSULE,
        showTicks = false
    ),
    lparams: LinearLayout.LayoutParams = params(widthMatchParent = true) {
        topMargin = 12.dp
    },
    sliderInit: LumenSlider.() -> Unit = {},
    onValueChanged: (LumenSlider, Float, Boolean) -> Unit = { _, _, _ -> },
    onValueCommitted: (LumenSlider, Float) -> Unit = { _, _ -> }
): LumenSlider {
    textView(
        key = "$key:title",
        lparams = params(widthMatchParent = true) {
            bottomMargin = 4.dp
        }
    ) {
        text = title
        textColor = colorResource(R.color.colorTextGray)
        textSize = 14f
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
    }
    return lumenSlider(key = key, lparams = lparams) {
        val range = LumenSliderRange(from = from, to = to, step = 0f)
        val clamped = value.coerceIn(from, to)
        contentDescription = title
        val skinned = context as? SkinnedActivity
        if (skinned != null) {
            skinned.configurePreparedSkinSlider(this, range, clamped, options)
        } else {
            val accent = colorResource(R.color.colorPrimaryAccent)
            val surface = colorResource(R.color.colorThemeBackground)
            configure(
                range = range,
                palette = LumenPalette(
                    primary = accent,
                    onPrimary = Color.WHITE,
                    secondary = accent,
                    tertiary = accent,
                    surface = surface,
                    background = surface,
                    surfaceVariant = surface,
                    textPrimary = colorResource(R.color.colorTextGray),
                    textSecondary = colorResource(R.color.colorTextDark)
                ),
                appearance = LumenSliderAppearance.Skin(null),
                options = options,
                value = clamped
            )
        }
        sliderInit()
        setOnValueChangeListener { slider, current, fromUser ->
            onValueChanged(slider, current, fromUser)
            if (fromUser && !slider.isDragging) {
                onValueCommitted(slider, current)
            }
        }
        setOnSlideListener(object : LumenSliderSlideListener {
            override fun onSlideFinished(slider: LumenSlider, value: Float) {
                onValueCommitted(slider, value)
            }
        })
    }
}

internal fun settingsComponent(content: LinearSettingsScope.() -> Unit): LinearSettingsScope.() -> Unit = content

/** Uses the real window content parent; no synthetic inflater or intermediary parent is installed. */
internal fun SkinnedActivity.setMeguvizContentView(content: FrameSettingsScope.() -> Unit): UiSession {
    val parent = findViewById<FrameLayout>(android.R.id.content)
    check(parent.childCount == 0) { "Close the previous content session before replacing its tree" }
    val binding = AndroidUiBinding.open(moduleWindowSession(), parent)
    val session = binding.ui
    try {
        SettingsScope(session, parent, FramePolicy) { width, height -> FrameLayout.LayoutParams(width, height) }.content()
        check(parent.childCount == 1) { "An Activity content session requires exactly one root" }
        val root = parent.getChildAt(0)
        val rootParams = root.layoutParams
        parent.removeView(root)
        setContentView(root, rootParams)
        check(root.parent === parent) { "The Activity changed its managed content parent during installation" }
    } catch (failure: Throwable) {
        try { binding.close() } catch (cleanup: Throwable) { if (cleanup !== failure) failure.addSuppressed(cleanup) }
        throw failure
    }
    return session
}
