// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.lib.accounts.service;

/** Public return contract used by BiliAccounts in the inspected 8.90.2 APK. */
public interface AccessToken {
    String getAccessKey();
    boolean isValid();
    boolean isExpired();
}
