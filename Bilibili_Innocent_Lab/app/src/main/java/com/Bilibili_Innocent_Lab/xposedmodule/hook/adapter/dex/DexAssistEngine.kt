// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import java.lang.reflect.Method

/** 后台 DEX 辅助查询最小输入；仅允许强结构特征且可运行时二次验真的条目入表。 */
internal data class DexAssistRequest(val query: DexAssistQuery, val codePaths: List<String>, val classLoader: ClassLoader)

internal enum class DexAssistQuery {
    SYSTEM_ENV_ROOT_RESULT, SYSTEM_ENV_HOOK_RESULT, BLOCK_UPDATE, PLAYER_DEFAULT_QUALITY,
    STORY_QUALITY_DEFAULT, STORY_QUALITY_RESOURCE, STORY_QUALITY_MATCH, COMMENT_REPLY_MAPPER,
    SEARCH_DEFAULT_WORDS_KOTLIN, SPONSOR_RUN_PLAYABLE, SPONSOR_PLAYER_WRAPPER, SPONSOR_CONTAINER_SCOPE,
    COMMENT_CLASSIC_NATIVE, COMMENT_CLASSIC_KOTLIN, PLAYER_POPUP_FREE_DATA_GUIDE, PLAYER_POPUP_ADVERT_FLOAT,
    BRAND_SPLASH_DECODER, FOLLOW_FEED_STYLE, PLAYER_SPEED_MENU, PLAYER_SPEED_LONG_PRESS_CALCULATOR,
    WECHAT_SHARE_WRAPPER_DISCOVERY, FOLLOW_FEED_DECORATION_CONSTRUCTORS, SEARCH_HOME_DELIVERY, SEARCH_HOME_STATE,
    PLAYER_END_PAGE_MERGER, OGV_TRENDING_CARD, OGV_DOUBLE_CARD, OGV_UPCOMING_CARD, PEGASUS_DIVIDER,
    HOME_CHROME_TOP, HOME_CHROME_TOP_LAYOUT, HOME_CHROME_TOP_BACKDROP, HOME_CHROME_TOP_CONTENT, HOME_CHROME_TOP_RIGHT_ACTIONS,
    HOME_CHROME_BOTTOM, HOME_CHROME_BOTTOM_ITEM, HOME_CHROME_BOTTOM_CONTENT, HOME_CHROME_SEMANTICS,
    COMMENT_COMPOSE_MORE_MENU, KMP_GRPC_WIRE_ENGINE, BRAND_SPLASH_KNTR_DRAW, CLOUD_KEY_FREEZE_CONTRACT,
    PRIVACY_IGNET_HTTP, PRIVACY_KNEURON, NORMAL_QUALITY_AUTO_SWITCH, DETAIL_SPECIAL_TAG_MAPPER,
    COMMENT_REPLY_BUTTON_NATIVE, GUEST_PLAYER_CORE_SERVICE, HOME_RECOMMEND_EARLY_LOAD_LISTENER,
    COMMENT_QUICK_REPLY_COLLECTOR, PAUSED_AD_COUNTDOWN, PAUSED_AD_REQUEST_API, BRAND_SPLASH_KNTR_EXIT,
    BRAND_SPLASH_KNTR_PAGE, HOME_TAB_RESOURCE, AI_PLAYLIST_DIRECTOR, FOLLOW_UP_RECOMMEND_BODY,
    DETAIL_RELATE_GAME_COMPONENT, LEGACY_STORY_DANMAKU_BIND, PLAYER_SPEED_THESEUS2_LONG_PRESS, MINE_MODULE_MENU_BUILDER,
    COMMENT_KMP_DISLIKE_HTTP
}

internal sealed interface DexAssistResult {
    data class Candidates(
        val methods: List<Method>, val classes: List<Class<*>> = emptyList(),
        val relatedClasses: Map<Method, List<Class<*>>> = emptyMap()
    ) : DexAssistResult

    data class Unavailable(val reason: Reason) : DexAssistResult

    enum class Reason {
        NO_CODE_PATH, NATIVE_UNAVAILABLE, NO_MATCH, QUERY_FAILED,
        TOO_MANY_ARCHIVES, TOO_MANY_MATCHES, PREVIOUS_ATTEMPT_UNFINISHED
    }
}

/** DexMeguviz 隔离接口；VersionAdapter 与 Hook 层不直接持有桥对象。 */
internal fun interface DexAssistEngine {
    fun resolve(request: DexAssistRequest): DexAssistResult
    fun resolveAll(queries: Set<DexAssistQuery>, codePaths: List<String>, classLoader: ClassLoader): Map<DexAssistQuery, DexAssistResult> =
        queries.associateWith { resolve(DexAssistRequest(it, codePaths, classLoader)) }
}

/** 单次适配内共享的 DEX 查询会话：首次取结果时将已登记查询合并为一趟执行。 */
internal class DexAssistSession(
    private val engine: DexAssistEngine,
    private val codePaths: List<String>,
    private val classLoader: ClassLoader,
    private val planned: Set<DexAssistQuery>
) {
    private val results: Map<DexAssistQuery, DexAssistResult> by lazy {
        if (planned.isEmpty()) emptyMap() else engine.resolveAll(planned, codePaths, classLoader)
    }

    fun result(query: DexAssistQuery): DexAssistResult =
        results[query] ?: engine.resolve(DexAssistRequest(query, codePaths, classLoader))
}

/** 从候选实现中选择唯一叶子方法或唯一 owner 方法组；多 owner 或歧义一律返回空/null。 */
internal object DexAssistCandidateSelector {

    fun selectSingleOwnerGroup(methods: Collection<Method>): List<Method> =
        methods.distinctBy(Method::toGenericString).groupBy(Method::getDeclaringClass)
            .entries.singleOrNull()?.value?.sortedBy(Method::toGenericString).orEmpty()

    fun selectUniqueLeaf(methods: Collection<Method>): Method? =
        methods.distinctBy(Method::toGenericString).groupBy(Method::getDeclaringClass).values.mapNotNull { group ->
            val owner = group.firstOrNull()?.declaringClass ?: return@mapNotNull null
            val ifaceSigs = inheritedInterfaces(owner)
                .flatMap { c -> KavaMemberLookup.declaredMethods(c).map { it.name to it.parameterTypes.toList() } }
                .toSet()
            group.filter { (it.name to it.parameterTypes.toList()) !in ifaceSigs }.singleOrNull() ?: group.singleOrNull()
        }.singleOrNull()

    private fun inheritedInterfaces(root: Class<*>): Set<Class<*>> {
        val visited = linkedSetOf<Class<*>>()
        val queue = ArrayDeque<Class<*>>()
        generateSequence(root) { it.superclass }.forEach { it.interfaces.forEach(queue::addLast) }
        while (queue.isNotEmpty()) {
            val iface = queue.removeFirst()
            if (visited.add(iface)) iface.interfaces.forEach(queue::addLast)
        }
        return visited
    }
}
