// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.search2.discover

import com.bilibili.search2.api.NegativeFeedback
import com.bilibili.search2.api.SearchReferral
import com.bilibili.search2.api.SearchSquareType

// From RenamedDelivery.kt
class RenamedDelivery(@JvmField val model: r) {
    fun getHistoryList(): List<History> = model.history
    fun receive(items: List<SearchSquareType>) { model.sections = items }
    fun refresh(items: List<SearchReferral.Guess>) { model.recommendation.setValue(g(items, "", null)) }
}
class WrongDelivery { fun getHistoryList(): List<String> = emptyList(); fun receive(items: List<String>) = Unit }

// From SearchHomeFixtures.kt
class History(val value: String)
class Cell<T>(private var value: T?) {
    var writes = 0
    var ignore = false
    fun getValue(): T? = value
    fun setValue(next: T?) { writes++; if (!ignore) value = next }
}
class g(@JvmField val values: List<SearchReferral.Guess>, val title: String?, @JvmField val feedback: NegativeFeedback?)
class r {
    @JvmField var sections: List<SearchSquareType>? = null
    var hot = false
    @JvmField val recommendation = Cell<g>(null)
    val discovery get() = recommendation.getValue()?.values?.isNotEmpty() == true
    val feedback get() = recommendation.getValue()?.feedback != null
    var history: List<History> = emptyList()
}
class q(@JvmField val model: r) {
    fun getHistoryList(): List<History> = model.history
    fun f(values: List<SearchSquareType>) {
        model.sections = values
        for (value in values) when (value.getType()) {
            "trending" -> model.hot = true
            "recommend" -> model.recommendation.setValue(g(listOf(SearchReferral.Guess()),"",NegativeFeedback()))
        }
    }
    fun b(values: List<SearchReferral.Guess>) {
        model.recommendation.setValue(g(values,"",model.recommendation.getValue()?.feedback))
    }
    fun e(values: List<History>) { model.history = values }
}

class LegacyPayload(@JvmField val values: List<SearchReferral.Guess>, val title: String?,
    @JvmField val feedback: NegativeFeedback?, val expand: Long, val close: Long)
class LegacyVM {
    @JvmField var sections: List<SearchSquareType>? = null
    @JvmField val recommendation = Cell<LegacyPayload>(null)
    inner class Callback {
        fun getHistoryList(): List<History> = emptyList()
        fun accept(items: List<SearchSquareType>) { sections = items }
        @Suppress("UNUSED_PARAMETER")
        fun update(items: List<SearchReferral.Guess>) = Unit
    }
}
