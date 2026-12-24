// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilibili.ship.theseus.united.page.intro.module.relate;

/** Minimal 8.90.2 DTO ABI; deliberately has no legacy type/getType names. */
public class r2 {
    private RelateCardType a = RelateCardType.AV;
    private final String reason;
    public r2() { this(null); }
    public r2(String reason) { this.reason = reason; }
    public RelateCardType y() { return a; }
    public String H() { return reason; }
}
