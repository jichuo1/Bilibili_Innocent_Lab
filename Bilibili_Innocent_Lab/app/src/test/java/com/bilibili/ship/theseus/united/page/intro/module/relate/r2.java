// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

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
