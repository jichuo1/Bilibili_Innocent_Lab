// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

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
