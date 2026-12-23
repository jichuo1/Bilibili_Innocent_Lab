// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bapis.bilibili.app.viewunite.common;

public class RelateCard {
    public enum CardCase { AV, BANGUMI, RESOURCE, GAME, CM, LIVE, AI_CARD, BANGUMI_AV, BANGUMI_UGC, SPECIAL, COURSE, MINI_PROGRAM, HISTORY_AV, CARD_NOT_SET }
    public enum RelateCardType { CARD_TYPE_UNKNOWN, AV, BANGUMI, RESOURCE, GAME, CM, LIVE, AI_RECOMMEND, BANGUMI_AV, BANGUMI_UGC, SPECIAL, COURSE, MINI_PROGRAM, HISTORY_AV, PLACEHOLDER, UNKNOWN }
    public CardCase getCardCase() { return CardCase.AV; }
    public RelateCardType getRelateCardType() { return RelateCardType.AV; }
    public int getRelateCardTypeValue() { return 1; }
    public CardBasicInfo getBasicInfo() { return new CardBasicInfo(); }
    public RelateAVCard getAv() { return new RelateAVCard(); }
    public RelateHistoryAVCard getHistoryAv() { return new RelateHistoryAVCard(); }
    public RelatedAICard getAiCard() { return new RelatedAICard(); }
    public RelateBangumiCard getBangumi() { return new RelateBangumiCard(); }
    public RelateBangumiResourceCard getResource() { return new RelateBangumiResourceCard(); }
    public RelateGameCard getGame() { return new RelateGameCard(); }
    public RelateSpecial getSpecial() { return new RelateSpecial(); }
    public boolean hasCm() { return false; }
    public boolean hasCmStock() { return false; }
    public RelateThreePoint getThreePoint() { return new RelateThreePoint(); }
}
