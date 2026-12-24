// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package aistub.common;

public class RelateCard {
    private final int type;
    private final CardBasicInfo basicInfo;

    public RelateCard(int type, CardBasicInfo basicInfo) {
        this.type = type;
        this.basicInfo = basicInfo;
    }

    public int getRelateCardTypeValue() { return type; }
    public boolean hasBasicInfo() { return basicInfo != null; }
    public CardBasicInfo getBasicInfo() { return basicInfo; }
}
