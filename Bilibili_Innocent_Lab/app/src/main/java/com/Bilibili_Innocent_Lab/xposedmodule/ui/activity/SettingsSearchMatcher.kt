// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import java.util.Locale

internal data class SettingsSearchItem(
    val key: String,
    val title: String,
    val detail: String,
    val section: String
)

internal data class SettingsSearchMatch(
    val item: SettingsSearchItem,
    val titleRanges: List<IntRange>,
    val detailRanges: List<IntRange>,
    val sectionRanges: List<IntRange>
)

/** 纯文本匹配层；索引合并已本地化的 UI 元数据和已构建页面的动态摘要。 */
internal object SettingsSearchMatcher {
    private val WHITESPACE_REGEX = Regex("\\s+")

    fun search(
        query: String,
        items: List<SettingsSearchItem>,
        limit: Int = 40
    ): List<SettingsSearchItem> = searchMatches(query, items, limit).map(SettingsSearchMatch::item)

    fun searchMatches(
        query: String,
        items: List<SettingsSearchItem>,
        limit: Int = 40
    ): List<SettingsSearchMatch> {
        val tokens = normalize(query).split(WHITESPACE_REGEX).filter(String::isNotBlank)
        if (tokens.isEmpty() || limit <= 0) return emptyList()

        return items.asSequence()
            .distinctBy { normalize(it.title) }
            .mapNotNull { item ->
                val title = normalize(item.title)
                val haystack = normalize("${item.title} ${item.detail} ${item.section}")
                if (tokens.all(haystack::contains)) {
                    val score = when {
                        title == tokens.joinToString(" ") -> 0
                        tokens.all(title::contains) -> 1
                        else -> 2
                    }
                    score to SettingsSearchMatch(
                        item = item,
                        titleRanges = findRanges(item.title, tokens),
                        detailRanges = findRanges(item.detail, tokens),
                        sectionRanges = findRanges(item.section, tokens)
                    )
                } else {
                    null
                }
            }
            .sortedWith(compareBy<Pair<Int, SettingsSearchMatch>> { it.first }
                .thenBy { it.second.item.title.length })
            .map(Pair<Int, SettingsSearchMatch>::second)
            .take(limit)
            .toList()
    }

    private fun findRanges(value: String, tokens: List<String>): List<IntRange> {
        if (value.isEmpty()) return emptyList()
        val ranges = tokens.distinct().flatMap { token ->
            buildList {
                var startIndex = 0
                while (startIndex <= value.length - token.length) {
                    val matchIndex = value.indexOf(
                        string = token,
                        startIndex = startIndex,
                        ignoreCase = true
                    )
                    if (matchIndex < 0) break
                    add(matchIndex until matchIndex + token.length)
                    startIndex = matchIndex + token.length.coerceAtLeast(1)
                }
            }
        }.sortedBy(IntRange::first)
        if (ranges.isEmpty()) return emptyList()

        return buildList {
            var current = ranges.first()
            ranges.drop(1).forEach { next ->
                if (next.first <= current.last + 1) {
                    current = current.first..maxOf(current.last, next.last)
                } else {
                    add(current)
                    current = next
                }
            }
            add(current)
        }
    }

    private fun normalize(value: String): String =
        value.trim().lowercase(Locale.ROOT).replace(WHITESPACE_REGEX, " ")
}
