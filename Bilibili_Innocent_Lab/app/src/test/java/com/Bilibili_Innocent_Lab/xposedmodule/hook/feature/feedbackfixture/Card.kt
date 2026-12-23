// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.feedbackfixture

enum class RelateCardType { AV }
class Card(@JvmField val type: RelateCardType, @JvmField val menu: Menu?)
class Menu(@JvmField val dislike: Reasons?, @JvmField val feedback: Reasons?)
class Reasons(@JvmField val list: List<Reason>)
class Reason(id: Long, mid: Long, tagId: Long, rid: Int, name: String) {
    // Deliberately reorder fields: declaration order is not constructor order.
    @JvmField val c: Int = rid
    @JvmField val e: String = name
    @JvmField val b: Long = mid
    @JvmField val d: Long = tagId
    @JvmField val a: Long = id
}
