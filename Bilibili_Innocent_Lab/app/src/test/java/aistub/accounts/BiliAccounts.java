// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package aistub.accounts;

import android.content.Context;

/** `com.bilibili.lib.accounts.BiliAccounts` 的最小替身。 */
public class BiliAccounts {
    public static AccessToken current;
    private static final BiliAccounts INSTANCE = new BiliAccounts();

    public static BiliAccounts get(Context context) { return INSTANCE; }

    public AccessToken getAccessToken() { return current; }
}
