// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout

internal data class PlayerLandscapeTarget(
    val element: PlayerLandscapeElement,
    val viewId: String? = null,
    val className: String? = null,
    val ancestorId: String? = null,
    val hiddenVisibility: Int = View.GONE,
    val liftTripleWrapper: Boolean = false,
    val mayHide: (View) -> Boolean = { true }
)

/**
 * 原生视频横屏全屏播放器控件目标定义（8.84.0–9.24.0 六版矩阵实包核对）。
 *
 * 仅作用于横屏全屏控制器子树，绝不触碰竖屏详情页简介区、锁屏解锁按钮、更多菜单或弹幕开关/设置。
 */
internal object PlayerLandscapeControlTargets {
    const val TRIPLE_WRAPPER_CLASS =
        "com.bilibili.app.gemini.player.widget.GeminiLandscapeTripleWrapperWidget"
    const val SIDE_RECOMMEND_PACKAGE_PREFIX = "com.bilibili.ship.theseus.ugc.recommend."
    const val SIDE_RECOMMEND_CONTAINER_ID = "end_widget_group"
    const val BILI_IMAGE_VIEW_CLASS = "com.bilibili.lib.image2.view.BiliImageView"
    const val VERTICAL_FULLSCREEN_SENTINEL_ID = "vertical_fullscreen_title"
    const val VERTICAL_DANMAKU_SEND_SENTINEL_ID = "player_vertical_danmaku_send"

    val CONTROLLER_CLASSES = listOf(
        "com.bilibili.playerbizcommonv2.widget.base.PlayerInsetControllerWidget",
        "com.bilibili.bangumi.widget.CommonPlayerInsetControllerWidget",
        "tv.danmaku.bili.ui.videospace.NormalPlayerInsetControllerWidget"
    )

    /** 任何时候都不能被误伤的相邻控件或解锁按钮资源名。 */
    val PROTECTED_VIEW_IDS = listOf(
        "bbplayer_fullscreen_back",
        "bbplayer_fullscreen_playersetting",
        "bbplayer_fullscreen_play",
        "bbplayer_fullscreen_playnext",
        "bbplayer_fullscreen_dmswitch",
        "bbplayer_fullscreen_dmsetting",
        "bbplayer_fullscreen_lockscreen_off_left",
        "bbplayer_fullscreen_lockscreen_off_right"
    )

    val UNLOCK_VIEW_IDS = listOf(
        "bbplayer_fullscreen_lockscreen_off_left",
        "bbplayer_fullscreen_lockscreen_off_right"
    )

    val targets: List<PlayerLandscapeTarget> = listOf(
        // 1. 左上角 UP 主头像 + 关注 / 追番入口（保留同容器内的在线人数文本）
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.UP_FOLLOW,
            className = "com.bilibili.app.gemini.player.widget.follow.GeminiPlayerFollowWithFaceWidget"
        ),
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.UP_FOLLOW,
            className = "com.bilibili.ship.theseus.ogv.followseason.OgvPlayerFollowSeasonWidget"
        ),
        // 2. 右上角点赞（含三连包装层与番剧/一起看控件）
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.LIKE,
            className = "com.bilibili.app.gemini.player.widget.like.GeminiPlayerLikeWidget",
            liftTripleWrapper = true
        ),
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.LIKE,
            viewId = "bbplayer_fullscreen_like",
            liftTripleWrapper = true
        ),
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.LIKE,
            className = "com.bilibili.bangumi.ui.page.detail.playerV2.widget.landscape.PgcPlayerLikeWidget"
        ),
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.LIKE,
            className = "com.bilibili.bangumi.ui.page.detail.playerV2.widget.landscape.PgcPlayerLikeCountWidget"
        ),
        // 3. 右上角点踩 / 不喜欢
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.DISLIKE,
            className = "com.bilibili.app.gemini.ugc.feature.GeminiPlayerDislikeWidget",
            liftTripleWrapper = true
        ),
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.DISLIKE,
            viewId = "bbplayer_fullscreen_dislike",
            liftTripleWrapper = true
        ),
        // 4. 右上角投币（含三连包装层与番剧控件）
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.COIN,
            className = "com.bilibili.app.gemini.player.widget.coin.GeminiPlayerCoinWidget",
            liftTripleWrapper = true
        ),
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.COIN,
            viewId = "bbplayer_fullscreen_coins",
            liftTripleWrapper = true
        ),
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.COIN,
            className = "com.bilibili.bangumi.ui.page.detail.playerV2.widget.landscape.PgcPlayerCoinWidget"
        ),
        // 5. 右上角充电
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.CHARGE,
            className = "com.bilibili.app.gemini.ugc.feature.actions.GeminiPlayerChargeBgWidget",
            liftTripleWrapper = true
        ),
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.CHARGE,
            className = "com.bilibili.app.gemini.ugc.feature.GeminiPlayerChargeWidget",
            liftTripleWrapper = true
        ),
        // 6. 右上角分享（不影响右侧「更多 / ⋮」按钮）
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.SHARE,
            className = "com.bilibili.app.gemini.player.widget.share.GeminiPlayerShareIconWidget"
        ),
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.SHARE,
            className = "com.bilibili.app.gemini.ugc.feature.share.GeminiShareIconWidget"
        ),
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.SHARE,
            className = "com.bilibili.app.gemini.ugc.feature.share.GeminiShareBeatIconWidget"
        ),
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.SHARE,
            className = "com.bilibili.tgwt.player.widget.TogetherWatchShareEnterWidget"
        ),
        // 7. 右侧截屏 / 动图按钮
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.SCREENSHOT,
            viewId = "bbplayer_fullscreen_screenshot",
            className = "com.bilibili.app.gemini.player.feature.snapshot.GeminiSnapshotGifWidget"
        ),
        // 8. 右侧锁屏按钮（解锁控件位于独立锁屏功能层，绝不被隐藏）
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.SCREEN_LOCK,
            viewId = "bbplayer_fullscreen_lockscreen_on",
            className = "com.bilibili.playerbizcommonv2.widget.base.PlayerLockWidget",
            mayHide = ::isNotUnlockButton
        ),
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.SCREEN_LOCK,
            className = "com.bilibili.playerbizcommon.widget.control.PlayerLockWidget",
            mayHide = ::isNotUnlockButton
        ),
        // 9. 右下角相关推荐侧边拉手（结构兜底由 Filter 补充，不硬编码混淆短名）
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.SIDE_RECOMMEND,
            viewId = "theseus_side_bar"
        ),
        // 10. 底栏弹幕输入框（INVISIBLE 保持 ConstraintLayout/LinearLayout 链路与占位）及内嵌热词推荐胶囊
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.DANMAKU_INPUT,
            viewId = "bbplayer_fullscreen_dminput",
            className = "com.bilibili.app.gemini.player.widget.danmaku.PlayerDanmakuSendWidget",
            hiddenVisibility = View.INVISIBLE
        ),
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.DANMAKU_INPUT,
            className = "com.bilibili.playerbizcommon.widget.control.PlayerDanmakuSendWidget",
            hiddenVisibility = View.INVISIBLE
        ),
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.DANMAKU_INPUT,
            viewId = "bbplayer_fullscreen_dmrecommend",
            hiddenVisibility = View.GONE
        ),
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.DANMAKU_INPUT,
            className = "com.bilibili.app.gemini.player.widget.danmaku.GeminiPlayerDanmakuRecommendWidget",
            hiddenVisibility = View.GONE
        ),
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.DANMAKU_INPUT,
            className = "com.bilibili.bangumi.ui.page.detail.view.BangumiPlayerDanmakuRecommendWidget",
            hiddenVisibility = View.GONE
        ),
        // 11. 右上角收藏按钮（含三连包装层兼容）
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.FAVORITE,
            className = "com.bilibili.app.gemini.ugc.feature.actions.GeminiPlayerFavoriteWidget",
            liftTripleWrapper = true
        ),
        // 12. 左上角在线观看人数（与 UP 主头像/关注解耦，可独立隐藏）
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.ONLINE_COUNT,
            className = "com.bilibili.app.gemini.player.widget.online.GeminiPlayerOnlineWidget"
        ),
        // 13. 横屏评论按钮
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.COMMENT,
            className = "com.bilibili.app.gemini.player.widget.comment.GeminiPlayerLandscapeCommentWidget"
        ),
        // 14. 背景音乐挂件
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.BGM,
            className = "com.bilibili.app.gemini.ugc.feature.GeminiPlayerBgmWidget"
        ),
        // 15. 看点图标与文本入口
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.WATCH_POINT,
            className = "com.bilibili.app.gemini.player.widget.watchpoint.GeminiWatchpointIconsWidget"
        ),
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.WATCH_POINT,
            className = "com.bilibili.app.gemini.player.widget.watchpoint.GeminiWatchpointTextWidget"
        ),
        // 16. 顶部电量与时间指示
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.BATTERY_TIME,
            className = "com.bilibili.playerbizcommon.widget.control.PlayerBatteryWidget"
        ),
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.BATTERY_TIME,
            className = "com.bilibili.playerbizcommon.widget.control.PlayerDateTextWidget"
        ),
        PlayerLandscapeTarget(
            element = PlayerLandscapeElement.BATTERY_TIME,
            className = "com.bilibili.playerbizcommonv2.widget.device.PlayerDateTextWidget"
        )
    )

    internal fun isNotUnlockButton(view: View): Boolean {
        val viewId = view.id
        if (viewId == View.NO_ID) return true
        val name = runCatching { view.resources.getResourceEntryName(viewId) }.getOrNull()
        return name != "bbplayer_fullscreen_lockscreen_off_left" &&
            name != "bbplayer_fullscreen_lockscreen_off_right"
    }

    /**
     * 当未来版本不再为侧边推荐拉手设置 `theseus_side_bar` ID 时的结构判据：
     * 仅匹配 `com.bilibili.ship.theseus.ugc.recommend.*` 下位于 `end_widget_group` 内的双子控件
     * 水平 LinearLayout（左箭头 FrameLayout + 右缩略图 BiliImageView）。
     */
    internal fun isLegacySideRecommendHandle(view: View): Boolean {
        if (view !is LinearLayout) return false
        if (!view.javaClass.name.startsWith(SIDE_RECOMMEND_PACKAGE_PREFIX)) return false
        if (view.childCount != 2) return false
        val arrowHolder = view.getChildAt(0) as? FrameLayout ?: return false
        val thumb = view.getChildAt(1)
        val hasArrowIcon = arrowHolder.childCount == 1 && arrowHolder.getChildAt(0) is ImageView
        return hasArrowIcon && thumb.javaClass.name == BILI_IMAGE_VIEW_CLASS
    }

    /** 查找 [TRIPLE_WRAPPER_CLASS] 内部包裹的单个业务按钮（1–2 层内，不遍历无关子树）。 */
    internal fun findTripleWrappedChild(wrapper: ViewGroup): View? {
        for (i in 0 until wrapper.childCount) {
            val child = wrapper.getChildAt(i)
            if (child is FrameLayout && child.javaClass.name == FrameLayout::class.java.name) {
                for (j in 0 until child.childCount) {
                    val inner = child.getChildAt(j)
                    if (inner !is ViewGroup || inner.javaClass.name.startsWith("com.bilibili.")) {
                        return inner
                    }
                }
            }
        }
        return null
    }
}
