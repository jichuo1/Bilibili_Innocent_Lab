// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

internal enum class PlayerToolbarElement(val id: String) {
    LISTEN("listen"),
    CAST_SCREEN("cast_screen"),
    HOME("home"),
    MINI_PLAYER("mini_player");

    val capabilityId = "player_toolbar_element_$id"

    companion object {
        fun parse(raw: String): Set<PlayerToolbarElement> {
            val ids = ExactRuleSetCodec.parse(raw)
            return entries.filterTo(linkedSetOf()) { it.id in ids }
        }

        fun encode(elements: Set<PlayerToolbarElement>): String =
            ExactRuleSetCodec.encode(entries.filter { it in elements }.map { it.id })

        fun normalize(raw: String): String = encode(parse(raw))
    }
}
