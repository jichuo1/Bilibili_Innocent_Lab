// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.vip

import android.content.Context
import androidx.core.content.edit
import org.json.JSONObject

internal interface VipClaimStateStorage {
    fun read(bucket: String): VipAutoClaimPolicy.AccountClaimRecord
    fun write(bucket: String, record: VipAutoClaimPolicy.AccountClaimRecord)
}

/**
 * 宿主私有状态存储：仅记录按单向哈希分桶的已领取周期与冷却时间，
 * 绝不写入 access_key、Cookie、mid 或接口正文，也不混入用户设置与备份。
 */
internal class SharedPreferencesVipClaimStateStorage(
    private val context: Context
) : VipClaimStateStorage {

    private val lock = Any()

    override fun read(bucket: String): VipAutoClaimPolicy.AccountClaimRecord = synchronized(lock) {
        loadAll()[bucket] ?: VipAutoClaimPolicy.AccountClaimRecord()
    }

    override fun write(bucket: String, record: VipAutoClaimPolicy.AccountClaimRecord) = synchronized(lock) {
        val all = loadAll().toMutableMap()
        all[bucket] = record
        val trimmed = trimBuckets(all, VipAutoClaimPolicy.MAX_PERSISTED_BUCKETS)
        saveAll(trimmed)
    }

    private fun loadAll(): Map<String, VipAutoClaimPolicy.AccountClaimRecord> = runCatching {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_BUCKETS, null).orEmpty()
        decodeJson(raw)
    }.getOrDefault(emptyMap())

    private fun saveAll(records: Map<String, VipAutoClaimPolicy.AccountClaimRecord>) {
        try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit { putString(KEY_BUCKETS, encodeJson(records)) }
        } catch (_: Throwable) {
            // 状态写入失败时静默降级，避免影响宿主进程。
        }
    }

    companion object {
        const val PREFS_NAME = "bil_vip_auto_claim_state"
        private const val KEY_BUCKETS = "buckets_v1"

        internal fun trimBuckets(
            records: Map<String, VipAutoClaimPolicy.AccountClaimRecord>,
            maxBuckets: Int = VipAutoClaimPolicy.MAX_PERSISTED_BUCKETS
        ): Map<String, VipAutoClaimPolicy.AccountClaimRecord> {
            if (records.size <= maxBuckets) return records
            return records.entries
                .sortedByDescending { it.value.updatedAtMs }
                .take(maxBuckets)
                .associateTo(linkedMapOf()) { it.key to it.value }
        }

        internal fun encodeJson(records: Map<String, VipAutoClaimPolicy.AccountClaimRecord>): String {
            val root = JSONObject()
            records.forEach { (bucket, record) ->
                root.put(
                    bucket,
                    JSONObject().apply {
                        put("exp_day", record.expClaimedDay)
                        put("exp_next_ms", record.expNextAllowedAtMs)
                        put("bcoin_month", record.bcoinClaimedMonth)
                        put("bcoin_until_ms", record.bcoinClaimedUntilMs)
                        put("bcoin_next_ms", record.bcoinNextAllowedAtMs)
                        put("non_vip_day", record.nonVipCheckedDay)
                        put("global_backoff_ms", record.globalBackoffUntilMs)
                        put("attempt_day", record.attemptDay)
                        put("attempt_count", record.attemptCount)
                        put("updated_at_ms", record.updatedAtMs)
                    }
                )
            }
            return root.toString()
        }

        internal fun decodeJson(raw: String): Map<String, VipAutoClaimPolicy.AccountClaimRecord> {
            if (raw.isBlank()) return emptyMap()
            val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
            val out = linkedMapOf<String, VipAutoClaimPolicy.AccountClaimRecord>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val bucket = keys.next()
                val obj = root.optJSONObject(bucket) ?: continue
                val legacyBackoff = obj.optLong("next_allowed_ms", 0L).coerceAtLeast(0L)
                out[bucket] = VipAutoClaimPolicy.AccountClaimRecord(
                    expClaimedDay = obj.optString("exp_day", ""),
                    expNextAllowedAtMs = obj.optLong("exp_next_ms", 0L).coerceAtLeast(0L),
                    bcoinClaimedMonth = obj.optString("bcoin_month", ""),
                    bcoinClaimedUntilMs = obj.optLong("bcoin_until_ms", 0L).coerceAtLeast(0L),
                    bcoinNextAllowedAtMs = obj.optLong("bcoin_next_ms", 0L).coerceAtLeast(0L),
                    nonVipCheckedDay = obj.optString("non_vip_day", ""),
                    globalBackoffUntilMs = obj.optLong("global_backoff_ms", legacyBackoff).coerceAtLeast(0L),
                    attemptDay = obj.optString("attempt_day", ""),
                    attemptCount = obj.optInt("attempt_count", 0).coerceAtLeast(0),
                    updatedAtMs = obj.optLong("updated_at_ms", 0L).coerceAtLeast(0L)
                )
            }
            return trimBuckets(out)
        }
    }
}
