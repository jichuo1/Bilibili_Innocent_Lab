// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.app.gemini.base.player

import com.bilibili.lib.media.resolver2.IResolveParams

// From GeminiCommonResolverParams.kt
class GeminiCommonResolverParams(private val aid: Long, private val cid: Long) : IResolveParams {
    fun getAvid() = aid
    fun getCid() = cid
}

// From SponsorParamsFixture.kt
enum class SponsorBusiness { UGC, PGC }
open class SponsorParent(val bizType: SponsorBusiness)
class GeminiCommonPlayableParams(val bvId: String, val cid: Long, val avid: Long,
    business: SponsorBusiness = SponsorBusiness.UGC) : SponsorParent(business)
