// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

internal enum class LiveRoomElement(val id: String) {
    LIKE_COUNT("like_count"),
    POPULARITY("popularity"),
    SHARE("share"),
    BATTERY("battery"),
    MORE_LIVE("more_live"),
    SCREEN_LOCK("screen_lock"),
    AUDIO_TO_TEXT("audio_to_text"),
    DANMAKU_INPUT("danmaku_input"),
    SHOPPING_CARD("shopping_card"),
    SHOPPING_CART("shopping_cart"),
    GIFT("gift"),
    GAME_PROMOTION("game_promotion");

    val capabilityId = "live_room_element_$id"

    companion object {
        fun parse(raw: String): Set<LiveRoomElement> {
            val ids = ExactRuleSetCodec.parse(raw)
            return entries.filterTo(linkedSetOf()) { it.id in ids }
        }

        fun encode(elements: Set<LiveRoomElement>): String =
            ExactRuleSetCodec.encode(entries.filter { it in elements }.map { it.id })

        fun normalize(raw: String): String = encode(parse(raw))
    }
}
