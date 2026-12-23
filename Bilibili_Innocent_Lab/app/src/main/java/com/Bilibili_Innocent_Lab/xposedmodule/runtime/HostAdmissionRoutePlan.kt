// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.runtime

/**
 * 启动授权的路线次序。保底和兼容优先：任一通道挂起都不能挡住别的路。
 *
 * t=0 并行 provider、API 29+ binder、local。广播会唤醒冻结模块、和首帧抢 CPU，
 * 只在 local 明确不可用（或根本没提交出去）时才发。
 *
 * 调用方只在「当前结果既不是 grant 也不是权威拒绝」时询问下一步。
 */
internal object HostAdmissionRoutePlan {
    const val PROVIDER = "provider"
    const val BINDER = "binder"
    const val LOCAL = "local"
    const val BROADCAST = "broadcast"

    enum class FollowUp { NONE, START_BROADCAST }

    fun binderRequired(sdkInt: Int): Boolean = sdkInt >= 29

    fun followUp(
        completedRoute: String,
        broadcastStarted: Boolean,
    ): FollowUp = when {
        completedRoute == LOCAL && !broadcastStarted -> FollowUp.START_BROADCAST
        else -> FollowUp.NONE
    }
}
