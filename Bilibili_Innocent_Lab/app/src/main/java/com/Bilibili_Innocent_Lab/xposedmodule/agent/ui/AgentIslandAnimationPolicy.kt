// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.agent.ui

/** 状态图标只在实际可见的活动任务中刷新，50ms 一帧，不与系统布局动画竞争。 */
internal object AgentIslandAnimationPolicy {
    const val FRAME_MS = 50L

    fun shouldAnimate(requested: Boolean, attached: Boolean, visible: Boolean,
                      animatorsEnabled: Boolean, closed: Boolean): Boolean =
        requested && attached && visible && animatorsEnabled && !closed

    fun dotAlpha(frame: Int, dot: Int): Int {
        val phase = (frame ushr 2) and 3
        val start = phaseAlpha(dot - phase)
        val end = phaseAlpha(dot - phase - 1)
        return start + (end - start) * (frame and 3) / 4
    }

    private fun phaseAlpha(distance: Int): Int = when (distance and 3) {
        0 -> 255
        1 -> 140
        2 -> 84
        else -> 56
    }
}
