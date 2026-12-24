// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilibili.search2.api

class SearchSquareType(private val kind: String?, val token: Any = Any(), val broken: Boolean = false) {
    fun getType(): String? { check(!broken); return kind }
    fun getTitle(): String = error("Filtering must never read a title")
}
class SearchReferral { class Guess }
class NegativeFeedback
