// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.pegasus.data.base

import com.bilibili.app.comm.list.common.api.model.PlayerArgs

open class BasePegasusData {
    open fun getBizType(): String = "UGC"
    open fun getCardType(): String = "CARD_TYPE_AV"
    open fun getAdInfo(): Object? = null
    open fun getCardGoto(): String = "av"
    open fun getGoTo(): String = "av"
    open fun getUri(): String = "bilibili://video/test"
    open fun getParam(): String = "BV1TEST"
    open fun getTitle(): String = "title"
    open fun getSubtitle(): String = "subtitle"
    open fun getDesc(): String = "desc"
    open fun getPlayerArgs(): PlayerArgs = PlayerArgs()
}
