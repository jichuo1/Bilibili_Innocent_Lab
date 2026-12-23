// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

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
