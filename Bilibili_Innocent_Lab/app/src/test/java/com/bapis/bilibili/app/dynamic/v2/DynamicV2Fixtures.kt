// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bapis.bilibili.app.dynamic.v2

// From DynamicCopyFixtures.kt
data class DynamicItem(val text: String = "", private val privilege: Boolean? = null, private val promotion: Int? = null) {
    private val modules = listOf(Module(ModuleDesc(text), promotion))
    private val extendModel = FixtureDynamicExtend(privilege)
    var moduleReads = 0
        private set
    fun getModulesList(): List<Module> { moduleReads++; return modules }
    fun getExtend() = extendModel
}
class FixtureDynamicExtend(private val privilege: Boolean?) {
    fun hasOnlyFansProperty() = privilege != null
    fun getOnlyFansProperty() = FixtureOnlyFansProperty(privilege == true)
}
class FixtureOnlyFansProperty(private val granted: Boolean) { fun getHasPrivilege() = granted }
class FixtureAdditional(private val value: Int) { fun getTypeValue() = value }
class Module(private val description: ModuleDesc, private val promotion: Int? = null) {
    fun hasModuleDesc() = true
    fun getModuleDesc() = description
    fun hasModuleAdditional() = promotion != null
    fun getModuleAdditional() = FixtureAdditional(promotion ?: 0)
}
class ModuleDesc(private val text: String) { fun getText() = text }
data class DynamicList(val items: List<DynamicItem> = emptyList(), val historyOffset: String = "next") {
    fun getListList() = items
    fun getList(index: Int) = items[index]
    class Builder(private val original: DynamicList) {
        private var items = original.items
        fun clearList() = apply { items = emptyList() }
        fun addAllList(values: Iterable<DynamicItem>) = apply { items = values.toList() }
        fun build() = original.copy(items = items)
    }
    companion object { @JvmStatic fun newBuilder(original: DynamicList) = Builder(original) }
}

data class DynRcmdReply(val items: DynamicList = DynamicList(), val regionRcmd: Any = Any()) {
    fun getDynamicList() = items

    class Builder(private val original: DynRcmdReply) {
        private var items = original.items
        fun setDynamicList(value: DynamicList) = apply { items = value }
        fun build() = original.copy(items = items)
    }

    companion object {
        private val DEFAULT = DynRcmdReply()
        @JvmStatic fun getDefaultInstance() = DEFAULT
        @JvmStatic fun newBuilder(original: DynRcmdReply) = Builder(original)
    }
}
data class UpListItem(val live: Int, val position: Long, val fail: Boolean = false) {
    fun getLiveStateValue() = live
    class Builder(private val original: UpListItem) {
        private var position = original.position
        fun setPos(value: Long) = apply { check(!original.fail); position = value }
        fun build() = UpListItem(original.live, position)
    }
    companion object { @JvmStatic fun newBuilder(original: UpListItem) = Builder(original) }
}
data class CardVideoUpList(
    val first: List<UpListItem> = emptyList(), val second: List<UpListItem> = emptyList(),
    val failSecond: Boolean = false
) {
    fun getListList() = first
    fun getListSecondList() = second
    class Builder(private val original: CardVideoUpList) {
        private var first = original.first
        private var second = original.second
        fun clearList() = apply { first = emptyList() }
        fun addAllList(values: Iterable<UpListItem>) = apply { first = values.toList() }
        fun clearListSecond() = apply { second = emptyList() }
        fun addAllListSecond(values: Iterable<UpListItem>) = apply {
            check(!original.failSecond); second = values.toList()
        }
        fun build() = CardVideoUpList(first, second)
    }
    companion object { @JvmStatic fun newBuilder(original: CardVideoUpList) = Builder(original) }
}
data class DynAllReply(
    val items: DynamicList = DynamicList(), val ups: CardVideoUpList = CardVideoUpList(),
    val topic: Boolean = true, val unrelated: Any = Any(), val failBuild: Boolean = false,
    val upPresent: Boolean = true, val failClear: Boolean = false
) {
    fun getDynamicList() = items
    fun getUpList() = ups
    fun hasUpList() = upPresent
    fun hasTopicList() = topic
    class Builder(private val original: DynAllReply) {
        private var items = original.items
        private var ups = original.ups
        private var topic = original.topic
        private var upPresent = original.upPresent
        fun clearUpList() = apply { if (!original.failClear) { ups = CardVideoUpList(); upPresent = false } }
        fun setDynamicList(value: DynamicList) = apply { items = value }
        fun setUpList(value: CardVideoUpList) = apply { ups = value }
        fun clearTopicList() = apply { topic = false }
        fun build(): DynAllReply {
            check(!original.failBuild)
            return DynAllReply(items, ups, topic, original.unrelated, upPresent = upPresent)
        }
    }
    companion object {
        private val DEFAULT = DynAllReply(topic = false, upPresent = false)
        @JvmStatic fun getDefaultInstance() = DEFAULT
        @JvmStatic fun newBuilder(original: DynAllReply) = Builder(original)
    }
}
data class DynVideoReply(val ups: CardVideoUpList = CardVideoUpList(), val upPresent: Boolean = true,
    val items: DynamicList = DynamicList(), val unrelated: Any = Any()) {
    fun getVideoUpList() = ups
    fun hasVideoUpList() = upPresent
    fun getDynamicList() = items
    class Builder(private val original: DynVideoReply) {
        private var present = original.upPresent
        private var ups = original.ups
        private var items = original.items
        fun clearVideoUpList() = apply { present = false; ups = CardVideoUpList() }
        fun setDynamicList(value: DynamicList) = apply { items = value }
        fun build() = DynVideoReply(ups, present, items, original.unrelated)
    }
    companion object {
        private val DEFAULT = DynVideoReply(upPresent = false)
        @JvmStatic fun getDefaultInstance() = DEFAULT
        @JvmStatic fun newBuilder(original: DynVideoReply) = Builder(original)
    }
}
@Suppress("UNUSED_PARAMETER")
class DynamicMoss {
    fun executeDynAll(request: Any): DynAllReply = DynAllReply(unrelated = request)
    fun executeDynVideo(request: Any): DynVideoReply = DynVideoReply(unrelated = request)
    fun dynAll(request: Any, handler: com.bilibili.lib.moss.api.MossResponseHandler) = Unit
    fun dynVideo(request: Any, handler: com.bilibili.lib.moss.api.MossResponseHandler) = Unit
    fun executeDynAllPersonal(request: Any): DynAllPersonalReply = DynAllPersonalReply()
    fun executeDynVideoPersonal(request: Any): DynVideoPersonalReply = DynVideoPersonalReply()
    fun dynAllPersonal(request: Any, handler: com.bilibili.lib.moss.api.MossResponseHandler) = Unit
    fun dynVideoPersonal(request: Any, handler: com.bilibili.lib.moss.api.MossResponseHandler) = Unit
    fun executeFeedFilter(request: Any): FeedFilterReply = FeedFilterReply()
    fun feedFilter(request: Any, handler: com.bilibili.lib.moss.api.MossResponseHandler) = Unit
    fun executeDynFriend(request: Any): DynFriendReply = DynFriendReply()
    fun dynFriend(request: Any, handler: com.bilibili.lib.moss.api.MossResponseHandler) = Unit
    fun executeDynUnLoginRcmd(request: Any): DynRcmdReply = DynRcmdReply()
    fun dynUnLoginRcmd(request: Any, handler: com.bilibili.lib.moss.api.MossResponseHandler) = Unit
    fun executeDynTab(request: DynTabReq): DynTabReply = DynTabReply()
    fun dynTab(request: DynTabReq, handler: com.bilibili.lib.moss.api.MossResponseHandler) = Unit
}

data class DynTabReq(val teenagersMode: Int = 0)

data class DynScreenTab(
    val title: String = "",
    val name: String = "",
    val defaultTab: Boolean = false,
    val titleExtra: String = ""
) {
    class Builder(private val original: DynScreenTab) {
        private var defaultTab = original.defaultTab
        fun setDefaultTab(value: Boolean) = apply { defaultTab = value }
        fun build() = original.copy(defaultTab = defaultTab)
    }

    companion object {
        @JvmStatic fun newBuilder(original: DynScreenTab) = Builder(original)
    }
}

data class DynTab(
    val title: String = "",
    val anchor: String = "",
    val uri: String = "",
    val defaultTab: Boolean = false
) {
    class Builder(private val original: DynTab) {
        private var defaultTab = original.defaultTab
        fun setDefaultTab(value: Boolean) = apply { defaultTab = value }
        fun build() = original.copy(defaultTab = defaultTab)
    }

    companion object {
        @JvmStatic fun newBuilder(original: DynTab) = Builder(original)
    }
}

data class DynTabReply(
    val screenTabs: List<DynScreenTab> = emptyList(),
    val dynTabs: List<DynTab> = emptyList(),
    val abTestVars: Map<String, String> = emptyMap(),
    val failBuild: Boolean = false,
    val corruptBuild: Boolean = false
) {
    fun getScreenTabList() = screenTabs
    fun getDynTabList() = dynTabs
    fun getAbTestVarsMap() = abTestVars

    fun toByteArray(): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        java.io.DataOutputStream(out).use { data ->
            data.writeInt(screenTabs.size)
            for (tab in screenTabs) {
                data.writeUTF(tab.title)
                data.writeUTF(tab.name)
                data.writeBoolean(tab.defaultTab)
                data.writeUTF(tab.titleExtra)
            }
            data.writeInt(dynTabs.size)
            for (tab in dynTabs) {
                data.writeUTF(tab.title)
                data.writeUTF(tab.anchor)
                data.writeUTF(tab.uri)
                data.writeBoolean(tab.defaultTab)
            }
            data.writeInt(abTestVars.size)
            for ((k, v) in abTestVars) {
                data.writeUTF(k)
                data.writeUTF(v)
            }
        }
        return out.toByteArray()
    }

    class Builder(private val original: DynTabReply) {
        private var screenTabs = original.screenTabs
        private var dynTabs = original.dynTabs
        fun clearScreenTab() = apply { screenTabs = emptyList() }
        fun addAllScreenTab(values: Iterable<DynScreenTab>) = apply { screenTabs = values.toList() }
        fun clearDynTab() = apply { dynTabs = emptyList() }
        fun addAllDynTab(values: Iterable<DynTab>) = apply { dynTabs = values.toList() }
        fun build(): DynTabReply {
            check(!original.failBuild) { "simulated build failure" }
            return if (original.corruptBuild) {
                original.copy(screenTabs = original.screenTabs, dynTabs = original.dynTabs)
            } else {
                original.copy(screenTabs = screenTabs, dynTabs = dynTabs)
            }
        }
    }

    companion object {
        private val DEFAULT = DynTabReply()
        @JvmStatic fun getDefaultInstance() = DEFAULT
        @JvmStatic fun newBuilder(original: DynTabReply) = Builder(original)
        @JvmStatic fun parseFrom(bytes: ByteArray): DynTabReply {
            if (bytes.isEmpty()) return DEFAULT
            return java.io.DataInputStream(java.io.ByteArrayInputStream(bytes)).use { data ->
                val screenCount = data.readInt()
                val screens = ArrayList<DynScreenTab>(screenCount)
                repeat(screenCount) {
                    screens += DynScreenTab(
                        title = data.readUTF(),
                        name = data.readUTF(),
                        defaultTab = data.readBoolean(),
                        titleExtra = data.readUTF()
                    )
                }
                val dynCount = data.readInt()
                val dyns = ArrayList<DynTab>(dynCount)
                repeat(dynCount) {
                    dyns += DynTab(
                        title = data.readUTF(),
                        anchor = data.readUTF(),
                        uri = data.readUTF(),
                        defaultTab = data.readBoolean()
                    )
                }
                val varCount = data.readInt()
                val vars = linkedMapOf<String, String>()
                repeat(varCount) {
                    val key = data.readUTF()
                    vars[key] = data.readUTF()
                }
                DynTabReply(screens, dyns, vars)
            }
        }
    }
}

// From DynamicRootReplyFixtures.kt
data class DynamicRootPaging(
    val offset: String = "next", val readOffset: String = "read", val hasMore: Boolean = true,
    val relation: Any = Any(), val additionUp: Any = Any(), val title: String = "title", val titleSub: String = "subtitle"
)

data class DynAllPersonalReply(
    val items: List<DynamicItem> = emptyList(), val paging: DynamicRootPaging = DynamicRootPaging(),
    val failBuild: Boolean = false
) {
    fun getListList() = items
    fun getList(index: Int) = items[index]
    fun getOffset() = paging.offset
    fun getReadOffset() = paging.readOffset
    fun getHasMore() = paging.hasMore
    class Builder(private val original: DynAllPersonalReply) {
        private var items = original.items
        fun clearList() = apply { items = emptyList() }
        fun addAllList(values: Iterable<DynamicItem>) = apply { items = values.toList() }
        fun build(): DynAllPersonalReply {
            check(!original.failBuild)
            return DynAllPersonalReply(items, original.paging)
        }
    }
    companion object {
        private val DEFAULT = DynAllPersonalReply()
        @JvmStatic fun getDefaultInstance() = DEFAULT
        @JvmStatic fun newBuilder(original: DynAllPersonalReply) = Builder(original)
    }
}

data class DynVideoPersonalReply(
    val items: List<DynamicItem> = emptyList(), val paging: DynamicRootPaging = DynamicRootPaging(),
    val failBuild: Boolean = false
) {
    fun getListList() = items
    fun getList(index: Int) = items[index]
    fun getOffset() = paging.offset
    fun getReadOffset() = paging.readOffset
    fun getHasMore() = paging.hasMore
    class Builder(private val original: DynVideoPersonalReply) {
        private var items = original.items
        fun clearList() = apply { items = emptyList() }
        fun addAllList(values: Iterable<DynamicItem>) = apply { items = values.toList() }
        fun build(): DynVideoPersonalReply {
            check(!original.failBuild)
            return DynVideoPersonalReply(items, original.paging)
        }
    }
    companion object {
        private val DEFAULT = DynVideoPersonalReply()
        @JvmStatic fun getDefaultInstance() = DEFAULT
        @JvmStatic fun newBuilder(original: DynVideoPersonalReply) = Builder(original)
    }
}

data class FeedFilterReply(val items: List<DynamicItem> = emptyList(), val paging: DynamicRootPaging = DynamicRootPaging()) {
    fun getListList() = items
    fun getList(index: Int) = items[index]
    fun getOffset() = paging.offset
    fun getHasMore() = paging.hasMore
    class Builder(private val original: FeedFilterReply) {
        private var items = original.items
        fun clearList() = apply { items = emptyList() }
        fun addAllList(values: Iterable<DynamicItem>) = apply { items = values.toList() }
        fun build() = FeedFilterReply(items, original.paging)
    }
    companion object {
        private val DEFAULT = FeedFilterReply()
        @JvmStatic fun getDefaultInstance() = DEFAULT
        @JvmStatic fun newBuilder(original: FeedFilterReply) = Builder(original)
    }
}

data class DynFriendReply(val items: List<DynamicItem> = emptyList(), val paging: DynamicRootPaging = DynamicRootPaging()) {
    fun getDynListList() = items
    fun getDynList(index: Int) = items[index]
    fun getOffset() = paging.offset
    fun getHasMore() = paging.hasMore
    class Builder(private val original: DynFriendReply) {
        private var items = original.items
        fun clearDynList() = apply { items = emptyList() }
        fun addAllDynList(values: Iterable<DynamicItem>) = apply { items = values.toList() }
        fun build() = DynFriendReply(items, original.paging)
    }
    companion object {
        private val DEFAULT = DynFriendReply()
        @JvmStatic fun getDefaultInstance() = DEFAULT
        @JvmStatic fun newBuilder(original: DynFriendReply) = Builder(original)
    }
}
