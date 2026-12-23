// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bapis.bilibili.main.community.reply.v1;

import com.bapis.bilibili.pagination.FeedPagination;

/** 回复脉络定位测试桩：DetailList 请求与其 Builder 的公开写入边界。 */
public final class DetailListReq {
    public static Builder newBuilder() {
        return new Builder();
    }

    public static final class Builder {
        public Builder setOid(long oid) {
            return this;
        }

        public Builder setType(long type) {
            return this;
        }

        public Builder setModeValue(int mode) {
            return this;
        }

        public Builder setPagination(FeedPagination pagination) {
            return this;
        }

        public Builder setRoot(long root) {
            return this;
        }

        public Builder setRpid(long rpid) {
            return this;
        }

        public DetailListReq build() {
            return new DetailListReq();
        }
    }
}
