// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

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
