// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.KmpGrpcWireAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.wire.CommentHotspotWireFilter
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/** 在主评论和楼中楼响应交给列表模型之前，移除「大家都在聊」的独立卡片。 */
internal class CommentHotspotFeatureInstaller(
    private val enabled: Boolean,
    private val kmpWireEngine: VersionAdapter.HookPoint?
) : FeatureInstaller {
    override val id: String = ID
    override val capabilityIds: List<String> = listOf(CAPABILITY)

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!enabled) return FeatureInstallResult.Skipped("disabled")
        if (environment.processName != "tv.danmaku.bili") return FeatureInstallResult.Skipped("non-main-process")
        val loader = environment.classLoader ?: return FeatureInstallResult.Skipped("missing-class-loader")
        val cardClass = KavaMemberLookup.classOrNull(loader, "$REPLY_PACKAGE.MixedCard")
            ?: return FeatureInstallResult.Skipped("missing-mixed-card")
        val hotspotType = KavaMemberLookup.classOrNull(loader, "$REPLY_PACKAGE.HotspotCard")
            ?: return FeatureInstallResult.Skipped("missing-hotspot-card")
        if (method(cardClass, "getHotspot")?.returnType != hotspotType) {
            return FeatureInstallResult.Skipped("unverified-hotspot-arm")
        }
        val javaMoss = KavaMemberLookup.classOrNull(loader, JAVA_MOSS)
        val kotlinMoss = KavaMemberLookup.classOrNull(loader, "$REPLY_PACKAGE.KReplyMoss")
        val handler = KavaMemberLookup.classOrNull(loader, "com.bilibili.lib.moss.api.MossResponseHandler")
            ?.takeIf { it.isInterface }
        val wireSurface = if (kotlinMoss != null) KmpGrpcWireAdapter.resolve(loader, kmpWireEngine) else null
        val kotlinBridge by lazy(LazyThreadSafetyMode.NONE) {
            KotlinMossChannel.prepare(environment, loader, LABEL, ID)
        }
        val loggedError = AtomicBoolean(false)
        var expected = 0
        var installed = 0
        var coveredSurfaces = 0
        for (surface in SURFACES) {
            val reply = KavaMemberLookup.classOrNull(loader, "$REPLY_PACKAGE.${surface.reply}") ?: continue
            if (method(reply, "getMixedCards", Int::class.javaPrimitiveType!!)?.returnType != cardClass) continue
            val before = installed
            val filter = JavaFilter.resolve(reply, cardClass)
            fun rewriteObject(original: Any): Any = runCatching { filter?.rewrite(original) ?: original }.getOrElse {
                environment.reportRuntimeEvidence(CAPABILITY, FeatureRuntimeStage.ERROR)
                if (loggedError.compareAndSet(false, true)) {
                    environment.logError(ID, "[BIL] 评论话题卡片改写失败，保留原响应: ${it.javaClass.simpleName}")
                }
                original
            }
            fun reportApplied() {
                environment.reportRuntimeEvidence(CAPABILITY, FeatureRuntimeStage.OBSERVED)
                environment.reportRuntimeEvidence(CAPABILITY, FeatureRuntimeStage.APPLIED)
            }
            val transform: (Any?, Any) -> Any = { _, original ->
                rewriteObject(original).also { if (it !== original) reportApplied() }
            }
            val request = KavaMemberLookup.classOrNull(loader, "$REPLY_PACKAGE.${surface.request}")
            if (javaMoss != null && request != null) {
                val sync = "execute${surface.rpc.replaceFirstChar { it.uppercaseChar() }}"
                if (method(javaMoss, sync, request)?.returnType == reply) {
                    expected++
                    if (filter != null && MossRpcChannel.mountJavaSync(
                            environment, javaMoss, sync, request, "$ID.${surface.rpc}.sync", ID, LABEL, transform
                        )
                    ) installed++
                }
                if (handler != null && method(javaMoss, surface.rpc, request, handler)?.returnType == Void.TYPE) {
                    expected++
                    if (filter != null && MossRpcChannel.mountJavaAsync(
                            environment, javaMoss, surface.rpc, request, handler, "$ID.${surface.rpc}.async", ID, LABEL,
                            transform = transform
                        )
                    ) installed++
                }
            }
            if (kotlinMoss != null) {
                expected++
                val kotlinReply = KavaMemberLookup.classOrNull(loader, "$REPLY_PACKAGE.K${surface.reply}")
                val kotlinCards = kotlinReply?.let { method(it, "getMixedCards") }
                if (kotlinCards != null && List::class.java.isAssignableFrom(kotlinCards.returnType)) {
                    val wireActive = AtomicBoolean(false)
                    val wireFilter = CommentHotspotWireFilter.resolve(reply, cardClass)
                    val fullMethod = KmpGrpcWireChannel.fullMethodName(JAVA_MOSS, surface.rpc)
                    val wireInstalled = wireFilter != null && fullMethod != null && KmpGrpcWireChannel.installRawBytes(
                        environment, wireSurface, fullMethod, LABEL, ID, wireActive = wireActive,
                        onRawReplyApplied = { environment.reportRuntimeEvidence(CAPABILITY, FeatureRuntimeStage.APPLIED) }
                    ) { bytes ->
                        wireFilter.rewrite(bytes).also {
                            if (it !== bytes) environment.reportRuntimeEvidence(CAPABILITY, FeatureRuntimeStage.OBSERVED)
                        }
                    }
                    val bridge = if (wireInstalled || filter == null) null else kotlinBridge
                    val fallbackInstalled = bridge != null && KotlinMossChannel.install(
                            environment, loader, bridge, JAVA_MOSS, surface.rpc, reply,
                            "$ID.${surface.rpc}.kotlin", LABEL, ID, supersededBy = wireActive,
                            confirmedTransform = { original ->
                                val updated = rewriteObject(original)
                                KotlinMossResponseHandlerProxy.ConfirmedReply(updated) {
                                    if (updated !== original) reportApplied()
                                }
                            }
                    ) { it }
                    if (wireInstalled || fallbackInstalled) installed++
                }
            }
            if (installed > before) coveredSurfaces++
        }
        val result = when {
            expected == 0 -> FeatureInstallResult.Skipped("no-confirmed-comment-rpc")
            installed == 0 -> FeatureInstallResult.Skipped("registration-failed")
            else -> FeatureInstallResult.Installed(installed,
                complete = installed == expected && coveredSurfaces == SURFACES.size)
        }
        environment.reportCapability(CAPABILITY, result)
        return result
    }

    internal class JavaFilter private constructor(
        private val type: Class<*>,
        private val cardType: Class<*>,
        private val cards: Method,
        private val typeValue: Method,
        private val hotspotType: Int,
        private val hasHotspot: Method,
        private val plan: ProtobufBuilderPlan,
        private val removeCard: Method
    ) {
        fun rewrite(original: Any): Any {
            if (!type.isInstance(original)) return original
            val items = cards.invoke(original) as? List<*> ?: return original
            var matches: MutableList<Int>? = null
            items.forEachIndexed { index, card ->
                if (cardType.isInstance(card) && hasHotspot.invoke(card) == true && typeValue.invoke(card) == hotspotType) {
                    val indexes = matches ?: ArrayList<Int>().also { matches = it }
                    indexes += index
                }
            }
            val removals = matches ?: return original
            return plan.edit(original) { builder ->
                for (index in removals.asReversed()) removeCard.invoke(builder, index)
            }
        }

        companion object {
            fun resolve(type: Class<*>, card: Class<*>): JavaFilter? {
                val cards = method(type, "getMixedCardsList")?.takeIf { List::class.java.isAssignableFrom(it.returnType) }
                    ?: return null
                val presence = method(card, "hasHotspot")?.takeIf { it.returnType == Boolean::class.javaPrimitiveType }
                    ?: return null
                val typeValue = method(card, "getTypeValue")?.takeIf { it.returnType == Int::class.javaPrimitiveType }
                    ?: return null
                val hotspot = CommentHotspotWireFilter.hotspotTypeValue(card) ?: return null
                val plan = ProtobufBuilderPlan.resolve(type) ?: return null
                val remove = plan.method("removeMixedCards", Int::class.javaPrimitiveType!!) ?: return null
                return JavaFilter(type, card, cards, typeValue, hotspot, presence, plan, remove)
            }
        }
    }

    private data class Surface(val rpc: String, val request: String, val reply: String)

    companion object {
        const val ID = "comment_hotspot_purify"
        const val CAPABILITY = "comments_hotspot_removed"
        private const val LABEL = "评论话题卡片净化"
        private const val REPLY_PACKAGE = "com.bapis.bilibili.main.community.reply.v1"
        private const val JAVA_MOSS = "$REPLY_PACKAGE.ReplyMoss"
        private val SURFACES = listOf(
            Surface("mainList", "MainListReq", "MainListReply"),
            Surface("detailList", "DetailListReq", "DetailListReply")
        )

        private fun method(type: Class<*>, name: String, vararg parameters: Class<*>): Method? =
            KavaMemberLookup.inheritedMethodOrNull(type, name, *parameters)?.takeIf { !Modifier.isStatic(it.modifiers) }
    }
}
