// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bapis.bilibili.pagination;

/** 回复脉络定位测试桩：模拟 protobuf lite 的 newBuilder/Builder 边界。 */
public final class FeedPagination {
    public static Builder newBuilder() {
        return new Builder();
    }

    public static final class Builder {
        public Builder setOffset(String offset) {
            return this;
        }

        public FeedPagination build() {
            return new FeedPagination();
        }
    }
}
