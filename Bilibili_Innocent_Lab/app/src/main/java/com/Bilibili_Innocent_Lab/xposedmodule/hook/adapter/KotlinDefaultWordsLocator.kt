// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.hasAnyClass
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.toHookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.cls
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.KotlinMossBridgeMembers
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isAbstract
import java.lang.reflect.Method

/** 只解析成员；DexMeguviz 查询由适配后台集中调度，安装器和快路径不创建桥。 */
internal object KotlinDefaultWordsLocator {
    const val MOSS = "com.bapis.bilibili.app.interfaces.v1.KSearchMoss"
    const val REQUEST = "com.bapis.bilibili.app.interfaces.v1.KDefaultWordsReq"
    const val DESCRIPTOR_GETTER = "getDefaultWordsMethod"
    const val DIAGNOSTIC = "dex.assist.search_default_words"

    fun applicable(loader: ClassLoader): Boolean = hasAnyClass(loader, MOSS, REQUEST)

    fun direct(loader: ClassLoader): Method? = loader.cls(MOSS)?.let {
        (KotlinMossBridgeMembers.callbackEntry(it, "defaultWords")
            ?: KotlinMossBridgeMembers.legacyCallbackEntry(it, "defaultWords"))?.takeIf(::verified)
    }

    fun select(candidates: Collection<Method>): Method? = candidates.filter {
        !it.isBridge && !it.isSynthetic && !it.isAbstract && verified(it)
    }.distinctBy(Method::toGenericString).singleOrNull()

    fun point(method: Method) = method.toHookPoint()

    fun resolve(loader: ClassLoader, point: VersionAdapter.HookPoint): Method? = runCatching {
        val owner = loader.cls(point.className) ?: return@runCatching null
        val names = point.paramClassNames?.takeIf { it.size in 4..5 } ?: return@runCatching null
        val types = names.map { loader.cls(it) ?: return@runCatching null }
        Lookup.methodOrNull(owner, point.methodName, *types.toTypedArray())?.takeIf(::verified)
    }.getOrNull()

    private fun verified(method: Method): Boolean =
        (KotlinMossBridgeMembers.isCallbackEntry(method) || KotlinMossBridgeMembers.isLegacyCallbackEntry(method)) &&
            method.parameterTypes[3].methods.any { it.name == "onNext" && it.returnType == Void.TYPE && it.parameterTypes.contentEquals(arrayOf(Any::class.java)) }

    fun needsQuery(enabled: Boolean, applicable: Boolean, directFound: Boolean): Boolean = enabled && applicable && !directFound
    fun refreshCache(enabled: Boolean, applicable: Boolean, directFound: Boolean, cachedFound: Boolean, attempted: Boolean): Boolean =
        needsQuery(enabled, applicable, directFound) && !cachedFound && !attempted
}
