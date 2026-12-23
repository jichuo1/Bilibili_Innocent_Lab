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

public final class ReplyInfo {
    public static ReplyInfo getDefaultInstance() {
        return new ReplyInfo();
    }

    public Content getContent() {
        return new Content();
    }

    public Member getMember() {
        return new Member();
    }

    public MemberV2 getMemberV2() {
        return new MemberV2();
    }

    public List<ReplyInfo> getRepliesList() {
        return Collections.emptyList();
    }

    // 以下为回复脉络的稳定业务身份；oid/type/rootRpid 组成线程键，rpid 是节点稳定 ID。
    public long getId() {
        return 0L;
    }

    public long getOid() {
        return 0L;
    }

    public long getType() {
        return 0L;
    }

    public long getRoot() {
        return 0L;
    }

    public long getParent() {
        return 0L;
    }

    public long getDialog() {
        return 0L;
    }

    public long getCtime() {
        return 0L;
    }

    public long getCount() {
        return 0L;
    }

    public long getMid() {
        return 0L;
    }

    public ParentReplyMember getParentReplyMember() {
        return new ParentReplyMember();
    }
}
