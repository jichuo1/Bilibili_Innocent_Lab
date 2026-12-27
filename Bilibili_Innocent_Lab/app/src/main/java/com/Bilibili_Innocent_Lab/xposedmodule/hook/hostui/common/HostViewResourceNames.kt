// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common

import android.content.res.Resources
import android.os.SystemClock
import android.view.View
import java.util.WeakHashMap

/** UI 线程使用。资源名不随滚动或换肤变化；不同宿主/插件的资源表不能混用同一 id。 */
internal object HostViewResourceNames {
    internal const val MISSING_TTL_MS = 2_000L
    internal const val MAX_MISSING_PER_TABLE = 512
    internal const val MAX_NAMES_PER_TABLE = 2048

    private val tables = WeakHashMap<Resources, LinkedHashMap<Int, String>>()
    private val missing = WeakHashMap<Resources, LinkedHashMap<Int, Long>>()
    private val passMissing = WeakHashMap<Resources, HashSet<Int>>()
    private var passDepth = 0
    private var passNowMs = 0L
    private var clockProvider: () -> Long = ::safeSystemUptimeMs
    private var systemClockAvailable = true

    /** 同一帧同步遍历内复用时间戳；有界 LRU 淘汰最旧条目避免雪崩，时钟不可用时仅在当轮遍历内缓存失败。 */
    fun <T> inPass(block: () -> T): T {
        if (passDepth++ == 0) passNowMs = clockProvider()
        try { return block() } finally {
            if (--passDepth == 0) passMissing.clear()
        }
    }

    fun name(view: View, id: Int = try { view.id } catch (_: Throwable) { View.NO_ID }): String {
        if (id == View.NO_ID || id ushr 24 == 0) return ""
        val resources = try { view.resources } catch (_: Throwable) { null } ?: return ""
        return name(resources, id)
    }

    internal fun name(resources: Resources, id: Int): String {
        // generateViewId 的无资源 id 没有包号，不向 AssetManager 查询，也不积累缓存。
        if (id == View.NO_ID || id ushr 24 == 0) return ""
        val names = tables.getOrPut(resources) { boundedLru(MAX_NAMES_PER_TABLE) }
        names[id]?.let { return it }
        val nowMs = if (passDepth > 0) passNowMs else clockProvider()
        if (nowMs > 0L) {
            val missingTable = missing[resources]
            val recordedAt = missingTable?.get(id)
            if (recordedAt != null && recordedAt > 0L && nowMs >= recordedAt && nowMs - recordedAt < MISSING_TTL_MS) {
                return ""
            }
        } else if (passDepth > 0 && passMissing[resources]?.contains(id) == true) {
            return ""
        }
        return try {
            resources.getResourceEntryName(id).orEmpty().also { names[id] = it }
        } catch (_: Resources.NotFoundException) {
            if (nowMs > 0L) {
                val table = missing.getOrPut(resources) { boundedLru(MAX_MISSING_PER_TABLE) }
                table[id] = nowMs
            } else if (passDepth > 0) {
                val table = passMissing.getOrPut(resources) { HashSet() }
                if (table.size < MAX_MISSING_PER_TABLE) table.add(id)
            }
            ""
        } catch (_: Throwable) {
            ""
        }
    }

    private fun <K, V> boundedLru(maxEntries: Int): LinkedHashMap<K, V> =
        object : LinkedHashMap<K, V>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > maxEntries
        }

    private fun safeSystemUptimeMs(): Long {
        if (!systemClockAvailable) return 0L
        return try {
            SystemClock.uptimeMillis()
        } catch (_: Throwable) {
            systemClockAvailable = false
            0L
        }
    }

    internal fun setClockForTests(provider: (() -> Long)?) {
        clockProvider = provider ?: ::safeSystemUptimeMs
        tables.clear()
        missing.clear()
        passMissing.clear()
        passDepth = 0
        passNowMs = 0L
    }

    internal fun missingSizeForTests(resources: Resources): Int = missing[resources]?.size ?: 0
    internal fun namesSizeForTests(resources: Resources): Int = tables[resources]?.size ?: 0
}
