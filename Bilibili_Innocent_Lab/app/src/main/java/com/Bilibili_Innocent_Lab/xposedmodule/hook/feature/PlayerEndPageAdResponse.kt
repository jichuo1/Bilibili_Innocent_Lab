package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.KmpGrpcWireAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** ViewEndPageReply.relates 的每一项是带位置的 ViewEndPageCard，只裁剪其中的 CM 卡片。 */
internal class PlayerEndPageAdResponse private constructor(
    private val reply: Class<*>,
    private val wrapper: Class<*>,
    private val getRelate: Method,
    private val cardType: PlayerEndPageAdLocator.CardType,
    private val list: Method,
    private val count: Method,
    private val emptyReply: Any,
    private val builder: ProtobufBuilderPlan,
    private val clear: Method,
    private val add: Method
) {
    data class Cleaned(val reply: Any, val removed: Int)

    fun clean(original: Any): Cleaned? {
        if (!reply.isInstance(original) || original === emptyReply) return null
        val source = list.invoke(original) as List<*>
        check(source.size <= MAX_CARDS && count.invoke(original) == source.size) { "invalid-end-page-relates" }
        if (source.isEmpty()) return null
        check(source.all(wrapper::isInstance)) { "unexpected-end-page-wrapper" }
        val filtered = CopyOnFilter.list(source) { cardType.isAd(getRelate.invoke(it)) }
        if (filtered === source) return null
        val copy = builder.edit(original) {
            clear.invoke(it)
            add.invoke(it, filtered)
        }
        val readback = list.invoke(copy) as List<*>
        check(count.invoke(copy) == filtered.size && readback.size == filtered.size &&
            readback.indices.all { readback[it] === filtered[it] }) { "end-page-ad-readback-failed" }
        return Cleaned(copy, source.size - filtered.size)
    }

    companion object {
        private const val WRAPPER = "com.bapis.bilibili.app.viewunite.v1.ViewEndPageCard"
        private const val RPC = "viewEndPage"
        private const val LOG = "player_end_page_ad_response"
        private const val MAX_CARDS = 512
        private const val ID = PlayerEndPageAdFeatureInstaller.ID

        data class Coverage(val installed: Int, val expected: Int)

        fun install(environment: HookEnvironment, wireEngine: HookPoint?): Coverage? {
            val loader = environment.classLoader ?: return null
            val owner = Lookup.classOrNull(loader, PlayerEndPageRecommendLocator.REPLY) ?: return null
            val moss = Lookup.classOrNull(loader, PlayerEndPageRecommendLocator.MOSS)
            val request = Lookup.classOrNull(loader, PlayerEndPageRecommendLocator.REQUEST)
            val access = PlayerEndPageRecommendLocator.resolve(owner, moss, request, handler = null)
            val wire = MossRpcChannel.resolveWireSurface(loader, wireEngine)
            val wireExpected = wire != null || KmpGrpcWireAdapter.applicable(loader)
            val kMoss = KotlinMossBridgeMembers.kotlinMossClassName(PlayerEndPageRecommendLocator.MOSS)
            val kotlinExpected = kMoss != null && Lookup.hasClass(loader, kMoss)
            val javaExpected = if (moss != null && request != null) 1 else 0
            val expected = javaExpected + if (wireExpected || kotlinExpected) 1 else 0
            val wrapper = Lookup.classOrNull(loader, WRAPPER) ?: return Coverage(0, expected)
            val type = PlayerEndPageAdLocator.cardType(loader) ?: return Coverage(0, expected)
            val policy = resolve(access, wrapper, type) ?: return Coverage(0, expected)
            fun clean(reply: Any): Cleaned? {
                if (!owner.isInstance(reply)) return null
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
                return runCatching { policy.clean(reply) }.onFailure {
                    environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ERROR)
                    environment.logError(LOG, "[BIL] 完播推荐广告清理失败，保留原响应")
                }.getOrNull()
            }
            fun applied(count: Int) = environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED, count)
            val mounted = MossRpcChannel.mountAll(
                environment = environment,
                loader = loader,
                hookIdPrefix = "$ID.response",
                javaMossClassName = PlayerEndPageRecommendLocator.MOSS,
                rpc = RPC,
                javaReplyClass = owner,
                what = "完播推荐广告",
                logKey = LOG,
                syncMethod = access.sync?.name,
                javaMossClass = moss,
                javaRequestClass = request,
                // 原生完播仓库走 Java executeViewEndPage，Theseus2 走 Kotlin suspend。
                handlerClass = null,
                wireSurface = wire,
                deferWireIfUnavailable = wireExpected,
                allowKotlinFallback = kotlinExpected,
                confirmedTransform = { original ->
                    val result = clean(original)
                    KotlinMossResponseHandlerProxy.ConfirmedReply(result?.reply ?: original) {
                        result?.let { applied(it.removed) }
                    }
                },
                transformJava = { _, original ->
                    clean(original)?.let { result -> applied(result.removed); result.reply } ?: original
                }
            )
            return Coverage(mounted.totalInstalledCount, expected)
        }

        internal fun resolve(
            access: PlayerEndPageRecommendLocator.Access,
            wrapper: Class<*>,
            type: PlayerEndPageAdLocator.CardType
        ): PlayerEndPageAdResponse? {
            if (!access.canCopy) return null
            val indexed = Lookup.methodOrNull(access.reply, "getRelates", Int::class.java)
                ?.takeIf { !Modifier.isStatic(it.modifiers) && it.returnType == wrapper } ?: return null
            val getRelate = Lookup.methodOrNull(indexed.returnType, "getRelate")
                ?.takeIf { !Modifier.isStatic(it.modifiers) && it.returnType == type.card } ?: return null
            val builder = access.plan ?: return null
            val add = builder.method("addAllRelates", Iterable::class.java)
                ?.takeIf { it.returnType == it.declaringClass } ?: return null
            val empty = access.defaultInstance?.invoke(null)?.takeIf(access.reply::isInstance) ?: return null
            return PlayerEndPageAdResponse(
                access.reply, wrapper, getRelate, type,
                access.list ?: return null, access.count ?: return null, empty, builder, access.clear ?: return null, add
            )
        }
    }
}
