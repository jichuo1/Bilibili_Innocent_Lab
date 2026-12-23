// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.vip

import android.content.Context
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.InjectedUiLocale

/**
 * 宿主进程内大会员自动领取成功 Toast 文案：
 * 复用 [InjectedUiLocale] 按模块/系统语言解析简中/繁中/英文，不依赖宿主资源表，也不含任何账号敏感信息。
 */
internal data class VipAutoClaimToastStrings(
    val experienceClaimed: String,
    val bcoinClaimed: String,
    val bothClaimed: String
) {
    fun messageFor(claimedExperience: Boolean, claimedBcoin: Boolean): String? = when {
        claimedExperience && claimedBcoin -> bothClaimed
        claimedExperience -> experienceClaimed
        claimedBcoin -> bcoinClaimed
        else -> null
    }

    companion object {
        fun resolve(
            context: Context?,
            explicitSelectionTag: String? = null
        ): VipAutoClaimToastStrings = when (InjectedUiLocale.resolveEffectiveTag(context, explicitSelectionTag)) {
            "zh-CN" -> VipAutoClaimToastStrings(
                experienceClaimed = "已自动领取大会员经验",
                bcoinClaimed = "已自动领取B币券",
                bothClaimed = "已自动领取大会员经验与B币券"
            )

            "zh-Hant" -> VipAutoClaimToastStrings(
                experienceClaimed = "已自動領取大會員經驗",
                bcoinClaimed = "已自動領取B幣券",
                bothClaimed = "已自動領取大會員經驗與B幣券"
            )

            else -> VipAutoClaimToastStrings(
                experienceClaimed = "Auto-claimed VIP daily EXP",
                bcoinClaimed = "Auto-claimed VIP B-Coin coupon",
                bothClaimed = "Auto-claimed VIP EXP & B-Coin coupon"
            )
        }
    }
}
