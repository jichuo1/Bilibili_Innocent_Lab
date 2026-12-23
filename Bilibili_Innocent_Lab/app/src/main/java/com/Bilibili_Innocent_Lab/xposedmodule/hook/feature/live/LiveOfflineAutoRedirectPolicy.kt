// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.live

/**
 * 阻止已下播直播间自动跳转策略（纯 JVM 可测）。
 *
 * 跨版本依据（8.84–9.25 四代静态反编译核验）：
 * - Classic RoomV3：`LiveGlobalFeedServiceImpl.qh(long)` 首行检查
 *   `LiveFFKVUtil.INSTANCE.getLiveRoomCloseScrollNext()`，为 `true` 时直接早退，
 *   不移除当前下播房间，也不派发 `BehaviorType.LIVE_FEEDS_NOW_LIVE_CLOSE`。
 * - New Compose FeedRoom（9.25+）：`LiveFeedRoomListServiceImpl` 读取
 *   `KConfig.INSTANCE.ff("dd.live_room_close_scroll_next", false)` 写入状态槽，
 *   `LiveFeedRoomListStore` 唯一的 `(long) -> void` 下播自动切房方法首行检查该槽，
 *   为 `true` 时直接早退。
 */
internal object LiveOfflineAutoRedirectPolicy {
    const val KCONFIG_CLOSE_SCROLL_NEXT_KEY = "dd.live_room_close_scroll_next"
    const val BEHAVIOR_TYPE_NOW_LIVE_CLOSE = "LIVE_FEEDS_NOW_LIVE_CLOSE"

    fun shouldOverrideKConfigFlag(key: String?): Boolean =
        key == KCONFIG_CLOSE_SCROLL_NEXT_KEY

    fun shouldSuppressBehaviorTypeName(enumName: String?): Boolean =
        enumName == BEHAVIOR_TYPE_NOW_LIVE_CLOSE
}
