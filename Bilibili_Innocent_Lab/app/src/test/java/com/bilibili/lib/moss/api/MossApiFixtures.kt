// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.lib.moss.api

import java.util.concurrent.TimeUnit

// From MossResponseHandler.kt
interface MossResponseHandler {
    fun onNext(reply: Any?)
    fun onError(error: Throwable)
    fun onCompleted()
}

// From CallOptions.kt
/** 只用于验证跨 ClassLoader 反射超时协议，不包含宿主代码。 */
class CallOptions {
    private var timeout: Long? = null

    fun withTimeout(value: Long?, unit: TimeUnit): CallOptions = CallOptions().apply {
        timeout = if (ignoreTimeout) null else value?.let(unit::toMillis)
    }

    fun getTimeoutInMs(): Long? = timeout

    companion object {
        var ignoreTimeout = false
    }
}
