// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import android.graphics.Bitmap
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.allowedOwner
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.boundedMethodOwners
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.boundedMethods
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.boundedOwners
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.hasAnyClass
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.isConcreteMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.resolveHookMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.toHookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.BrandSplashKntrAccess
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.BrandSplashKntrRenderer
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.brandSplashDrawConstructorAbi
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.brandSplashKntrModelConstructor
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.brandSplashPageAbi
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** 定位 KMP 自选/跳过品牌开屏（draw lambda、exit 协程与 page Composable）；复用时由当前 ClassLoader 完整验真。 */
internal object BrandSplashKntrAdapter {
    const val TRACE_MARK = "kntr.srcs.app.splash.brand.startup.BrandSplashPage.<anonymous> ("
    const val PAGE_TRACE_MARK = "BrandSplashPage ("
    const val DIAGNOSTIC = "dex.assist.brand_splash_kntr_draw"
    const val DIAGNOSTIC_EXIT = "dex.assist.brand_splash_kntr_exit"
    const val DIAGNOSTIC_PAGE = "dex.assist.brand_splash_kntr_page"
    val query = DexAssistQuery.BRAND_SPLASH_KNTR_DRAW
    val queryExit = DexAssistQuery.BRAND_SPLASH_KNTR_EXIT
    val queryPage = DexAssistQuery.BRAND_SPLASH_KNTR_PAGE
    private const val STARTUP_PACKAGE = "kntr.srcs.app.splash.brand.startup."
    private const val BRAND_SOURCE_ENUM = "kntr.srcs.app.splash.brand.model.BrandSplashSource"

    fun applicable(loader: ClassLoader): Boolean =
        BrandSplashKntrAccess.present(loader) || hasAnyClass(loader, BrandSplashKntrRenderer.PAGE, BRAND_SOURCE_ENUM)
    fun allowedOwnerName(name: String): Boolean = allowedOwner(name, STARTUP_PACKAGE)

    fun verified(loader: ClassLoader, owner: Class<*>): Boolean = runCatching {
        if (!allowedOwnerName(owner.name)) return false
        val invokes = Lookup.declaredMethods(owner) {
            !Modifier.isStatic(it.modifiers) && !Modifier.isAbstract(it.modifiers) && it.name == "invoke" && it.parameterCount == 3
        }
        if (invokes.size != 1) return false
        val fields = Lookup.declaredFields(owner) { !Modifier.isStatic(it.modifiers) }
        val modelField = fields.filter { brandSplashKntrModelConstructor(it.type) != null }.singleOrNull() ?: return false
        val imageBitmap = Lookup.classOrNull(loader, "androidx.compose.ui.graphics.AndroidImageBitmap_androidKt")
            ?.let { Lookup.methodOrNull(it, "asImageBitmap", classOf<Bitmap>()) }?.returnType
        if (imageBitmap != null) {
            val bitmapFields = fields.filter { it.type == imageBitmap }
            if (bitmapFields.size > 1) return false
            if (bitmapFields.size == 1) {
                val resClass = Lookup.classOrNull(loader, "org.jetbrains.compose.resources.DrawableResource") ?: return false
                if (Lookup.declaredConstructors(owner, true).none {
                        brandSplashDrawConstructorAbi(it.parameterTypes.map(Class<*>::getName), imageBitmap.name, modelField.type.name, resClass.name)
                    }) return false
            }
        }
        true
    }.getOrDefault(false)

    fun direct(loader: ClassLoader): String? = Lookup.classOrNull(loader, BrandSplashKntrRenderer.COMPACT_DRAW)?.takeIf { verified(loader, it) }?.name
    fun resolve(loader: ClassLoader, cached: String?): String? =
        cached?.takeIf(::allowedOwnerName)?.let { Lookup.classOrNull(loader, it) }?.takeIf { verified(loader, it) }?.name
    fun needsQuery(loader: ClassLoader, cached: String?, enabled: Boolean, attempted: Boolean): Boolean =
        enabled && !attempted && applicable(loader) && direct(loader) == null && resolve(loader, cached) == null

    fun locate(loader: ClassLoader, session: DexAssistSession?, enabled: Boolean, cached: String?, planned: Boolean): String? {
        if (!enabled) return cached
        direct(loader)?.let { return it }
        resolve(loader, cached)?.let { return it }
        if (!planned) return null
        return session.boundedMethodOwners(query)?.filter { verified(loader, it) }?.singleOrNull()?.name
    }

    fun directExit(loader: ClassLoader): String? = BrandSplashKntrAccess.exit(loader)?.owner?.name
    fun resolveExit(loader: ClassLoader, cached: String?): String? =
        cached?.takeIf(::allowedOwnerName)?.let { BrandSplashKntrAccess.resolveVerified(loader, it)?.owner?.name }
    fun needsExitQuery(loader: ClassLoader, cached: String?, enabled: Boolean, attempted: Boolean): Boolean =
        enabled && !attempted && applicable(loader) && directExit(loader) == null && resolveExit(loader, cached) == null

    fun locateExit(loader: ClassLoader, session: DexAssistSession?, enabled: Boolean, cached: String?, planned: Boolean): String? {
        if (!enabled) return cached
        directExit(loader)?.let { return cached?.takeIf { resolveExit(loader, it) != null } }
        resolveExit(loader, cached)?.let { return it }
        if (!planned) return null
        val verified = session.boundedOwners(queryExit)?.mapNotNull { o ->
            if (!allowedOwnerName(o.name)) null else BrandSplashKntrAccess.resolveVerified(loader, o.name)
        } ?: return null
        val chosen = verified.filter { it.waitsForImages }.ifEmpty { verified }
        return chosen.map { it.owner.name }.distinct().singleOrNull()
    }

    fun verifiedPageMethod(loader: ClassLoader, method: Method): Boolean = runCatching {
        val composer = Lookup.classOrNull(loader, "androidx.compose.runtime.Composer") ?: return false
        val modifier = Lookup.classOrNull(loader, "androidx.compose.ui.Modifier") ?: return false
        val function0 = Lookup.classOrNull(loader, "kotlin.jvm.functions.Function0") ?: return false
        if (!method.isConcreteMethod(static = true) || method.returnType != Void.TYPE || !allowedOwnerName(method.declaringClass.name)) return false
        val params = method.parameterTypes
        val abi = brandSplashPageAbi(params.map(Class<*>::getName)) ?: return false
        params[1] == function0 && params[2] == modifier && params[abi.composerIndex] == composer && brandSplashKntrModelConstructor(params[0]) != null
    }.getOrDefault(false)

    fun directPage(loader: ClassLoader): Method? =
        (('a'..'z').map { STARTUP_PACKAGE + it } + "${STARTUP_PACKAGE}BrandSplashPageKt")
            .mapNotNull { Lookup.classOrNull(loader, it) }.flatMap(Lookup::declaredMethods)
            .singleOrNull { verifiedPageMethod(loader, it) }

    fun resolvePage(loader: ClassLoader, cached: HookPoint?): Method? {
        if (cached?.paramClassNames?.size !in 6..7) return null
        return resolveHookMethod(loader, cached, allowedOwner = ::allowedOwnerName, makeAccessible = false) { verifiedPageMethod(loader, it) }
    }

    fun needsPageQuery(loader: ClassLoader, cached: HookPoint?, enabled: Boolean, attempted: Boolean): Boolean =
        enabled && !attempted && applicable(loader) && resolvePage(loader, cached) == null && directPage(loader) == null

    fun locatePage(loader: ClassLoader, session: DexAssistSession?, enabled: Boolean, cached: HookPoint?, planned: Boolean): HookPoint? {
        if (!enabled) return cached
        directPage(loader)?.let { return cached?.takeIf { resolvePage(loader, it) != null } }
        resolvePage(loader, cached)?.let { return cached }
        if (!planned) return null
        return session.boundedMethods(queryPage)?.filter { verifiedPageMethod(loader, it) }
            ?.distinctBy(Method::toGenericString)?.singleOrNull()?.toHookPoint()
    }
}
