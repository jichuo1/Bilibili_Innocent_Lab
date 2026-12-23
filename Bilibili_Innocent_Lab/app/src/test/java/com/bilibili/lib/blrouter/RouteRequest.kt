// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.lib.blrouter

import android.net.Uri

/** 游客收藏路由查找与拦截测试共用的宿主请求形状。 */
internal class RouteRequest(
    @Suppress("UNUSED_PARAMETER") builder: Builder
) {
    internal class Builder {
        private var targetUri: Uri? = null

        @Suppress("UNUSED_PARAMETER")
        constructor(uri: String)

        @Suppress("UNUSED_PARAMETER")
        constructor(uri: Uri)

        fun getTargetUri(): Uri? = targetUri

        fun setTargetUri(uri: Uri): Builder = apply { targetUri = uri }
    }
}
