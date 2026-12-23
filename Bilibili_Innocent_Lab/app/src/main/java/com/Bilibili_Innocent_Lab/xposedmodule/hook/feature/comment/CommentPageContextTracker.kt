// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.OjinjinEngineMode
import com.bilab.plugin.api.spi.PluginCommentPageItem
import java.security.MessageDigest

/**
 * 评论分类器页级上下文装配器（纯 Kotlin、无 Android/Xposed 依赖、严格零 PII）：
 *
 * - 归一化单页零 PII 字段（`postedEpochSec`、`isTop`、`replyCount`、`videoTitle`、`videoId`）；
 * - 按 128-bit SHA-256 摘要追踪跨视频完全重复正文（不保留正文原文，有界 LRU）；
 * - 按视频维护近期自然顺序无偏 peers 窗口，在楼中楼 / 小页响应时补齐 LOO 群组上下文，同时严格排除目标自身正文；
 * - 仅对包含 Meta 融合头的模型代次（MeguvizCAC v2.5+ / v3.x / custom_local）启用页级上下文装配。
 */
internal class CommentPageContextTracker {

    internal data class TextDigest(val hi: Long, val lo: Long)

    internal data class NormalizedInput(
        val item: PluginCommentPageItem,
        val dupDigest: TextDigest?
    )

    internal data class AssembledPageBatch(
        val items: List<PluginCommentPageItem>,
        val targetCount: Int,
        val cohortCountByVid: Map<String, Int>
    )

    internal data class MetaGroupSummary(
        val clockCount: Int,
        val structCount: Int,
        val replyCount: Int,
        val titleCount: Int,
        val cohortCount: Int
    )

    /** 有界按视频保存近期自然顺序评论（仅零 PII 字段）。 */
    private val videoPeerWindows = object : LinkedHashMap<String, LinkedHashMap<String, PluginCommentPageItem>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LinkedHashMap<String, PluginCommentPageItem>>?): Boolean {
            if (size > MAX_TRACKED_VIDEOS) {
                eldest?.key?.let(titledVideoIds::remove)
                return true
            }
            return false
        }
    }

    /** 记录已完成历史 peers 标题回填的视频键，避免重复扫描 peers 窗口。 */
    private val titledVideoIds = HashSet<String>(8)

    /** 有界跨视频重复正文摘要表（仅存 128-bit SHA-256 摘要与视频键集合，不保留正文原文）。 */
    private val crossVideoDupTracker = object : LinkedHashMap<TextDigest, LinkedHashSet<String>>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TextDigest, LinkedHashSet<String>>?): Boolean =
            size > MAX_DUP_TEXT_KEYS
    }

    /**
     * 在锁外完成输入清洗与跨视频摘要计算（整批仅获取一次 SHA-256 实例，避免锁内 JCA 查找与字符串分配）。
     */
    fun prepareInputs(rawItems: List<PluginCommentPageItem>, computeDigests: Boolean): List<NormalizedInput> {
        val out = ArrayList<NormalizedInput>(minOf(rawItems.size, MAX_BATCH_SIZE))
        var sha256: MessageDigest? = null
        for (raw in rawItems) {
            if (out.size >= MAX_BATCH_SIZE) break
            val cleanText = raw.text.trim()
            if (cleanText.isEmpty()) continue
            val cleanVideoId = raw.videoId?.trim()?.takeIf(String::isNotEmpty)
            val cleanTitle = raw.videoTitle?.trim()?.takeIf(String::isNotEmpty)
            val cleanTs = raw.postedEpochSec?.takeIf { it > MIN_VALID_EPOCH_SEC }
            val cleanReplyCount = raw.replyCount?.takeIf { it >= 0 }
            val item = PluginCommentPageItem(
                text = cleanText,
                postedEpochSec = cleanTs,
                isTop = raw.isTop,
                replyCount = cleanReplyCount,
                videoTitle = cleanTitle,
                videoId = cleanVideoId,
                crossVideoExactDupCount = maxOf(1, raw.crossVideoExactDupCount)
            )
            val digest = if (computeDigests && cleanVideoId != null &&
                cleanText.codePointCount(0, cleanText.length) >= MIN_DUP_CODEPOINTS
            ) {
                val md = sha256 ?: MessageDigest.getInstance("SHA-256").also { sha256 = it }
                digest128(md, cleanText)
            } else {
                null
            }
            out += NormalizedInput(item, digest)
        }
        return out
    }

    /**
     * 必须在调用方锁内执行：更新跨视频重复计数与同视频无偏 peers 窗口，并装配本次推理批次。
     */
    fun assembleLocked(inputs: List<NormalizedInput>): AssembledPageBatch {
        val titleByVid = HashMap<String, String>(4)
        for (input in inputs) {
            val vid = input.item.videoId ?: continue
            val title = input.item.videoTitle
            if (title != null) titleByVid[vid] = title
        }
        for (input in inputs) {
            val vid = input.item.videoId ?: continue
            if (vid !in titleByVid) {
                val existingTitle = videoPeerWindows[vid]?.values?.firstNotNullOfOrNull { it.videoTitle }
                if (existingTitle != null) titleByVid[vid] = existingTitle
            }
        }

        val enrichedTargets = ArrayList<PluginCommentPageItem>(inputs.size)
        val targetTextsByVid = HashMap<String, HashSet<String>>(4)
        for (input in inputs) {
            val item = input.item
            val vid = item.videoId
            val title = item.videoTitle ?: vid?.let(titleByVid::get)
            val dupCount = if (vid != null && input.dupDigest != null) {
                recordCrossVideoDupLocked(input.dupDigest, vid, item.crossVideoExactDupCount)
            } else {
                item.crossVideoExactDupCount
            }
            val enriched = if (title != item.videoTitle || dupCount != item.crossVideoExactDupCount) {
                item.copy(videoTitle = title, crossVideoExactDupCount = dupCount)
            } else {
                item
            }
            enrichedTargets += enriched
            if (vid != null) {
                targetTextsByVid.getOrPut(vid) { HashSet() }.add(enriched.text)
            }
        }

        // 当本次响应样本偏少（如楼中楼 DetailList 仅 3~4 条）时，按自然顺序补齐同视频无偏 peers，并严格排除目标正文自身。
        val assembled = ArrayList<PluginCommentPageItem>(
            minOf(MAX_BATCH_SIZE, maxOf(enrichedTargets.size, COHORT_TARGET_BATCH_SIZE))
        )
        assembled.addAll(enrichedTargets)
        if (assembled.size < COHORT_TARGET_BATCH_SIZE && targetTextsByVid.isNotEmpty()) {
            for ((vid, targetTexts) in targetTextsByVid) {
                val peers = videoPeerWindows[vid] ?: continue
                val latestTitle = titleByVid[vid]
                val peerSnapshot = peers.values.toList()
                for (idx in peerSnapshot.indices.reversed()) {
                    if (assembled.size >= COHORT_TARGET_BATCH_SIZE) break
                    val peer = peerSnapshot[idx]
                    if (peer.text in targetTexts) continue
                    assembled += if (latestTitle != null && peer.videoTitle == null) {
                        peer.copy(videoTitle = latestTitle)
                    } else {
                        peer
                    }
                }
            }
        }

        // 每个视频最多一次性回填历史 peers 的新标题，避免按目标条数重复扫描窗口。
        for ((vid, latestTitle) in titleByVid) {
            val window = videoPeerWindows[vid] ?: continue
            if (titledVideoIds.add(vid)) {
                val iterator = window.entries.iterator()
                while (iterator.hasNext()) {
                    val entry = iterator.next()
                    if (entry.value.videoTitle == null) {
                        entry.setValue(entry.value.copy(videoTitle = latestTitle))
                    }
                }
            }
        }

        for (item in enrichedTargets) {
            val vid = item.videoId ?: continue
            val window = videoPeerWindows.getOrPut(vid) { LinkedHashMap(MAX_PEERS_PER_VIDEO + 4) }
            val prev = window[item.text]
            val merged = if (prev != null) mergePageItem(prev, item) else item
            window.remove(item.text)
            window[item.text] = merged
            while (window.size > MAX_PEERS_PER_VIDEO) {
                val oldestKey = window.keys.firstOrNull() ?: break
                window.remove(oldestKey)
            }
        }

        return AssembledPageBatch(
            items = assembled,
            targetCount = enrichedTargets.size,
            cohortCountByVid = countByVideoId(assembled)
        )
    }

    private fun recordCrossVideoDupLocked(digest: TextDigest, videoId: String, initialCount: Int): Int {
        val videos = crossVideoDupTracker.getOrPut(digest) { LinkedHashSet(MAX_DUP_VIDEOS_PER_KEY) }
        if (videos.size < MAX_DUP_VIDEOS_PER_KEY) {
            videos.add(videoId)
        }
        return maxOf(1, initialCount, videos.size)
    }

    private fun mergePageItem(previous: PluginCommentPageItem, current: PluginCommentPageItem): PluginCommentPageItem =
        PluginCommentPageItem(
            text = current.text,
            postedEpochSec = current.postedEpochSec ?: previous.postedEpochSec,
            isTop = current.isTop ?: previous.isTop,
            replyCount = current.replyCount ?: previous.replyCount,
            videoTitle = current.videoTitle ?: previous.videoTitle,
            videoId = current.videoId ?: previous.videoId,
            crossVideoExactDupCount = maxOf(previous.crossVideoExactDupCount, current.crossVideoExactDupCount)
        )

    companion object {
        internal const val MAX_BATCH_SIZE = 80
        internal const val COHORT_TARGET_BATCH_SIZE = 24
        internal const val MIN_RICH_COHORT_SIZE = 4
        private const val MAX_TRACKED_VIDEOS = 6
        private const val MAX_PEERS_PER_VIDEO = 48
        private const val MAX_DUP_TEXT_KEYS = 1024
        private const val MAX_DUP_VIDEOS_PER_KEY = 4
        private const val MIN_DUP_CODEPOINTS = 12
        private const val MIN_VALID_EPOCH_SEC = 1_000_000_000L

        private val CAC_V25_PLUS_FORMAT_PATTERN = Regex("""^cac_v(?:2[5-9]|[3-9]\d*)""")
        private val MEGUVIZ_CAC_MAJOR_PATTERN = Regex("""^meguvizcac_v(\d+)""")

        internal fun isCacV25PlusId(rawId: String): Boolean {
            val id = rawId.trim().lowercase(java.util.Locale.ROOT)
            if (CAC_V25_PLUS_FORMAT_PATTERN.containsMatchIn(id)) return true
            val major = MEGUVIZ_CAC_MAJOR_PATTERN.find(id)?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (major != null) return major >= 2
            return id.startsWith("meguvizcac_") && !id.startsWith("meguvizcac_v0") && !id.startsWith("meguvizcac_v1")
        }

        internal fun isCacV25PlusTier(tier: String): Boolean =
            tier.split(':').any(::isCacV25PlusId)

        internal fun supportsPageCohortFusion(mode: OjinjinEngineMode): Boolean =
            mode.id == OjinjinEngineMode.CUSTOM_LOCAL.id || isCacV25PlusId(mode.id)

        /** 推广/商单识别仅在包含双任务 promo 头的 MeguvizCAC v2.5+ / v3.x+（或对应的本地自定义包）上生效。 */
        internal fun supportsPromoDetection(mode: OjinjinEngineMode): Boolean =
            supportsPageCohortFusion(mode)

        internal fun supportsPromoForRecord(record: InstalledCommentModelRecord): Boolean =
            isCacV25PlusId(record.formatHint) || isCacV25PlusId(record.id)

        internal fun supportsPromoForSpec(spec: OfficialCommentModelSpec): Boolean =
            spec.family == OfficialCommentModelFamily.MEGUVIZ_CAC_V25 || isCacV25PlusId(spec.id)

        internal fun hasPageMeta(item: PluginCommentPageItem): Boolean =
            item.postedEpochSec != null ||
                item.isTop != null ||
                item.replyCount != null ||
                item.videoTitle != null ||
                item.videoId != null ||
                item.crossVideoExactDupCount >= 2

        internal fun countByVideoId(items: List<PluginCommentPageItem>): Map<String, Int> {
            val counts = HashMap<String, Int>(4)
            for (item in items) {
                val vid = item.videoId ?: continue
                counts[vid] = (counts[vid] ?: 0) + 1
            }
            return counts
        }

        internal fun summarizeMetaGroups(
            items: List<PluginCommentPageItem>,
            cohortByVid: Map<String, Int>
        ): MetaGroupSummary {
            var clock = 0
            var struct = 0
            var reply = 0
            var title = 0
            var cohort = 0
            for (item in items) {
                if (item.postedEpochSec != null) clock++
                if (item.isTop != null) {
                    struct++
                    if (item.replyCount != null) reply++
                }
                if (item.videoTitle != null) title++
                if ((item.videoId?.let(cohortByVid::get) ?: 0) >= 2) cohort++
            }
            return MetaGroupSummary(clock, struct, reply, title, cohort)
        }

        private fun digest128(md: MessageDigest, text: String): TextDigest {
            val bytes = md.digest(text.toByteArray(Charsets.UTF_8))
            var hi = 0L
            var lo = 0L
            for (i in 0 until 8) {
                hi = (hi shl 8) or (bytes[i].toLong() and 0xFFL)
                lo = (lo shl 8) or (bytes[i + 8].toLong() and 0xFFL)
            }
            return TextDigest(hi, lo)
        }
    }
}
