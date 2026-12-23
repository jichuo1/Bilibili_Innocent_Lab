// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.lib.accounts.model;

public final class AccessToken implements com.bilibili.lib.accounts.service.AccessToken {
    private final String key;
    private final boolean valid;
    private final boolean expired;

    public AccessToken(String key, boolean valid, boolean expired) {
        this.key = key;
        this.valid = valid;
        this.expired = expired;
    }
    public String getAccessKey() { return key; }
    public boolean isValid() { return valid; }
    public boolean isExpired() { return expired; }
}
