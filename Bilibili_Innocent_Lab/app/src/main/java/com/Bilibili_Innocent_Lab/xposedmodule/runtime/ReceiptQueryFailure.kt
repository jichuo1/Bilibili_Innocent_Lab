// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.runtime

/** 只记录有界原因，不把传输失败伪装成载荷校验失败。 */
internal enum class ReceiptQueryFailure {
    NONE, UNHANDLED, TIMEOUT, SEND_FAILED, MALFORMED_RESPONSE, NONCE_MISMATCH,
    UNSUPPORTED_PROTOCOL, DIGEST_MISMATCH, SOURCE_MISMATCH, SURFACE_MISMATCH, SESSION_MISMATCH,
    ENDPOINT_DEAD, INVALID_SEQUENCE, STORE_FAILED
}

internal object ReceiptQueryPolicy {
    fun isUnavailable(reason: ReceiptQueryFailure): Boolean =
        reason == ReceiptQueryFailure.UNHANDLED || reason == ReceiptQueryFailure.TIMEOUT ||
            reason == ReceiptQueryFailure.SEND_FAILED

    fun headerFailure(handled: Boolean, hasExtras: Boolean, nonceMatches: Boolean): ReceiptQueryFailure =
        when {
            !handled -> ReceiptQueryFailure.UNHANDLED
            !hasExtras -> ReceiptQueryFailure.MALFORMED_RESPONSE
            !nonceMatches -> ReceiptQueryFailure.NONCE_MISMATCH
            else -> ReceiptQueryFailure.NONE
        }
}
