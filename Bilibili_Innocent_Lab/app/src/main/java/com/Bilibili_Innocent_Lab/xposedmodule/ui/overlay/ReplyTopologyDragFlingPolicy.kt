// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.overlay

/**
 * 回复脉络悬浮窗标题栏拖拽定位策略（纯 JVM，无 Android 依赖）：
 * - 拖动面板移动位置为纯跟手位移，松手即停，不做松手惯性滑行（fling）；
 * - 仅执行屏幕安全边界夹紧，并抵御 NaN / Infinity / 反转边界等异常数值；
 * - 面板内部回复列表的滑动惯性由 `RecyclerView` 原生提供，全树画布惯性由 `ReplyTopologyTreeCanvas` 独立保留。
 */
internal object ReplyTopologyDragFlingPolicy {

    fun clampAxis(
        value: Float,
        min: Float,
        max: Float,
        fallback: Float = min
    ): Float {
        if (!min.isFinite() || !max.isFinite()) {
            return if (fallback.isFinite()) fallback else 0f
        }
        val lower = minOf(min, max)
        val upper = maxOf(min, max)
        val safeFallback = if (fallback.isFinite()) fallback.coerceIn(lower, upper) else lower
        return if (value.isFinite()) value.coerceIn(lower, upper) else safeFallback
    }
}
