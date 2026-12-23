// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import android.content.Context
import android.content.SharedPreferences
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.AtomicJsonCache
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.TargetAppStorage
import com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.RemoteHookConfigContract
import org.json.JSONObject
import java.io.File

/** 适配缓存读写、宿主版本读取与重置清理存储（不引用 `VersionAdapter` 单例成员，避免触发 `<clinit>`）。 */
internal object AdaptCacheStore {
    internal const val PREF_FILE = "innocent_lab_version_adapter"
    internal const val KEY_ADAPTED_VERSION = "adapted_bili_version"
    internal const val KEY_ADAPT_RESULT = "adapt_result"
    internal const val KEY_RESET_TS = RemoteHookConfigContract.KEY_ADAPTER_RESET_TIMESTAMP
    internal const val CACHE_FILE_NAME = "innocent_lab_adapt.json"
    internal const val DEX_ASSIST_MARKER_FILE_NAME = "innocent_lab_dex_assist.pending"
    internal const val DEX_SOURCE_UNAVAILABLE = "unavailable"

    @Volatile private var lastCacheStatus = "not-read"
    internal fun cacheStatus(): String = lastCacheStatus
    internal fun recordCacheStatus(status: String) { lastCacheStatus = status }

    internal fun prefs(context: Context): SharedPreferences = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
    internal fun cacheFile(context: Context? = null): File = TargetAppStorage.cacheFile(CACHE_FILE_NAME, context)
    internal fun dexAssistMarkerFile(context: Context? = null): File = TargetAppStorage.cacheFile(DEX_ASSIST_MARKER_FILE_NAME, context)

    @Suppress("DEPRECATION")
    internal fun biliVersionCode(context: Context): Int =
        runCatching { context.packageManager.getPackageInfo("tv.danmaku.bili", 0).versionCode }.getOrDefault(0)

    internal fun clearCache(context: Context, modulePrefs: SharedPreferences? = null) {
        runCatching { modulePrefs?.edit()?.putLong(KEY_RESET_TS, System.currentTimeMillis())?.apply() }
        runCatching { prefs(context).edit().remove(KEY_ADAPTED_VERSION).remove(KEY_ADAPT_RESULT).apply() }
        runCatching { cacheFile(context).delete() }
        runCatching { dexAssistMarkerFile(context).delete() }
    }

    internal fun writeCache(result: VersionAdapter.AdaptResult, context: Context? = null): Boolean =
        AtomicJsonCache.write(cacheFile(context), AdaptResultCodec.toJson(result).toString()) {
            runCatching { AdaptResultCodec.fromJson(JSONObject(it)) != null }.getOrDefault(false)
        }

    internal fun writePrefsCache(context: Context, result: VersionAdapter.AdaptResult): Boolean = runCatching {
        prefs(context).edit().putInt(KEY_ADAPTED_VERSION, result.biliVersionCode)
            .putString(KEY_ADAPT_RESULT, AdaptResultCodec.toJson(result).toString()).apply()
        true
    }.getOrDefault(false)

    private fun readPrefsResult(context: Context): VersionAdapter.AdaptResult? {
        val p = prefs(context)
        val v = p.getInt(KEY_ADAPTED_VERSION, 0)
        val json = p.getString(KEY_ADAPT_RESULT, null) ?: return null
        return AdaptResultCodec.fromJson(JSONObject(json))?.takeIf { it.biliVersionCode == v }
    }

    internal fun readRawCacheCandidates(context: Context?, resetTimestamp: Long): List<VersionAdapter.AdaptResult> {
        val resetTs = resetTimestamp.coerceAtLeast(0L)
        val out = ArrayList<VersionAdapter.AdaptResult>(2)
        runCatching {
            val f = cacheFile(context)
            if (f.exists()) AdaptResultCodec.fromJson(JSONObject(f.readText()))?.takeIf { it.ts >= resetTs }?.let(out::add)
        }
        if (context != null) runCatching { readPrefsResult(context)?.takeIf { it.ts >= resetTs }?.let(out::add) }
        return out
    }

    internal fun loadCached(context: Context?, resetTimestamp: Long): VersionAdapter.AdaptResult? =
        loadCached(context, resetTimestamp, context?.let(ProtocolFingerprintBuilder::readHostIdentity))

    internal fun loadCached(context: Context?, resetTimestamp: Long, identity: VersionAdapter.HostIdentity?): VersionAdapter.AdaptResult? {
        val resetTs = resetTimestamp.coerceAtLeast(0L)
        val expectedFp = identity?.fingerprint
        fun accepted(result: VersionAdapter.AdaptResult, source: String): VersionAdapter.AdaptResult? = when {
            result.ts < resetTs -> { lastCacheStatus = "$source-stale-reset"; null }
            expectedFp != null && !AdaptResultValidator.isUsableWith(result, expectedFp) -> { lastCacheStatus = "$source-fingerprint-mismatch"; null }
            (identity?.versionCode ?: 0).let { it != 0 && result.biliVersionCode != it } -> { lastCacheStatus = "$source-version-mismatch"; null }
            else -> { lastCacheStatus = "$source-hit"; result }
        }
        runCatching {
            val f = cacheFile(context)
            if (!f.exists()) null else AdaptResultCodec.fromJson(JSONObject(f.readText())) ?: run { lastCacheStatus = "file-invalid"; null }
        }.onFailure { lastCacheStatus = "file-read-failed:${it.javaClass.simpleName}" }.getOrNull()?.let { accepted(it, "file") }?.let { return it }

        if (context != null) {
            runCatching { readPrefsResult(context) }.onFailure { lastCacheStatus = "prefs-read-failed:${it.javaClass.simpleName}" }
                .getOrNull()?.let { accepted(it, "prefs") }?.let { return it }
        }
        if (listOf("invalid", "mismatch", "failed", "stale").none(lastCacheStatus::contains)) lastCacheStatus = "miss"
        return null
    }

    internal fun readStartupCache(context: Context, resetTimestamp: Long): VersionAdapter.StartupCacheSnapshot {
        val identity = ProtocolFingerprintBuilder.readHostIdentity(context)
        val resetTs = resetTimestamp.coerceAtLeast(0L)
        return VersionAdapter.StartupCacheSnapshot(identity, resetTs, loadCached(context, resetTs, identity))
    }

    internal fun isCached(context: Context, resetTimestamp: Long): Boolean =
        loadCached(context, resetTimestamp)?.biliVersionCode == biliVersionCode(context)
}
