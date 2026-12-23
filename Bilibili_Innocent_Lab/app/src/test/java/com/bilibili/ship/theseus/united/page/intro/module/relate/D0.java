// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.ship.theseus.united.page.intro.module.relate;

public class D0 {
    public enum CardType {
        CARD_TYPE_AV,
        CARD_TYPE_CM,
        CARD_TYPE_GAME,
        CARD_TYPE_UNKNOWN
    }

    public CardType type = CardType.CARD_TYPE_AV;
    private String title = "fixture";

    public CardType getType() {
        return type;
    }

    public String d() {
        return title;
    }
}
