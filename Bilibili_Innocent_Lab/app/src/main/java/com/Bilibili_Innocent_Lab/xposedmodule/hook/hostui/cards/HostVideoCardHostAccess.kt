// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.cards

import android.content.Context
import android.os.SystemClock
import android.view.View
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import io.github.jichuo1.meguviz.android.extensions.isUiInNightMode
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.WeakHashMap

/** 只缓存宿主成员，不持有 Activity；宿主主题接口不可用时回退到系统模式。 */
internal class HostVideoCardHostAccess(
    loader: ClassLoader,
    private val cacheTtlMs: Long = NIGHT_CACHE_TTL_MS,
    private val clock: () -> Long = DEFAULT_CLOCK
) {
    private class NightCache(val night: Boolean, val uiMode: Int, val cachedAt: Long)

    private val dislikeItem = KavaMemberLookup.classOrNull(loader,
        "com.bilibili.pegasus.data.card.DislikeItemData")
    private val holderLock = Any()
    private val holderFields = HashMap<Class<*>, List<Field>>()
    private val useDefaultClock = clock === DEFAULT_CLOCK
    @Volatile
    private var systemClockAvailable = true
    @Volatile
    private var nightCache: NightCache? = null
    private val nightTheme = KavaMemberLookup.classOrNull(loader, "com.bilibili.lib.ui.util.NightTheme")
        ?.let { KavaMemberLookup.methodOrNull(it, "isNightTheme", Context::class.java) }
    private val roundCover = KavaMemberLookup.classOrNull(loader,
        "com.bilibili.app.comm.list.common.widget.RoundCircleFrameLayout")
    private val setRadius = roundCover?.let {
        KavaMemberLookup.methodOrNull(it, "setRadius", Float::class.javaPrimitiveType!!)
    }

    init {
        synchronized(instancesLock) { instances[this] = Unit }
    }

    fun isNight(context: Context): Boolean {
        val now = readNowMs()
        val configuration = context.resources?.configuration
        val uiMode = configuration?.uiMode ?: 0
        val cacheActive = isCacheActive(now)
        if (cacheActive) {
            val cached = nightCache
            if (cached != null && uiMode == cached.uiMode && now >= cached.cachedAt && now - cached.cachedAt < cacheTtlMs) {
                return cached.night
            }
        }
        val hostNight = runCatching { nightTheme?.invoke(null, context) as? Boolean }.getOrNull()
        val resolved = hostNight ?: (configuration?.isUiInNightMode == true)
        nightCache = if (cacheActive) NightCache(resolved, uiMode, now) else null
        return resolved
    }

    private fun readNowMs(): Long {
        if (!useDefaultClock) return clock()
        if (!systemClockAvailable) return 0L
        return try {
            SystemClock.uptimeMillis()
        } catch (_: Throwable) {
            systemClockAvailable = false
            0L
        }
    }

    fun setCoverRadius(view: View, radius: Float) {
        if (roundCover?.isInstance(view) == true) setRadius?.invoke(view, radius)
    }

    /** 反馈占位条目没有封面/标题，按宿主数据类型识别，不依赖文案或混淆后的 holder 名称。 */
    fun isDislikeHolder(holder: Any): Boolean {
        val itemType = dislikeItem ?: return false
        val type = holder.javaClass
        val fields = synchronized(holderLock) {
            holderFields[type] ?: run {
                if (holderFields.size >= MAX_HOLDER_FIELDS) holderFields.clear()
                KavaMemberLookup.fields(type, includeSuperclasses = true, makeAccessible = true) { field ->
                    !Modifier.isStatic(field.modifiers) && field.type.isAssignableFrom(itemType)
                }.also { holderFields[type] = it }
            }
        }
        return fields.any { field -> runCatching { itemType.isInstance(field.get(holder)) }.getOrDefault(false) }
    }

    fun trimCaches() {
        synchronized(holderLock) { holderFields.clear() }
        nightCache = null
    }

    private fun isCacheActive(now: Long): Boolean = cacheTtlMs > 0L && (clock !== DEFAULT_CLOCK || now > 0L)

    internal fun holderCacheSizeForTests(): Int = synchronized(holderLock) { holderFields.size }

    companion object {
        internal const val MAX_HOLDER_FIELDS = 128
        internal const val NIGHT_CACHE_TTL_MS = 250L
        private val DEFAULT_CLOCK: () -> Long = { runCatching { SystemClock.uptimeMillis() }.getOrDefault(0L) }
        private val instancesLock = Any()
        private val instances = WeakHashMap<HostVideoCardHostAccess, Unit>()

        fun trimAllCaches() {
            val snapshot = synchronized(instancesLock) { instances.keys.toList() }
            snapshot.forEach { it.trimCaches() }
        }
    }
}
