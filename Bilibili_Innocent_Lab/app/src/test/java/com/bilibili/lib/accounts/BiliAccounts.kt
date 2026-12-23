// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.lib.accounts

import android.content.Context

class BiliAccounts {
    var loggedIn = true
    fun isLogin(): Boolean {
        check(!fail) { "account fixture failure" }
        return loggedIn
    }
    // The public API returns a service interface, not the model implementation.
    fun getAccessToken(): com.bilibili.lib.accounts.service.AccessToken? = current
    companion object {
        val instance = BiliAccounts()
        var fail = false
        var current: com.bilibili.lib.accounts.service.AccessToken? = null
        @JvmStatic fun get(context: Context?): BiliAccounts {
            check(!fail) { "account fixture failure" }
            return instance
        }
    }
}
