// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package kz3

import android.app.Activity
import com.bilibili.socialize.share.core.BiliShareConfiguration
import com.tencent.mm.opensdk.modelmsg.SendMessageToWX
import com.tencent.mm.opensdk.openapi.IWXAPI
import com.tencent.mm.opensdk.openapi.WXAPIFactory
import com.tencent.mm.opensdk.openapi.WeChatFixtureRuntime

class a(activity: Activity?, config: BiliShareConfiguration) {
    @JvmField var api: IWXAPI? = null
    fun Q(req: SendMessageToWX.Req) = Unit
    fun t() {
        WeChatFixtureRuntime.call("legacy", this) {
            WeChatFixtureRuntime.initializeFailure?.let { throw it }
            if (api == null) {
                api = WXAPIFactory.createWXAPI(null, "share", true)
                if (api!!.isWXAppInstalled()) check(api!!.registerApp("share"))
            }
            check(api!!.isWXAppInstalled()) { "-234" }
        }
    }
}
