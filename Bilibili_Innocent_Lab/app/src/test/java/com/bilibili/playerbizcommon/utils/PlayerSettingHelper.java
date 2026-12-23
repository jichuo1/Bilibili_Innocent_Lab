// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.playerbizcommon.utils;

/** 8.84.0–8.87.0 quality helper fixture; settings getter must not be hooked. */
public final class PlayerSettingHelper {
    public int getDefaultQuality() {
        return 80;
    }

    public int getSettingsQuality() {
        return 64;
    }
}
