// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bapis.bilibili.app.viewunite.common;

/**
 * JVM 替身：{@code viewunite.common.Owner}。
 *
 * <p>UP 会员标住在 {@code owner.vip} 这个子消息里，所以这里给出
 * {@code hasVip} 与 Builder 上的 {@code clearVip}。{@code name} 只是为了断言
 * "清会员标不会顺手动掉 UP 主信息行"。
 */
public class Owner {

    private final String name;
    private final Vip vip;

    public Owner(String name, Vip vip) {
        this.name = name;
        this.vip = vip;
    }

    public String getName() {
        return name;
    }

    // 8.90.2 protocol uses title for the display name; getName remains a test convenience above.
    public String getTitle() {
        return name;
    }

    public long getMid() {
        return 0L;
    }

    public Vip getVip() {
        return vip;
    }

    public boolean hasVip() {
        return vip != null;
    }

    public static Builder newBuilder(Owner original) {
        return new Builder(original);
    }

    public static final class Builder {

        private final String name;
        private Vip vip;

        Builder(Owner original) {
            this.name = original.name;
            this.vip = original.vip;
        }

        public Builder clearVip() {
            vip = null;
            return this;
        }

        public Owner build() {
            return new Owner(name, vip);
        }
    }
}
