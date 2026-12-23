// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

internal enum class PlayerLandscapeElement(val id: String) {
    UP_FOLLOW("up_follow"),
    LIKE("like"),
    DISLIKE("dislike"),
    COIN("coin"),
    CHARGE("charge"),
    SHARE("share"),
    SCREENSHOT("screenshot"),
    SCREEN_LOCK("screen_lock"),
    SIDE_RECOMMEND("side_recommend"),
    DANMAKU_INPUT("danmaku_input"),
    FAVORITE("favorite"),
    ONLINE_COUNT("online_count"),
    COMMENT("comment"),
    BGM("bgm"),
    WATCH_POINT("watch_point"),
    BATTERY_TIME("battery_time");

    val capabilityId = "player_landscape_element_$id"

    companion object {
        fun parse(raw: String): Set<PlayerLandscapeElement> {
            val ids = ExactRuleSetCodec.parse(raw)
            return entries.filterTo(linkedSetOf()) { it.id in ids }
        }

        fun encode(elements: Set<PlayerLandscapeElement>): String =
            ExactRuleSetCodec.encode(entries.filter { it in elements }.map { it.id })

        fun normalize(raw: String): String = encode(parse(raw))
    }
}
