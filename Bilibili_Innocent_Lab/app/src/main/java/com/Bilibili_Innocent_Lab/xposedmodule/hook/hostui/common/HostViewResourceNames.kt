// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common

import android.content.res.Resources
import android.os.SystemClock
import android.util.SparseArray
import android.view.View
import java.util.WeakHashMap

/** UI 线程使用。资源名不随滚动或换肤变化；不同宿主/插件的资源表不能混用同一 id。 */
internal object HostViewResourceNames {
    private const val MISSING_TTL_MS = 10_000L
    private const val MAX_MISSING_PER_TABLE = 512

    private val tables = WeakHashMap<Resources, SparseArray<String>>()
    private val missing = WeakHashMap<Resources, HashMap<Int, Long>>()
    private var passDepth = 0
    private var passNowMs = 0L
    private var systemClockAvailable = true

    /** 同一帧同步遍历内复用时间戳，失败条目保留 10s 短 TTL（有界），避免每帧重复抛 NotFoundException。 */
    fun <T> inPass(block: () -> T): T {
        if (passDepth++ == 0) passNowMs = safeUptimeMs()
        try { return block() } finally {
            --passDepth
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
        val names = tables.getOrPut(resources) { SparseArray() }
        names[id]?.let { return it }
        val nowMs = if (passDepth > 0) passNowMs else safeUptimeMs()
        val missingTable = missing[resources]
        val recordedAt = missingTable?.get(id)
        if (recordedAt != null && nowMs >= recordedAt && nowMs - recordedAt < MISSING_TTL_MS) {
            return ""
        }
        return try {
            resources.getResourceEntryName(id).orEmpty().also { names.put(id, it) }
        } catch (_: Resources.NotFoundException) {
            val table = missingTable ?: HashMap<Int, Long>().also { missing[resources] = it }
            if (table.size >= MAX_MISSING_PER_TABLE) table.clear()
            table[id] = nowMs
            ""
        } catch (_: Throwable) {
            ""
        }
    }

    private fun safeUptimeMs(): Long {
        if (!systemClockAvailable) return 0L
        return try {
            SystemClock.uptimeMillis()
        } catch (_: Throwable) {
            systemClockAvailable = false
            0L
        }
    }
}
