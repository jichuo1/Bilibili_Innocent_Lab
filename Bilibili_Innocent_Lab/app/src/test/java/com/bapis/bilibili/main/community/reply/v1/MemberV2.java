// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bapis.bilibili.main.community.reply.v1;

public final class MemberV2 {
    public Basic getBasic() {
        return new Basic();
    }

    public static final class Basic {
        public long getLevel() {
            return 6L;
        }

        public String getName() {
            return "member";
        }
    }
}
