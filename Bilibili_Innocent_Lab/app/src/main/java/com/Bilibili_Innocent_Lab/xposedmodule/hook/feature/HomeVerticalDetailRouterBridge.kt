// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.content.Intent
import android.net.Uri
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import java.lang.reflect.Constructor
import java.lang.reflect.Method

/**
 * 预解析 `BLRouter` / `RouteRequest` / `RouteRequest$Builder` 公开成员（热路径零反射查找）。
 *
 * 8.84–9.19.4（56 份宿主 DEX 矩阵）核验：
 * - 仅 Hook `BLRouter.newCall`（真实跳转入口），绝不 Hook `BLRouter.findRoutes`（避免污染
 *   `AdMiniProgramUtil` / `AdStoryTwistWidget` / `FunctionWidgetGuideManager` 等只读路由探测与白名单收集）；
 * - 普通视频热路径仅读 `attributes` + 单个 `h5awaken` 键，零 `getPureUri()` 懒序列化、零 23 键白名单扫描；
 * - 命中 Story 路由时按**洁净白名单**构造全新 `RouteRequest.Builder(cleanVideoUri)`，彻底隔离 Story 的
 *   `preload_info`/`player_preload`/`player_shared_id`/`story_item`/`h5awaken`/`props`/`forward`/`prev`/
 *   `runtime`/`origData`/`options` 等污染态，杜绝 9.9/9.13 `BusinessScopeDriverImpl` DI 递归崩溃与“视频不见了”。
 */
internal class HomeVerticalBLRouterBridge private constructor(
    val newCallMethod: Method,
    val routeRequestClass: Class<*>,
    private val getTargetUri: Method,
    private val getPureUri: Method?,
    private val getAttributes: Method,
    private val getExtras: Method,
    private val getFlags: Method?,
    private val getRequestCode: Method?,
    private val attrGet: Method,
    private val attrIsEmpty: Method?,
    private val attrKeySet: Method?,
    private val bundleGet: Method,
    private val bundleIsEmpty: Method?,
    private val mutablePutString: Method,
    private val builderUriCtor: Constructor<*>?,
    private val builderStringCtor: Constructor<*>?,
    private val builderGetExtras: Method,
    private val builderSetFlags: Method?,
    private val builderSetRequestCode: Method?,
    private val builderBuild: Method
) {
    fun targetUriString(request: Any): String? =
        runCatching { getTargetUri.invoke(request)?.toString() }.getOrNull()

    /** 按需读取含查询串的完整原 URI（仅对确认命中的候选路由调用，避免普通视频触发 35KB 懒构造）。 */
    fun pureUriString(request: Any): String? =
        getPureUri?.let { runCatching { it.invoke(request)?.toString() }.getOrNull() }

    /** 一次读取 `router`/`type` 两个属性（支持大小写回退）；`AttributeContainer.isEmpty()` 为 true 时零查找短路。 */
    fun readStoryAttributes(request: Any): Pair<String?, String?> = runCatching {
        val container = getAttributes.invoke(request) ?: return@runCatching null to null
        if (attrIsEmpty != null && attrIsEmpty.invoke(container) == true) {
            return@runCatching null to null
        }
        var router = attrGet.invoke(container, ROUTER_ATTR) as? String
        var type = attrGet.invoke(container, TYPE_ATTR) as? String
        val keySetMethod = attrKeySet
        if ((router == null || type == null) && keySetMethod != null) {
            val keys = runCatching { keySetMethod.invoke(container) as? Set<*> }.getOrNull()
            keys?.forEach { rawKey ->
                val key = rawKey as? String ?: return@forEach
                if (router == null && key.equals(ROUTER_ATTR, ignoreCase = true)) {
                    router = attrGet.invoke(container, key) as? String
                } else if (type == null && key.equals(TYPE_ATTR, ignoreCase = true)) {
                    type = attrGet.invoke(container, key) as? String
                }
            }
        }
        router to type
    }.getOrDefault(null to null)

    /** 普通视频热路径单键探针：仅查 `h5awaken`，避免对 99.9% 普通视频做 28 次反射查找。 */
    fun readH5AwakenExtra(request: Any): String? = runCatching {
        val extras = getExtras.invoke(request) ?: return@runCatching null
        if (bundleIsEmpty != null && bundleIsEmpty.invoke(extras) == true) {
            return@runCatching null
        }
        readNonBlankString(extras, H5AWAKEN_EXTRA, rejectNonPositive = false)
    }.getOrNull()

    /** 仅在已确认是 Story 候选路由后调用：读取身份、`from_spmid`、`h5awaken` 及安全白名单参数。 */
    fun readRoutingExtras(request: Any, cachedH5Awaken: String? = null): RoutingExtras = runCatching {
        val extras = getExtras.invoke(request) ?: return@runCatching RoutingExtras.EMPTY
        if (bundleIsEmpty != null && bundleIsEmpty.invoke(extras) == true) {
            return@runCatching RoutingExtras.EMPTY
        }
        val safeExtras = linkedMapOf<String, String>()
        HomeVerticalDetailRoutePolicy.SAFE_PASSTHROUGH_KEYS.forEach { key ->
            val rejectNonPositive = key == CID_EXTRA || key == "p" || key == "page"
            val value = readNonBlankString(extras, key, rejectNonPositive = rejectNonPositive)
                ?: return@forEach
            HomeVerticalDetailRoutePolicy.sanitizeNormalizedSafeExtra(key, value)?.let {
                safeExtras[key] = it
            }
        }
        RoutingExtras(
            aid = readNonBlankString(extras, AID_EXTRA, rejectNonPositive = true),
            avid = readNonBlankString(extras, AVID_EXTRA, rejectNonPositive = true),
            bvid = readNonBlankString(extras, BVID_EXTRA, rejectNonPositive = false),
            fromSpmid = safeExtras[FROM_SPMID_EXTRA]
                ?: readNonBlankString(extras, FROM_SPMID_EXTRA, rejectNonPositive = false),
            h5awaken = cachedH5Awaken
                ?: readNonBlankString(extras, H5AWAKEN_EXTRA, rejectNonPositive = false),
            safeExtras = safeExtras
        )
    }.getOrDefault(RoutingExtras.EMPTY)

    /** 按洁净白名单重建标准普通详情 `RouteRequest`。 */
    fun rebuildRequest(original: Any, plan: HomeVerticalRouterRewritePlan): Any? = runCatching {
        val baseUri = if (!plan.fromStoryRoute) {
            val preservedAttrs = collectNonStoryAttributes(original)
            HomeVerticalDetailRoutePolicy.appendPreservedRouterAttributes(
                plan.targetUri,
                preservedAttrs
            )
        } else {
            plan.targetUri
        }
        val parsedUri = runCatching { Uri.parse(baseUri) }.getOrNull()
        val builder = when {
            parsedUri != null && builderUriCtor != null -> builderUriCtor.newInstance(parsedUri)
            builderStringCtor != null -> builderStringCtor.newInstance(baseUri)
            else -> return@runCatching null
        }
        val targetExtras = builderGetExtras.invoke(builder) ?: return@runCatching null
        if (plan.aid != null && plan.aid > 0L) {
            mutablePutString.invoke(targetExtras, AID_EXTRA, plan.aid.toString())
        }
        if (!plan.bvid.isNullOrBlank()) {
            mutablePutString.invoke(targetExtras, BVID_EXTRA, plan.bvid)
        }
        mutablePutString.invoke(targetExtras, FROM_EXTRA, DETAIL_SOURCE_VALUE)
        plan.safeExtras.forEach { (key, value) ->
            val sanitized = HomeVerticalDetailRoutePolicy.sanitizeNormalizedSafeExtra(key, value)
                ?: return@forEach
            mutablePutString.invoke(targetExtras, key, sanitized)
        }
        if (getFlags != null && builderSetFlags != null) {
            val rawFlags = (getFlags.invoke(original) as? Int) ?: 0
            val safeFlags = rawFlags and SAFE_NAVIGATION_FLAGS_MASK
            if (safeFlags != 0) builderSetFlags.invoke(builder, safeFlags)
        }
        if (getRequestCode != null && builderSetRequestCode != null) {
            val requestCode = (getRequestCode.invoke(original) as? Int) ?: -1
            if (requestCode >= 0) builderSetRequestCode.invoke(builder, requestCode)
        }
        val rebuilt = builderBuild.invoke(builder) ?: return@runCatching null
        if (!routeRequestClass.isInstance(rebuilt)) return@runCatching null
        val rebuiltUri = targetUriString(rebuilt) ?: return@runCatching null
        if (HomeVerticalDetailRoutePolicy.isStrictStoryVideoRoute(rebuiltUri) ||
            !HomeVerticalDetailRoutePolicy.isVideoDetailRoute(rebuiltUri)
        ) {
            return@runCatching null
        }
        val (rebuiltRouter, rebuiltType) = readStoryAttributes(rebuilt)
        if (HomeVerticalDetailRoutePolicy.isStoryAttributeValue(rebuiltRouter) ||
            HomeVerticalDetailRoutePolicy.isStoryAttributeValue(rebuiltType)
        ) {
            return@runCatching null
        }
        val rebuiltExtras = getExtras.invoke(rebuilt) ?: return@runCatching null
        val rebuiltAid = runCatching { bundleGet.invoke(rebuiltExtras, AID_EXTRA) as? String }.getOrNull()
        val rebuiltBvid = runCatching { bundleGet.invoke(rebuiltExtras, BVID_EXTRA) as? String }.getOrNull()
        if (rebuiltAid == null && rebuiltBvid == null) return@runCatching null
        if (rebuiltAid != null && (rebuiltAid.isBlank() || rebuiltAid.toLongOrNull()?.let { it <= 0L } != false)) {
            return@runCatching null
        }
        if (rebuiltBvid != null && rebuiltBvid.isBlank()) {
            return@runCatching null
        }
        rebuilt
    }.getOrNull()

    private fun readNonBlankString(extras: Any, key: String, rejectNonPositive: Boolean): String? =
        when (val value = runCatching { bundleGet.invoke(extras, key) }.getOrNull()) {
            is String -> value.trim().takeIf(String::isNotEmpty)
            is Int, is Long, is Short, is Byte -> {
                val longVal = (value as Number).toLong()
                if (rejectNonPositive && longVal <= 0L) null else longVal.toString()
            }
            else -> null
        }

    private fun collectNonStoryAttributes(request: Any): Map<String, String> {
        val keySetMethod = attrKeySet ?: return emptyMap()
        val container = runCatching { getAttributes.invoke(request) }.getOrNull()
            ?: return emptyMap()
        if (attrIsEmpty?.let { runCatching { it.invoke(container) == true }.getOrDefault(false) } == true) {
            return emptyMap()
        }
        val keys = runCatching { keySetMethod.invoke(container) as? Set<*> }.getOrNull()
            ?: return emptyMap()
        if (keys.isEmpty()) return emptyMap()
        val result = linkedMapOf<String, String>()
        keys.forEach { rawKey ->
            val key = rawKey as? String ?: return@forEach
            val value = runCatching { attrGet.invoke(container, key) as? String }.getOrNull()
                ?: return@forEach
            if ((key.equals(ROUTER_ATTR, ignoreCase = true) ||
                    key.equals(TYPE_ATTR, ignoreCase = true)) &&
                HomeVerticalDetailRoutePolicy.isStoryAttributeValue(value)
            ) {
                return@forEach
            }
            if (key.contains(STORY_ATTR_VALUE, ignoreCase = true)) return@forEach
            result[key] = value
        }
        return result
    }

    internal data class RoutingExtras(
        val aid: String?,
        val avid: String?,
        val bvid: String?,
        val fromSpmid: String?,
        val h5awaken: String?,
        val safeExtras: Map<String, String>
    ) {
        companion object {
            val EMPTY = RoutingExtras(null, null, null, null, null, emptyMap())
        }
    }

    companion object {
        const val BLROUTER_CLASS = "com.bilibili.lib.blrouter.BLRouter"
        const val STORY_ATTR_VALUE = "story"

        private const val ROUTE_REQUEST_CLASS = "com.bilibili.lib.blrouter.RouteRequest"
        private const val ROUTE_REQUEST_BUILDER_CLASS = "com.bilibili.lib.blrouter.RouteRequest\$Builder"
        private const val ATTRIBUTE_CONTAINER_CLASS = "com.bilibili.lib.blrouter.AttributeContainer"
        private const val BUNDLE_LIKE_CLASS = "com.bilibili.lib.blrouter.BundleLike"
        private const val MUTABLE_BUNDLE_LIKE_CLASS = "com.bilibili.lib.blrouter.MutableBundleLike"
        private const val ROUTER_ATTR = "router"
        private const val TYPE_ATTR = "type"
        private const val AID_EXTRA = "aid"
        private const val AVID_EXTRA = "avid"
        private const val BVID_EXTRA = "bvid"
        private const val CID_EXTRA = "cid"
        private const val FROM_EXTRA = "from"
        private const val FROM_SPMID_EXTRA = "from_spmid"
        private const val H5AWAKEN_EXTRA = "h5awaken"
        private const val DETAIL_SOURCE_VALUE = "7"

        internal const val SAFE_NAVIGATION_FLAGS_MASK: Int =
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                Intent.FLAG_ACTIVITY_NO_ANIMATION

        fun resolve(loader: ClassLoader): HomeVerticalBLRouterBridge? {
            val blRouterClass = KavaMemberLookup.classOrNull(loader, BLROUTER_CLASS) ?: return null
            val routeRequestClass = KavaMemberLookup.classOrNull(loader, ROUTE_REQUEST_CLASS) ?: return null
            val builderClass = KavaMemberLookup.classOrNull(loader, ROUTE_REQUEST_BUILDER_CLASS) ?: return null
            val attrClass = KavaMemberLookup.classOrNull(loader, ATTRIBUTE_CONTAINER_CLASS) ?: return null
            val bundleLikeClass = KavaMemberLookup.classOrNull(loader, BUNDLE_LIKE_CLASS) ?: return null
            val mutableBundleClass = KavaMemberLookup.classOrNull(loader, MUTABLE_BUNDLE_LIKE_CLASS) ?: return null

            val newCall = KavaMemberLookup.declaredMethods(blRouterClass, makeAccessible = true) {
                it.name == "newCall" && it.isStatic && !it.isSynthetic && !it.isBridge &&
                    it.parameterCount == 5 &&
                    it.parameterTypes[0] == routeRequestClass &&
                    it.parameterTypes[4] == Boolean::class.javaPrimitiveType
            }.singleOrNull() ?: return null

            val getTargetUri = KavaMemberLookup.methodOrNull(routeRequestClass, "getTargetUri") ?: return null
            val getAttributes = KavaMemberLookup.methodOrNull(routeRequestClass, "getAttributes") ?: return null
            val getExtras = KavaMemberLookup.methodOrNull(routeRequestClass, "getExtras") ?: return null
            val attrGet = KavaMemberLookup.methodOrNull(attrClass, "getAttribute", String::class.java) ?: return null
            val bundleGet = KavaMemberLookup.methodOrNull(bundleLikeClass, "get", String::class.java) ?: return null
            val mutablePutString = KavaMemberLookup.methodOrNull(
                mutableBundleClass, "put", String::class.java, String::class.java
            ) ?: return null
            val builderUriCtor = KavaMemberLookup.declaredConstructors(
                builderClass,
                makeAccessible = true
            ) { it.parameterTypes.contentEquals(arrayOf(Uri::class.java)) }.singleOrNull()
            val builderStringCtor = KavaMemberLookup.declaredConstructors(
                builderClass,
                makeAccessible = true
            ) { it.parameterTypes.contentEquals(arrayOf(String::class.java)) }.singleOrNull()
            if (builderUriCtor == null && builderStringCtor == null) return null
            val builderGetExtras = KavaMemberLookup.methodOrNull(builderClass, "getExtras") ?: return null
            val builderBuild = KavaMemberLookup.methodOrNull(builderClass, "build") ?: return null

            return HomeVerticalBLRouterBridge(
                newCallMethod = newCall,
                routeRequestClass = routeRequestClass,
                getTargetUri = getTargetUri,
                getPureUri = KavaMemberLookup.methodOrNull(routeRequestClass, "getPureUri"),
                getAttributes = getAttributes,
                getExtras = getExtras,
                getFlags = KavaMemberLookup.methodOrNull(routeRequestClass, "getFlags"),
                getRequestCode = KavaMemberLookup.methodOrNull(routeRequestClass, "getRequestCode"),
                attrGet = attrGet,
                attrIsEmpty = KavaMemberLookup.methodOrNull(attrClass, "isEmpty"),
                attrKeySet = KavaMemberLookup.methodOrNull(attrClass, "getKeySet"),
                bundleGet = bundleGet,
                bundleIsEmpty = KavaMemberLookup.methodOrNull(bundleLikeClass, "isEmpty"),
                mutablePutString = mutablePutString,
                builderUriCtor = builderUriCtor,
                builderStringCtor = builderStringCtor,
                builderGetExtras = builderGetExtras,
                builderSetFlags = KavaMemberLookup.methodOrNull(
                    builderClass, "setFlags", Int::class.javaPrimitiveType!!
                ),
                builderSetRequestCode = KavaMemberLookup.methodOrNull(
                    builderClass, "setRequestCode", Int::class.javaPrimitiveType!!
                ),
                builderBuild = builderBuild
            )
        }
    }
}

/**
 * 预解析 `BRouter`（`kntr.base.router.Router.launch(Uri)`）及 `Uri` 构造器（热路径零反射查找）。
 *
 * 仅 Hook `launch(Uri)` 而**绝不 Hook** `find(Uri)`；在 `launch(Uri)` 回调内可通过只读调用
 * `Router.find(candidateUri)` 探测目标是否在该宿主 `kntr-base-router` 注册：
 * - 9.17+ `theseus2` 宿主在 `kntr-base-router` 下注册的是 `experimental-bilibili://video/{id}`，而非
 *   `bilibili://video/{id}`（后者在 `kntr-base-router` 下返回 `UnregisteredTarget` 断链）；
 * - 优先探测 `experimental-bilibili://video/{id}`，次选 `bilibili://video/{id}`；若两者均未注册则
 *   fail-open（不改写），交由 `BLRouter`/`Instrumentation` 兜底，杜绝静默死链。
 */
internal class HomeVerticalBRouterBridge private constructor(
    val launchMethod: Method,
    val uriClass: Class<*>,
    private val probeFindMethod: Method?,
    private val unregisteredTargetClass: Class<*>?,
    private val urisKtToUri: Method?,
    private val uriBuildUpon: Method?,
    private val builderScheme: Method?,
    private val builderEncodedAuthority: Method?,
    private val builderAuthority: Method?,
    private val builderEncodedPath: Method?,
    private val builderClearQuery: Method?,
    private val builderEncodedQuery: Method?,
    private val builderEncodedFragment: Method?,
    private val builderBuild: Method?
) {
    /**
     * 按宿主 `kntr-base-router` 实际注册表选择可用目标并重写 `Uri`：
     * 避免把 `experimental-bilibili://story/{id}` 盲改成未注册的 `bilibili://video/{id}` 触发 `UnregisteredTarget`。
     */
    fun rewriteUriForRouter(
        routerInstance: Any?,
        originalUri: Any,
        plan: HomeVerticalRouterRewritePlan
    ): Any? {
        val candidates = if (plan.fromExperimentalScheme || plan.fromStoryRoute) {
            listOf(plan.experimentalDetailUri, plan.nativeDetailUri).distinct()
        } else {
            listOf(plan.detailUri, plan.experimentalDetailUri, plan.nativeDetailUri).distinct()
        }
        val canProbe = probeFindMethod != null && routerInstance != null
        for (candidateStr in candidates) {
            val built = rewriteUri(originalUri, candidateStr) ?: continue
            if (!canProbe) {
                return built
            }
            val target = runCatching { probeFindMethod!!.invoke(routerInstance, built) }.getOrNull()
            if (target != null && !isUnregisteredTarget(target)) {
                return built
            }
        }
        return null
    }

    internal fun rewriteUri(originalUri: Any, detailUri: String): Any? = runCatching {
        val rebuilt = if (urisKtToUri != null) {
            urisKtToUri.invoke(null, detailUri)
        } else {
            rebuildViaBuilder(originalUri, detailUri)
        } ?: return@runCatching null
        if (!uriClass.isInstance(rebuilt)) return@runCatching null
        val rebuiltStr = rebuilt.toString()
        if (HomeVerticalDetailRoutePolicy.isStrictStoryVideoRoute(rebuiltStr) ||
            !HomeVerticalDetailRoutePolicy.isVideoDetailRoute(rebuiltStr)
        ) {
            return@runCatching null
        }
        rebuilt
    }.getOrNull()

    private fun isUnregisteredTarget(target: Any): Boolean {
        if (unregisteredTargetClass != null && unregisteredTargetClass.isInstance(target)) {
            return true
        }
        return target.javaClass.name == UNREGISTERED_TARGET_CLASS
    }

    private fun rebuildViaBuilder(originalUri: Any, detailUri: String): Any? {
        val authorityMethod = builderEncodedAuthority ?: builderAuthority
        if (uriBuildUpon == null || builderScheme == null || authorityMethod == null ||
            builderEncodedPath == null || builderClearQuery == null ||
            builderEncodedQuery == null || builderEncodedFragment == null || builderBuild == null
        ) {
            return null
        }
        val schemeEnd = detailUri.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = detailUri.substring(0, schemeEnd)
        val authorityStart = schemeEnd + 3
        val pathStart = detailUri.indexOfAny(charArrayOf('/', '?', '#'), authorityStart)
            .takeIf { it >= 0 } ?: detailUri.length
        val authority = detailUri.substring(authorityStart, pathStart)
        val fragmentStart = detailUri.indexOf('#', pathStart)
            .takeIf { it >= 0 } ?: detailUri.length
        val queryStart = detailUri.indexOf('?', pathStart)
            .takeIf { it in pathStart until fragmentStart }
        val pathEnd = queryStart ?: fragmentStart
        val encodedPath = detailUri.substring(pathStart, pathEnd)
        val encodedQuery = queryStart?.let { detailUri.substring(it + 1, fragmentStart) }
        val encodedFragment = if (fragmentStart < detailUri.length) {
            detailUri.substring(fragmentStart + 1)
        } else {
            null
        }
        val builder = uriBuildUpon.invoke(originalUri) ?: return null
        builderScheme.invoke(builder, scheme)
        authorityMethod.invoke(builder, authority)
        builderEncodedPath.invoke(builder, encodedPath)
        builderClearQuery.invoke(builder)
        if (encodedQuery != null) {
            builderEncodedQuery.invoke(builder, encodedQuery)
        }
        builderEncodedFragment.invoke(builder, encodedFragment)
        return builderBuild.invoke(builder)
    }

    companion object {
        const val BROUTER_CLASS = "kntr.base.router.Router"
        const val BROUTER_URI_CLASS = "com.bilibili.lib.brouter.uri.Uri"

        private const val UNREGISTERED_TARGET_CLASS = "kntr.base.router.target.UnregisteredTarget"
        private const val BROUTER_URI_BUILDER_CLASS = "com.bilibili.lib.brouter.uri.Builder"
        private const val BROUTER_URIS_KT_CLASS = "kntr.common.router.UrisKt"

        fun resolve(loader: ClassLoader, uriClass: Class<*>, launchMethod: Method): HomeVerticalBRouterBridge? {
            val routerClass = launchMethod.declaringClass
            val probeFindMethod = KavaMemberLookup.declaredMethods(routerClass, makeAccessible = true) {
                it.name == "find" && !it.isStatic && !it.isSynthetic && !it.isBridge &&
                    it.parameterCount == 1 && it.parameterTypes[0] == uriClass
            }.singleOrNull()
            val unregisteredTargetClass = KavaMemberLookup.classOrNull(loader, UNREGISTERED_TARGET_CLASS)
            val urisKtToUri = KavaMemberLookup.classOrNull(loader, BROUTER_URIS_KT_CLASS)
                ?.let { KavaMemberLookup.methodOrNull(it, "toUri", String::class.java) }
                ?.takeIf { it.isStatic && uriClass.isAssignableFrom(it.returnType) }
            val uriBuildUpon = KavaMemberLookup.methodOrNull(uriClass, "buildUpon")
            val builderClass = KavaMemberLookup.classOrNull(loader, BROUTER_URI_BUILDER_CLASS)
            val builderScheme = builderClass?.let { KavaMemberLookup.methodOrNull(it, "scheme", String::class.java) }
            val builderEncodedAuthority = builderClass?.let {
                KavaMemberLookup.methodOrNull(it, "encodedAuthority", String::class.java)
            }
            val builderAuthority = builderClass?.let {
                KavaMemberLookup.methodOrNull(it, "authority", String::class.java)
            }
            val builderEncodedPath = builderClass?.let {
                KavaMemberLookup.methodOrNull(it, "encodedPath", String::class.java)
            }
            val builderClearQuery = builderClass?.let { KavaMemberLookup.methodOrNull(it, "clearQuery") }
            val builderEncodedQuery = builderClass?.let {
                KavaMemberLookup.methodOrNull(it, "encodedQuery", String::class.java)
            }
            val builderEncodedFragment = builderClass?.let {
                KavaMemberLookup.methodOrNull(it, "encodedFragment", String::class.java)
            }
            val builderBuild = builderClass?.let { KavaMemberLookup.methodOrNull(it, "build") }
            val canRebuildViaBuilder = uriBuildUpon != null && builderScheme != null &&
                (builderEncodedAuthority != null || builderAuthority != null) &&
                builderEncodedPath != null && builderClearQuery != null &&
                builderEncodedQuery != null && builderEncodedFragment != null && builderBuild != null
            if (urisKtToUri == null && !canRebuildViaBuilder) return null
            return HomeVerticalBRouterBridge(
                launchMethod = launchMethod,
                uriClass = uriClass,
                probeFindMethod = probeFindMethod,
                unregisteredTargetClass = unregisteredTargetClass,
                urisKtToUri = urisKtToUri,
                uriBuildUpon = uriBuildUpon,
                builderScheme = builderScheme,
                builderEncodedAuthority = builderEncodedAuthority,
                builderAuthority = builderAuthority,
                builderEncodedPath = builderEncodedPath,
                builderClearQuery = builderClearQuery,
                builderEncodedQuery = builderEncodedQuery,
                builderEncodedFragment = builderEncodedFragment,
                builderBuild = builderBuild
            )
        }
    }
}
