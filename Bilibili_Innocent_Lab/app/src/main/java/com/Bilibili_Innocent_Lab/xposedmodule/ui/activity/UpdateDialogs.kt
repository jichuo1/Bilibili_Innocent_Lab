// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

@file:Suppress("SetTextI18n")

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

// Context.MODE_PRIVATE 在类体里靠继承直接可见，扩展函数里不行，必须显式导入。
import android.content.Context.MODE_PRIVATE
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.RippleDrawable
import io.github.jichuo1.meguviz.drawable.android.RecipeDrawable
import io.github.jichuo1.meguviz.drawable.model.DrawingRecipe
import io.github.jichuo1.meguviz.drawable.model.FillSpec
import io.github.jichuo1.meguviz.drawable.model.Length
import io.github.jichuo1.meguviz.drawable.model.ShapeSpec
import android.os.Handler
import android.os.Looper
import android.text.method.LinkMovementMethod
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.ColorUtils
import androidx.core.view.setPadding
import com.Bilibili_Innocent_Lab.xposedmodule.BuildConfig
import com.Bilibili_Innocent_Lab.xposedmodule.R
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ColdStartUpdateSession
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.GitHubReleaseChecker
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.UpdateChannelStore
import com.Bilibili_Innocent_Lab.xposedmodule.ui.release.HighlightKind
import com.Bilibili_Innocent_Lab.xposedmodule.ui.release.ReleaseHighlightsCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.ui.release.ReleaseHighlightsLayout
import com.Bilibili_Innocent_Lab.xposedmodule.ui.release.ReleaseHighlightsStore
import com.Bilibili_Innocent_Lab.xposedmodule.ui.release.ReleaseNotesMarkdownRenderer
import com.Bilibili_Innocent_Lab.xposedmodule.ui.release.ReleaseNotesScrollView
import com.Bilibili_Innocent_Lab.xposedmodule.ui.widget.MaxHeightScrollView
import io.github.jichuo1.meguviz.android.extensions.textColor
import io.github.jichuo1.meguviz.android.extensions.toast
import java.lang.ref.WeakReference
import android.widget.FrameLayout as NativeFrameLayout
import android.widget.LinearLayout as NativeLinearLayout
import android.widget.TextView as NativeTextView

/*
 * 更新与版本亮点相关的弹窗，从 MainActivity 外移而来（函数体逐字搬迁，未改行为）：
 * 更新渠道选择、发现新版本、冷启动更新提示排队、版本亮点。
 *
 * 写成 `MainActivity` 的扩展函数，是为了原样调用设置页的共用底座——
 * createModalContainer() / presentModalDialog() / presentSizedModalDialog() /
 * dismissWithAnimation()，那套东西承载了返回手势接管、图标锚点形变、气泡摆放
 * 与背景毛玻璃的完整时序。只有被外部调用的入口是 internal，其余文件私有。
 *
 * 冷启动更新提示的排队状态（updateUiResumed / updateUiHandler）与亮点弹窗的
 * 去重状态（releaseHighlightsDialog / pendingHighlightsFrom / activeHighlightsFrom）
 * 仍住在 MainActivity 上，因此一并放宽成 internal。这几个是第 4 步要收进
 * ViewModel/Controller 的状态机，届时这里的直接引用要跟着收敛。
 */

/** 「更新渠道」选择弹窗：稳定版 / 预览版（含 Alpha），风格与 GitHub 二级界面统一。 */
/**
 * @param origin / @param cover / @param parentDialog / @param parentContainer 与
 *   [showTelemetryInfoDialog] 同义：从 GitHub 面板里打开时，本面板从「更新渠道」行长出来、
 *   盖住 GitHub 面板而不关闭它；全部为 null 时退回居中缩放入场。
 */
internal fun MainActivity.showUpdateChannelDialog(
    origin: SettingsBackupMotionRect? = null,
    cover: SettingsBackupMotionRect? = null,
    parentDialog: Dialog? = null,
    parentContainer: NativeLinearLayout? = null,
    recoilAnchor: View? = null
) {
    val density = resources.displayMetrics.density
    // 选定渠道后两张卡片一起退场：父面板上"当前渠道"已过期，不能再把它露出来。
    fun closeCoveredParent() {
        val parent = parentDialog ?: return
        val parentView = parentContainer ?: return
        if (parent.isShowing) dismissWithAnimation(parent, parentView) {}
    }
    val dialog = Dialog(this).also { installDialogElasticInteraction(it) }
    val container = createModalContainer()
    val updatePrefs = applicationContext.getSharedPreferences(UpdateChannelStore.PREF_FILE, MODE_PRIVATE)
    val current = readUpdateChannel(updatePrefs)

    container.addView(
        NativeTextView(this).apply {
            text = getString(R.string.update_channel)
            textColor = getColor(R.color.colorTextDark)
            textSize = 17f
            setLineSpacing(4 * density, 1f)
        },
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = (12 * density).toInt() }
    )

    container.addView(
        createGitHubMenuRow(
            title = getString(R.string.update_channel_stable_title),
            subtitle = getString(R.string.update_channel_stable_desc),
            highlight = current == GitHubReleaseChecker.UpdateChannel.STABLE
        ) {
            closeCoveredParent()
            dismissWithAnimation(dialog, container) {
                applyUpdateChannel(GitHubReleaseChecker.UpdateChannel.STABLE)
            }
        }
    )
    container.addView(
        createGitHubMenuRow(
            title = getString(R.string.update_channel_preview_title),
            subtitle = getString(R.string.update_channel_preview_desc) + "\n" +
                getString(R.string.update_channel_preview_warning),
            highlight = current == GitHubReleaseChecker.UpdateChannel.PREVIEW
        ) {
            closeCoveredParent()
            dismissWithAnimation(dialog, container) {
                applyUpdateChannel(GitHubReleaseChecker.UpdateChannel.PREVIEW)
            }
        },
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = (6 * density).toInt() }
    )

    container.addView(
        createGitHubMenuRow(
            title = getString(R.string.update_channel_canary_title),
            subtitle = getString(R.string.update_channel_canary_desc),
            highlight = current == GitHubReleaseChecker.UpdateChannel.CANARY
        ) {
            closeCoveredParent()
            dismissWithAnimation(dialog, container) {
                applyUpdateChannel(GitHubReleaseChecker.UpdateChannel.CANARY)
            }
        },
        NativeLinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = (6 * density).toInt() }
    )

    // 盖住 GitHub 面板时卡片被抬到父面板高度，多出的空档默认落在最后一行下面，"关闭"会浮在
    // 半空、和父面板那颗对不上（2026-09-24 用户报告"下面整个空着"）。与遥测说明面板同一做法：
    // weight 弹性占位把空档收到关闭行上面，关闭行贴着卡片底边；按钮与 GitHub 面板共用
    // createPanelCloseButton，两张卡片的底边与内边距相同，位置自然重合。非覆盖场景卡片是
    // WRAP_CONTENT，占位高度恒为 0。
    container.addView(
        android.view.View(this),
        NativeLinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
    )
    val buttonRow = NativeLinearLayout(this).apply {
        orientation = NativeLinearLayout.HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        addView(createPanelCloseButton { dismissWithAnimation(dialog, container) {} })
    }
    container.addView(
        buttonRow,
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = (22 * density).toInt() }
    )

    presentModalDialog(dialog, container, morphAnchorBounds = origin, coverBounds = cover, recoilAnchor = recoilAnchor)
}

/** Avoids replacing a confirmation dialog the user is already interacting with. */
internal fun MainActivity.showUpdateDialogWhenIdle(
    channel: GitHubReleaseChecker.UpdateChannel,
    release: GitHubReleaseChecker.ReleaseInfo,
    retryCount: Int = 0
) {
    if (isFinishing || isDestroyed || !updateUiResumed) return
    val updatePrefs = applicationContext.getSharedPreferences(UpdateChannelStore.PREF_FILE, MODE_PRIVATE)
    if (readUpdateChannel(updatePrefs) != channel) return
    if (activeConfirmDialog?.isShowing == true) {
        if (retryCount < 20) {
            updateUiHandler.postDelayed(
                { showUpdateDialogWhenIdle(channel, release, retryCount + 1) },
                500L
            )
        }
        return
    }
    showUpdateAvailableDialog(release)
}

internal fun MainActivity.showUpdateAvailableDialog(release: GitHubReleaseChecker.ReleaseInfo) {
    val density = resources.displayMetrics.density
    val dialog = Dialog(this).also { installDialogElasticInteraction(it) }
    val container = createModalContainer()

    container.addView(
        NativeTextView(this).apply {
            // Alpha 预发布使用独立标题，明确标识"预览版本"。
            text = if (release.prerelease) {
                getString(R.string.update_available_prerelease_title, release.displayName)
            } else {
                getString(R.string.update_available_title, release.displayName)
            }
            textColor = getColor(R.color.colorTextDark)
            textSize = 19f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setLineSpacing(4 * density, 1f)
        },
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    )

    if (release.prerelease) {
        container.addView(
            NativeTextView(this).apply {
                text = getString(R.string.update_available_prerelease_note)
                textColor = 0xFFFF5722.toInt()
                textSize = 12f
                setLineSpacing(3 * density, 1f)
            },
            NativeLinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * density).toInt() }
        )
    }

    container.addView(
        NativeTextView(this).apply {
            text = getString(
                R.string.update_available_message,
                BuildConfig.VERSION_NAME,
                release.tagName
            )
            textColor = getColor(R.color.colorTextGray)
            textSize = 14f
            setLineSpacing(4 * density, 1f)
        },
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = (12 * density).toInt() }
    )

    if (release.releaseNotes.isNotEmpty()) {
        container.addView(
            NativeTextView(this).apply {
                setText(R.string.update_release_notes_title)
                textColor = getColor(R.color.colorTextDark)
                textSize = 13f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            },
            NativeLinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (14 * density).toInt() }
        )

        val renderer = ReleaseNotesMarkdownRenderer(
            context = this,
            textColor = getColor(R.color.colorTextDark),
            linkColor = monetColors.primary,
            codeBackgroundColor = ColorUtils.setAlphaComponent(monetColors.surfaceVariant, 0x58),
            quoteColor = ColorUtils.setAlphaComponent(monetColors.primary, 0xA8),
            onOpenHttpsLink = ::openExternalUrl
        )
        val presentation = renderer.render(release.releaseNotes)
        val releaseNotesText = when (presentation) {
            is ReleaseNotesMarkdownRenderer.Presentation.Formatted -> presentation.text
            is ReleaseNotesMarkdownRenderer.Presentation.PlainText -> {
                Log.w("BilibiliInnocentLab", "release notes markdown render failed; using plain text")
                presentation.text
            }
        }
        val notesTextView = NativeTextView(this).apply {
            text = releaseNotesText
            textColor = getColor(R.color.colorTextDark)
            textSize = 13.5f
            setLinkTextColor(monetColors.primary)
            setLineSpacing(3 * density, 1.05f)
            includeFontPadding = false
            linksClickable = true
            movementMethod = LinkMovementMethod.getInstance()
            highlightColor = ColorUtils.setAlphaComponent(monetColors.primary, 0x28)
            setPadding(0, (5 * density).toInt(), (4 * density).toInt(), (5 * density).toInt())
        }
        val notesScroll = ReleaseNotesScrollView(this).apply {
            maximumHeight = modalScrollMaxHeight(360, 0.34f, minFloorDp = 96)
            isFillViewport = false
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = true
            scrollBarStyle = View.SCROLLBARS_INSIDE_OVERLAY
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength((12 * density).toInt())
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(
                notesTextView,
                NativeFrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        container.addView(
            notesScroll,
            NativeLinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (4 * density).toInt() }
        )
        if (release.releaseNotesTruncated) {
            container.addView(
                NativeTextView(this).apply {
                    setText(R.string.update_release_notes_truncated)
                    textColor = getColor(R.color.colorTextGray)
                    textSize = 11.5f
                    setLineSpacing(2 * density, 1f)
                },
                NativeLinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (6 * density).toInt() }
            )
        }
    }

    val buttonRow = NativeLinearLayout(this).apply {
        orientation = NativeLinearLayout.HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
    }
    buttonRow.addView(
        NativeTextView(this).apply {
            text = getString(R.string.update_later)
            textColor = getColor(R.color.colorTextGray)
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(
                (12 * density).toInt(),
                (11 * density).toInt(),
                (12 * density).toInt(),
                (11 * density).toInt()
            )
            background = selfRippleBackground(14f)
            isClickable = true
            isFocusable = true
            setOnClickListener { dismissWithAnimation(dialog, container) {} }
        }
    )
    buttonRow.addView(
        NativeTextView(this).apply {
            text = getString(if (release.actionsBuild) R.string.update_canary_telegram else R.string.update_details)
            textColor = monetColors.primary
            textSize = 15f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(
                (10 * density).toInt(),
                (11 * density).toInt(),
                (10 * density).toInt(),
                (11 * density).toInt()
            )
            background = selfRippleBackground(14f)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                dismissWithAnimation(dialog, container) {
                    if (release.actionsBuild) {
                        openExternalUrl(com.Bilibili_Innocent_Lab.xposedmodule.runtime.CanaryBuildChecker.TELEGRAM_CHANNEL_URL)
                    } else {
                        openReleaseDetailsWithFallback(release.htmlUrl)
                    }
                }
            }
        },
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = (4 * density).toInt() }
    )
    buttonRow.addView(
        NativeTextView(this).apply {
            text = getString(if (release.actionsBuild) R.string.update_canary_actions else R.string.update_now)
            textColor = monetColors.onPrimary
            textSize = 15f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(
                (14 * density).toInt(),
                (11 * density).toInt(),
                (14 * density).toInt(),
                (11 * density).toInt()
            )
            val radius = 20 * density
            val content = RecipeDrawable.forView(
                this,
                DrawingRecipe.of(ShapeSpec.roundRect(Length.dp(20f)), FillSpec.solid(monetColors.primary))
            )
            val rippleMask = RecipeDrawable.forView(
                this,
                DrawingRecipe.of(ShapeSpec.roundRect(Length.dp(20f)), FillSpec.solid(Color.WHITE))
            )
            background = object : RippleDrawable(
                ColorStateList.valueOf(
                    ColorUtils.setAlphaComponent(monetColors.onPrimary, 0x33)
                ),
                content,
                rippleMask
            ) {
                override fun getOutline(outline: Outline) {
                    if (bounds.isEmpty) outline.setEmpty()
                    else outline.setRoundRect(bounds, radius)
                }
            }
            skinActionButton(this, filled = true)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                dismissWithAnimation(dialog, container) {
                    openExternalUrl(if (release.actionsBuild) release.htmlUrl
                        else release.apkDownloadUrl ?: release.htmlUrl)
                }
            }
        },
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = (8 * density).toInt() }
    )
    container.addView(
        buttonRow,
        NativeLinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = (20 * density).toInt() }
    )

    presentModalDialog(dialog, container)
}

internal fun MainActivity.showReleaseHighlights(
    fromRevision: Int = pendingHighlightsFrom ?: (ReleaseHighlightsCatalog.currentRevision - 1), automatic: Boolean = false
) {
    if (!userTermsDecision.isAuthorized || !updateUiResumed || isFinishing || isDestroyed) return
    if (activeConfirmDialog?.isShowing == true) return
    val entries = ReleaseHighlightsCatalog.entriesAfter(fromRevision, automatic)
    val density = resources.displayMetrics.density
    val dialog = Dialog(this).also { installDialogElasticInteraction(it) }
    val container = createModalContainer()
    container.addView(NativeTextView(this).apply {
        text = getString(R.string.highlights_title)
        textSize = 19f; textColor = getColor(R.color.colorTextDark)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    })
    container.addView(NativeTextView(this).apply {
        text = getString(R.string.highlights_version, BuildConfig.VERSION_NAME)
        textSize = 13f; textColor = getColor(R.color.colorTextGray)
    }, NativeLinearLayout.LayoutParams(-1,-2).apply { topMargin = (6 * density).toInt() })
    container.addView(NativeTextView(this).apply {
        text = getString(R.string.highlights_intro)
        textSize = 12f; textColor = getColor(R.color.colorTextGray)
    }, NativeLinearLayout.LayoutParams(-1,-2).apply { topMargin = (8 * density).toInt() })
    val rows = NativeLinearLayout(this).apply { orientation = NativeLinearLayout.VERTICAL }
    val targets = collectSettingsSearchTargets()
    entries.forEach { entry ->
        val destination = entry.destination
        val available = destination != null && targets.count { destination.settingId in it.settingIds } == 1
        val kind = getString(when (entry.kind) {
            HighlightKind.NEW -> R.string.highlights_new
            HighlightKind.IMPROVED -> R.string.highlights_improved
            HighlightKind.FIXED -> R.string.highlights_fixed
        })
        val action = if (destination == null) "" else "\n" + getString(
            if (available) R.string.highlights_go_to_setting else R.string.highlights_unavailable)
        val row = createGitHubMenuRow(
            getString(R.string.highlights_entry_title,kind,getString(entry.titleRes)),
            getString(entry.descriptionRes) + action, highlight = false
        ) {
            if (available) dismissWithAnimation(dialog,container) {
                revealHighlightDestination(destination.settingId)
            }
        }
        row.isClickable = available
        rows.addView(row,NativeLinearLayout.LayoutParams(-1,-2).apply { bottomMargin = (5 * density).toInt() })
    }
    if (entries.isEmpty()) rows.addView(NativeTextView(this).apply {
        text = getString(R.string.highlights_empty); textSize = 14f
        textColor = getColor(R.color.colorTextGray)
    })
    val maxHeight = modalScrollMaxHeight(380, 0.48f)
    val bodyTopMargin = (12 * density).toInt()
    val buttons = NativeLinearLayout(this).apply { orientation = NativeLinearLayout.HORIZONTAL; gravity = Gravity.END }
    buttons.addView(createTermsActionButton(getString(R.string.highlights_full_notes),false) {
        dismissWithAnimation(dialog,container) { openExternalUrl(GitHubReleaseChecker.REPOSITORY_URL + "/releases") }
    },NativeLinearLayout.LayoutParams(0,-2,1f))
    buttons.addView(createTermsActionButton(getString(R.string.highlights_acknowledge),true) {
        dismissWithAnimation(dialog,container) {}
    },NativeLinearLayout.LayoutParams(0,-2,1f).apply { marginStart = (8 * density).toInt() })
    container.addView(buttons,NativeLinearLayout.LayoutParams(-1,-2).apply { topMargin = (12 * density).toInt() })
    val width = modalPreferredWidth(520)
    val innerWidth = (width - container.paddingLeft - container.paddingRight).coerceAtLeast(1)
    var fixedHeight = 0
    for (index in 0 until container.childCount) {
        val child = container.getChildAt(index)
        val params = child.layoutParams as NativeLinearLayout.LayoutParams
        child.measure(View.MeasureSpec.makeMeasureSpec((innerWidth - params.leftMargin - params.rightMargin).coerceAtLeast(1),
            View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))
        fixedHeight += child.measuredHeight + params.topMargin + params.bottomMargin
    }
    val budget = ReleaseHighlightsLayout.budget((usableWindowSizePx().second - (64 * density).toInt()).coerceAtLeast(1),
        container.paddingTop + container.paddingBottom, fixedHeight, bodyTopMargin,
        maxHeight, (96 * density).toInt())
    if (budget.scrollWholeContent) {
        val all = NativeLinearLayout(this).apply { orientation = NativeLinearLayout.VERTICAL }
        val buttonIndex = container.indexOfChild(buttons)
        val existing = (0 until container.childCount).map { container.getChildAt(it) }
        container.removeAllViews()
        existing.forEachIndexed { idx, child ->
            if (idx == buttonIndex) {
                all.addView(rows, NativeLinearLayout.LayoutParams(-1, -2).apply { topMargin = bodyTopMargin })
            }
            all.addView(child)
        }
        val whole = MaxHeightScrollView(this, budget.bodyHeight).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(all, NativeFrameLayout.LayoutParams(-1, -2))
        }
        container.addView(whole, NativeLinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
    } else {
        val body = MaxHeightScrollView(this, budget.bodyHeight).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(rows, NativeFrameLayout.LayoutParams(-1, -2))
        }
        container.addView(
            body,
            container.indexOfChild(buttons),
            NativeLinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = bodyTopMargin
            }
        )
    }
    dialog.setOnShowListener {
        pendingHighlightsFrom = null
        releaseHighlightsDialog = dialog
        activeHighlightsFrom = fromRevision
        activeHighlightsAutomatic = automatic
        if (!ReleaseHighlightsStore.markPresented(applicationContext)) {
            Log.w("BilibiliInnocentLab","Update highlights display marker could not be persisted")
        }
    }
    presentSizedModalDialog(dialog,container,width)
}

private fun MainActivity.openReleaseDetailsWithFallback(officialUrl: String) {
    toast(getString(R.string.update_details_opening))
    val activityRef = WeakReference(this)
    Thread({
        val result = runCatching {
            GitHubReleaseChecker.resolveReleaseDetailsDestination(officialUrl)
        }
        Handler(Looper.getMainLooper()).post {
            val activity = activityRef.get() ?: return@post
            if (activity.isFinishing || activity.isDestroyed) return@post
            result.fold(
                onSuccess = { destination ->
                    if (destination.usesMirror) {
                        activity.toast(activity.getString(R.string.update_details_using_mirror))
                    }
                    activity.openExternalUrl(destination.url)
                },
                onFailure = { error ->
                    Log.w("BilibiliInnocentLab", "release details resolution failed", error)
                    activity.toast(activity.getString(R.string.open_link_failed))
                }
            )
        }
    }, "github-release-details-probe").apply {
        isDaemon = true
        start()
    }
}

/** 保存渠道选择并立即按新渠道检查一次；检查失败保留渠道，下次可继续。 */
private fun MainActivity.applyUpdateChannel(channel: GitHubReleaseChecker.UpdateChannel) {
    val updatePrefs = applicationContext.getSharedPreferences(UpdateChannelStore.PREF_FILE, MODE_PRIVATE)
    if (readUpdateChannel(updatePrefs) == channel) return
    UpdateChannelStore.write(applicationContext, channel)
    ColdStartUpdateSession.state.channelChanged()
    renderUpdateBadge()
    checkForUpdates(manual = true)
}
