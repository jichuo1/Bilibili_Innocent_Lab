// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.pegasus;

import com.bilibili.pegasus.data.base.BasePegasusData;

public class PegasusHolderData extends BasePegasusData {
    public String getHolderType() { return "small_cover_v2"; }

    /** 宿主 8.84–9.17.0 同名同签名；默认大卡，未覆写的夹具卡片从不参与小卡凑组。 */
    public HolderStyle getHolderStyle() { return HolderStyle.DOUBLE_COLUMN_LARGE_CARD; }
}
