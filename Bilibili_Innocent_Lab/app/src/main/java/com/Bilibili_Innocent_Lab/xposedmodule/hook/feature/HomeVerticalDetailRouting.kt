// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Base64
import org.json.JSONObject

/** 规范视频身份，不保存标题、完整 URI 或跟踪参数。 */
internal data class CanonicalHomeVideoId(
    val kind: Kind,
    val value: String
) {
    enum class Kind { BV, AID }
}

/** 路由入口廉价分类，避免重复前缀扫描。 */
internal enum class HomeVerticalRouterUriKind {
    NONE,
    STORY,
    VIDEO
}

/**
 * 首页竖屏（Story）→ 普通视频详情页的纯策略与单一真源白名单（覆盖 8.84 – 9.25+）。
 *
 * 设计红线：
 * 1. **洁净白名单重建（防 `BusinessScopeDriverImpl` DI 递归崩溃与跨层污染逃逸）**：
 *    无论 `storyRoot` 还是带 Story 提示/`h5awaken` 的 `videoRoot`，均严格按 [SAFE_PASSTHROUGH_KEYS]
 *    白名单生成干净目标 URI 与参数，彻底剥离 `preload_info`、`player_preload`、`player_shared_id`、
 *    `story_item`、`h5awaken`、`props`/`__compat_prop_in_extras_`、`forward`、`fullscreen_mode`/
 *    `window_fullscreen`/`from_story_bottom_drag`、`-Bpt.*`/`pt.*` 与残留 `#fragment`。
 * 2. **防“啊叻？视频不见了？”**：
 *    - `bilibili://` / `experimental-bilibili://` 路径规范为纯数字 `aid` 或 Base58 `BV...`；
 *      `http(s)://(www|m).bilibili.com/video` 保留小写 `av$aid` 或 `BV...`；
 *    - 绝不输出空串或 `"0"` 的 `aid`/`bvid` 占位；输入侧把空串和 `"0"` 当未提供占位忽略；
 *    - `BV_PATTERN` 严格限定 Base58 字符集（排除 `0/O/I/l` 与英文词如 `bvid1234`），且原样保留 Base58 大小写。
 * 3. **防 `h5awaken` 反向重导回 Story（对照 9.19.4 `theseus2` 字节码）**：
 *    遍历全部 `h5awaken` 参数，剥离全部空白字符、兼容无 padding 标准/URL-safe Base64、对解码结果再做最多
 *    2 轮百分号解码，完整命中 `open_app_addition=%7B%22is_story_play%22%3A%221%22%7D` 及 `+1`/`01`/`true`。
 * 4. **保留详情页主动切竖屏（Issue #9）**：
 *    所有路由与深链入口最先精确匹配 `from_spmid == united.player-video-detail.0.0`（多值任一命中即放行）。
 */
internal object HomeVerticalDetailRoutePolicy {
    private const val EXPERIMENTAL_STORY_TRANSLUCENT_URI_ROOT =
        "experimental-bilibili://story_translucent"
    private const val EXPERIMENTAL_STORY_URI_ROOT = "experimental-bilibili://story"
    private const val STORY_TRANSLUCENT_URI_ROOT = "bilibili://story_translucent"
    private const val STORY_URI_ROOT = "bilibili://story"
    private const val HTTPS_STORY_URI_ROOT = "https://story"
    private const val HTTP_STORY_URI_ROOT = "http://story"

    private const val EXPERIMENTAL_UNITED_VIDEO_URI_ROOT = "experimental-bilibili://united_video"
    private const val EXPERIMENTAL_VIDEO_URI_ROOT = "experimental-bilibili://video"
    private const val UNITED_VIDEO_URI_ROOT = "bilibili://united_video"
    private const val VIDEO_URI_ROOT = "bilibili://video"
    private const val HTTPS_WWW_VIDEO_URI_ROOT = "https://www.bilibili.com/video"
    private const val HTTP_WWW_VIDEO_URI_ROOT = "http://www.bilibili.com/video"
    private const val HTTPS_M_VIDEO_URI_ROOT = "https://m.bilibili.com/video"
    private const val HTTP_M_VIDEO_URI_ROOT = "http://m.bilibili.com/video"
    private const val VIDEO_URI_PREFIX = "$VIDEO_URI_ROOT/"
    private const val EXPERIMENTAL_VIDEO_URI_PREFIX = "$EXPERIMENTAL_VIDEO_URI_ROOT/"

    private const val MAX_ROUTE_LENGTH = 262_144

    /**
     * 普通详情页播放器的页面级 spmid（精确相等，严禁用前缀匹配）。
     * `united.player-video-detail.story-back.type.click` 等为点击埋点名，非页面 `from_spmid`。
     */
    private const val DETAIL_PLAYER_SPMID = "united.player-video-detail.0.0"

    /** 严格 Base58 BV 号（排除 `0/O/I/l` 与 `bvid1234`/`bvranking` 等非 BV 词）。 */
    private val BV_PATTERN = Regex("BV[1-9A-HJ-NP-Za-km-z]{9,12}", RegexOption.IGNORE_CASE)
    private val AID_PATTERN = Regex("(?:av)?[0-9]{1,19}", RegexOption.IGNORE_CASE)
    private val NUMERIC_TOKEN_PATTERN = Regex("[0-9]+(?:\\.[0-9]+)?")
    private val H5AWAKEN_STORY_PLAY_PATTERN =
        Regex("""\\?"is_story_play\\?"\s*:\s*(?:\\?"\+?[0]*1\\?"|\+?[0]*1|true)""", RegexOption.IGNORE_CASE)

    /** 详情页主动切竖屏精确放行判据（Issue #9）。 */
    fun isDetailPageVerticalSwitch(fromSpmid: String?): Boolean =
        fromSpmid?.trim() == DETAIL_PLAYER_SPMID

    /** 单遍分类 URI 归属，供热路径 O(1) 短路使用。 */
    fun classifyRouterUri(uri: String?): HomeVerticalRouterUriKind {
        if (uri == null) return HomeVerticalRouterUriKind.NONE
        if (storyRootFor(uri) != null) return HomeVerticalRouterUriKind.STORY
        if (videoRootFor(uri) != null) return HomeVerticalRouterUriKind.VIDEO
        return HomeVerticalRouterUriKind.NONE
    }

    /**
     * 将明确带有视频身份的 Story 路由（或带 Story 提示/`h5awaken` 的视频路由）按洁净白名单规范化。
     * 无 aid/BV 的根页、身份冲突或非哔哩哔哩路由均 fail-open。
     */
    fun normalizeVideoDetailUri(uri: String): String? {
        if (hasDetailPageVerticalSwitchInQuery(uri)) return null
        STORY_URI_ROOTS.forEach { root ->
            when (val parsed = parseRouteResult(uri, root)) {
                is RouteParseResult.Parsed -> return buildCleanDetailUri(uri, parsed.route, VIDEO_URI_ROOT)
                else -> Unit
            }
        }
        val videoRoot = videoRootFor(uri) ?: return null
        if (!hasStoryRoutingHintInQuery(uri) && !hasAnyStoryH5AwakenInQuery(uri)) return null
        val parsed = parseRouteResult(uri, videoRoot) as? RouteParseResult.Parsed ?: return null
        return buildCleanDetailUri(uri, parsed.route, videoRoot).takeUnless { it == uri }
    }

    /**
     * 在 `BLRouter.newCall` / `BRouter.launch` 前置入口规划洁净白名单改写。
     */
    fun planRouterRewrite(
        snapshot: HomeVerticalRouterRequestSnapshot
    ): HomeVerticalRouterRewriteOutcome {
        fun skip(reason: HomeVerticalLaunchSkip) =
            HomeVerticalRouterRewriteOutcome.Skipped(reason)
        val original = snapshot.targetUri ?: return skip(HomeVerticalLaunchSkip.NO_DATA_URI)
        val pureUri = snapshot.pureUri?.takeIf(String::isNotEmpty) ?: original
        val storyRoot = storyRootFor(original) ?: storyRootFor(pureUri)
        val videoRoot = if (storyRoot == null) {
            videoRootFor(original) ?: videoRootFor(pureUri)
        } else {
            null
        }
        val hasStoryAttr = isStoryAttributeValue(snapshot.routerAttribute) ||
            isStoryAttributeValue(snapshot.typeAttribute)
        val hasStoryQueryHint = videoRoot != null && hasStoryRoutingHintInQuery(pureUri)
        val hasStoryAwaken = videoRoot != null && (
            hasStoryH5AwakenHint(snapshot.h5awaken) ||
                hasAnyStoryH5AwakenInQuery(pureUri)
            )
        if (storyRoot == null &&
            (videoRoot == null || (!hasStoryAttr && !hasStoryQueryHint && !hasStoryAwaken))
        ) {
            return skip(HomeVerticalLaunchSkip.NOT_STORY_ROUTE)
        }
        // Issue #9：任意来源出现详情页主动切竖屏 spmid 即刻放行，优先于长度/身份解析。
        if (isDetailPageVerticalSwitch(snapshot.fromSpmid) ||
            hasDetailPageVerticalSwitchInQuery(pureUri)
        ) {
            return skip(HomeVerticalLaunchSkip.DETAIL_PAGE_VERTICAL_SWITCH)
        }
        if (original.length > MAX_ROUTE_LENGTH || pureUri.length > MAX_ROUTE_LENGTH) {
            return skip(HomeVerticalLaunchSkip.ROUTE_TOO_LONG)
        }

        val extraIdentities = parseIntentIdentities(
            HomeVerticalIntentRouteSnapshot(
                dataUri = pureUri,
                aid = snapshot.aid,
                avid = snapshot.avid,
                bvid = snapshot.bvid
            )
        ) ?: return skip(HomeVerticalLaunchSkip.MALFORMED_INTENT_IDENTITY)
        if (hasSameKindConflict(extraIdentities)) {
            return skip(HomeVerticalLaunchSkip.IDENTITY_CONFLICT)
        }

        val matchedRoot = storyRoot ?: videoRoot!!
        val parsedTargetUri = if (isRouteFor(pureUri, matchedRoot)) pureUri else original
        val route = when (val parsed = parseRouteResult(parsedTargetUri, matchedRoot)) {
            is RouteParseResult.Parsed -> parsed.route
            RouteParseResult.Conflict -> return skip(HomeVerticalLaunchSkip.IDENTITY_CONFLICT)
            RouteParseResult.Malformed -> return skip(HomeVerticalLaunchSkip.MALFORMED_ROUTE)
            RouteParseResult.NoIdentity -> {
                if (!permitsFallbackIdentity(parsedTargetUri, matchedRoot)) {
                    return skip(HomeVerticalLaunchSkip.MALFORMED_ROUTE)
                }
                val fallback = extraIdentities
                    .firstOrNull { it.kind == CanonicalHomeVideoId.Kind.AID }
                    ?: extraIdentities.firstOrNull()
                    ?: return skip(HomeVerticalLaunchSkip.NO_IDENTITY)
                ParsedRoute(fallback, setOf(fallback), rawToken = null)
            }
        }

        val identities = linkedSetOf<CanonicalHomeVideoId>().apply {
            addAll(route.identities)
            addAll(extraIdentities)
        }
        if (hasSameKindConflict(identities)) {
            return skip(HomeVerticalLaunchSkip.IDENTITY_CONFLICT)
        }

        val aid = identities
            .firstOrNull { it.kind == CanonicalHomeVideoId.Kind.AID }
            ?.value
            ?.toLongOrNull()
            ?.takeIf { it > 0L }
        val bvid = identities
            .firstOrNull { it.kind == CanonicalHomeVideoId.Kind.BV }
            ?.value
            ?.takeIf(String::isNotEmpty)
        if (aid == null && bvid == null) {
            return skip(HomeVerticalLaunchSkip.NO_IDENTITY)
        }

        val safeParams = collectSafePassthroughParams(pureUri, snapshot.safeExtras)
        val targetRoot = storyRoot?.let { VIDEO_URI_ROOT } ?: videoRoot!!
        val pathToken = formatPathToken(targetRoot, aid, bvid)
        val targetPathUri = "$targetRoot/$pathToken"
        val detailUri = appendSafeQueryParams(targetPathUri, safeParams)
        val experimentalPathUri = "$EXPERIMENTAL_VIDEO_URI_PREFIX${aid?.toString() ?: bvid!!}"
        val experimentalDetailUri = appendSafeQueryParams(experimentalPathUri, safeParams)
        val nativeDetailUri = appendSafeQueryParams("$VIDEO_URI_PREFIX${aid?.toString() ?: bvid!!}", safeParams)

        return HomeVerticalRouterRewriteOutcome.Planned(
            HomeVerticalRouterRewritePlan(
                detailUri = detailUri,
                targetUri = targetPathUri,
                experimentalDetailUri = experimentalDetailUri,
                nativeDetailUri = nativeDetailUri,
                identity = aid?.let { CanonicalHomeVideoId(CanonicalHomeVideoId.Kind.AID, it.toString()) }
                    ?: CanonicalHomeVideoId(CanonicalHomeVideoId.Kind.BV, bvid!!),
                aid = aid,
                bvid = bvid,
                safeExtras = safeParams,
                fromStoryRoute = storyRoot != null,
                fromExperimentalScheme = original.startsWith("experimental-bilibili://", ignoreCase = true) ||
                    pureUri.startsWith("experimental-bilibili://", ignoreCase = true),
                clearStoryAttributes = hasStoryAttr
            )
        )
    }

    /**
     * 在最终 Activity 启动边界生成干净的普通详情页启动契约，作为前置路由之外的兜底安全网。
     */
    fun planActivityLaunch(
        snapshot: HomeVerticalActivityLaunchSnapshot,
        backend: HomeVerticalDetailBackend
    ): HomeVerticalActivityLaunchOutcome {
        fun skip(reason: HomeVerticalLaunchSkip) =
            HomeVerticalActivityLaunchOutcome.Skipped(reason)
        if (snapshot.componentPackage != null && snapshot.componentPackage != TARGET_PACKAGE) {
            return skip(HomeVerticalLaunchSkip.CROSS_PACKAGE)
        }
        if (snapshot.targetPackage != null && snapshot.targetPackage != TARGET_PACKAGE) {
            return skip(HomeVerticalLaunchSkip.CROSS_PACKAGE)
        }
        val original = snapshot.dataUri ?: return skip(HomeVerticalLaunchSkip.NO_DATA_URI)
        val storyRoot = storyRootFor(original)
        val videoRoot = if (storyRoot == null && snapshot.allowStoryHintVideoRoute) {
            videoRootFor(original)?.takeIf {
                hasStoryRoutingHintInQuery(original) || hasAnyStoryH5AwakenInQuery(original)
            }
        } else {
            null
        }
        val matchedRoot = storyRoot ?: videoRoot ?: return skip(HomeVerticalLaunchSkip.NOT_STORY_ROUTE)

        if (isDetailPageVerticalSwitch(snapshot.fromSpmid) ||
            hasDetailPageVerticalSwitchInQuery(original)
        ) {
            return skip(HomeVerticalLaunchSkip.DETAIL_PAGE_VERTICAL_SWITCH)
        }
        if (original.length > MAX_ROUTE_LENGTH) {
            return skip(HomeVerticalLaunchSkip.ROUTE_TOO_LONG)
        }

        val extraIdentities = parseIntentIdentities(
            HomeVerticalIntentRouteSnapshot(
                dataUri = original,
                componentPackage = snapshot.componentPackage,
                targetPackage = snapshot.targetPackage,
                aid = snapshot.aid,
                avid = snapshot.avid,
                bvid = snapshot.bvid
            )
        ) ?: return skip(HomeVerticalLaunchSkip.MALFORMED_INTENT_IDENTITY)
        if (hasSameKindConflict(extraIdentities)) {
            return skip(HomeVerticalLaunchSkip.IDENTITY_CONFLICT)
        }

        val route = when (val parsed = parseRouteResult(original, matchedRoot)) {
            is RouteParseResult.Parsed -> parsed.route
            RouteParseResult.Conflict -> return skip(HomeVerticalLaunchSkip.IDENTITY_CONFLICT)
            RouteParseResult.Malformed -> return skip(HomeVerticalLaunchSkip.MALFORMED_ROUTE)
            RouteParseResult.NoIdentity -> {
                if (!permitsFallbackIdentity(original, matchedRoot)) {
                    return skip(HomeVerticalLaunchSkip.MALFORMED_ROUTE)
                }
                val fallback = extraIdentities
                    .firstOrNull { it.kind == CanonicalHomeVideoId.Kind.AID }
                    ?: extraIdentities.firstOrNull()
                    ?: return skip(HomeVerticalLaunchSkip.NO_IDENTITY)
                ParsedRoute(fallback, setOf(fallback), rawToken = null)
            }
        }

        val identities = linkedSetOf<CanonicalHomeVideoId>().apply {
            addAll(route.identities)
            addAll(extraIdentities)
        }
        if (hasSameKindConflict(identities)) {
            return skip(HomeVerticalLaunchSkip.IDENTITY_CONFLICT)
        }

        val aid = identities
            .firstOrNull { it.kind == CanonicalHomeVideoId.Kind.AID }
            ?.value
            ?.toLongOrNull()
            ?.takeIf { it > 0L }
        val bvid = identities
            .firstOrNull { it.kind == CanonicalHomeVideoId.Kind.BV }
            ?.value
            .orEmpty()
        if (aid == null && bvid.isEmpty()) {
            return skip(HomeVerticalLaunchSkip.NO_IDENTITY)
        }

        val safeParams = collectSafePassthroughParams(original, snapshot.safeExtras)
        val effectiveFromSpmid = snapshot.fromSpmid
            ?.trim()
            ?.takeIf(String::isNotEmpty)
            ?: extractFromSpmid(original)
        if (effectiveFromSpmid != null && FROM_SPMID_QUERY !in safeParams) {
            safeParams[FROM_SPMID_QUERY] = effectiveFromSpmid
        }
        val cid = snapshot.preloadCid?.takeIf { it > 0L }
            ?: safeParams[CID_QUERY]?.toLongOrNull()?.takeIf { it > 0L }
            ?: extractCidQuery(original)

        val plan = when (backend) {
            HomeVerticalDetailBackend.LEGACY -> {
                val canonicalToken = aid?.toString() ?: bvid
                if (cid != null) safeParams[CID_QUERY] = cid.toString()
                val detailUri = appendSafeQueryParams("$VIDEO_URI_PREFIX$canonicalToken", safeParams)
                HomeVerticalActivityLaunchPlan.Legacy(
                    detailUri = detailUri,
                    safeExtras = safeParams
                )
            }

            HomeVerticalDetailBackend.UNITED -> {
                val routeToken = aid?.toString() ?: bvid
                val targetUrl = "$UNITED_VIDEO_URI_ROOT/$routeToken"
                val detailUri = buildUnitedDetailUri(targetUrl, effectiveFromSpmid, aid, bvid, cid)
                HomeVerticalActivityLaunchPlan.United(
                    detailUri = detailUri,
                    targetUrl = targetUrl,
                    aid = aid,
                    bvid = bvid,
                    cid = cid,
                    safeExtras = safeParams
                )
            }
        }
        return HomeVerticalActivityLaunchOutcome.Planned(plan)
    }

    /** 构造或同步更新 `United` 目标 `detailUri`（绝不输出空串 `aid=`/`bvid=` 占位）。 */
    fun buildUnitedDetailUri(
        targetUrl: String,
        fromSpmid: String?,
        aid: Long?,
        bvid: String,
        cid: Long?
    ): String = buildString {
        append(targetUrl)
        var hasQuery = false
        fun appendParam(key: String, value: String) {
            append(if (hasQuery) '&' else '?')
            hasQuery = true
            append(key).append('=').append(encodeQueryComponent(value))
        }
        if (!fromSpmid.isNullOrBlank()) {
            appendParam(FROM_SPMID_QUERY, fromSpmid)
        }
        if (aid != null && aid > 0L) {
            appendParam("aid", aid.toString())
        }
        if (bvid.isNotEmpty()) {
            appendParam("bvid", bvid)
        }
        if (cid != null && cid > 0L) {
            appendParam(CID_QUERY, cid.toString())
        }
    }

    /**
     * 清理 `IntentHandlerActivity` 深链中强制进入 Story 的路由提示与 `h5awaken` 载荷。
     *
     * 严守两条边界：
     * 1. Issue #9（`from_spmid == united.player-video-detail.0.0`）直接放行返回 null；
     * 2. 命中需清理的 Story/Video 路由时按洁净白名单重写，防止仅删 `-Arouter=story` 解除下游武装却遗留脏参数。
     */
    fun sanitizeIntentHandlerUri(uri: String): String? {
        if (uri.length > MAX_ROUTE_LENGTH) return null
        if (hasDetailPageVerticalSwitchInQuery(uri)) return null
        val storyRoot = storyRootFor(uri)
        val videoRoot = if (storyRoot == null) videoRootFor(uri) else null
        if (storyRoot == null && videoRoot == null) return null
        if (!hasStoryRoutingHintInQuery(uri) && !hasAnyStoryH5AwakenInQuery(uri)) return null
        val matchedRoot = storyRoot ?: videoRoot!!
        return when (val parsed = parseRouteResult(uri, matchedRoot)) {
            is RouteParseResult.Parsed -> {
                val targetRoot = storyRoot ?: videoRoot!!
                buildCleanDetailUri(uri, parsed.route, targetRoot).takeUnless { it == uri }
            }

            else -> sanitizeStoryRoutingHints(uri).takeUnless { it == uri }
        }
    }

    /** 启动边界廉价门禁：只判归属（不设长度上限，超长由策略层归因上报）。 */
    fun isStrictStoryVideoRoute(uri: String?): Boolean =
        uri != null && storyRootFor(uri) != null

    /** 前置路由入口廉价门禁：判断 URI 是否可能是 Story 路由或带 Story 提示的视频路由。 */
    fun isPotentialStoryRouterUri(uri: String?): Boolean {
        if (uri == null) return false
        if (storyRootFor(uri) != null) return true
        return videoRootFor(uri) != null && hasStoryRoutingHintFast(uri)
    }

    /** 判断是否是普通视频详情路由根。 */
    fun isVideoDetailRoute(uri: String?): Boolean =
        uri != null && videoRootFor(uri) != null

    /** 判断 URI 是否属于 Story 或 Video 路由家族。 */
    fun isStoryOrVideoRoute(uri: String?): Boolean =
        classifyRouterUri(uri) != HomeVerticalRouterUriKind.NONE

    /** 判断某属性值是否代表 Story 路由目标（含 `story` 与 `story_translucent`）。 */
    fun isStoryAttributeValue(value: String?): Boolean =
        value.equals(STORY_ATTR_VALUE, ignoreCase = true) ||
            value.equals(STORY_TRANSLUCENT_ATTR_VALUE, ignoreCase = true)

    fun isVertexActivityClassName(className: String?): Boolean =
        className != null && (
            className.startsWith(VERTEX_LAUNCHER_PACKAGE_PREFIX) ||
                className.endsWith(VERTEX_ACTIVITY_SUFFIX)
            )

    fun isStoryActivityClassName(className: String?): Boolean {
        val simpleName = className?.substringAfterLast('.') ?: return false
        return simpleName.startsWith("StoryVideoActivity") ||
            simpleName.startsWith("StoryTransparentActivity") ||
            simpleName.startsWith("StoryVideoCmpActivity")
    }

    /** 廉价提取 `from_spmid` 查询参数（若出现详情页主动切竖屏值优先返回之，保障 Issue #9 放行）。 */
    fun extractFromSpmid(raw: String?): String? {
        if (raw == null) return null
        if (hasDetailPageVerticalSwitchInQuery(raw)) return DETAIL_PLAYER_SPMID
        return extractUniqueQueryParam(raw, FROM_SPMID_QUERY, MAX_FROM_SPMID_LENGTH)
            ?.trim()
            ?.takeIf(String::isNotEmpty)
    }

    fun extractCidQuery(raw: String?): Long? =
        raw?.let { extractUniqueQueryParam(it, CID_QUERY, MAX_NUMERIC_QUERY_LENGTH) }
            ?.toLongOrNull()
            ?.takeIf { it > 0L }

    internal data class ExtractedStoryUriTarget(
        val aid: Long? = null,
        val bvid: String? = null,
        val cid: Long? = null,
        val roomId: Long? = null
    )

    /**
     * 从 Story / Video 路由 URI 提取用户显式打开的稿件或直播间身份（复用同一路由根与查询区边界）。
     * 仅含 `bilibili://story` 根路径且无有效目标参数时返回 null。
     */
    internal fun extractStoryUriTarget(raw: String?): ExtractedStoryUriTarget? {
        if (raw == null || raw.length > MAX_ROUTE_LENGTH) return null
        val matchedRoot = storyRootFor(raw) ?: videoRootFor(raw) ?: return null
        var aid: Long? = null
        var bvid: String? = null
        when (val parsed = parseRouteResult(raw, matchedRoot)) {
            is RouteParseResult.Parsed -> {
                aid = parsed.route.identities
                    .firstOrNull { it.kind == CanonicalHomeVideoId.Kind.AID }
                    ?.value?.toLongOrNull()?.takeIf { it > 0L }
                bvid = parsed.route.identities
                    .firstOrNull { it.kind == CanonicalHomeVideoId.Kind.BV }
                    ?.value?.takeIf(String::isNotEmpty)
            }
            else -> {
                // 兼容 `bilibili://story/feed?aid=...` / `bilibili://story/live?room_id=...` 等非视频 ID 子路径。
                val queryAid = extractUniqueQueryParam(raw, "aid", MAX_NUMERIC_QUERY_LENGTH)
                    ?: extractUniqueQueryParam(raw, "avid", MAX_NUMERIC_QUERY_LENGTH)
                aid = canonicalIdentity(queryAid)
                    ?.takeIf { it.kind == CanonicalHomeVideoId.Kind.AID }
                    ?.value?.toLongOrNull()?.takeIf { it > 0L }
                val queryBvid = extractUniqueQueryParam(raw, "bvid", MAX_NUMERIC_QUERY_LENGTH)
                bvid = canonicalIdentity(queryBvid)
                    ?.takeIf { it.kind == CanonicalHomeVideoId.Kind.BV }
                    ?.value?.takeIf(String::isNotEmpty)
            }
        }
        val cid = extractCidQuery(raw) ?: extractPlayerPreloadCidFromUri(raw)
        if (aid == null) {
            aid = extractPlayerPreloadAidFromUri(raw)
        }
        val roomId = (extractUniqueQueryParam(raw, "room_id", MAX_NUMERIC_QUERY_LENGTH)
            ?: extractUniqueQueryParam(raw, "roomid", MAX_NUMERIC_QUERY_LENGTH))
            ?.toLongOrNull()?.takeIf { it > 0L }
        if (aid == null && bvid == null && cid == null && roomId == null) return null
        return ExtractedStoryUriTarget(aid = aid, bvid = bvid, cid = cid, roomId = roomId)
    }

    fun extractPlayerPreloadAidFromUri(raw: String?): Long? {
        if (raw == null || raw.length > MAX_ROUTE_LENGTH) return null
        val encoded = extractUniqueRawQueryParam(raw, PLAYER_PRELOAD_QUERY) ?: return null
        if (encoded.length > MAX_PLAYER_PRELOAD_LENGTH * 3) return null
        if (!encoded.startsWith('{') && !encoded.startsWith("%7B", ignoreCase = true)) {
            return null
        }
        val decoded = decodeQueryComponent(encoded) ?: return null
        return parsePlayerPreloadAid(decoded)
    }

    fun parsePlayerPreloadAid(raw: String?): Long? {
        val json = raw?.trim()
            ?.takeIf {
                it.length in 2..MAX_PLAYER_PRELOAD_LENGTH &&
                    it.startsWith('{') &&
                    it.contains("\"aid\"")
            }
            ?: return null
        return runCatching { JSONObject(json).optLong("aid", -1L).takeIf { it > 0L } }
            .getOrNull()
    }

    fun extractPlayerPreloadCidFromUri(raw: String?): Long? {
        if (raw == null || raw.length > MAX_ROUTE_LENGTH) return null
        val encoded = extractUniqueRawQueryParam(raw, PLAYER_PRELOAD_QUERY) ?: return null
        if (encoded.length > MAX_PLAYER_PRELOAD_LENGTH * 3) return null
        if (!encoded.startsWith('{') && !encoded.startsWith("%7B", ignoreCase = true)) {
            return null
        }
        val decoded = decodeQueryComponent(encoded) ?: return null
        return parsePlayerPreloadCid(decoded)
    }

    /**
     * 检测 `h5awaken` 载荷是否显式携带 `is_story_play = 1 / +1 / 01 / true`。
     *
     * 对照 9.19.4 `theseus2/detail/route/ugc/b->a` 真实解码路径：
     * 1. 先按 3x URL 编码上限解出查询值；
     * 2. 剔除全部空白字符（兼容 form-urlencoded 空格 / 制表符 / 换行）并按需补齐 Base64 padding 后解码；
     * 3. 对解码出的 URL 载荷再执行最多 2 轮 `%` 解码（覆盖 `open_app_addition=%7B%22is_story_play%22%3A%221%22%7D`）。
     */
    fun hasStoryH5AwakenHint(rawValue: String?): Boolean {
        val trimmed = rawValue?.trim()?.takeIf { it.length in 8..(MAX_H5AWAKEN_LENGTH * 3) } ?: return false
        var current = trimmed
        repeat(2) {
            if ('%' in current) {
                current = decodeQueryComponent(current) ?: current
            }
        }
        if (current.length > MAX_H5AWAKEN_LENGTH) return false
        if (H5AWAKEN_STORY_PLAY_PATTERN.containsMatchIn(current)) return true
        if (current.startsWith('{')) return false
        var decoded = decodeBase64Utf8(current) ?: return false
        if (H5AWAKEN_STORY_PLAY_PATTERN.containsMatchIn(decoded)) return true
        repeat(2) {
            if ('%' in decoded) {
                val next = decodeQueryComponent(decoded) ?: return@repeat
                if (next == decoded) return@repeat
                decoded = next
                if (H5AWAKEN_STORY_PLAY_PATTERN.containsMatchIn(decoded)) return true
            }
        }
        return false
    }

    /** 校验单个允许透传的安全参数键值；不合规则返回 null。 */
    fun sanitizeSafePassthroughExtra(key: String, rawValue: String?): String? =
        sanitizeNormalizedSafeExtra(key.lowercase(), rawValue)

    internal fun sanitizeNormalizedSafeExtra(normalizedKey: String, rawValue: String?): String? {
        if (normalizedKey !in SAFE_PASSTHROUGH_KEYS) return null
        val value = rawValue?.trim()?.takeIf(String::isNotEmpty) ?: return null
        return when (normalizedKey) {
            CID_QUERY -> value.toLongOrNull()?.takeIf { it > 0L }?.toString()
            "p", "page" -> value.toIntOrNull()?.takeIf { it > 0 }?.toString()
            in NUMERIC_PROGRESS_KEYS -> value.takeIf {
                it.length <= MAX_NUMERIC_QUERY_LENGTH && NUMERIC_TOKEN_PATTERN.matches(it)
            }
            in COMMENT_AND_TAB_KEYS -> value.takeIf { it.length <= MAX_COMMENT_PARAM_LENGTH }
            in ATTRIBUTION_KEYS -> value.takeIf { it.length <= MAX_FROM_SPMID_LENGTH }
            else -> null
        }
    }

    fun appendPreservedRouterAttributes(uri: String, attributes: Map<String, String>): String {
        if (attributes.isEmpty()) return uri
        val existingKeys = collectDecodedQueryKeys(uri)
        val extras = mutableListOf<String>()
        attributes.forEach { (rawKey, rawValue) ->
            val key = rawKey.trim()
            if (key.isEmpty()) return@forEach
            val attrQueryKey = "-A$key"
            if (attrQueryKey.lowercase() in existingKeys) return@forEach
            extras += "${encodeQueryComponent(attrQueryKey)}=${encodeQueryComponent(rawValue)}"
        }
        if (extras.isEmpty()) return uri
        val fragmentStart = uri.indexOf('#').takeIf { it >= 0 } ?: uri.length
        val base = uri.substring(0, fragmentStart)
        val fragment = if (fragmentStart < uri.length) uri.substring(fragmentStart) else ""
        val separator = when {
            '?' !in base -> "?"
            base.endsWith('?') || base.endsWith('&') -> ""
            else -> "&"
        }
        return base + separator + extras.joinToString("&") + fragment
    }

    fun parsePlayerPreloadCid(raw: String?): Long? {
        val json = raw?.trim()
            ?.takeIf {
                it.length in 2..MAX_PLAYER_PRELOAD_LENGTH &&
                    it.startsWith('{') &&
                    it.contains("\"cid\"")
            }
            ?: return null
        return runCatching { JSONObject(json).optLong("cid", -1L).takeIf { it > 0L } }
            .getOrNull()
    }

    internal fun canonicalIdentity(raw: String?): CanonicalHomeVideoId? {
        val token = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (BV_PATTERN.matches(token)) {
            return CanonicalHomeVideoId(
                CanonicalHomeVideoId.Kind.BV,
                "BV" + token.substring(2)
            )
        }
        if (!AID_PATTERN.matches(token)) return null
        val digits = if (token.startsWith("av", ignoreCase = true)) token.substring(2) else token
        val value = digits.toLongOrNull()?.takeIf { it > 0L } ?: return null
        return CanonicalHomeVideoId(CanonicalHomeVideoId.Kind.AID, value.toString())
    }

    private fun isIgnoredIdentityPlaceholder(raw: String, expectedKind: CanonicalHomeVideoId.Kind): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return true
        if (trimmed == "0") return true
        if (expectedKind == CanonicalHomeVideoId.Kind.AID) {
            val digits = if (trimmed.startsWith("av", ignoreCase = true)) trimmed.substring(2) else trimmed
            if (digits.isNotEmpty() && digits.all(Char::isDigit) && digits.toLongOrNull() == 0L) {
                return true
            }
        }
        return false
    }

    private fun hasSameKindConflict(identities: Collection<CanonicalHomeVideoId>): Boolean {
        var seenAid: String? = null
        var seenBv: String? = null
        for (id in identities) {
            when (id.kind) {
                CanonicalHomeVideoId.Kind.AID -> {
                    if (seenAid != null && seenAid != id.value) return true
                    seenAid = id.value
                }

                CanonicalHomeVideoId.Kind.BV -> {
                    if (seenBv != null && seenBv != id.value) return true
                    seenBv = id.value
                }
            }
        }
        return false
    }

    private sealed interface RouteParseResult {
        data class Parsed(val route: ParsedRoute) : RouteParseResult
        data object NoIdentity : RouteParseResult
        data object Malformed : RouteParseResult
        data object Conflict : RouteParseResult
    }

    private fun parseRouteResult(raw: String?, root: String): RouteParseResult {
        val route = raw?.takeIf { it.length <= MAX_ROUTE_LENGTH && isRouteFor(it, root) }
            ?: return RouteParseResult.Malformed
        val suffixStart = route.indexOfFirstFrom(root.length) { it == '?' || it == '#' }
        val pathEnd = suffixStart.takeIf { it >= 0 } ?: route.length
        val path = route.substring(root.length, pathEnd)
        val rawToken = when {
            path.isEmpty() || path == "/" -> null
            !path.startsWith('/') -> return RouteParseResult.Malformed
            else -> {
                val trimmed = path.substring(1).removeSuffix("/")
                if (trimmed.isEmpty() || '/' in trimmed) return RouteParseResult.Malformed
                decodePathSegment(trimmed) ?: return RouteParseResult.Malformed
            }
        }
        val pathIdentity = if (rawToken != null) {
            canonicalIdentity(rawToken) ?: return RouteParseResult.Malformed
        } else {
            null
        }
        val query = parseQueryIdentities(route) ?: return RouteParseResult.Malformed
        val identities = linkedSetOf<CanonicalHomeVideoId>().apply {
            pathIdentity?.let(::add)
            addAll(query)
        }
        if (hasSameKindConflict(identities)) return RouteParseResult.Conflict
        val primary = pathIdentity
            ?: identities.firstOrNull { it.kind == CanonicalHomeVideoId.Kind.AID }
            ?: identities.firstOrNull { it.kind == CanonicalHomeVideoId.Kind.BV }
            ?: return RouteParseResult.NoIdentity
        return RouteParseResult.Parsed(ParsedRoute(primary, identities, rawToken))
    }

    private fun storyRootFor(raw: String?): String? =
        STORY_URI_ROOTS.firstOrNull { isRouteFor(raw, it) }

    private fun videoRootFor(raw: String?): String? =
        VIDEO_URI_ROOTS.firstOrNull { isRouteFor(raw, it) }

    /**
     * 单一真源查询区边界：先截断 `#fragment`，仅在 `0 until fragmentStart` 内找 `'?'`。
     * 彻底杜绝 `#frag?aid=123` / `#frag?from_spmid=...` / `#frag?-Arouter=story` 被误当查询串。
     */
    private fun queryBounds(raw: String): Long {
        val fragmentStart = raw.indexOf('#').let { if (it >= 0) it else raw.length }
        val queryStart = raw.indexOf('?')
        if (queryStart < 0 || queryStart >= fragmentStart) return -1L
        return ((queryStart + 1).toLong() shl 32) or (fragmentStart.toLong() and 0xFFFF_FFFFL)
    }

    private fun boundsStart(packed: Long): Int = (packed ushr 32).toInt()
    private fun boundsEnd(packed: Long): Int = packed.toInt()

    /**
     * 真正零分配扫描查询串中是否包含 Story 路由提示键（`-Arouter` / `-Atype` / 非空 `h5awaken`）。
     * 使用 `regionMatches` 避免 `substring` / `lowercase` 堆分配，同时不误匹配 `history`。
     */
    private fun hasStoryRoutingHintFast(raw: String): Boolean {
        val packed = queryBounds(raw)
        if (packed < 0L) return false
        var start = boundsStart(packed)
        val endLimit = boundsEnd(packed)
        while (start < endLimit) {
            val end = raw.indexOf('&', start).let { if (it in start until endLimit) it else endLimit }
            if (end > start) {
                val eq = raw.indexOf('=', start).let { if (it in start until end) it else end }
                val keyLen = eq - start
                if (keyLen > 0) {
                    val hasPercent = raw.indexOf('%', start).let { it in start until eq }
                    if (!hasPercent) {
                        if ((keyLen == 8 && raw.regionMatches(start, "-arouter", 0, 8, ignoreCase = true)) ||
                            (keyLen == 6 && raw.regionMatches(start, "-atype", 0, 6, ignoreCase = true))
                        ) {
                            return true
                        }
                        if (keyLen == 8 &&
                            raw.regionMatches(start, H5AWAKEN_QUERY, 0, 8, ignoreCase = true) &&
                            eq < end - 1
                        ) {
                            return true
                        }
                    } else {
                        val decodedKey = decodeQueryComponent(raw.substring(start, eq))?.lowercase()
                        if (decodedKey in STORY_ROUTING_QUERY_KEYS ||
                            (decodedKey == H5AWAKEN_QUERY && eq < end - 1)
                        ) {
                            return true
                        }
                    }
                }
            }
            start = end + 1
        }
        return false
    }

    private fun hasStoryRoutingHintInQuery(raw: String): Boolean {
        val packed = queryBounds(raw)
        if (packed < 0L) return false
        var start = boundsStart(packed)
        val endLimit = boundsEnd(packed)
        while (start < endLimit) {
            val end = raw.indexOf('&', start).let { if (it in start until endLimit) it else endLimit }
            if (end > start && isStoryRoutingHint(raw.substring(start, end))) return true
            start = end + 1
        }
        return false
    }

    /** 扫描查询串中全部 `h5awaken` 项（支持多值，任一命中即返回 true）。 */
    fun hasAnyStoryH5AwakenInQuery(raw: String): Boolean {
        val packed = queryBounds(raw)
        if (packed < 0L) return false
        var start = boundsStart(packed)
        val endLimit = boundsEnd(packed)
        while (start < endLimit) {
            val end = raw.indexOf('&', start).let { if (it in start until endLimit) it else endLimit }
            val delimiter = raw.indexOf('=', start).let { if (it in (start + 1) until end) it else -1 }
            if (delimiter > start) {
                val keyLen = delimiter - start
                val keyMatches = (keyLen == 8 && raw.regionMatches(start, H5AWAKEN_QUERY, 0, 8, ignoreCase = true)) ||
                    (raw.indexOf('%', start).let { it in start until delimiter } &&
                        decodeQueryComponent(raw.substring(start, delimiter))?.equals(H5AWAKEN_QUERY, ignoreCase = true) == true)
                if (keyMatches && hasStoryH5AwakenHint(raw.substring(delimiter + 1, end))) {
                    return true
                }
            }
            start = end + 1
        }
        return false
    }

    fun hasDetailPageVerticalSwitchInQuery(raw: String): Boolean {
        val packed = queryBounds(raw)
        if (packed < 0L) return false
        var start = boundsStart(packed)
        val endLimit = boundsEnd(packed)
        while (start < endLimit) {
            val end = raw.indexOf('&', start).let { if (it in start until endLimit) it else endLimit }
            val delimiter = raw.indexOf('=', start).let { if (it in (start + 1) until end) it else -1 }
            if (delimiter > start) {
                val keyLen = delimiter - start
                val keyMatches = (keyLen == FROM_SPMID_QUERY.length &&
                    raw.regionMatches(start, FROM_SPMID_QUERY, 0, keyLen, ignoreCase = true)) ||
                    (raw.indexOf('%', start).let { it in start until delimiter } &&
                        decodeQueryComponent(raw.substring(start, delimiter))?.equals(FROM_SPMID_QUERY, ignoreCase = true) == true)
                if (keyMatches) {
                    val rawVal = raw.substring(delimiter + 1, end)
                    if (rawVal.length <= MAX_FROM_SPMID_LENGTH * 3) {
                        val decoded = if ('%' in rawVal) decodeQueryComponent(rawVal) else rawVal
                        if (decoded?.trim() == DETAIL_PLAYER_SPMID) return true
                    }
                }
            }
            start = end + 1
        }
        return false
    }

    private fun parseIntentIdentities(
        snapshot: HomeVerticalIntentRouteSnapshot
    ): Set<CanonicalHomeVideoId>? {
        val identities = linkedSetOf<CanonicalHomeVideoId>()
        fun addChecked(raw: String?, expectedKind: CanonicalHomeVideoId.Kind): Boolean {
            if (raw == null || isIgnoredIdentityPlaceholder(raw, expectedKind)) return true
            val identity = canonicalIdentity(raw) ?: return false
            if (identity.kind != expectedKind) return false
            identities += identity
            return true
        }
        if (!addChecked(snapshot.bvid, CanonicalHomeVideoId.Kind.BV)) return null
        if (!addChecked(snapshot.aid, CanonicalHomeVideoId.Kind.AID)) return null
        if (!addChecked(snapshot.avid, CanonicalHomeVideoId.Kind.AID)) return null
        return identities
    }

    /** 只允许“无路径、且没有显式非法视频身份”的根路由从外部结构化字段补身份。 */
    private fun permitsFallbackIdentity(raw: String?, root: String): Boolean {
        val route = raw?.takeIf { it.length <= MAX_ROUTE_LENGTH && isRouteFor(it, root) }
            ?: return false
        val suffixStart = route.indexOfFirstFrom(root.length) { it == '?' || it == '#' }
        val pathEnd = suffixStart.takeIf { it >= 0 } ?: route.length
        val path = route.substring(root.length, pathEnd)
        if (path.isNotEmpty() && path != "/") return false
        return parseQueryIdentities(route)?.isEmpty() == true
    }

    private data class ParsedRoute(
        val primaryIdentity: CanonicalHomeVideoId,
        val identities: Set<CanonicalHomeVideoId>,
        val rawToken: String?
    )

    private fun isRouteFor(raw: String?, root: String): Boolean {
        if (raw == null || raw.length < root.length || !raw.startsWith(root, ignoreCase = true)) {
            return false
        }
        if (raw.length == root.length) return true
        val next = raw[root.length]
        return next == '/' || next == '?' || next == '#'
    }

    /** 保留 Web URL 的 `av{aid}` 前缀，native/KMP 路由使用纯数字 `aid`（防大小写 `AV` 失配）。 */
    private fun formatPathToken(targetRoot: String, aid: Long?, bvid: String?): String {
        val isHttpWebRoot = targetRoot.startsWith("http://", ignoreCase = true) ||
            targetRoot.startsWith("https://", ignoreCase = true)
        if (isHttpWebRoot) {
            if (!bvid.isNullOrEmpty()) return bvid
            return "av${aid!!}"
        }
        return aid?.toString() ?: bvid!!
    }

    private fun buildCleanDetailUri(raw: String, route: ParsedRoute, targetRoot: String): String {
        val aid = route.identities.firstOrNull { it.kind == CanonicalHomeVideoId.Kind.AID }
            ?.value?.toLongOrNull()?.takeIf { it > 0L }
        val bvid = route.identities.firstOrNull { it.kind == CanonicalHomeVideoId.Kind.BV }?.value
        val pathToken = formatPathToken(targetRoot, aid, bvid)
        val safeParams = collectSafePassthroughParams(raw, emptyMap())
        return appendSafeQueryParams("$targetRoot/$pathToken", safeParams)
    }

    private fun collectSafePassthroughParams(
        rawUri: String,
        extraOverrides: Map<String, String>
    ): LinkedHashMap<String, String> {
        val result = linkedMapOf<String, String>()
        var cidConflicted = false
        val packed = queryBounds(rawUri)
        if (packed >= 0L) {
            var start = boundsStart(packed)
            val endLimit = boundsEnd(packed)
            while (start < endLimit) {
                val end = rawUri.indexOf('&', start).let { if (it in start until endLimit) it else endLimit }
                val delimiter = rawUri.indexOf('=', start).let { if (it in (start + 1) until end) it else -1 }
                if (delimiter > start) {
                    val rawKey = rawUri.substring(start, delimiter)
                    val key = (if ('%' in rawKey) decodeQueryComponent(rawKey) else rawKey)?.lowercase()
                    if (key != null && key in SAFE_PASSTHROUGH_KEYS) {
                        val rawVal = rawUri.substring(delimiter + 1, end)
                        val maxEncoded = maxEncodedLengthFor(key)
                        if (rawVal.length <= maxEncoded) {
                            val decodedVal = if ('%' in rawVal) decodeQueryComponent(rawVal) else rawVal
                            val sanitized = sanitizeNormalizedSafeExtra(key, decodedVal)
                            if (sanitized != null) {
                                if (key == CID_QUERY) {
                                    val prev = result[CID_QUERY]
                                    if (prev != null && prev != sanitized) {
                                        cidConflicted = true
                                    } else if (!cidConflicted) {
                                        result[CID_QUERY] = sanitized
                                    }
                                } else if (key !in result) {
                                    result[key] = sanitized
                                }
                            }
                        }
                    }
                }
                start = end + 1
            }
        }
        if (cidConflicted) {
            result.remove(CID_QUERY)
        }
        extraOverrides.forEach { (rawKey, rawVal) ->
            val key = rawKey.lowercase()
            if (key == CID_QUERY && cidConflicted) return@forEach
            if (key in SAFE_PASSTHROUGH_KEYS && key !in result) {
                sanitizeNormalizedSafeExtra(key, rawVal)?.let { result[key] = it }
            }
        }
        return result
    }

    private fun maxEncodedLengthFor(normalizedKey: String): Int = when (normalizedKey) {
        CID_QUERY, "p", "page", in NUMERIC_PROGRESS_KEYS -> MAX_NUMERIC_QUERY_LENGTH * 3
        in COMMENT_AND_TAB_KEYS -> MAX_COMMENT_PARAM_LENGTH * 12
        else -> MAX_FROM_SPMID_LENGTH * 12
    }

    private fun appendSafeQueryParams(baseUri: String, params: Map<String, String>): String {
        if (params.isEmpty()) return baseUri
        return buildString(baseUri.length + params.size * 24) {
            append(baseUri)
            var first = '?' !in baseUri
            params.forEach { (key, value) ->
                append(if (first) '?' else '&')
                first = false
                append(encodeQueryComponent(key)).append('=').append(encodeQueryComponent(value))
            }
        }
    }

    /** 仅在无明确视频身份时作兜底：去掉强制 Story 参数与 Story `h5awaken`，不留空尾 `?`。 */
    private fun sanitizeStoryRoutingHints(raw: String): String {
        val packed = queryBounds(raw)
        if (packed < 0L) return raw
        val startIdx = boundsStart(packed)
        val endLimit = boundsEnd(packed)
        val queryStart = startIdx - 1
        val retained = ArrayList<String>()
        var changed = false
        var start = startIdx
        while (start < endLimit) {
            val end = raw.indexOf('&', start).let { if (it in start until endLimit) it else endLimit }
            val comp = raw.substring(start, end)
            if (comp.isNotEmpty() && !isStoryRoutingHintOrAwaken(comp)) {
                retained += comp
            } else {
                changed = true
            }
            start = end + 1
        }
        if (!changed) return raw
        return buildString(raw.length) {
            append(raw, 0, queryStart)
            if (retained.isNotEmpty()) append('?').append(retained.joinToString("&"))
            if (endLimit < raw.length) append(raw, endLimit, raw.length)
        }
    }

    private fun isStoryRoutingHintOrAwaken(component: String): Boolean {
        if (isStoryRoutingHint(component)) return true
        val delimiter = component.indexOf('=')
        if (delimiter <= 0) return false
        val encodedName = component.substring(0, delimiter)
        val name = decodeQueryComponent(encodedName)?.lowercase() ?: return false
        if (name != H5AWAKEN_QUERY) return false
        return hasStoryH5AwakenHint(component.substring(delimiter + 1))
    }

    private fun isStoryRoutingHint(component: String): Boolean {
        val delimiter = component.indexOf('=')
        val encodedName = if (delimiter >= 0) component.substring(0, delimiter) else component
        val name = decodeQueryComponent(encodedName)?.lowercase() ?: return false
        if (name !in STORY_ROUTING_QUERY_KEYS) return false
        val encodedValue = if (delimiter >= 0) component.substring(delimiter + 1) else ""
        val value = decodeQueryComponent(encodedValue) ?: return false
        return isStoryAttributeValue(value)
    }

    /**
     * 解析查询串里的 `aid`/`avid`/`bvid` 身份。
     * 空串占位与 `"0"` 视为未提供跳过；显式非法值返回 null 触发 fail-open。
     */
    private fun parseQueryIdentities(raw: String): Set<CanonicalHomeVideoId>? {
        val packed = queryBounds(raw)
        if (packed < 0L) return emptySet()
        val identities = linkedSetOf<CanonicalHomeVideoId>()
        var start = boundsStart(packed)
        val endLimit = boundsEnd(packed)
        while (start < endLimit) {
            val end = raw.indexOf('&', start).let { if (it in start until endLimit) it else endLimit }
            val delimiter = raw.indexOf('=', start).let { if (it in (start + 1) until end) it else -1 }
            if (delimiter > start) {
                val rawKey = raw.substring(start, delimiter)
                val name = (if ('%' in rawKey) decodeQueryComponent(rawKey) else rawKey)?.lowercase()
                if (name != null && name in VIDEO_ID_QUERY_KEYS) {
                    val expectedKind = if (name == "bvid") {
                        CanonicalHomeVideoId.Kind.BV
                    } else {
                        CanonicalHomeVideoId.Kind.AID
                    }
                    val rawVal = raw.substring(delimiter + 1, end)
                    val value = (if ('%' in rawVal) decodeQueryComponent(rawVal) else rawVal) ?: return null
                    if (!isIgnoredIdentityPlaceholder(value, expectedKind)) {
                        val identity = canonicalIdentity(value) ?: return null
                        if (identity.kind != expectedKind) return null
                        identities += identity
                    }
                }
            }
            start = end + 1
        }
        return identities
    }

    /**
     * 严格 RFC 3986 ASCII 十六进制百分号解码（不将字面 `+` 误转为空格，不接受全角数字，
     * 对非法 UTF-8 字节序列返回 null 而非产生 `\uFFFD` 污染）。
     */
    private fun percentDecodeUtf8(raw: String): String? {
        if ('%' !in raw) return raw
        val out = ByteArrayOutputStream(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '%') {
                if (i + 2 >= raw.length) return null
                val hi = asciiHexDigit(raw[i + 1])
                val lo = asciiHexDigit(raw[i + 2])
                if (hi < 0 || lo < 0) return null
                out.write((hi shl 4) or lo)
                i += 3
            } else {
                val cp = ch.code
                if (cp < 0x80) {
                    out.write(cp)
                    i += 1
                } else {
                    if (Character.isLowSurrogate(ch)) return null
                    val end = if (Character.isHighSurrogate(ch)) {
                        if (i + 1 >= raw.length || !Character.isLowSurrogate(raw[i + 1])) return null
                        i + 2
                    } else {
                        i + 1
                    }
                    out.write(raw.substring(i, end).toByteArray(Charsets.UTF_8))
                    i = end
                }
            }
        }
        return runCatching {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(out.toByteArray()))
                .toString()
        }.getOrNull()
    }

    private fun asciiHexDigit(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'a'..'f' -> ch - 'a' + 10
        in 'A'..'F' -> ch - 'A' + 10
        else -> -1
    }

    private fun decodePathSegment(raw: String): String? = percentDecodeUtf8(raw)

    private fun decodeQueryComponent(raw: String): String? = percentDecodeUtf8(raw)

    private fun encodeQueryComponent(raw: String): String =
        URLEncoder.encode(raw, Charsets.UTF_8.name()).replace("+", "%20")

    /** 剥离全部空白字符并兼容无 padding 的标准 / URL-safe Base64。 */
    private fun decodeBase64Utf8(raw: String): String? = runCatching {
        val sb = StringBuilder(raw.length)
        for (i in 0 until raw.length) {
            val ch = raw[i]
            if (!ch.isWhitespace()) sb.append(ch)
        }
        if (sb.isEmpty()) return@runCatching null
        val cleaned = sb.toString()
        val isUrlSafe = '-' in cleaned || '_' in cleaned
        val bytes = if (isUrlSafe) {
            Base64.getUrlDecoder().decode(cleaned)
        } else {
            val padded = when (cleaned.length % 4) {
                2 -> "$cleaned=="
                3 -> "$cleaned="
                else -> cleaned
            }
            Base64.getDecoder().decode(padded)
        }
        String(bytes, Charsets.UTF_8)
    }.getOrNull()

    private fun extractUniqueRawQueryParam(raw: String, expectedName: String): String? {
        val packed = queryBounds(raw)
        if (packed < 0L) return null
        var matched: String? = null
        var start = boundsStart(packed)
        val endLimit = boundsEnd(packed)
        while (start < endLimit) {
            val end = raw.indexOf('&', start).let { if (it in start until endLimit) it else endLimit }
            val delimiter = raw.indexOf('=', start).let { if (it in (start + 1) until end) it else -1 }
            if (delimiter > start) {
                val keyLen = delimiter - start
                val keyMatches = (keyLen == expectedName.length &&
                    raw.regionMatches(start, expectedName, 0, keyLen, ignoreCase = true)) ||
                    (raw.indexOf('%', start).let { it in start until delimiter } &&
                        decodeQueryComponent(raw.substring(start, delimiter))?.equals(expectedName, ignoreCase = true) == true)
                if (keyMatches) {
                    val value = raw.substring(delimiter + 1, end)
                    if (matched == null) {
                        matched = value
                    } else if (matched != value) {
                        return null
                    }
                }
            }
            start = end + 1
        }
        return matched
    }

    private fun extractUniqueQueryParam(
        raw: String,
        expectedName: String,
        maxValueLength: Int
    ): String? {
        val packed = queryBounds(raw)
        if (packed < 0L) return null
        var matched: String? = null
        var start = boundsStart(packed)
        val endLimit = boundsEnd(packed)
        while (start < endLimit) {
            val end = raw.indexOf('&', start).let { if (it in start until endLimit) it else endLimit }
            val delimiter = raw.indexOf('=', start).let { if (it in (start + 1) until end) it else -1 }
            if (delimiter > start) {
                val keyLen = delimiter - start
                val keyMatches = (keyLen == expectedName.length &&
                    raw.regionMatches(start, expectedName, 0, keyLen, ignoreCase = true)) ||
                    (raw.indexOf('%', start).let { it in start until delimiter } &&
                        decodeQueryComponent(raw.substring(start, delimiter))?.equals(expectedName, ignoreCase = true) == true)
                if (keyMatches) {
                    val rawValue = raw.substring(delimiter + 1, end)
                    if (rawValue.length > maxValueLength * 12) return null
                    val decoded = decodeQueryComponent(rawValue) ?: return null
                    if (decoded.length > maxValueLength) return null
                    if (matched == null) {
                        matched = decoded
                    } else if (matched != decoded) {
                        return null
                    }
                }
            }
            start = end + 1
        }
        return matched
    }

    private fun collectDecodedQueryKeys(raw: String): Set<String> {
        val packed = queryBounds(raw)
        if (packed < 0L) return emptySet()
        val keys = hashSetOf<String>()
        var start = boundsStart(packed)
        val endLimit = boundsEnd(packed)
        while (start < endLimit) {
            val end = raw.indexOf('&', start).let { if (it in start until endLimit) it else endLimit }
            val delimiter = raw.indexOf('=', start).let { if (it in start until end) it else end }
            if (delimiter > start) {
                decodeQueryComponent(raw.substring(start, delimiter))
                    ?.lowercase()
                    ?.let(keys::add)
            }
            start = end + 1
        }
        return keys
    }

    private inline fun String.indexOfFirstFrom(
        startIndex: Int,
        predicate: (Char) -> Boolean
    ): Int {
        for (index in startIndex until length) if (predicate(this[index])) return index
        return -1
    }

    private const val STORY_ATTR_VALUE = "story"
    private const val STORY_TRANSLUCENT_ATTR_VALUE = "story_translucent"
    private const val FROM_SPMID_QUERY = "from_spmid"
    private const val CID_QUERY = "cid"
    private const val PLAYER_PRELOAD_QUERY = "player_preload"
    private const val H5AWAKEN_QUERY = "h5awaken"
    private const val MAX_FROM_SPMID_LENGTH = 512
    private const val MAX_COMMENT_PARAM_LENGTH = 256
    private const val MAX_NUMERIC_QUERY_LENGTH = 32
    private const val MAX_H5AWAKEN_LENGTH = 8192
    private const val VERTEX_LAUNCHER_PACKAGE_PREFIX = "kntr.common.compose.launcher."
    private const val VERTEX_ACTIVITY_SUFFIX = "VertexActivity"
    private const val MAX_PLAYER_PRELOAD_LENGTH = 131_072
    private const val TARGET_PACKAGE = "tv.danmaku.bili"

    private val STORY_ROUTING_QUERY_KEYS = setOf("-arouter", "-atype")
    private val VIDEO_ID_QUERY_KEYS = setOf("aid", "avid", "bvid")
    private val NUMERIC_PROGRESS_KEYS = setOf(
        "start_progress",
        "dm_progress",
        "pprogress",
        "jump_start_progress",
        "history_progress",
        "t",
        "seek"
    )
    private val COMMENT_AND_TAB_KEYS = setOf(
        "comment_root_id",
        "comment_secondary_id",
        "reply_dmid",
        "exposed_comment_ids",
        "comment_on",
        "comment_auto_focus",
        "tab_index",
        "tab_name"
    )
    private val ATTRIBUTION_KEYS = setOf(
        FROM_SPMID_QUERY,
        "from_out_spmid",
        "search_id",
        "search_query",
        "trackid"
    )

    /** 唯一真源：Story → 普通详情页允许洁净透传的安全非污染参数集合。 */
    internal val SAFE_PASSTHROUGH_KEYS: Set<String> = buildSet {
        add(CID_QUERY)
        add("p")
        add("page")
        addAll(NUMERIC_PROGRESS_KEYS)
        addAll(COMMENT_AND_TAB_KEYS)
        addAll(ATTRIBUTION_KEYS)
    }

    private val STORY_URI_ROOTS = listOf(
        EXPERIMENTAL_STORY_TRANSLUCENT_URI_ROOT,
        EXPERIMENTAL_STORY_URI_ROOT,
        STORY_TRANSLUCENT_URI_ROOT,
        STORY_URI_ROOT,
        HTTPS_STORY_URI_ROOT,
        HTTP_STORY_URI_ROOT
    )
    private val VIDEO_URI_ROOTS = listOf(
        EXPERIMENTAL_UNITED_VIDEO_URI_ROOT,
        EXPERIMENTAL_VIDEO_URI_ROOT,
        UNITED_VIDEO_URI_ROOT,
        VIDEO_URI_ROOT,
        HTTPS_WWW_VIDEO_URI_ROOT,
        HTTP_WWW_VIDEO_URI_ROOT,
        HTTPS_M_VIDEO_URI_ROOT,
        HTTP_M_VIDEO_URI_ROOT
    )
}

internal data class HomeVerticalIntentRouteSnapshot(
    val dataUri: String?,
    val componentPackage: String? = null,
    val componentClass: String? = null,
    val targetPackage: String? = null,
    val aid: String? = null,
    val avid: String? = null,
    val bvid: String? = null
)

/**
 * @param requiresOnCreate 后端 Activity 必须自己声明 `onCreate(Bundle)` 才算真正承载详情页。
 */
internal enum class HomeVerticalDetailBackend(
    val activityClassName: String,
    val requiresOnCreate: Boolean
) {
    UNITED("com.bilibili.ship.theseus.detail.UnitedBizDetailsActivity", requiresOnCreate = false),
    LEGACY("com.bilibili.video.videodetail.VideoDetailsActivity", requiresOnCreate = true)
}

internal data class HomeVerticalActivityLaunchSnapshot(
    val dataUri: String?,
    val componentPackage: String? = null,
    val targetPackage: String? = null,
    val aid: String? = null,
    val avid: String? = null,
    val bvid: String? = null,
    val preloadCid: Long? = null,
    val fromSpmid: String? = null,
    val safeExtras: Map<String, String> = emptyMap(),
    /** 目标 Activity 本身就是 Story 承载页时，允许接管携带 `-Arouter=story` / Story `h5awaken` 的视频路由。 */
    val allowStoryHintVideoRoute: Boolean = false
)

internal data class HomeVerticalRouterRequestSnapshot(
    val targetUri: String?,
    val pureUri: String? = null,
    val routerAttribute: String? = null,
    val typeAttribute: String? = null,
    val aid: String? = null,
    val avid: String? = null,
    val bvid: String? = null,
    val fromSpmid: String? = null,
    val h5awaken: String? = null,
    val safeExtras: Map<String, String> = emptyMap()
)

internal data class HomeVerticalRouterRewritePlan(
    val detailUri: String,
    val targetUri: String,
    /** `kntr-base-router`（9.17+ `theseus2`）下注册的 `experimental-bilibili://video/{id}` 候选 URI。 */
    val experimentalDetailUri: String,
    /** 经典 `bilibili://video/{id}` 候选 URI。 */
    val nativeDetailUri: String,
    val identity: CanonicalHomeVideoId,
    val aid: Long?,
    val bvid: String?,
    val safeExtras: Map<String, String> = emptyMap(),
    val fromStoryRoute: Boolean = true,
    val fromExperimentalScheme: Boolean = false,
    val clearStoryAttributes: Boolean = false
)

internal sealed interface HomeVerticalRouterRewriteOutcome {
    data class Planned(val plan: HomeVerticalRouterRewritePlan) : HomeVerticalRouterRewriteOutcome
    data class Skipped(val reason: HomeVerticalLaunchSkip) : HomeVerticalRouterRewriteOutcome
}

internal enum class HomeVerticalLaunchSkip {
    NO_DATA_URI,
    CROSS_PACKAGE,
    NOT_STORY_ROUTE,
    ROUTE_TOO_LONG,
    MALFORMED_ROUTE,
    NO_IDENTITY,
    MALFORMED_INTENT_IDENTITY,
    IDENTITY_CONFLICT,

    /** 用户在普通详情页里主动点“竖屏”，宿主要进 Story——这是预期放行，不是失败。 */
    DETAIL_PAGE_VERTICAL_SWITCH
}

internal sealed interface HomeVerticalActivityLaunchOutcome {
    data class Planned(val plan: HomeVerticalActivityLaunchPlan) : HomeVerticalActivityLaunchOutcome
    data class Skipped(val reason: HomeVerticalLaunchSkip) : HomeVerticalActivityLaunchOutcome
}

internal sealed interface HomeVerticalActivityLaunchPlan {
    val detailUri: String
    val safeExtras: Map<String, String>

    data class Legacy(
        override val detailUri: String,
        override val safeExtras: Map<String, String> = emptyMap()
    ) : HomeVerticalActivityLaunchPlan

    data class United(
        override val detailUri: String,
        val targetUrl: String,
        val aid: Long?,
        val bvid: String,
        val cid: Long?,
        override val safeExtras: Map<String, String> = emptyMap()
    ) : HomeVerticalActivityLaunchPlan
}
