// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import java.lang.reflect.Method

/**
 * 动态页 `DynTabReply` 协议级 copy-on-change 改写器。
 *
 * 经典竖屏（`ExhibitionFragment` → `MediatorFragment`）、宽屏/平板（`WideMediatorFragment`）与
 * 9.15+ Compose/KMP 动态页（`FollowingListCmpRootFragment` → `KDynamicMoss.dynTab`）统一由同一份
 * `DynTabReply`（及其线格式等价体 `KDynTabReply`）的 `screenTab` / `dynTab` 驱动默认选中与标签集合。
 * 在协议边界改写 `defaultTab` 与同城/校园项，不依赖 `MediatorFragment` 内部 `addTab`/`setText` 顺序，
 * 且天然保留用户当次会话内的手动切页行为。
 *
 * 严格遵循 copy-on-change：不修改 `defaultInstance`、无变化返回原引用、保留无关字段、构建后核验结果。
 */
internal class DynamicTabReplyRewriter private constructor(
    val replyClass: Class<*>,
    val parseFromBytes: Method?,
    private val defaultInstance: Any?,
    private val replyBuilder: ProtobufBuilderPlan,
    private val screenTab: ScreenTabMembers,
    private val dynTab: DynTabMembers?
) {

    internal data class RewriteResult(
        val reply: Any,
        val changed: Boolean,
        val removedCity: Boolean = false,
        val removedSchool: Boolean = false,
        val videoPreferred: Boolean = false,
        val error: Throwable? = null
    )

    private class ScreenTabMembers(
        val listGetter: Method,
        val clear: Method,
        val addAll: Method,
        val itemClass: Class<*>,
        val itemBuilder: ProtobufBuilderPlan,
        val getTitle: Method,
        val getName: Method,
        val getDefaultTab: Method,
        val setDefaultTab: Method
    )

    private class DynTabMembers(
        val listGetter: Method,
        val clear: Method,
        val addAll: Method,
        val itemClass: Class<*>,
        val itemBuilder: ProtobufBuilderPlan,
        val getTitle: Method,
        val getAnchor: Method,
        val getUri: Method?,
        val getDefaultTab: Method,
        val setDefaultTab: Method
    )

    private data class ListOutcome(
        val items: List<Any>,
        val expectedDefaults: BooleanArray,
        val changed: Boolean,
        val removedCity: Boolean,
        val removedSchool: Boolean,
        val videoPreferred: Boolean
    )

    fun rewrite(
        source: Any,
        hideCity: Boolean,
        hideSchool: Boolean,
        preferVideo: Boolean
    ): RewriteResult {
        if (!hideCity && !hideSchool && !preferVideo) return RewriteResult(source, changed = false)
        if (!replyClass.isInstance(source) || source === defaultInstance) {
            return RewriteResult(source, changed = false)
        }
        return runCatching {
            val screenOutcome = rewriteScreenTabs(source, hideCity, hideSchool, preferVideo)
            val dynOutcome = dynTab?.let { rewriteDynTabs(source, it, hideCity, hideSchool, preferVideo) }
            val screenChanged = screenOutcome?.changed == true
            val dynChanged = dynOutcome?.changed == true
            if (!screenChanged && !dynChanged) {
                return@runCatching RewriteResult(source, changed = false)
            }
            val rebuilt = replyBuilder.edit(source) { builder ->
                if (screenChanged && screenOutcome != null) {
                    screenTab.clear.invoke(builder)
                    screenTab.addAll.invoke(builder, screenOutcome.items)
                }
                if (dynChanged && dynOutcome != null && dynTab != null) {
                    dynTab.clear.invoke(builder)
                    dynTab.addAll.invoke(builder, dynOutcome.items)
                }
            }
            verifyRebuilt(rebuilt, screenOutcome.takeIf { screenChanged }, dynOutcome.takeIf { dynChanged })
            RewriteResult(
                reply = rebuilt,
                changed = true,
                removedCity = (screenOutcome?.removedCity == true) || (dynOutcome?.removedCity == true),
                removedSchool = (screenOutcome?.removedSchool == true) || (dynOutcome?.removedSchool == true),
                videoPreferred = (screenOutcome?.videoPreferred == true) || (dynOutcome?.videoPreferred == true)
            )
        }.getOrElse { failure ->
            RewriteResult(source, changed = false, error = failure)
        }
    }

    private fun rewriteScreenTabs(
        source: Any,
        hideCity: Boolean,
        hideSchool: Boolean,
        preferVideo: Boolean
    ): ListOutcome? {
        val rawList = screenTab.listGetter.invoke(source) as? List<*> ?: return null
        if (rawList.isEmpty()) return null
        val items = ArrayList<Any>(rawList.size)
        for (entry in rawList) {
            if (entry != null && screenTab.itemClass.isInstance(entry)) {
                items += entry
            }
        }
        if (items.isEmpty()) return null

        val kept = ArrayList<Any>(items.size)
        var removedCity = false
        var removedSchool = false
        for (item in items) {
            val title = screenTab.getTitle.invoke(item) as? String
            val name = screenTab.getName.invoke(item) as? String
            val hidden = DynamicTabsFeatureInstaller.hiddenKind(title, name, hideCity, hideSchool)
            if (hidden != null) {
                when (hidden) {
                    DynamicTabsFeatureInstaller.Companion.HiddenKind.CITY -> removedCity = true
                    DynamicTabsFeatureInstaller.Companion.HiddenKind.SCHOOL -> removedSchool = true
                }
            } else {
                kept += item
            }
        }
        val filteredChanged: Boolean
        val working: List<Any>
        if (kept.isEmpty()) {
            // 安全护栏：过滤不会清空整个标签列表。
            working = items
            filteredChanged = false
            removedCity = false
            removedSchool = false
        } else {
            working = kept
            filteredChanged = kept.size != items.size
        }

        val currentDefaults = BooleanArray(working.size) { index ->
            screenTab.getDefaultTab.invoke(working[index]) as? Boolean == true
        }
        val videoIndex = if (preferVideo) {
            working.indexOfFirst { item ->
                val title = screenTab.getTitle.invoke(item) as? String
                val name = screenTab.getName.invoke(item) as? String
                DynamicTabsFeatureInstaller.isVideoTab(title, name)
            }
        } else {
            -1
        }
        val targetDefaultIndex = when {
            videoIndex >= 0 -> videoIndex
            filteredChanged && currentDefaults.none { it } -> 0
            else -> -1
        }
        val expectedDefaults = BooleanArray(working.size) { index ->
            if (targetDefaultIndex >= 0) index == targetDefaultIndex else currentDefaults[index]
        }

        var defaultChanged = false
        val updatedItems = ArrayList<Any>(working.size)
        for (index in working.indices) {
            val item = working[index]
            val desired = expectedDefaults[index]
            if (currentDefaults[index] != desired) {
                val rebuiltItem = screenTab.itemBuilder.edit(item) { builder ->
                    screenTab.setDefaultTab.invoke(builder, desired)
                }
                updatedItems += rebuiltItem
                defaultChanged = true
            } else {
                updatedItems += item
            }
        }

        return ListOutcome(
            items = updatedItems,
            expectedDefaults = expectedDefaults,
            changed = filteredChanged || defaultChanged,
            removedCity = removedCity,
            removedSchool = removedSchool,
            videoPreferred = videoIndex >= 0 && defaultChanged
        )
    }

    private fun rewriteDynTabs(
        source: Any,
        members: DynTabMembers,
        hideCity: Boolean,
        hideSchool: Boolean,
        preferVideo: Boolean
    ): ListOutcome? {
        val rawList = members.listGetter.invoke(source) as? List<*> ?: return null
        if (rawList.isEmpty()) return null
        val items = ArrayList<Any>(rawList.size)
        for (entry in rawList) {
            if (entry != null && members.itemClass.isInstance(entry)) {
                items += entry
            }
        }
        if (items.isEmpty()) return null

        val kept = ArrayList<Any>(items.size)
        var removedCity = false
        var removedSchool = false
        for (item in items) {
            val title = members.getTitle.invoke(item) as? String
            val anchor = members.getAnchor.invoke(item) as? String
            val hidden = DynamicTabsFeatureInstaller.hiddenKind(title, anchor, hideCity, hideSchool)
            if (hidden != null) {
                when (hidden) {
                    DynamicTabsFeatureInstaller.Companion.HiddenKind.CITY -> removedCity = true
                    DynamicTabsFeatureInstaller.Companion.HiddenKind.SCHOOL -> removedSchool = true
                }
            } else {
                kept += item
            }
        }
        val filteredChanged: Boolean
        val working: List<Any>
        if (kept.isEmpty()) {
            working = items
            filteredChanged = false
            removedCity = false
            removedSchool = false
        } else {
            working = kept
            filteredChanged = kept.size != items.size
        }

        val currentDefaults = BooleanArray(working.size) { index ->
            members.getDefaultTab.invoke(working[index]) as? Boolean == true
        }
        // 仅当顶层 dynTab 自身存在独立“视频”页签（旧版顶栏双页签或 KMP top-tab 模式）时才改写 dynTab.defaultTab；
        // 现代单容器模式 dynTab 只有“动态/all”一个父容器，“视频”位于 screenTab 中，绝不清空父容器 defaultTab。
        val videoIndex = if (preferVideo) {
            working.indexOfFirst { item ->
                val title = members.getTitle.invoke(item) as? String
                val anchor = members.getAnchor.invoke(item) as? String
                val uri = members.getUri?.invoke(item) as? String
                DynamicTabsFeatureInstaller.isVideoDynTab(title, anchor, uri)
            }
        } else {
            -1
        }
        val targetDefaultIndex = when {
            videoIndex >= 0 -> videoIndex
            filteredChanged && currentDefaults.none { it } -> 0
            else -> -1
        }
        val expectedDefaults = BooleanArray(working.size) { index ->
            if (targetDefaultIndex >= 0) index == targetDefaultIndex else currentDefaults[index]
        }

        var defaultChanged = false
        val updatedItems = ArrayList<Any>(working.size)
        for (index in working.indices) {
            val item = working[index]
            val desired = expectedDefaults[index]
            if (currentDefaults[index] != desired) {
                val rebuiltItem = members.itemBuilder.edit(item) { builder ->
                    members.setDefaultTab.invoke(builder, desired)
                }
                updatedItems += rebuiltItem
                defaultChanged = true
            } else {
                updatedItems += item
            }
        }

        return ListOutcome(
            items = updatedItems,
            expectedDefaults = expectedDefaults,
            changed = filteredChanged || defaultChanged,
            removedCity = removedCity,
            removedSchool = removedSchool,
            videoPreferred = videoIndex >= 0 && defaultChanged
        )
    }

    private fun verifyRebuilt(
        rebuilt: Any,
        screenOutcome: ListOutcome?,
        dynOutcome: ListOutcome?
    ) {
        if (screenOutcome != null) {
            val actual = screenTab.listGetter.invoke(rebuilt) as? List<*>
                ?: error("rebuilt DynTabReply missing screenTabList")
            check(actual.size == screenOutcome.items.size) {
                "rebuilt screenTabList size mismatch: ${actual.size} != ${screenOutcome.items.size}"
            }
            for (index in actual.indices) {
                val item = checkNotNull(actual[index]) { "rebuilt screenTab[$index] is null" }
                val actualDefault = screenTab.getDefaultTab.invoke(item) as? Boolean == true
                check(actualDefault == screenOutcome.expectedDefaults[index]) {
                    "rebuilt screenTab[$index].defaultTab mismatch"
                }
            }
        }
        if (dynOutcome != null && dynTab != null) {
            val actual = dynTab.listGetter.invoke(rebuilt) as? List<*>
                ?: error("rebuilt DynTabReply missing dynTabList")
            check(actual.size == dynOutcome.items.size) {
                "rebuilt dynTabList size mismatch: ${actual.size} != ${dynOutcome.items.size}"
            }
            for (index in actual.indices) {
                val item = checkNotNull(actual[index]) { "rebuilt dynTab[$index] is null" }
                val actualDefault = dynTab.getDefaultTab.invoke(item) as? Boolean == true
                check(actualDefault == dynOutcome.expectedDefaults[index]) {
                    "rebuilt dynTab[$index].defaultTab mismatch"
                }
            }
        }
    }

    companion object {
        const val DYN_TAB_REPLY_CLASS = "com.bapis.bilibili.app.dynamic.v2.DynTabReply"
        const val DYN_SCREEN_TAB_CLASS = "com.bapis.bilibili.app.dynamic.v2.DynScreenTab"
        const val DYN_TAB_CLASS = "com.bapis.bilibili.app.dynamic.v2.DynTab"
        const val DYN_TAB_REQ_CLASS = "com.bapis.bilibili.app.dynamic.v2.DynTabReq"
        const val DYNAMIC_MOSS_CLASS = "com.bapis.bilibili.app.dynamic.v2.DynamicMoss"
        const val K_DYNAMIC_MOSS_CLASS = "com.bapis.bilibili.app.dynamic.v2.KDynamicMoss"

        fun resolve(loader: ClassLoader): DynamicTabReplyRewriter? {
            val replyClass = KavaMemberLookup.classOrNull(loader, DYN_TAB_REPLY_CLASS) ?: return null
            val replyBuilder = ProtobufBuilderPlan.resolve(replyClass) ?: return null
            val screenTab = resolveScreenTab(loader, replyClass, replyBuilder) ?: return null
            val dynTab = resolveDynTab(loader, replyClass, replyBuilder)
            val parseFromBytes = KavaMemberLookup.methodOrNull(replyClass, "parseFrom", classOf<ByteArray>())
                ?.takeIf { it.isStatic && replyClass.isAssignableFrom(it.returnType) }
            val defaultInstance = KavaMemberLookup.methodOrNull(replyClass, "getDefaultInstance")
                ?.takeIf { it.isStatic && it.parameterCount == 0 }
                ?.let { method -> runCatching { method.invoke(null)?.takeIf(replyClass::isInstance) }.getOrNull() }
            return DynamicTabReplyRewriter(
                replyClass = replyClass,
                parseFromBytes = parseFromBytes,
                defaultInstance = defaultInstance,
                replyBuilder = replyBuilder,
                screenTab = screenTab,
                dynTab = dynTab
            )
        }

        private fun resolveScreenTab(
            loader: ClassLoader,
            replyClass: Class<*>,
            replyBuilder: ProtobufBuilderPlan
        ): ScreenTabMembers? {
            val itemClass = KavaMemberLookup.classOrNull(loader, DYN_SCREEN_TAB_CLASS) ?: return null
            val listGetter = listNoArg(replyClass, "getScreenTabList") ?: return null
            val clear = replyBuilder.method("clearScreenTab") ?: return null
            val addAll = replyBuilder.method("addAllScreenTab", classOf<Iterable<*>>()) ?: return null
            val itemBuilder = ProtobufBuilderPlan.resolve(itemClass) ?: return null
            val getTitle = stringNoArg(itemClass, "getTitle") ?: return null
            val getName = stringNoArg(itemClass, "getName") ?: return null
            val getDefaultTab = booleanNoArg(itemClass, "getDefaultTab") ?: return null
            val setDefaultTab = itemBuilder.method("setDefaultTab", Boolean::class.javaPrimitiveType!!)
                ?: return null
            return ScreenTabMembers(
                listGetter = listGetter,
                clear = clear,
                addAll = addAll,
                itemClass = itemClass,
                itemBuilder = itemBuilder,
                getTitle = getTitle,
                getName = getName,
                getDefaultTab = getDefaultTab,
                setDefaultTab = setDefaultTab
            )
        }

        private fun resolveDynTab(
            loader: ClassLoader,
            replyClass: Class<*>,
            replyBuilder: ProtobufBuilderPlan
        ): DynTabMembers? {
            val itemClass = KavaMemberLookup.classOrNull(loader, DYN_TAB_CLASS) ?: return null
            val listGetter = listNoArg(replyClass, "getDynTabList") ?: return null
            val clear = replyBuilder.method("clearDynTab") ?: return null
            val addAll = replyBuilder.method("addAllDynTab", classOf<Iterable<*>>()) ?: return null
            val itemBuilder = ProtobufBuilderPlan.resolve(itemClass) ?: return null
            val getTitle = stringNoArg(itemClass, "getTitle") ?: return null
            val getAnchor = stringNoArg(itemClass, "getAnchor") ?: return null
            val getUri = stringNoArg(itemClass, "getUri")
            val getDefaultTab = booleanNoArg(itemClass, "getDefaultTab") ?: return null
            val setDefaultTab = itemBuilder.method("setDefaultTab", Boolean::class.javaPrimitiveType!!)
                ?: return null
            return DynTabMembers(
                listGetter = listGetter,
                clear = clear,
                addAll = addAll,
                itemClass = itemClass,
                itemBuilder = itemBuilder,
                getTitle = getTitle,
                getAnchor = getAnchor,
                getUri = getUri,
                getDefaultTab = getDefaultTab,
                setDefaultTab = setDefaultTab
            )
        }

        private fun listNoArg(owner: Class<*>, name: String): Method? =
            KavaMemberLookup.inheritedMethodOrNull(owner, name)
                ?.takeIf { !it.isStatic && List::class.java.isAssignableFrom(it.returnType) }

        private fun stringNoArg(owner: Class<*>, name: String): Method? =
            KavaMemberLookup.inheritedMethodOrNull(owner, name)
                ?.takeIf { !it.isStatic && it.returnType == String::class.java }

        private fun booleanNoArg(owner: Class<*>, name: String): Method? =
            KavaMemberLookup.inheritedMethodOrNull(owner, name)
                ?.takeIf { !it.isStatic && it.returnType == Boolean::class.javaPrimitiveType }
    }
}
