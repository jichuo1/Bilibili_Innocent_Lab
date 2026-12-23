// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.content.ClipData
import android.net.Uri
import android.os.Bundle
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import java.lang.reflect.Constructor
import java.lang.reflect.Method

/**
 * 预解析 `BLRouter` / `RouteRequest` / `RouteRequest$Builder` 公开成员（热路径零反射查找）。
 *
 * 8.90 / 9.14 / 9.23 字节码核验：`BLRouter.newCall` 与 `RouteRequest` / `RouteRequest$Builder`
 * 28 个公开成员签名完全一致，不依赖任何混淆符号。
 */
internal class HomeVerticalBLRouterBridge private constructor(
    val newCallMethod: Method,
    val routeRequestClass: Class<*>,
    private val getTargetUri: Method,
    private val getAttributes: Method,
    private val getExtras: Method,
    private val getProps: Method?,
    private val getData: Method?,
    private val getFlags: Method?,
    private val getRequestCode: Method?,
    private val getOptions: Method?,
    private val getClipData: Method?,
    private val getAnimIn: Method?,
    private val getAnimOut: Method?,
    private val getForward: Method?,
    private val getPrev: Method?,
    private val getRuntime: Method?,
    private val attrGet: Method,
    private val attrIsEmpty: Method?,
    private val attrKeySet: Method?,
    private val bundleGet: Method,
    private val bundleGetBundle: Method?,
    private val bundleIsEmpty: Method?,
    private val bundleKeySet: Method?,
    private val bundleToBundle: Method?,
    private val mutablePutString: Method,
    private val mutablePutBundle: Method?,
    private val mutablePutLong: Method? = null,
    private val mutablePutInt: Method? = null,
    private val mutablePutBoolean: Method? = null,
    private val builderUriCtor: Constructor<*>?,
    private val builderStringCtor: Constructor<*>?,
    private val builderGetExtras: Method,
    private val builderGetProps: Method?,
    private val builderSetFlags: Method?,
    private val builderSetRequestCode: Method?,
    private val builderSetOptions: Method?,
    private val builderClipData: Method?,
    private val builderSetData: Method?,
    private val builderSetAnimIn: Method?,
    private val builderSetAnimOut: Method?,
    private val builderSetForward: Method?,
    private val builderSetPrev: Method?,
    private val builderSetRuntime: Method?,
    private val builderBuild: Method
) {
    fun targetUriString(request: Any): String? =
        runCatching { getTargetUri.invoke(request)?.toString() }.getOrNull()

    /** 一次读取 `router`/`type` 两个属性；`AttributeContainer.isEmpty()` 为 true 时零查找短路。 */
    fun readStoryAttributes(request: Any): Pair<String?, String?> = runCatching {
        val container = getAttributes.invoke(request) ?: return@runCatching null to null
        if (attrIsEmpty != null && attrIsEmpty.invoke(container) == true) {
            return@runCatching null to null
        }
        val router = attrGet.invoke(container, ROUTER_ATTR) as? String
        val type = attrGet.invoke(container, TYPE_ATTR) as? String
        router to type
    }.getOrDefault(null to null)

    /** 一次读取策略层所需的 4 个字符串 extra；`BundleLike.isEmpty()` 为 true 时零查找短路。 */
    fun readRoutingExtras(request: Any): RoutingExtras = runCatching {
        val extras = getExtras.invoke(request) ?: return@runCatching RoutingExtras.EMPTY
        if (bundleIsEmpty != null && bundleIsEmpty.invoke(extras) == true) {
            return@runCatching RoutingExtras.EMPTY
        }
        RoutingExtras(
            aid = readNonBlankString(extras, AID_EXTRA),
            avid = readNonBlankString(extras, AVID_EXTRA),
            bvid = readNonBlankString(extras, BVID_EXTRA),
            fromSpmid = readNonBlankString(extras, FROM_SPMID_EXTRA)
        )
    }.getOrDefault(RoutingExtras.EMPTY)

    fun rebuildRequest(original: Any, detailUri: String): Any? = runCatching {
        val preservedAttrs = collectNonStoryAttributes(original)
        val effectiveUri = HomeVerticalDetailRoutePolicy.appendPreservedRouterAttributes(
            detailUri,
            preservedAttrs
        )
        val parsedUri = runCatching { Uri.parse(effectiveUri) }.getOrNull()
        val builder = when {
            parsedUri != null && builderUriCtor != null -> builderUriCtor.newInstance(parsedUri)
            builderStringCtor != null -> builderStringCtor.newInstance(effectiveUri)
            else -> return@runCatching null
        }
        copyBundleLike(
            source = getExtras.invoke(original),
            target = builderGetExtras.invoke(builder),
            filterStoryKeys = true
        )
        if (getProps != null && builderGetProps != null) {
            copyBundleLike(
                source = getProps.invoke(original),
                target = builderGetProps.invoke(builder),
                filterStoryKeys = false
            )
        }
        if (getFlags != null && builderSetFlags != null) {
            val flags = (getFlags.invoke(original) as? Int) ?: 0
            if (flags != 0) builderSetFlags.invoke(builder, flags)
        }
        if (getRequestCode != null && builderSetRequestCode != null) {
            val requestCode = (getRequestCode.invoke(original) as? Int) ?: -1
            if (requestCode >= 0) builderSetRequestCode.invoke(builder, requestCode)
        }
        if (getOptions != null && builderSetOptions != null) {
            val options = getOptions.invoke(original)
            if (options != null) builderSetOptions.invoke(builder, options)
        }
        if (getClipData != null && builderClipData != null) {
            val clipData = getClipData.invoke(original)
            if (clipData != null) builderClipData.invoke(builder, clipData)
        }
        if (getAnimIn != null && builderSetAnimIn != null) {
            val animIn = (getAnimIn.invoke(original) as? Int) ?: -1
            if (animIn != -1) builderSetAnimIn.invoke(builder, animIn)
        }
        if (getAnimOut != null && builderSetAnimOut != null) {
            val animOut = (getAnimOut.invoke(original) as? Int) ?: -1
            if (animOut != -1) builderSetAnimOut.invoke(builder, animOut)
        }
        if (getForward != null && builderSetForward != null) {
            val forward = getForward.invoke(original)
            if (forward != null) builderSetForward.invoke(builder, forward)
        }
        if (getPrev != null && builderSetPrev != null) {
            val prev = getPrev.invoke(original)
            if (prev != null) builderSetPrev.invoke(builder, prev)
        }
        if (getRuntime != null && builderSetRuntime != null) {
            val runtime = getRuntime.invoke(original) as? List<*>
            if (!runtime.isNullOrEmpty()) builderSetRuntime.invoke(builder, runtime)
        }
        if (getData != null && builderSetData != null) {
            val origData = getData.invoke(original) as? Uri
            if (origData != null) {
                val dataStr = origData.toString()
                val rewrittenData = if (
                    HomeVerticalDetailRoutePolicy.isPotentialStoryRouterUri(dataStr)
                ) {
                    val normalized = HomeVerticalDetailRoutePolicy.normalizeVideoDetailUri(dataStr)
                        ?: detailUri
                    runCatching { Uri.parse(normalized) }.getOrNull() ?: origData
                } else {
                    origData
                }
                builderSetData.invoke(builder, rewrittenData)
            }
        }
        val rebuilt = builderBuild.invoke(builder) ?: return@runCatching null
        if (!routeRequestClass.isInstance(rebuilt)) return@runCatching null
        val rebuiltUri = targetUriString(rebuilt) ?: return@runCatching null
        if (HomeVerticalDetailRoutePolicy.isStrictStoryVideoRoute(rebuiltUri)) {
            return@runCatching null
        }
        val (rebuiltRouter, rebuiltType) = readStoryAttributes(rebuilt)
        if (rebuiltRouter.equals(STORY_ATTR_VALUE, ignoreCase = true) ||
            rebuiltType.equals(STORY_ATTR_VALUE, ignoreCase = true)
        ) {
            return@runCatching null
        }
        rebuilt
    }.getOrNull()

    private fun readNonBlankString(extras: Any, key: String): String? =
        when (val value = bundleGet.invoke(extras, key)) {
            is String -> value.trim().takeIf(String::isNotEmpty)
            is Number -> value.toString()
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
                value.equals(STORY_ATTR_VALUE, ignoreCase = true)
            ) {
                return@forEach
            }
            result[key] = value
        }
        return result
    }

    private fun copyBundleLike(source: Any?, target: Any?, filterStoryKeys: Boolean) {
        if (source == null || target == null) return
        if (bundleIsEmpty?.let { runCatching { it.invoke(source) == true }.getOrDefault(false) } == true) {
            return
        }
        val keys = bundleKeySet?.let { runCatching { it.invoke(source) as? Set<*> }.getOrNull() }
        if (keys != null) {
            keys.forEach { rawKey ->
                val key = rawKey as? String ?: return@forEach
                val value = runCatching { bundleGet.invoke(source, key) }.getOrNull()
                if (value != null) {
                    if (shouldSkipCopiedExtra(key, value, filterStoryKeys)) return@forEach
                    when (value) {
                        is String -> mutablePutString.invoke(target, key, value)
                        is Bundle -> mutablePutBundle?.invoke(target, key, value)
                        is Long -> {
                            if (mutablePutLong != null) mutablePutLong.invoke(target, key, value)
                            else mutablePutString.invoke(target, key, value.toString())
                        }
                        is Int -> {
                            if (mutablePutInt != null) mutablePutInt.invoke(target, key, value)
                            else mutablePutString.invoke(target, key, value.toString())
                        }
                        is Boolean -> {
                            if (mutablePutBoolean != null) mutablePutBoolean.invoke(target, key, value)
                            else mutablePutString.invoke(target, key, value.toString())
                        }
                        is Number -> mutablePutString.invoke(target, key, value.toString())
                    }
                    return@forEach
                }
                val nested = bundleGetBundle?.let {
                    runCatching { it.invoke(source, key) as? Bundle }.getOrNull()
                }
                if (nested != null && !shouldSkipCopiedExtra(key, nested, filterStoryKeys)) {
                    mutablePutBundle?.invoke(target, key, nested)
                }
            }
            return
        }
        val bundle = bundleToBundle?.let { runCatching { it.invoke(source) as? Bundle }.getOrNull() }
            ?: return
        @Suppress("DEPRECATION")
        bundle.keySet().orEmpty().forEach { key ->
            val value = bundle.get(key)
            if (shouldSkipCopiedExtra(key, value, filterStoryKeys)) return@forEach
            when (value) {
                is String -> mutablePutString.invoke(target, key, value)
                is Bundle -> mutablePutBundle?.invoke(target, key, value)
                is Number, is Boolean -> mutablePutString.invoke(target, key, value.toString())
            }
        }
    }

    private fun shouldSkipCopiedExtra(key: String, value: Any?, filterStoryKeys: Boolean): Boolean {
        if (!filterStoryKeys) return false
        if (key in SKIPPED_REBUILD_EXTRAS) return true
        // UnitedDetailInterceptor 只在 extras.get("aid"/"bvid") == null 时才从路径 {id} 回填；
        // 若 Story 调用方写入了空串占位，原样拷贝会让详情页拿到 aid=0/空 bvid。
        if (key in IDENTITY_EXTRA_KEYS && value is String && value.isBlank()) {
            return true
        }
        if (value is String && value.equals(STORY_ATTR_VALUE, ignoreCase = true) &&
            (key.equals(ROUTER_ATTR, ignoreCase = true) ||
                key.equals(TYPE_ATTR, ignoreCase = true) ||
                key.equals("-A$ROUTER_ATTR", ignoreCase = true) ||
                key.equals("-A$TYPE_ATTR", ignoreCase = true))
        ) {
            return true
        }
        return false
    }

    internal data class RoutingExtras(
        val aid: String?,
        val avid: String?,
        val bvid: String?,
        val fromSpmid: String?
    ) {
        companion object {
            val EMPTY = RoutingExtras(null, null, null, null)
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
        private const val FROM_SPMID_EXTRA = "from_spmid"

        private val IDENTITY_EXTRA_KEYS = setOf(AID_EXTRA, AVID_EXTRA, BVID_EXTRA)
        private val SKIPPED_REBUILD_EXTRAS = setOf(
            "blrouter.pureurl",
            "blrouter.targeturl",
            "blrouter.pagename",
            "blrouter.matchrule",
            "blrouter.native.start",
            "blrouter.props",
            "blrouter.forward",
            "kntr:vertex_source",
            "from_story_bottom_drag",
            "back_story_avid_key",
            "capture_bitmap_key",
            "detail_shared_player_id",
            "return_transition_key",
            "forward_capture_key"
        )

        fun resolve(loader: ClassLoader): HomeVerticalBLRouterBridge? {
            val blRouterClass = KavaMemberLookup.classOrNull(loader, BLROUTER_CLASS) ?: return null
            val routeRequestClass = KavaMemberLookup.classOrNull(loader, ROUTE_REQUEST_CLASS) ?: return null
            val builderClass = KavaMemberLookup.classOrNull(loader, ROUTE_REQUEST_BUILDER_CLASS) ?: return null
            val attrClass = KavaMemberLookup.classOrNull(loader, ATTRIBUTE_CONTAINER_CLASS) ?: return null
            val bundleLikeClass = KavaMemberLookup.classOrNull(loader, BUNDLE_LIKE_CLASS) ?: return null
            val mutableBundleClass = KavaMemberLookup.classOrNull(loader, MUTABLE_BUNDLE_LIKE_CLASS) ?: return null

            val newCall = KavaMemberLookup.declaredMethods(blRouterClass, makeAccessible = true) {
                it.name == "newCall" && it.isStatic && it.parameterCount == 5 &&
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
                getAttributes = getAttributes,
                getExtras = getExtras,
                getProps = KavaMemberLookup.methodOrNull(routeRequestClass, "getProps"),
                getData = KavaMemberLookup.methodOrNull(routeRequestClass, "getData"),
                getFlags = KavaMemberLookup.methodOrNull(routeRequestClass, "getFlags"),
                getRequestCode = KavaMemberLookup.methodOrNull(routeRequestClass, "getRequestCode"),
                getOptions = KavaMemberLookup.methodOrNull(routeRequestClass, "getOptions"),
                getClipData = KavaMemberLookup.methodOrNull(routeRequestClass, "getClipData"),
                getAnimIn = KavaMemberLookup.methodOrNull(routeRequestClass, "getAnimIn"),
                getAnimOut = KavaMemberLookup.methodOrNull(routeRequestClass, "getAnimOut"),
                getForward = KavaMemberLookup.methodOrNull(routeRequestClass, "getForward"),
                getPrev = KavaMemberLookup.methodOrNull(routeRequestClass, "getPrev"),
                getRuntime = KavaMemberLookup.methodOrNull(routeRequestClass, "getRuntime"),
                attrGet = attrGet,
                attrIsEmpty = KavaMemberLookup.methodOrNull(attrClass, "isEmpty"),
                attrKeySet = KavaMemberLookup.methodOrNull(attrClass, "getKeySet"),
                bundleGet = bundleGet,
                bundleGetBundle = KavaMemberLookup.methodOrNull(bundleLikeClass, "getBundle", String::class.java),
                bundleIsEmpty = KavaMemberLookup.methodOrNull(bundleLikeClass, "isEmpty"),
                bundleKeySet = KavaMemberLookup.methodOrNull(bundleLikeClass, "keySet"),
                bundleToBundle = KavaMemberLookup.methodOrNull(bundleLikeClass, "toBundle"),
                mutablePutString = mutablePutString,
                mutablePutBundle = KavaMemberLookup.methodOrNull(
                    mutableBundleClass, "put", String::class.java, Bundle::class.java
                ),
                mutablePutLong = KavaMemberLookup.methodOrNull(
                    mutableBundleClass, "put", String::class.java, Long::class.javaPrimitiveType!!
                ),
                mutablePutInt = KavaMemberLookup.methodOrNull(
                    mutableBundleClass, "put", String::class.java, Int::class.javaPrimitiveType!!
                ),
                mutablePutBoolean = KavaMemberLookup.methodOrNull(
                    mutableBundleClass, "put", String::class.java, Boolean::class.javaPrimitiveType!!
                ),
                builderUriCtor = builderUriCtor,
                builderStringCtor = builderStringCtor,
                builderGetExtras = builderGetExtras,
                builderGetProps = KavaMemberLookup.methodOrNull(builderClass, "getProps"),
                builderSetFlags = KavaMemberLookup.methodOrNull(
                    builderClass, "setFlags", Int::class.javaPrimitiveType!!
                ),
                builderSetRequestCode = KavaMemberLookup.methodOrNull(
                    builderClass, "setRequestCode", Int::class.javaPrimitiveType!!
                ),
                builderSetOptions = KavaMemberLookup.methodOrNull(builderClass, "setOptions", Bundle::class.java),
                builderClipData = KavaMemberLookup.methodOrNull(builderClass, "clipData", ClipData::class.java),
                builderSetData = KavaMemberLookup.methodOrNull(builderClass, "setData", Uri::class.java),
                builderSetAnimIn = KavaMemberLookup.methodOrNull(
                    builderClass, "setAnimIn", Int::class.javaPrimitiveType!!
                ),
                builderSetAnimOut = KavaMemberLookup.methodOrNull(
                    builderClass, "setAnimOut", Int::class.javaPrimitiveType!!
                ),
                builderSetForward = KavaMemberLookup.methodOrNull(builderClass, "setForward", routeRequestClass),
                builderSetPrev = KavaMemberLookup.methodOrNull(builderClass, "setPrev", routeRequestClass),
                builderSetRuntime = KavaMemberLookup.methodOrNull(builderClass, "setRuntime", List::class.java),
                builderBuild = builderBuild
            )
        }
    }
}

/**
 * 预解析 `BRouter`（`kntr.base.router.Router.launch(Uri)`）及 `Uri` 构造器（热路径零反射查找）。
 *
 * 仅 Hook `launch(Uri)` 而绝不 Hook `find(Uri)`，避免干扰 `VertexActivity.onCreate` 通过
 * `RouteVertexSource` 查找 Compose `VertexEntry`。
 */
internal class HomeVerticalBRouterBridge private constructor(
    val launchMethod: Method,
    val uriClass: Class<*>,
    private val urisKtToUri: Method?,
    private val uriBuildUpon: Method?,
    private val builderScheme: Method?,
    private val builderAuthority: Method?,
    private val builderEncodedPath: Method?,
    private val builderClearQuery: Method?,
    private val builderEncodedQuery: Method?,
    private val builderEncodedFragment: Method?,
    private val builderBuild: Method?
) {
    fun rewriteUri(originalUri: Any, detailUri: String): Any? = runCatching {
        val rebuilt = if (urisKtToUri != null) {
            urisKtToUri.invoke(null, detailUri)
        } else {
            rebuildViaBuilder(originalUri, detailUri)
        } ?: return@runCatching null
        if (!uriClass.isInstance(rebuilt)) return@runCatching null
        if (HomeVerticalDetailRoutePolicy.isStrictStoryVideoRoute(rebuilt.toString())) {
            return@runCatching null
        }
        rebuilt
    }.getOrNull()

    private fun rebuildViaBuilder(originalUri: Any, detailUri: String): Any? {
        if (uriBuildUpon == null || builderScheme == null || builderAuthority == null ||
            builderEncodedPath == null || builderEncodedQuery == null || builderBuild == null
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
        val queryStart = detailUri.indexOf('?', pathStart).takeIf { it >= 0 }
        val fragmentStart = detailUri.indexOf('#', queryStart ?: pathStart)
            .takeIf { it >= 0 } ?: detailUri.length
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
        builderAuthority.invoke(builder, authority)
        builderEncodedPath.invoke(builder, encodedPath)
        if (encodedQuery != null) {
            builderEncodedQuery.invoke(builder, encodedQuery)
        } else {
            builderClearQuery?.invoke(builder)
        }
        if (encodedFragment != null && builderEncodedFragment != null) {
            builderEncodedFragment.invoke(builder, encodedFragment)
        }
        return builderBuild.invoke(builder)
    }

    companion object {
        const val BROUTER_CLASS = "kntr.base.router.Router"
        const val BROUTER_URI_CLASS = "com.bilibili.lib.brouter.uri.Uri"

        private const val BROUTER_URI_BUILDER_CLASS = "com.bilibili.lib.brouter.uri.Builder"
        private const val BROUTER_URIS_KT_CLASS = "kntr.common.router.UrisKt"

        fun resolve(loader: ClassLoader, uriClass: Class<*>, launchMethod: Method): HomeVerticalBRouterBridge? {
            val urisKtToUri = KavaMemberLookup.classOrNull(loader, BROUTER_URIS_KT_CLASS)
                ?.let { KavaMemberLookup.methodOrNull(it, "toUri", String::class.java) }
                ?.takeIf { it.isStatic && uriClass.isAssignableFrom(it.returnType) }
            val uriBuildUpon = KavaMemberLookup.methodOrNull(uriClass, "buildUpon")
            val builderClass = KavaMemberLookup.classOrNull(loader, BROUTER_URI_BUILDER_CLASS)
            val builderScheme = builderClass?.let { KavaMemberLookup.methodOrNull(it, "scheme", String::class.java) }
            val builderAuthority = builderClass?.let { KavaMemberLookup.methodOrNull(it, "authority", String::class.java) }
            val builderEncodedPath = builderClass?.let { KavaMemberLookup.methodOrNull(it, "encodedPath", String::class.java) }
            val builderClearQuery = builderClass?.let { KavaMemberLookup.methodOrNull(it, "clearQuery") }
            val builderEncodedQuery = builderClass?.let { KavaMemberLookup.methodOrNull(it, "encodedQuery", String::class.java) }
            val builderEncodedFragment = builderClass?.let { KavaMemberLookup.methodOrNull(it, "encodedFragment", String::class.java) }
            val builderBuild = builderClass?.let { KavaMemberLookup.methodOrNull(it, "build") }
            val canRebuildViaBuilder = uriBuildUpon != null && builderScheme != null &&
                builderAuthority != null && builderEncodedPath != null &&
                builderEncodedQuery != null && builderBuild != null
            if (urisKtToUri == null && !canRebuildViaBuilder) return null
            return HomeVerticalBRouterBridge(
                launchMethod = launchMethod,
                uriClass = uriClass,
                urisKtToUri = urisKtToUri,
                uriBuildUpon = uriBuildUpon,
                builderScheme = builderScheme,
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
