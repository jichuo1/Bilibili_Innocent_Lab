// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package aistub.accounts;

/** `com.bilibili.lib.accounts.model.AccessToken` 的最小替身。 */
public class AccessToken {
    private final String accessKey;
    private final boolean valid;
    private final boolean expired;

    public AccessToken(String accessKey, boolean valid, boolean expired) {
        this.accessKey = accessKey;
        this.valid = valid;
        this.expired = expired;
    }

    public String getAccessKey() { return accessKey; }
    public boolean isValid() { return valid; }
    public boolean isExpired() { return expired; }
}
