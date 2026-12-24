// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.PlayerSpeedMenuAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Requests keep their native bar, errors and cancellation; credit only the audited downstream protection. */
internal object PauseRequestCoverage {
    private const val AD_API = "kntr.app.ad.biz.videodetail.pausedpage."
    private const val SERVICE = "com.bilibili.ship.theseus.united.page.pausedpage.PausedPageService"
    private const val VIDEO_DETAIL = "com.bilibili.gripper.api.ad.biz.GAdVideoDetail"
    private const val CONTRACT = "com.bilibili.gripper.api.ad.biz.videodetail.pausedpage.IVDPausedPage"
    private const val IMPLEMENTATION = "com.bilibili.ad.adview.videodetail.pausedpage.VDPausedPage"
    private const val CONTINUATION = "kotlin.coroutines.Continuation"
    private const val LAMBDA = "kotlin.coroutines.jvm.internal.SuspendLambda"
    private const val CONTINUATION_IMPL = "kotlin.coroutines.jvm.internal.ContinuationImpl"
    private const val OBJECT = "java.lang.Object"
    private const val STRING = "java.lang.String"
    private const val KOTLIN_REPLY = "${PauseResponseAdapter.PACKAGE}.KPlayPauseReply"
    private val requestPrefix = listOf("long", "long", "${PauseResponseAdapter.PACKAGE}.KTabType",
        STRING, "int", "long", "long", "int", "int")
    private val requestSuffix = listOf("java.util.List", "int", STRING, STRING, "kotlin.jvm.functions.Function2")
    private val apiRequest = requestPrefix + "boolean" + requestSuffix + CONTINUATION_IMPL
    // 9.15–9.17 的 AdPausedPageApi 请求入口为 15 参（尚未增加 boolean 参数）：915/916 为 a#b，917 为 a#c。
    private val apiRequest15 = requestPrefix + requestSuffix + CONTINUATION_IMPL
    internal val API_REQUEST_PARAMETERS: List<String> = apiRequest
    internal val API_REQUEST_PARAMETERS_15: List<String> = apiRequest15
    private val supportedApiRequests: List<List<String>> = listOf(apiRequest, apiRequest15)
    private val videoDetailRequest = requestPrefix + requestSuffix + CONTINUATION

    internal fun allowedApiOwnerName(name: String): Boolean = name.length in 1..512 &&
        (name.startsWith(AD_API) || PlayerSpeedMenuAdapter.flattenedOwner(name))

    internal fun verifiedApiEntry(
        method: Method,
        parameters: List<String> = apiRequest
    ): Boolean = !Modifier.isStatic(method.modifiers) &&
        !Modifier.isAbstract(method.modifiers) &&
        !method.isBridge &&
        !method.isSynthetic &&
        method.returnType.name == OBJECT &&
        method.parameterTypes.map(Class<*>::getName) == parameters

    internal fun verifiedSupportedApiEntry(method: Method): Boolean =
        supportedApiRequests.any { verifiedApiEntry(method, it) }

    internal fun resolveApiEntry(
        loader: ClassLoader,
        cached: VersionAdapter.HookPoint?,
        parameters: List<String>? = null
    ): Method? {
        val point = cached ?: return null
        if (point.viewField != null || !allowedApiOwnerName(point.className)) return null
        val candidates = parameters?.let(::listOf) ?: supportedApiRequests
        if (point.paramClassNames != null && point.paramClassNames !in candidates) return null
        val owner = Lookup.classOrNull(loader, point.className)
            ?.takeIf { !it.isInterface } ?: return null
        return Lookup.declaredMethods(owner) { method ->
            method.name == point.methodName && candidates.any { verifiedApiEntry(method, it) }
        }.singleOrNull()
    }

    /** 逐构建验真的请求入口快速提示；未登记或未命中时继续走同包 15/16 参结构扫描。 */
    internal fun apiOwnerName(hostVersionCode: Int?): String? = when (hostVersionCode) {
        9150300, 9161100, 9170300, 9180100, 9180200, 9180300 -> AD_API + "a"
        // 9.20–9.24 构建远端 dexq / MeguvizDexDash 验真：请求入口仍是 b#c(16 参)Object，
        // AdPausedPageApi 内部类、KViewMoss.playPause 与 KPlayPauseReply.getBar/getData 结构同 9.19。
        9190200, 9190400, 9200100, 9200200, 9200300, 9210100, 9210200, 9210300, 9220200, 9220300,
        9230300, 9240200, 9240300 -> AD_API + "b"
        // 9.25.0 起 AdPausedPageApi 去混淆恢复全名，请求入口为 AdPausedPageApi#d(16 参)Object。
        9250200, 9250300 -> AD_API + "AdPausedPageApi"
        else -> null
    }

    internal fun apiMethodName(hostVersionCode: Int?): String = when (hostVersionCode) {
        9150300, 9161100 -> "b"
        9250200, 9250300 -> "d"
        else -> "c"
    }

    internal fun hasVerifiedApiEntry(
        loader: ClassLoader,
        hostVersionCode: Int?,
        parameters: List<String>? = null,
        cachedApiEntry: VersionAdapter.HookPoint? = null
    ): Boolean {
        val candidates = parameters?.let(::listOf) ?: supportedApiRequests
        val pinned = apiOwnerName(hostVersionCode)
        val pinnedMethod = apiMethodName(hostVersionCode)
        if (pinned != null) {
            val pinnedOwner = Lookup.classOrNull(loader, pinned)
            if (candidates.any { entry(pinnedOwner, pinnedMethod, OBJECT, it) }) {
                return true
            }
        }
        val inPkgUnique = (('a'..'z').map(Char::toString) + "AdPausedPageApi").flatMap { suffix ->
            val owner = Lookup.classOrNull(loader, "$AD_API$suffix")
                ?.takeIf { !it.isInterface } ?: return@flatMap emptyList()
            Lookup.declaredMethods(owner) { method -> candidates.any { verifiedApiEntry(method, it) } }
        }.size == 1
        if (inPkgUnique) return true
        return resolveApiEntry(loader, cachedApiEntry, parameters) != null
    }

    fun covered(
        loader: ClassLoader,
        hostVersionCode: Int?,
        families: Set<String>,
        kotlinInstalled: Boolean,
        cachedApiEntry: VersionAdapter.HookPoint? = null,
        apiEntryVerified: Boolean? = null
    ): Set<String> {
        if (!kotlinInstalled || families.none { it == "ad-api" || it == "theseus" }) return emptySet()
        // The two request carriers enter the same API; its receive lambda calls the typed suspend
        // playPause, which delegates to the installed Kotlin callback before bar/ad UI dispatch.
        fun type(name: String) = Lookup.classOrNull(loader, name)
        if (!(apiEntryVerified ?: hasVerifiedApiEntry(loader, hostVersionCode, cachedApiEntry = cachedApiEntry)) ||
            !coroutine(type(AD_API + "AdPausedPageApi\$requestPausedPage\$awaitResponse\$2\$1"), LAMBDA) ||
            !coroutine(type(AD_API + "AdPausedPageApi\$receivePausedPageResult\$2"), LAMBDA) ||
            !entry(type(PauseResponseAdapter.KOTLIN_MOSS), "playPause", OBJECT,
                listOf("${PauseResponseAdapter.PACKAGE}.KPlayPauseReq", CONTINUATION)) ||
            !entry(type(KOTLIN_REPLY), "getBar", "${PauseResponseAdapter.PACKAGE}.KPauseBar", emptyList()) ||
            !entry(type(KOTLIN_REPLY), "getData", "$KOTLIN_REPLY\$IData", emptyList())) return emptySet()

        return buildSet {
            if ("ad-api" in families &&
                coroutine(type(AD_API + "AdPausedPageApi\$requestPausedPage\$1"), CONTINUATION_IMPL)) add("ad-api")
            if ("theseus" in families) {
                val contract = type(CONTRACT)?.takeIf { it.isInterface }
                val implementation = type(IMPLEMENTATION)
                if (contract != null && implementation != null && contract.isAssignableFrom(implementation) &&
                    entry(type(VIDEO_DETAIL), "getPausedPage", CONTRACT, emptyList()) &&
                    entry(contract, "requestPausedPage", OBJECT, videoDetailRequest) &&
                    entry(implementation, "requestPausedPage", OBJECT, videoDetailRequest) &&
                    coroutine(type("$SERVICE\$requestPausedPageResult\$result\$1"), LAMBDA)) add("theseus")
            }
        }
    }

    private fun coroutine(owner: Class<*>?, superclass: String): Boolean =
        owner?.superclass?.name == superclass && entry(owner, "invokeSuspend", OBJECT, listOf(OBJECT))

    private fun entry(owner: Class<*>?, name: String, result: String, parameters: List<String>): Boolean =
        owner != null && Lookup.declaredMethods(owner) { method ->
            !Modifier.isStatic(method.modifiers) &&
                (owner.isInterface || !Modifier.isAbstract(method.modifiers)) &&
                !method.isBridge &&
                !method.isSynthetic &&
                method.name == name && method.returnType.name == result &&
                method.parameterTypes.map(Class<*>::getName) == parameters
        }.size == 1
}
