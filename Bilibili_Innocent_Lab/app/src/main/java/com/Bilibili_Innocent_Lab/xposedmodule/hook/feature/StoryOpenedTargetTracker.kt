// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * 用户显式点开进入 Story 播放页的目标稿件/直播间身份（覆盖 8.84 – 9.25+ 全系列 Story 入口）。
 *
 * 仅代表用户在首页推荐、搜索、空间、深链（如 `bilibili://story/<aid>?cid=...&avid=...`）或详情页主动打开的那一条，
 * 用于在 `StoryPurifyFeatureInstaller` 过滤响应与播放器列表时放行该目标稿件，防止宿主判定首位变化并弹出
 * “视频不见了，已为你推荐其他精彩内容” 后强制换播；后续推荐流、续页及其他条目仍严格按规则净化。
 */
internal data class StoryOpenedTarget(
    val aid: Long? = null,
    val bvid: String? = null,
    val cid: Long? = null,
    val roomId: Long? = null
) {
    val hasIdentity: Boolean
        get() = aid != null || bvid != null || roomId != null || cid != null

    /**
     * 按最权威且无歧义的标识符比对当前 `StoryDetail` 条目：
     * - 存在 `aid` 且条目也给出有效 `aid` 时直接按 `aid` 精确判定（即使服务端更新 `cid` 也不误杀）；
     * - 否则按 `bvid` 或直播 `roomId` 判定；
     * - 仅当入口完全未提供 `aid`/`bvid`/`roomId`（仅在预加载载荷给出 `cid`）时才退化按 `cid` 比对。
     */
    fun matches(
        itemAid: Long? = null,
        itemBvid: String? = null,
        itemCid: Long? = null,
        itemRoomId: Long? = null
    ): Boolean {
        if (aid != null && itemAid != null && itemAid > 0L) {
            return itemAid == aid
        }
        val normalizedItemBvid = itemBvid?.trim()?.takeIf(String::isNotEmpty)
        if (bvid != null && normalizedItemBvid != null) {
            return normalizedItemBvid == bvid
        }
        if (roomId != null && itemRoomId != null && itemRoomId > 0L) {
            return itemRoomId == roomId
        }
        if (aid == null && bvid == null && roomId == null && cid != null && itemCid != null && itemCid > 0L) {
            return itemCid == cid
        }
        return false
    }

    companion object {
        internal const val BLROUTER_PURE_URL_EXTRA = "blrouter.pureurl"
        private const val INTENT_URI_EXTRA = "uri"
        private const val AID_EXTRA = "aid"
        private const val AVID_EXTRA = "avid"
        private const val BVID_EXTRA = "bvid"
        private const val CID_EXTRA = "cid"
        private const val ROOM_ID_EXTRA = "room_id"
        private const val ROOMID_EXTRA = "roomid"
        private const val PLAYER_PRELOAD_EXTRA = "player_preload"
        private const val STORY_ITEM_EXTRA = "story_item"

        /** 纯 Kotlin 目标解析入口，复用 [HomeVerticalDetailRoutePolicy] 单一真源 URI/ID 规范。 */
        fun fromSignals(
            dataUri: String? = null,
            pureUrl: String? = null,
            uriExtra: String? = null,
            aidExtra: Any? = null,
            avidExtra: Any? = null,
            bvidExtra: Any? = null,
            cidExtra: Any? = null,
            roomIdExtra: Any? = null,
            playerPreloadExtra: String? = null,
            seedTarget: StoryOpenedTarget? = null
        ): StoryOpenedTarget? {
            var aid: Long? = null
            var bvid: String? = null
            var cid: Long? = null
            var roomId: Long? = null

            fun mergeUri(raw: String?) {
                val parsed = HomeVerticalDetailRoutePolicy.extractStoryUriTarget(raw) ?: return
                if (aid == null && parsed.aid != null) aid = parsed.aid
                if (bvid == null && parsed.bvid != null) bvid = parsed.bvid
                if (cid == null && parsed.cid != null) cid = parsed.cid
                if (roomId == null && parsed.roomId != null) roomId = parsed.roomId
            }

            mergeUri(dataUri)
            if (pureUrl != dataUri) mergeUri(pureUrl)
            if (uriExtra != dataUri && uriExtra != pureUrl) mergeUri(uriExtra)

            if (aid == null) aid = parsePositiveAid(aidExtra) ?: parsePositiveAid(avidExtra)
            if (bvid == null) bvid = parseBvid(bvidExtra)
            if (cid == null) cid = parsePositiveLong(cidExtra)
            if (roomId == null) roomId = parsePositiveLong(roomIdExtra)

            if (playerPreloadExtra != null) {
                if (aid == null) aid = HomeVerticalDetailRoutePolicy.parsePlayerPreloadAid(playerPreloadExtra)
                if (cid == null) cid = HomeVerticalDetailRoutePolicy.parsePlayerPreloadCid(playerPreloadExtra)
            }

            if (seedTarget != null) {
                if (aid == null) aid = seedTarget.aid
                if (bvid == null) bvid = seedTarget.bvid
                if (cid == null) cid = seedTarget.cid
                if (roomId == null) roomId = seedTarget.roomId
            }

            if (aid == null && bvid == null && cid == null && roomId == null) return null
            return StoryOpenedTarget(aid = aid, bvid = bvid, cid = cid, roomId = roomId)
        }

        fun fromIntent(
            intent: Intent?,
            readSeedItem: (Any) -> StoryOpenedTarget? = { null }
        ): StoryOpenedTarget? {
            if (intent == null) return null
            val dataUri = runCatching { intent.data?.toString() }.getOrNull()
            // 快速路径：若 data URI 已给出明确主键（aid / bvid / roomId），直接返回，零 Intent.extras 反序列化。
            val fromDataOnly = fromSignals(dataUri = dataUri)
            if (fromDataOnly != null &&
                (fromDataOnly.aid != null || fromDataOnly.bvid != null || fromDataOnly.roomId != null)
            ) {
                return fromDataOnly
            }
            val extras: Bundle? = runCatching { intent.extras }.getOrNull()
            fun extraValue(key: String): Any? = runCatching {
                @Suppress("DEPRECATION")
                extras?.get(key)
            }.getOrNull()

            val pureUrl = extraValue(BLROUTER_PURE_URL_EXTRA) as? String
            val uriExtra = extraValue(INTENT_URI_EXTRA) as? String
            val aidExtra = extraValue(AID_EXTRA)
            val avidExtra = extraValue(AVID_EXTRA)
            val bvidExtra = extraValue(BVID_EXTRA)
            val cidExtra = extraValue(CID_EXTRA)
            val roomIdExtra = extraValue(ROOM_ID_EXTRA) ?: extraValue(ROOMID_EXTRA)
            val playerPreload = extraValue(PLAYER_PRELOAD_EXTRA) as? String
            val seedTarget = extraValue(STORY_ITEM_EXTRA)?.let { item ->
                runCatching { readSeedItem(item) }.getOrNull()
            }
            return fromSignals(
                dataUri = dataUri,
                pureUrl = pureUrl,
                uriExtra = uriExtra,
                aidExtra = aidExtra,
                avidExtra = avidExtra,
                bvidExtra = bvidExtra,
                cidExtra = cidExtra,
                roomIdExtra = roomIdExtra,
                playerPreloadExtra = playerPreload,
                seedTarget = seedTarget
            )
        }

        /** 廉价归属门禁：识别标准 Story Activity 家族与携带严格 Story 路由的容器 Activity。 */
        fun isTrackedStoryActivity(activityClassName: String?, intent: Intent?): Boolean {
            if (HomeVerticalDetailRoutePolicy.isStoryActivityClassName(activityClassName)) {
                return true
            }
            val dataUri = runCatching { intent?.data?.toString() }.getOrNull()
            if (HomeVerticalDetailRoutePolicy.isStrictStoryVideoRoute(dataUri)) {
                return true
            }
            if (HomeVerticalDetailRoutePolicy.isVertexActivityClassName(activityClassName)) {
                val pureUrl = runCatching { intent?.getStringExtra(BLROUTER_PURE_URL_EXTRA) }.getOrNull()
                if (HomeVerticalDetailRoutePolicy.isStrictStoryVideoRoute(pureUrl)) {
                    return true
                }
            }
            return false
        }

        internal fun parsePositiveAid(raw: Any?): Long? {
            when (raw) {
                is Number -> return raw.toLong().takeIf { it > 0L }
                is CharSequence -> {
                    val identity = HomeVerticalDetailRoutePolicy.canonicalIdentity(raw.toString())
                    if (identity?.kind == CanonicalHomeVideoId.Kind.AID) {
                        return identity.value.toLongOrNull()?.takeIf { it > 0L }
                    }
                    return null
                }
                else -> return null
            }
        }

        internal fun parseBvid(raw: Any?): String? {
            val text = (raw as? CharSequence)?.toString() ?: return null
            val identity = HomeVerticalDetailRoutePolicy.canonicalIdentity(text) ?: return null
            return identity.value.takeIf { identity.kind == CanonicalHomeVideoId.Kind.BV }
        }

        internal fun parsePositiveLong(raw: Any?): Long? = when (raw) {
            is Number -> raw.toLong().takeIf { it > 0L }
            is CharSequence -> raw.toString().trim().toLongOrNull()?.takeIf { it > 0L }
            else -> null
        }
    }
}

/** 安装期预解析的 `StoryDetail` 身份读取器，热路径零反射查找，缺字段优雅降级。 */
internal class StoryDetailIdentityAccessors(
    private val aidGetter: Method? = null,
    private val bvidGetter: Method? = null,
    private val cidGetter: Method? = null,
    private val roomIdGetter: Method? = null,
    private val paramGetter: Method? = null
) {
    val isAvailable: Boolean
        get() = aidGetter != null || bvidGetter != null || cidGetter != null ||
            roomIdGetter != null || paramGetter != null

    /**
     * 仅在条目已命中过滤规则且存在活跃目标时调用：按目标携带的字段按需反射最少 getter。
     */
    fun matches(item: Any, target: StoryOpenedTarget): Boolean {
        if (!isAvailable) return false
        val itemAid = if (target.aid != null) readAid(item) else null
        if (target.aid != null && itemAid != null && itemAid > 0L) {
            return itemAid == target.aid
        }
        val itemBvid = if (target.bvid != null) readBvid(item) else null
        if (target.bvid != null && itemBvid != null) {
            return itemBvid == target.bvid
        }
        val itemRoomId = if (target.roomId != null) readRoomId(item) else null
        if (target.roomId != null && itemRoomId != null && itemRoomId > 0L) {
            return itemRoomId == target.roomId
        }
        if (target.aid == null && target.bvid == null && target.roomId == null && target.cid != null) {
            val itemCid = readCid(item)
            return itemCid != null && itemCid > 0L && itemCid == target.cid
        }
        return false
    }

    fun readIdentity(item: Any): StoryOpenedTarget? {
        if (!isAvailable) return null
        val aid = readAid(item)
        val bvid = readBvid(item)
        val cid = readCid(item)
        val roomId = readRoomId(item)
        if (aid == null && bvid == null && cid == null && roomId == null) return null
        return StoryOpenedTarget(aid = aid, bvid = bvid, cid = cid, roomId = roomId)
    }

    private fun readAid(item: Any): Long? {
        val direct = invokePositiveLong(aidGetter, item)
        if (direct != null) return direct
        val param = invokeString(paramGetter, item)
        return StoryOpenedTarget.parsePositiveAid(param)
    }

    private fun readBvid(item: Any): String? =
        StoryOpenedTarget.parseBvid(invokeString(bvidGetter, item))

    private fun readCid(item: Any): Long? = invokePositiveLong(cidGetter, item)

    private fun readRoomId(item: Any): Long? = invokePositiveLong(roomIdGetter, item)

    private fun invokePositiveLong(method: Method?, target: Any): Long? {
        if (method == null || !method.declaringClass.isInstance(target)) return null
        val value = runCatching { method.invoke(target) }.getOrNull() ?: return null
        return StoryOpenedTarget.parsePositiveLong(value)
    }

    private fun invokeString(method: Method?, target: Any): String? {
        if (method == null || !method.declaringClass.isInstance(target)) return null
        return runCatching { method.invoke(target) as? String }.getOrNull()
    }

    companion object {
        private val EMPTY = StoryDetailIdentityAccessors()

        fun resolve(storyClass: Class<*>?): StoryDetailIdentityAccessors {
            if (storyClass == null) return EMPTY
            fun zeroArg(name: String, accept: (Class<*>) -> Boolean): Method? =
                KavaMemberLookup.publicMethodOrNull(storyClass, name)
                    ?.takeIf { !Modifier.isStatic(it.modifiers) && accept(it.returnType) }

            val isIdType: (Class<*>) -> Boolean = { type ->
                type == Long::class.javaPrimitiveType ||
                    type == Long::class.javaObjectType ||
                    type == Int::class.javaPrimitiveType ||
                    type == Int::class.javaObjectType ||
                    type == String::class.java
            }
            val isStr: (Class<*>) -> Boolean = { it == String::class.java }
            return StoryDetailIdentityAccessors(
                aidGetter = zeroArg("getAid", isIdType),
                bvidGetter = zeroArg("getBvid", isStr),
                cidGetter = zeroArg("getCid", isIdType),
                roomIdGetter = zeroArg("getRoomId", isIdType),
                paramGetter = zeroArg("getParam", isStr)
            )
        }
    }
}

/**
 * 线程安全、无界防泄漏的 Story 显式打开目标会话表：
 * - 仅用 [WeakReference] 索引宿主 Activity，有界上限 [MAX_SESSIONS]，绝不强持 Activity；
 * - 维护嵌套 Story 页面栈（A → B → 关闭 B 返回 A），无目标的 Story Tab 打开时清空当前活跃目标防串页；
 * - 热路径 [currentSnapshot] 单次 `@Volatile` 读且预分配 [ActiveSnapshot.memoRules]，零锁零分配。
 */
internal class StoryOpenedTargetSessionStore {
    internal class ActiveSnapshot(
        val target: StoryOpenedTarget?,
        val memoRules: Array<Any?>
    )

    private class Session(
        val ownerId: Int,
        val ownerRef: WeakReference<Any>,
        var target: StoryOpenedTarget?
    )

    private val sessions = ArrayList<Session>(4)

    @Volatile
    private var activeSnapshot: ActiveSnapshot = EMPTY_SNAPSHOT

    @Volatile
    private var hasTrackedSessions: Boolean = false

    fun currentSnapshot(): ActiveSnapshot = activeSnapshot

    @Synchronized
    fun onStoryLaunch(owner: Any, target: StoryOpenedTarget?) {
        pruneDeadLocked()
        val id = System.identityHashCode(owner)
        val existingIndex = findSessionIndexLocked(id, owner)
        val session = if (existingIndex >= 0) {
            sessions.removeAt(existingIndex).apply { this.target = target }
        } else {
            if (sessions.size >= MAX_SESSIONS) {
                sessions.removeAt(0)
            }
            Session(id, WeakReference(owner), target)
        }
        sessions.add(session)
        publishTopLocked()
    }

    @Synchronized
    fun onStoryResume(owner: Any) {
        pruneDeadLocked()
        val id = System.identityHashCode(owner)
        val index = findSessionIndexLocked(id, owner)
        if (index < 0) return
        if (index != sessions.lastIndex) {
            val session = sessions.removeAt(index)
            sessions.add(session)
        }
        publishTopLocked()
    }

    @Synchronized
    fun onStoryDestroy(owner: Any) {
        pruneDeadLocked()
        val id = System.identityHashCode(owner)
        val index = findSessionIndexLocked(id, owner)
        if (index >= 0) {
            sessions.removeAt(index)
        }
        publishTopLocked()
    }

    fun onActivityCreate(
        activity: Activity,
        intent: Intent?,
        readSeedItem: (Any) -> StoryOpenedTarget?
    ) {
        if (!StoryOpenedTarget.isTrackedStoryActivity(activity.javaClass.name, intent)) return
        onStoryLaunch(activity, StoryOpenedTarget.fromIntent(intent, readSeedItem))
    }

    fun onActivityNewIntent(
        activity: Activity,
        intent: Intent?,
        readSeedItem: (Any) -> StoryOpenedTarget?
    ) {
        if (!StoryOpenedTarget.isTrackedStoryActivity(activity.javaClass.name, intent)) return
        onStoryLaunch(activity, StoryOpenedTarget.fromIntent(intent, readSeedItem))
    }

    fun onActivityResume(activity: Activity) {
        if (!StoryOpenedTarget.isTrackedStoryActivity(activity.javaClass.name, activity.intent)) return
        onStoryResume(activity)
    }

    fun onActivityDestroy(activity: Activity) {
        if (!hasTrackedSessions) return
        onStoryDestroy(activity)
    }

    private fun findSessionIndexLocked(ownerId: Int, owner: Any): Int {
        for (i in sessions.indices) {
            val s = sessions[i]
            if (s.ownerId == ownerId && s.ownerRef.get() === owner) return i
        }
        return -1
    }

    private fun pruneDeadLocked() {
        var i = sessions.lastIndex
        while (i >= 0) {
            if (sessions[i].ownerRef.get() == null) {
                sessions.removeAt(i)
            }
            i--
        }
    }

    private fun publishTopLocked() {
        hasTrackedSessions = sessions.isNotEmpty()
        val topTarget = sessions.lastOrNull()?.target
        val current = activeSnapshot
        if (current.target == topTarget) return
        activeSnapshot = if (topTarget == null) {
            EMPTY_SNAPSHOT
        } else {
            ActiveSnapshot(topTarget, arrayOf<Any?>(topTarget))
        }
    }

    companion object {
        private const val MAX_SESSIONS = 8
        private val EMPTY_RULES = emptyArray<Any?>()
        internal val EMPTY_SNAPSHOT = ActiveSnapshot(null, EMPTY_RULES)
    }
}
