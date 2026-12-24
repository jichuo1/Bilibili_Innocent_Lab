// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bapis.bilibili.main.community.reply.v1;

public final class MainListReq {
    private final long oid;
    private final String extra;

    public MainListReq(long oid, String extra) {
        this.oid = oid;
        this.extra = extra;
    }

    public long getOid() { return oid; }
    public String getExtra() { return extra; }

    public static Builder newBuilder(MainListReq original) { return new Builder(original); }

    public static final class Builder {
        private final long oid;
        private String extra;

        Builder(MainListReq original) {
            oid = original.oid;
            extra = original.extra;
        }

        public Builder setExtra(String value) {
            extra = value;
            return this;
        }

        public MainListReq build() { return new MainListReq(oid, extra); }
    }
}
