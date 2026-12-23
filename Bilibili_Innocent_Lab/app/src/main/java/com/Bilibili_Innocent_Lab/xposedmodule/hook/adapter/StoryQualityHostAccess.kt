// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.BOOL
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.INT
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.LONG
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.cls
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.exactMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.findMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.isInstanceMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.staticSingleton
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.typedField
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.uniqueDeclaredCtor
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.uniqueDeclaredField
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.uniqueDeclaredMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerQualitySessions.Admission
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerQualitySessions.ItemKey
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** 安装期解析 Story 运行所需的完整对象关系；回调只使用已解析的成员。 */
internal class StoryQualityHostAccess private constructor(
    val roles: StoryQualityLocator.HostAccess,
    val handler: Class<*>, val provider: Class<*>, val params: Class<*>,
    val select: Method, val request: Method, val requestParamsIndex: Int, val reload: Method?,
    val resolveConstructor: Constructor<*>, val resolveInvoke: Method, val resolveCreate: Method,
    val resolveTask: Field, val resolveProvider: Field, val resolveParams: Field?,
    val shared: SharedAccess?,
    private val serviceHandler: Field, private val handlerProvider: Field,
    private val current: Method, private val at: Method, private val pointer: Method,
    private val display: Method, private val avid: Method, private val cid: Method, private val from: Method,
    private val bizType: Method, private val ugc: Any,
    private val account: Field, private val login: Method,
    private val teenagersGet: Method, private val teenagersEnabled: Method,
    private val lessonsEnabled: Method, private val lessons: Any,
    private val accountInfo: Field, private val effectiveVip: Method,
    private val core: Field, private val media: Method,
    val consumerMethod: Method?, private val providerConsumer: Field?,
    val listenerSuccess: Method?, private val state: Method?, private val position: Method?,
    private val language: Method?, private val production: Method?, private val unit: Any
) {
    class SharedAccess(
        val ready: Method, private val pointerIndex: Method, private val resolverParams: Method,
        private val resolver: Class<*>, private val aid: Method, private val cid: Method,
        private val ownerContainer: Field? = null, private val builderParams: Field? = null,
        private val sharingBundle: Method? = null
    ) {
        val usesBuilder: Boolean get() = builderParams != null
        fun hasSharingBundle(builder: Any): Boolean = builderParams?.get(builder)?.let { sharingBundle?.invoke(it) } != null
        fun ownsContainer(owner: Any, container: Any): Boolean = ownerContainer?.get(owner) === container
        fun index(pointer: Any): Int? = (pointerIndex.invoke(pointer) as? Int)?.takeIf { it >= 0 }
        fun confirms(parameters: Any?, item: ItemKey): Boolean? {
            val resolved = resolverParams.invoke(parameters) ?: return null
            return resolved.javaClass == resolver && aid.invoke(resolved) == item.aid && cid.invoke(resolved) == item.cid
        }
    }

    data class ReplaySnapshot(val position: Long, val language: String?, val productionType: Int)
    val reparseReady: Boolean get() = reload != null && consumerMethod != null && providerConsumer != null &&
        listenerSuccess != null && state != null && position != null && language != null && production != null

    fun service(owner: Any): Any? = roles.serviceField.get(owner)
    fun handler(owner: Any): Any? = service(owner)?.let(serviceHandler::get)
    fun provider(owner: Any): Any? = handler(owner)?.let(handlerProvider::get)
    fun handlerOfService(service: Any): Any? = serviceHandler.get(service)
    fun current(owner: Any): Any? = current.invoke(owner)
    fun canSelect(handler: Any): Boolean = pointer.invoke(handler) != null
    fun currentIndex(handler: Any): Int? = pointer.invoke(handler)?.let { shared?.index(it) }
    fun mediaResource(owner: Any): Any? = service(owner)?.let(core::get)?.let { media.invoke(it) }
    fun consumer(owner: Any): Any? = provider(owner)?.let { providerConsumer?.get(it) }
    fun completed(value: Any?): Boolean = value === unit
    fun isPlaying(owner: Any): Boolean = runCatching { service(owner)?.let { state?.invoke(core.get(it)) == 4 } == true }.getOrDefault(false)
    fun currentPosition(owner: Any): Long? = runCatching {
        service(owner)?.let { (position?.invoke(core.get(it)) as? Number)?.toLong()?.takeIf { p -> p >= 0L } }
    }.getOrNull()

    fun replaySnapshot(owner: Any): ReplaySnapshot? = runCatching {
        if (!reparseReady || !isPlaying(owner)) return null
        val res = mediaResource(owner) ?: return null
        ReplaySnapshot(currentPosition(owner) ?: return null, language?.invoke(res) as? String, production?.invoke(res) as? Int ?: return null)
    }.getOrNull()

    fun reparse(owner: Any, qn: Int, snapshot: ReplaySnapshot) {
        provider(owner)?.let { reload?.invoke(it, qn, snapshot.position, snapshot.language, true, snapshot.productionType, null) }
    }

    fun vip(owner: Any): Boolean? = runCatching {
        service(owner)?.let(accountInfo::get)?.let { effectiveVip.invoke(it) as? Boolean }
    }.getOrNull()

    fun at(provider: Any, index: Int): Any? =
        if (at.parameterTypes[0] == INT) at.invoke(provider, index, null) else at.invoke(provider, null, index)

    fun item(parameters: Any?): ItemKey? = runCatching {
        if (!params.isInstance(parameters)) return null
        val details = display.invoke(parameters) ?: return null
        ItemKey(avid.invoke(details) as Long, cid.invoke(details) as Long).takeIf { it.aid > 0 && it.cid > 0 }
    }.getOrNull()

    fun admission(owner: Any?, parameters: Any?, confirmedShared: Boolean = false): Admission = runCatching {
        val item = item(parameters) ?: return Admission.UNKNOWN
        if (owner == null) return Admission.UNKNOWN
        if (bizType.invoke(parameters) !== ugc) return Admission.DENY
        val origin = from.invoke(parameters)
        if (origin in setOf("live", "music", "bangumi", "pugv")) return Admission.DENY
        if (origin != "vupload") {
            if (!confirmedShared) return Admission.DENY
            when ((shared ?: return Admission.DENY).confirms(parameters, item)) {
                true -> Unit; false -> return Admission.DENY; null -> return Admission.UNKNOWN
            }
        }
        val svc = service(owner) ?: return Admission.UNKNOWN
        val curAccount = account.get(svc) ?: return Admission.UNKNOWN
        if (login.invoke(curAccount) != true) return Admission.DENY
        val teen = teenagersGet.invoke(null) ?: return Admission.UNKNOWN
        if (teenagersEnabled.invoke(teen, "player") == true || lessonsEnabled.invoke(null, lessons, "player") == true) Admission.DENY else Admission.ALLOW
    }.getOrDefault(Admission.UNKNOWN)

    companion object {
        const val HANDLER = "com.bilibili.video.story.player.StoryVideoPlayHandler"
        const val PROVIDER = "com.bilibili.video.story.player.datasource.PlayableProvider"
        const val PARAMS = "tv.danmaku.biliplayerv2.service.Video\$PlayableParams"
        const val RESOLVE = "com.bilibili.video.story.player.datasource.PlayableProvider\$resolve\$1"
        const val TASK = "tv.danmaku.biliplayerv2.service.resolve.AbsMediaResourceResolveTask"

        fun resolve(loader: ClassLoader, roles: StoryQualityLocator.HostAccess): StoryQualityHostAccess? = runCatching {
            if (!roles.points.semanticComplete) return null
            val handler = loader.cls(HANDLER) ?: return null
            val provider = loader.cls(PROVIDER) ?: return null
            val params = loader.cls(PARAMS) ?: return null
            val displayClass = loader.cls("tv.danmaku.biliplayerv2.service.Video\$DisplayParams") ?: return null
            val resolver = loader.cls(RESOLVE) ?: return null
            val task = loader.cls(TASK) ?: return null
            val resource = loader.cls(StoryQualityLocator.MEDIA_RESOURCE) ?: return null
            val flattenedPolicy = roles.policy?.declaringClass?.name?.let(StoryQualityLocator::flattenedQualityOwner) == true
            val serviceHandler = roles.service.typedField(handler) ?: return null
            val handlerProvider = handler.typedField(provider) ?: return null
            val current = roles.owner.findMethod("getCurrentPlayableParam", params) ?: return null
            val pointer = handler.findMethod("getCurrentVideoItem", loader.cls("tv.danmaku.biliplayerv2.service.CurrentVideoPointer") ?: return null) ?: return null
            val shared = resolveShared(loader, roles.owner, params, pointer.returnType)
            val select = handler.uniqueDeclaredMethod { it.isInstanceMethod() && it.returnType == INT && it.parameterTypes.contentEquals(arrayOf(INT)) } ?: return null
            val request = provider.uniqueDeclaredMethod {
                val p = it.parameterTypes
                it.isInstanceMethod() && it.returnType == Void.TYPE && p.size in 6..7 &&
                    p[0] == Integer::class.java && p[1] == BOOL && p[2] == String::class.java && p[3] == INT &&
                    p.count { t -> t == params } == 1 && (p.size == 6 || p[4] == BOOL) && p[p.size - 2] == params &&
                    (p.last().name.startsWith("com.bilibili.video.story.player.datasource.") || flattenedPolicy && p.size == 7 && flattenedReparseListener(p.last(), resource))
            } ?: return null
            val accessors = Lookup.declaredMethods(provider, true) {
                it.isInstanceMethod() && it.returnType == params &&
                    (it.parameterTypes.contentEquals(arrayOf(INT, String::class.java)) || it.parameterTypes.contentEquals(arrayOf(String::class.java, INT)))
            }
            val at = (if (flattenedPolicy && flattenedReparseListener(request.parameterTypes.last(), resource)) {
                accessors.singleOrNull { it.name == "h" && it.parameterTypes.contentEquals(arrayOf(INT, String::class.java)) }
            } else accessors.singleOrNull()) ?: return null
            val ctor = resolver.uniqueDeclaredCtor {
                it.parameterTypes.count { t -> t == task } == 1 && it.parameterTypes.count { t -> t == provider } == 1 &&
                    it.parameterTypes.lastOrNull()?.name == StoryQualityLocator.CONTINUATION
            } ?: return null
            val resolveParams = Lookup.declaredFields(resolver, true) { !Modifier.isStatic(it.modifiers) && it.type == params }
            if (resolveParams.size > 1) return null
            val cont = loader.cls(StoryQualityLocator.CONTINUATION) ?: return null
            val accounts = loader.cls("com.bilibili.lib.accounts.BiliAccounts") ?: return null
            val accountInfoClass = loader.cls("com.bilibili.lib.accountinfo.BiliAccountInfo") ?: return null
            val coreClass = loader.cls("tv.danmaku.biliplayerv2.service.IPlayerCoreService") ?: return null
            val function = loader.cls("kotlin.jvm.functions.Function1") ?: return null
            val reload = provider.uniqueDeclaredMethod {
                it.isInstanceMethod() && it.returnType == Void.TYPE &&
                    it.parameterTypes.contentEquals(arrayOf(Int::class.javaObjectType, Long::class.javaObjectType, String::class.java, BOOL, INT, function))
            }
            val consumerClass = loader.cls("$HANDLER\$mPlayableConsumer\$1")
            val mediaItem = loader.cls("tv.danmaku.videoplayer.coreV2.MediaItem")
            val consumerMethod = consumerClass?.uniqueDeclaredMethod {
                val p = it.parameterTypes; val off = if (p.size == 5 && p[0] == INT) 1 else 0
                it.isInstanceMethod() && it.returnType == mediaItem && p.size == 4 + off && p[off] == params &&
                    p[off + 1] == resource && p[off + 2] == mediaItem && p.last() == Long::class.javaObjectType
            }
            val providerConsumer = consumerClass?.let { c -> provider.uniqueDeclaredField { !Modifier.isStatic(it.modifiers) && it.type != Any::class.java && it.type.isAssignableFrom(c) } }
            val listener = request.parameterTypes.last()
            val listenerSuccess = if (!listener.isInterface) null else listener.methods.filter {
                !Modifier.isStatic(it.modifiers) && it.returnType == Void.TYPE && it.parameterTypes.contentEquals(arrayOf(resource))
            }.singleOrNull()
            val unit = loader.cls("kotlin.Unit")?.staticSingleton("INSTANCE") ?: return null
            val teenagers = loader.cls("com.bilibili.teenagersmode.TeenagersMode") ?: return null
            val restricted = loader.cls("com.bilibili.app.comm.restrict.RestrictedMode") ?: return null
            val restrictedType = loader.cls("com.bilibili.app.comm.restrict.RestrictedType") ?: return null
            val lessons = restrictedType.staticSingleton("LESSONS") ?: return null
            val bizTypeClass = loader.cls("tv.danmaku.videoplayer.coreV2.VideoBizType") ?: return null
            val ugc = bizTypeClass.staticSingleton("UGC") ?: return null
            StoryQualityHostAccess(
                roles, handler, provider, params, select, request, request.parameterTypes.indexOf(params), reload, ctor,
                resolver.findMethod("invokeSuspend", Any::class.java, Any::class.java) ?: return null,
                resolver.findMethod("create", cont, Any::class.java, cont) ?: return null,
                resolver.typedField(task) ?: return null, resolver.typedField(provider) ?: return null, resolveParams.singleOrNull(),
                shared, serviceHandler, handlerProvider, current, at, pointer,
                params.findMethod("getDisplayParams", displayClass, allowAbstract = true) ?: return null,
                displayClass.findMethod("getAvid", LONG) ?: return null, displayClass.findMethod("getCid", LONG) ?: return null,
                params.findMethod("getFrom", String::class.java) ?: return null, params.findMethod("getBizType", bizTypeClass) ?: return null, ugc,
                roles.service.typedField(accounts) ?: return null, accounts.findMethod("isLogin", BOOL) ?: return null,
                teenagers.findMethod("getInstance", teenagers, static = true) ?: return null,
                teenagers.findMethod("isEnable", BOOL, String::class.java) ?: return null,
                restricted.findMethod("isEnable", BOOL, restrictedType, String::class.java, static = true) ?: return null, lessons,
                roles.service.typedField(accountInfoClass) ?: return null, accountInfoClass.findMethod("isEffectiveVip", BOOL) ?: return null,
                roles.service.typedField(coreClass) ?: return null,
                coreClass.exactMethod("getMediaResource", resource, allowAbstract = true) ?: return null,
                consumerMethod, providerConsumer, listenerSuccess,
                coreClass.exactMethod("getState", INT, allowAbstract = true),
                coreClass.exactMethod("getRealCurrentPosition", INT, allowAbstract = true),
                resource.findMethod("getCurrentLanguage", String::class.java), resource.findMethod("getCurProductionType", INT), unit
            )
        }.getOrNull()

        private fun resolveShared(loader: ClassLoader, owner: Class<*>, params: Class<*>, pointer: Class<*>): SharedAccess? = runCatching {
            val container = loader.cls("tv.danmaku.biliplayerv2.IPlayerContainer") ?: return null
            val bundle = loader.cls("tv.danmaku.biliplayerv2.PlayerSharingBundle") ?: return null
            val legacy = Lookup.declaredMethods(owner, true) { it.isInstanceMethod() && it.returnType == Void.TYPE && it.parameterTypes.contentEquals(arrayOf(container, bundle)) }
            if (legacy.size > 1) return null
            val builder = if (legacy.isEmpty()) loader.cls("tv.danmaku.biliplayerv2.IPlayerContainer\$Builder") ?: return null else null
            val playerParams = if (builder != null) loader.cls("tv.danmaku.biliplayerv2.PlayerParamsV2") ?: return null else null
            val ready = legacy.singleOrNull() ?: builder?.findMethod("build", container) ?: return null
            val resolverType = loader.cls("com.bilibili.lib.media.resolver2.IResolveParams") ?: return null
            val resolver = loader.cls("com.bilibili.app.gemini.base.player.GeminiCommonResolverParams") ?: return null
            SharedAccess(
                ready, pointer.findMethod("getIndex", INT) ?: return null,
                params.findMethod("getResolveParams", resolverType, allowAbstract = true) ?: return null,
                resolver, resolver.findMethod("getAvid", LONG) ?: return null, resolver.findMethod("getCid", LONG) ?: return null,
                if (builder != null) owner.typedField(container) ?: return null else null,
                if (builder != null) builder.typedField(playerParams ?: return null) ?: return null else null,
                playerParams?.let { it.findMethod("getSharingBundle", bundle) ?: return null }
            )
        }.getOrNull()

        private fun flattenedReparseListener(type: Class<*>, resource: Class<*>): Boolean = type.isInterface && type.methods.let { ms ->
            ms.count { !Modifier.isStatic(it.modifiers) && it.returnType == Void.TYPE && it.parameterTypes.contentEquals(arrayOf(resource)) } == 1 &&
                ms.count { !Modifier.isStatic(it.modifiers) && it.name == "onError" && it.returnType == Void.TYPE && it.parameterCount == 0 } == 1
        }
    }
}
