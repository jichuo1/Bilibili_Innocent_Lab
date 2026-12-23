// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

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
