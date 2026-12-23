// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bapis.bilibili.main.community.reply.v1;

import java.util.Collections;
import java.util.List;

public final class MainListReply {
    public List<ReplyInfo> getRepliesList() {
        return Collections.emptyList();
    }

    public List<ReplyInfo> getTopRepliesList() {
        return Collections.emptyList();
    }

    public ReplyInfo getUpTop() {
        return ReplyInfo.getDefaultInstance();
    }

    public ReplyInfo getAdminTop() {
        return ReplyInfo.getDefaultInstance();
    }

    public ReplyInfo getVoteTop() {
        return ReplyInfo.getDefaultInstance();
    }

    public boolean hasQoe() {
        return true;
    }

    public QoeInfo getQoe() {
        return new QoeInfo();
    }

    public boolean hasOperation() {
        return true;
    }

    public Operation getOperation() {
        return new Operation();
    }

    public boolean hasOperationV2() {
        return true;
    }

    public OperationV2 getOperationV2() {
        return new OperationV2();
    }
}
