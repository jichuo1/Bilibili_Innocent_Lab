// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package tv.danmaku.bili.splash.ad.model;

public final class SplashItem {
    public boolean isAd() { return true; }
    public boolean isAdLoc() { return true; }
    public long getCmMark() { return 1L; }
    public String getAdCb() { return "callback"; }
    public String getUri() { return "bilibili://ad/test"; }
    public int getCardType() { return 1; }
    public long getServerType() { return 1L; }
}
