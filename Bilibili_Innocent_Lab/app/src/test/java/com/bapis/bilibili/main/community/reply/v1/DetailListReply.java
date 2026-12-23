// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bapis.bilibili.main.community.reply.v1;

import com.bapis.bilibili.pagination.FeedPaginationReply;

/** 回复脉络定位测试桩：DetailList 响应的根节点与分页回执。 */
public final class DetailListReply {
    public ReplyInfo getRoot() {
        return ReplyInfo.getDefaultInstance();
    }

    public FeedPaginationReply getPaginationReply() {
        return new FeedPaginationReply();
    }
}
