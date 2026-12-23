// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.video.story.action

import com.bilibili.video.story.player.StoryPlayer

class LegacyToggle

class StoryAbsController {
    var toggle: LegacyToggle? = null
    var failure: RuntimeException? = null
    protected fun getMDanmakuToggle(): LegacyToggle? { failure?.let { throw it }; return toggle }
    protected fun setMDanmakuToggle(value: LegacyToggle?) { toggle = value }
    protected fun getMPlayer(): StoryPlayer? = null
    fun bind(player: StoryPlayer?, index: Int) = Unit
}
