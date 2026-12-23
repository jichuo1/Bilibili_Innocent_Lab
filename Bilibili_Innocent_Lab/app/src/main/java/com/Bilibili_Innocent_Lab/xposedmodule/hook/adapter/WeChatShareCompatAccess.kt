// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.MAX_CANDIDATES
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.hasAllClasses
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.BOOL
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.INT
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.cls
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.exactMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.namedField
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.typedField
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import org.json.JSONObject
import java.lang.reflect.Field
import java.lang.reflect.Method

/** DEX 发现并经全量结构验真的分享包装落点；只存类名，恢复时完整复验。 */
data class WeChatShareClasses(
    val legacyOwner: String?, val legacyInitialize: String?,
    val modernOwner: String?, val modernInitialize: String?,
    val usesLegacyConstructors: Boolean
) {
    internal fun toProfile() = WeChatShareVersionProfile(legacyOwner, modernOwner, usesLegacyConstructors, legacyInitialize, modernInitialize)
    fun toJson() = JSONObject().put("legacy", legacyOwner ?: JSONObject.NULL).put("legacy_init", legacyInitialize ?: JSONObject.NULL)
        .put("modern", modernOwner ?: JSONObject.NULL).put("modern_init", modernInitialize ?: JSONObject.NULL).put("legacy_ctors", usesLegacyConstructors)

    companion object {
        fun fromJson(value: JSONObject): WeChatShareClasses? {
            fun optName(k: String) = value.optString(k).takeIf { it.length in 1..512 && it.all { c -> c.isLetterOrDigit() || c in "._$" } }
            val legacy = if (value.isNull("legacy")) null else optName("legacy") ?: return null
            val legacyInit = if (value.isNull("legacy_init")) null else optName("legacy_init") ?: return null
            if ((legacy == null) != (legacyInit == null)) return null
            val modern = if (value.isNull("modern")) null else optName("modern") ?: return null
            val modernInit = if (value.isNull("modern_init")) null else optName("modern_init") ?: return null
            if ((modern == null) != (modernInit == null) || (legacy == null && modern == null) || value.opt("legacy_ctors") !is Boolean) return null
            return WeChatShareClasses(legacy, legacyInit, modern, modernInit, value.getBoolean("legacy_ctors"))
        }

        internal fun fromProfile(p: WeChatShareVersionProfile) =
            WeChatShareClasses(p.legacyOwner, p.legacyInitialize, p.modernOwner, p.modernOwner?.let { p.modernInitialize }, p.usesLegacyConstructors)
    }
}

/** 微信分享的已审计宿主边界：分享包装独占 IWXAPI，不触碰登录/支付及 WXEntryActivity 回调。 */
internal class WeChatShareCompatAccess private constructor(
    val factory: Method, val wrappers: List<Wrapper>, val expectedWrappers: Int, private val signatureCheck: Field
) {
    data class Wrapper(val key: String, val initialize: Method, val api: Field)

    fun relaxExisting(wrapper: Wrapper, receiver: Any): Boolean {
        val api = wrapper.api.get(receiver) ?: return false
        if (!signatureCheck.declaringClass.isInstance(api) || !signatureCheck.getBoolean(api)) return false
        signatureCheck.setBoolean(api, false)
        return !signatureCheck.getBoolean(api)
    }

    fun isRelaxed(api: Any?): Boolean = api != null && signatureCheck.declaringClass.isInstance(api) && !signatureCheck.getBoolean(api)

    companion object {
        private const val SDK = "com.tencent.mm.opensdk.openapi."
        private const val WX_PACKAGE = "kntr.common.share.common.handler.wx."
        const val DIAGNOSTIC = "dex.assist.wechat_share"
        val queries = setOf(DexAssistQuery.WECHAT_SHARE_WRAPPER_DISCOVERY)

        fun locate(loader: ClassLoader?, versionCode: Int, cached: WeChatShareClasses? = null): WeChatShareCompatAccess? {
            loader ?: return null
            val direct = WeChatShareVersionProfile.forVersion(versionCode)?.let { locateWithProfile(loader, it) }
            if (direct != null && direct.wrappers.size == direct.expectedWrappers) return direct
            val fromCache = cached?.let { locateWithProfile(loader, it.toProfile()) }
            return when {
                direct == null -> fromCache
                fromCache != null && fromCache.wrappers.size > direct.wrappers.size -> fromCache
                else -> direct
            }
        }

        fun resolve(loader: ClassLoader, classes: WeChatShareClasses): WeChatShareCompatAccess? = locateWithProfile(loader, classes.toProfile())
        fun applicable(loader: ClassLoader): Boolean = hasAllClasses(loader, SDK + "IWXAPI", SDK + "WXAPIFactory", SDK + "BaseWXApiImplV10")
        fun needsQuery(enabled: Boolean, applicable: Boolean, directFound: Boolean) = enabled && applicable && !directFound
        fun refreshCache(enabled: Boolean, applicable: Boolean, directFound: Boolean, cachedFound: Boolean, attempted: Boolean) =
            needsQuery(enabled, applicable, directFound) && !cachedFound && !attempted
        fun refreshCache(
            enabled: Boolean, applicable: () -> Boolean, directFound: () -> Boolean, cachedFound: () -> Boolean, attempted: () -> Boolean
        ): Boolean = enabled && !attempted() && applicable() && !cachedFound() && !directFound()

        fun assisted(loader: ClassLoader, session: DexAssistSession?): WeChatShareClasses? =
            (session?.result(DexAssistQuery.WECHAT_SHARE_WRAPPER_DISCOVERY) as? DexAssistResult.Candidates)?.let { discover(loader, it) }

        fun discover(loader: ClassLoader, candidates: DexAssistResult.Candidates): WeChatShareClasses? {
            if (candidates.methods.size > MAX_CANDIDATES) return null
            val api = loader.cls(SDK + "IWXAPI") ?: return null
            data class Hit(val owner: Class<*>, val init: Method, val usesLegacy: Boolean)
            val legacyHits = mutableListOf<Hit>()
            val modernHits = mutableListOf<Hit>()
            var wxOwners = 0
            for ((owner, methods) in candidates.methods.groupBy(Method::getDeclaringClass)) {
                val inWx = owner.name.startsWith(WX_PACKAGE)
                if (inWx) wxOwners++
                if (owner.typedField(api) == null) continue
                var modernMatched = false
                if (inWx || '.' !in owner.name) {
                    for (usesLegacy in listOf(true, false)) {
                        if (!hasModernStructure(loader, owner, usesLegacy)) continue
                        methods.singleOrNull { !it.isStatic && it.parameterCount == 0 && it.returnType == BOOL }
                            ?.let { modernHits += Hit(owner, it, usesLegacy); modernMatched = true }
                    }
                    if (!inWx && modernMatched) wxOwners++
                }
                if (!inWx && !modernMatched) {
                    if (!hasSingleVoidArg(owner, loader.cls("com.tencent.mm.opensdk.modelmsg.SendMessageToWX\$Req") ?: continue)) continue
                    val init = methods.singleOrNull { !it.isStatic && it.parameterCount == 0 && it.returnType == Void.TYPE } ?: continue
                    val legacyCtor = hasLegacyCtor(loader, owner)
                    val webpage = loader.cls("com.bilibili.socialize.share.core.shareparam.ShareParamWebPage")?.let { hasSingleVoidArg(owner, it) } == true
                    if (legacyCtor != webpage) legacyHits += Hit(owner, init, legacyCtor)
                }
            }
            val legacy = if (legacyHits.size > 1) return null else legacyHits.singleOrNull()
            val modern = if (wxOwners == 0) { if (modernHits.isEmpty()) null else return null } else modernHits.singleOrNull() ?: return null
            if ((legacy == null && modern == null) || (legacy != null && modern != null && modern.usesLegacy != legacy.usesLegacy)) return null
            val classes = WeChatShareClasses(legacy?.owner?.name, legacy?.init?.name, modern?.owner?.name, modern?.init?.name, legacy?.usesLegacy ?: modern!!.usesLegacy)
            return classes.takeIf { locateWithProfile(loader, it.toProfile())?.let { a -> a.wrappers.size == a.expectedWrappers } == true }
        }

        private fun hasSingleVoidArg(owner: Class<*>, arg: Class<*>) =
            Lookup.declaredMethods(owner) { !it.isStatic && it.returnType == Void.TYPE && it.parameterTypes.contentEquals(arrayOf(arg)) }.size == 1

        private fun hasLegacyCtor(loader: ClassLoader, owner: Class<*>): Boolean {
            val activity = loader.cls("android.app.Activity") ?: return false
            val config = loader.cls("com.bilibili.socialize.share.core.BiliShareConfiguration") ?: return false
            return Lookup.constructorOrNull(owner, activity, config) != null
        }

        private fun hasModernStructure(loader: ClassLoader, owner: Class<*>, usesLegacy: Boolean): Boolean {
            val ctx = loader.cls(if (usesLegacy) "android.content.Context" else WX_PACKAGE + "WeChatShareActivity") ?: return false
            val type = loader.cls(WX_PACKAGE + "WeChatShareType")?.takeIf(Class<*>::isEnum) ?: return false
            return Lookup.constructorOrNull(owner, ctx, type) != null
        }

        private fun locateWithProfile(loader: ClassLoader, profile: WeChatShareVersionProfile): WeChatShareCompatAccess? {
            val api = loader.cls(SDK + "IWXAPI") ?: return null
            val impl = loader.cls(SDK + "BaseWXApiImplV10") ?: return null
            val factoryClass = loader.cls(SDK + "WXAPIFactory") ?: return null
            val ctx = loader.cls("android.content.Context") ?: return null
            val flag = impl.namedField("checkSignature", BOOL) ?: return null
            val factory = factoryClass.exactMethod("createWXAPI", api, ctx, String::class.java, BOOL, INT, static = true, allowAbstract = true) ?: return null
            val wrappers = listOfNotNull(
                profile.legacyOwner?.let { n -> profile.legacyInitialize?.let { wrapper(loader, api, "legacy", n, it, Void.TYPE, profile) } },
                profile.modernOwner?.let { wrapper(loader, api, "kntr", it, profile.modernInitialize, BOOL, profile) }
            ).ifEmpty { return null }
            return WeChatShareCompatAccess(factory, wrappers, profile.expectedWrappers, flag)
        }

        private fun wrapper(
            loader: ClassLoader, api: Class<*>, key: String, name: String, initName: String, returnType: Class<*>, profile: WeChatShareVersionProfile
        ): Wrapper? {
            val owner = loader.cls(name) ?: return null
            val init = owner.exactMethod(initName, returnType, allowAbstract = true) ?: return null
            val field = owner.typedField(api) ?: return null
            val valid = if (key == "legacy") {
                val req = loader.cls("com.tencent.mm.opensdk.modelmsg.SendMessageToWX\$Req") ?: return null
                hasSingleVoidArg(owner, req) && if (profile.usesLegacyConstructors) hasLegacyCtor(loader, owner)
                else loader.cls("com.bilibili.socialize.share.core.shareparam.ShareParamWebPage")?.let { hasSingleVoidArg(owner, it) } == true
            } else hasModernStructure(loader, owner, profile.usesLegacyConstructors)
            return if (valid) Wrapper(key, init, field) else null
        }
    }
}
