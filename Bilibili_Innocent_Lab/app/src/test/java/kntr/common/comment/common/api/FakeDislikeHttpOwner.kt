// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package kntr.common.comment.common.api

import kotlin.coroutines.Continuation

internal object FakeDislikeHttpOwner {
    @JvmStatic
    fun standardOrder(params: Map<String, String>, cont: Continuation<Any>, suppressFold: Boolean): Any = suppressFold

    @JvmStatic
    fun reordered(suppressFold: Boolean, params: Map<String, String>, cont: Continuation<Any>): Any = suppressFold

    @JvmStatic
    fun wrongReturn(params: Map<String, String>, cont: Continuation<Any>, suppressFold: Boolean): String = ""
}
