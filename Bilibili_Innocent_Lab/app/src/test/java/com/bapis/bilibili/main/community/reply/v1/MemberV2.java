// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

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
