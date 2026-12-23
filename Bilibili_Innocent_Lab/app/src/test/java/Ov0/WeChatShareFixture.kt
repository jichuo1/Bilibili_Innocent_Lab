// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package Ov0

import com.bilibili.socialize.share.core.shareparam.ShareParamWebPage
import com.tencent.mm.opensdk.modelmsg.SendMessageToWX
import com.tencent.mm.opensdk.openapi.IWXAPI
import com.tencent.mm.opensdk.openapi.WXAPIFactory
import com.tencent.mm.opensdk.openapi.WeChatFixtureRuntime

class a {
    @JvmField var api: IWXAPI? = null
    fun A(req: SendMessageToWX.Req) = Unit
    fun s(page: ShareParamWebPage) = Unit
    fun l() {
        WeChatFixtureRuntime.call("legacy", this) {
            if (api == null) api = WXAPIFactory.createWXAPI(null, "share", true)
            check(api!!.isWXAppInstalled())
        }
    }
}
