// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package kntr.common.share.common.handler.wx

import android.content.Context
import com.tencent.mm.opensdk.openapi.IWXAPI
import com.tencent.mm.opensdk.openapi.WXAPIFactory
import com.tencent.mm.opensdk.openapi.WeChatFixtureRuntime

enum class WeChatShareType { SESSION, TIMELINE }
class WeChatShareActivity

class i(activity: WeChatShareActivity?, type: WeChatShareType) {
    @JvmField var api: IWXAPI? = null
    fun b(): Boolean = WeChatFixtureRuntime.call("kntr", this) {
        if (api == null) {
            api = WXAPIFactory.createWXAPI(null, "share", true)
            if (!api!!.isWXAppInstalled()) return@call false
            api!!.registerApp("share")
        }
        true
    } as Boolean
}

class k(context: Context?, type: WeChatShareType) {
    @JvmField var api: IWXAPI? = null
    fun j(): Boolean = WeChatFixtureRuntime.call("kntr", this) {
        if (api == null) {
            api = WXAPIFactory.createWXAPI(null, "share", true)
            if (!api!!.isWXAppInstalled()) return@call false
            api!!.registerApp("share")
        }
        true
    } as Boolean
}
