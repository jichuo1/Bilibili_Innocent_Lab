// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.KmpGrpcWireAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.coordinator.NativeHookCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.FakeXposedFramework
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernHookRuntime
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernMemberHookCreator
import io.github.libxposed.api.XposedInterface
import kmpfixture.modern.Descriptor
import kmpfixture.modern.GrpcEngine
import kmpfixture.modern.Handler as KmpWireHandler
import kmpfixture.modern.KMossException
import kmpfixture.modern.Service as KmpWireService
import kotlinx.serialization.SerializationStrategy
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.lang.reflect.Executable

class PlayerEndPageAdFeatureInstallerTest {
    private enum class Kind { VIDEO, CM, UNKNOWN }
    private class Card(val kind: Kind, val unreadable: Boolean = false) {
        fun getRelateCardType(): Kind {
            check(!unreadable)
            return kind
        }
    }

    private class AdTransformer {
        fun accepts(card: Card, fromDetails: Boolean) = card.kind == Kind.CM && !fromDetails
    }

    private class Ambiguous {
        fun accepts(card: Card, flag: Boolean) = card.kind == Kind.CM && !flag
        fun reports(card: Card, flag: Boolean) = card.kind == Kind.VIDEO && flag
    }

    private class WrongSignature {
        fun accepts(card: Any, flag: Boolean) = card is Card && !flag
    }

    private class IndexedCard(val index: Long, private val card: Card?) {
        fun getRelate(): Card? = card
    }

    private class Reply(private val cards: List<IndexedCard>, val extra: Int) {
        fun getRelates(index: Int): IndexedCard = cards[index]
        fun getRelatesList(): List<IndexedCard> = cards
        fun getRelatesCount(): Int = cards.size

        class Builder(original: Reply) {
            private val cards = original.cards.toMutableList()
            private val extra = original.extra
            fun clearRelates(): Builder = apply { cards.clear() }
            fun addAllRelates(value: Iterable<IndexedCard>): Builder = apply { cards.addAll(value) }
            fun build(): Reply = Reply(cards.toList(), extra)
        }

        companion object {
            private val EMPTY = Reply(emptyList(), 0)
            @JvmStatic fun getDefaultInstance(): Reply = EMPTY
            @JvmStatic fun newBuilder(original: Reply): Builder = Builder(original)
        }
    }

    private class Request
    private interface Handler { fun onNext(reply: Reply) }
    private class Moss {
        fun executeViewEndPage(request: Request): Reply = Reply(emptyList(), 0)
        fun viewEndPage(request: Request, handler: Handler) = Unit
    }

    private val loader = javaClass.classLoader!!
    private val id = PlayerEndPageAdFeatureInstaller.ID

    @Test fun onlyAcceptedAdsAreDroppedByTheEndPageRenderer() {
        val registrar = PlayerPortTestRegistrar()
        val stages = mutableListOf<Pair<FeatureRuntimeStage, Int>>()
        var reported: FeatureInstallResult? = null
        val environment = HookEnvironment("tv.danmaku.bili", loader, HookPointRegistry(loader), registrar,
            { _, _ -> }, { _, _ -> }, { _, _ -> },
            capabilityEvidence = { name, result -> assertEquals(id, name); reported = result },
            runtimeEvidence = { name, stage, count -> assertEquals(id, name); stages += stage to count })
        val gate = PlayerEndPageAdLocator.access(AdTransformer::class.java, Card::class.java, Kind::class.java)
        assertNotNull(gate)
        val installer = PlayerEndPageAdFeatureInstaller(true) { gate }
        assertEquals(FeatureInstallResult.Installed(1), installer.install(environment))
        assertEquals(FeatureInstallResult.Installed(1), reported)
        assertEquals(setOf(id), registrar.hooks.keys)
        stages.clear()
        val transformer = AdTransformer()
        fun accepts(card: Card, fromDetails: Boolean): Boolean =
            registrar.invoke(id, transformer, arrayOf(card, fromDetails)) {
                transformer.accepts(card, fromDetails)
            } as Boolean

        // The host appends only accepted components. Other transformers and action buttons are outside this hook.
        val first = Card(Kind.VIDEO)
        val ad = Card(Kind.CM)
        val other = Card(Kind.UNKNOWN)
        val last = Card(Kind.VIDEO)
        val cards = listOf(first, ad, other, last)
        val rendered = cards.filter { card -> accepts(card, false) || card.kind != Kind.CM }
        assertEquals(listOf(first, other, last), rendered)
        assertEquals(listOf(FeatureRuntimeStage.OBSERVED, FeatureRuntimeStage.APPLIED), stages.map { it.first })
        assertEquals(1, stages.last().second)
        stages.clear()
        assertFalse(accepts(ad, true))
        val failure = IllegalStateException("host failure")
        assertSame(failure, assertThrows(IllegalStateException::class.java) {
            registrar.invoke(id, transformer, arrayOf(ad, false)) { throw failure }
        })
        assertTrue(stages.isEmpty())
        // Preserve an unfamiliar card or a failed type read even if a future CM transformer accepts it.
        assertEquals(true, registrar.invoke(id, transformer, arrayOf(other, false)) { true })
        assertEquals(true, registrar.invoke(id, transformer, arrayOf(Card(Kind.CM, unreadable = true), false)) { true })
        assertTrue(stages.none { it.first == FeatureRuntimeStage.APPLIED })
        assertEquals(FeatureRuntimeStage.ERROR, stages.last().first)
    }

    @Test fun unknownAndAmbiguousShapesNeverInstall() {
        assertNull(PlayerEndPageAdLocator.access(Ambiguous::class.java, Card::class.java, Kind::class.java))
        assertNull(PlayerEndPageAdLocator.access(WrongSignature::class.java, Card::class.java, Kind::class.java))
        assertNull(PlayerEndPageAdLocator.access(AdTransformer::class.java, Card::class.java, String::class.java))
        val registrar = PlayerPortTestRegistrar()
        val environment = HookEnvironment("tv.danmaku.bili", loader, HookPointRegistry(loader), registrar,
            { _, _ -> }, { _, _ -> }, { _, _ -> })
        assertTrue(PlayerEndPageAdFeatureInstaller(false) { error("disabled resolver") }
            .install(environment) is FeatureInstallResult.Skipped)
        assertTrue(PlayerEndPageAdFeatureInstaller(true) { error("child-process resolver") }
            .install(environment.copy(processName = "tv.danmaku.bili:download")) is FeatureInstallResult.Skipped)
        assertTrue(PlayerEndPageAdFeatureInstaller(true) { null }.install(environment) is FeatureInstallResult.Skipped)
        assertTrue(registrar.hooks.isEmpty())
    }

    @Test fun wirePolicyRemovesOnlyCmAndRetainsOriginalWrapperPositionsAndOtherFields() {
        val access = PlayerEndPageRecommendLocator.resolve(Reply::class.java, null, null, null)
        val type = requireNotNull(PlayerEndPageAdLocator.cardType(Card::class.java, Kind::class.java))
        val policy = requireNotNull(PlayerEndPageAdResponse.resolve(access, IndexedCard::class.java, type))
        val video = IndexedCard(2, Card(Kind.VIDEO))
        val ad = IndexedCard(5, Card(Kind.CM))
        val unknown = IndexedCard(8, Card(Kind.UNKNOWN))
        val missing = IndexedCard(12, null)
        val cards = listOf(video, ad, unknown, missing, IndexedCard(14, Card(Kind.CM)))
        val original = Reply(cards, 7)
        val clean = requireNotNull(policy.clean(original))
        val copy = clean.reply as Reply
        assertEquals(2, clean.removed)
        assertEquals(7, copy.extra)
        assertEquals(listOf(video, unknown, missing), copy.getRelatesList())
        assertEquals(listOf(2L, 8L, 12L), copy.getRelatesList().map(IndexedCard::index))
        assertSame(cards, original.getRelatesList())
        assertNull(policy.clean(copy))
        assertNull(policy.clean(Reply.getDefaultInstance()))
        assertThrows(ReflectiveOperationException::class.java) {
            policy.clean(Reply(listOf(ad, IndexedCard(17, Card(Kind.CM, unreadable = true))), 99))
        }
    }

    @Test fun eachPreferenceCombinationUsesOneLogicalResponseSubscriptionOnTheNativeSlot() {
        val bindings = mapOf(
            PlayerEndPageRecommendLocator.REPLY to Reply::class.java,
            PlayerEndPageRecommendLocator.MOSS to Moss::class.java,
            PlayerEndPageRecommendLocator.REQUEST to Request::class.java,
            PlayerEndPageRecommendLocator.HANDLER to Handler::class.java,
            "com.bapis.bilibili.app.viewunite.v1.ViewEndPageCard" to IndexedCard::class.java,
            "com.bapis.bilibili.app.viewunite.common.RelateCard" to Card::class.java,
            "com.bapis.bilibili.app.viewunite.common.RelateCardType" to Kind::class.java
        )
        val host = object : ClassLoader(loader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> =
                bindings[name] ?: super.loadClass(name, resolve)
        }
        val sync = Moss::class.java.getDeclaredMethod("executeViewEndPage", Request::class.java)
        val ui = requireNotNull(PlayerEndPageAdLocator.access(AdTransformer::class.java, Card::class.java, Kind::class.java))
        val video = IndexedCard(2, Card(Kind.VIDEO))
        val ad = IndexedCard(5, Card(Kind.CM))
        val original = Reply(listOf(video, ad), 7)
        for (hideAll in listOf(false, true)) {
            val physical = mutableListOf<Executable>()
            val logical = mutableListOf<Pair<String, Executable>>()
            val framework = FakeXposedFramework()
            val runtime = ModernHookRuntime(framework.xposed).also { it.attachHost("tv.danmaku.bili", host) }
            val coordinator = NativeHookCoordinator({ slot, method, policy, configure ->
                physical += method
                runtime.install(slot, method, policy, configure)
            })
            val registry = HookPointRegistry(host)
            val registrar = object : HookRegistrar by TestHookRegistrar {
                override fun exact(id: String, owner: Class<*>, methodName: String, vararg parameterTypes: Class<*>,
                                   block: ModernMemberHookCreator.() -> Unit) {
                    val member = requireNotNull(registry.resolveExact(id, owner, methodName, *parameterTypes))
                    if (!registry.claim(id, member)) return
                    coordinator.install(id, member, block = block)
                    registry.markInstalled(id, member)
                    logical += id to member
                }
            }
            val environment = HookEnvironment("tv.danmaku.bili", host, registry, registrar, { _, _ -> }, { _, _ -> }, { _, _ -> })
            val all = PlayerEndPageRecommendFeatureInstaller(enabled = hideAll)
            val ads = PlayerEndPageAdFeatureInstaller(enabled = true, responseEnabled = !hideAll) { ui }
            all.install(environment)
            ads.install(environment)
            all.install(environment)
            ads.install(environment)
            val responseId = if (hideAll) "player_end_page_recommend.sync" else "$id.response.sync.executeViewEndPage"
            assertEquals(listOf(responseId to sync), logical.filter { it.second == sync })
            assertEquals(1, physical.count { it == sync })
            assertEquals(physical.size, coordinator.diagnostics().logicalSubscriptionCount)
            assertEquals(hideAll, logical.any { it.first == "player_end_page_recommend.async" })
            assertTrue(logical.any { it.first == id })

            val callback = framework.handles[physical.indexOf(sync)].hooker
            val actual = callback.intercept(object : XposedInterface.Chain {
                override fun getExecutable() = sync
                override fun getThisObject() = Moss()
                override fun getArgs(): List<Any?> = error("sync reply needs no arguments")
                override fun getArg(index: Int): Any? = error("sync reply needs no arguments")
                override fun proceed() = original
                override fun proceed(args: Array<Any?>) = original
                override fun proceedWith(thisObject: Any) = original
                override fun proceedWith(thisObject: Any, args: Array<Any?>) = original
            }) as Reply
            assertEquals(if (hideAll) emptyList() else listOf(video), actual.getRelatesList())
            assertEquals(7, actual.extra)
            assertEquals(listOf(video, ad), original.getRelatesList())
        }
    }

    enum class RichCardType { UNKNOWN, AV, BANGUMI, RESOURCE, GAME, CM, LIVE, HISTORY_AV }
    enum class RichCardCase { CARD_NOT_SET, AV, BANGUMI, CM, HISTORY_AV }

    data class RichCmCard(
        val sourceContentPresent: Boolean,
        val natureAd: Int,
        val livePresent: Boolean = false
    ) {
        fun hasSourceContent(): Boolean = sourceContentPresent
        fun hasLive(): Boolean = livePresent
    }

    data class RichRelateCard(
        val type: RichCardType,
        val cardCase: RichCardCase,
        val avPresent: Boolean,
        val cmPresent: Boolean,
        val cmStockPresent: Boolean = false,
        val cmCard: RichCmCard? = null
    ) {
        fun getRelateCardType(): RichCardType = type
        fun hasAv(): Boolean = avPresent
        fun hasCm(): Boolean = cmPresent
        fun hasCmStock(): Boolean = cmStockPresent
        fun getCm(): RichCmCard = cmCard ?: EMPTY_CM

        companion object {
            val EMPTY_CM = RichCmCard(sourceContentPresent = false, natureAd = 0, livePresent = false)
            val DEFAULT = RichRelateCard(
                type = RichCardType.UNKNOWN,
                cardCase = RichCardCase.CARD_NOT_SET,
                avPresent = false,
                cmPresent = false
            )

            fun normalAv() = RichRelateCard(
                type = RichCardType.AV,
                cardCase = RichCardCase.AV,
                avPresent = true,
                cmPresent = false
            )

            fun disguisedAd() = RichRelateCard(
                type = RichCardType.CM,
                cardCase = RichCardCase.CM,
                avPresent = false,
                cmPresent = true,
                cmCard = RichCmCard(sourceContentPresent = true, natureAd = 1)
            )

            fun standardAd() = RichRelateCard(
                type = RichCardType.CM,
                cardCase = RichCardCase.CM,
                avPresent = false,
                cmPresent = true,
                cmCard = RichCmCard(sourceContentPresent = true, natureAd = 0)
            )

            fun cmStockAd() = RichRelateCard(
                type = RichCardType.CM,
                cardCase = RichCardCase.CARD_NOT_SET,
                avPresent = false,
                cmPresent = false,
                cmStockPresent = true
            )
        }
    }

    data class RichEndPageCard(
        val cardIndex: Long,
        val relatePresent: Boolean,
        val relateCard: RichRelateCard?
    ) {
        fun hasRelate(): Boolean = relatePresent
        fun getRelate(): RichRelateCard = relateCard ?: RichRelateCard.DEFAULT
    }

    data class RichWireReply(
        val cards: List<RichEndPageCard>,
        val halfTag: String = "keep-half",
        val endCmType: Int = 1
    ) {
        fun getRelates(index: Int): RichEndPageCard = cards[index]
        fun getRelatesList(): List<RichEndPageCard> = cards
        fun getRelatesCount(): Int = cards.size

        fun toByteArray(): ByteArray = ByteArrayOutputStream().also { out ->
            DataOutputStream(out).use { s ->
                s.writeUTF(halfTag)
                s.writeInt(endCmType)
                s.writeInt(cards.size)
                for (item in cards) {
                    s.writeLong(item.cardIndex)
                    s.writeBoolean(item.relatePresent)
                    val card = item.relateCard
                    s.writeBoolean(card != null)
                    if (card != null) {
                        s.writeInt(card.type.ordinal)
                        s.writeInt(card.cardCase.ordinal)
                        s.writeBoolean(card.avPresent)
                        s.writeBoolean(card.cmPresent)
                        s.writeBoolean(card.cmStockPresent)
                        val cm = card.cmCard
                        s.writeBoolean(cm != null)
                        if (cm != null) {
                            s.writeBoolean(cm.sourceContentPresent)
                            s.writeInt(cm.natureAd)
                            s.writeBoolean(cm.livePresent)
                        }
                    }
                }
            }
        }.toByteArray()

        class Builder(original: RichWireReply) {
            private val cards = original.cards.toMutableList()
            private val halfTag = original.halfTag
            private val endCmType = original.endCmType
            fun clearRelates(): Builder = apply { cards.clear() }
            fun addAllRelates(value: Iterable<RichEndPageCard>): Builder = apply { cards.addAll(value) }
            fun build(): RichWireReply = RichWireReply(cards.toList(), halfTag, endCmType)
        }

        companion object {
            var builderCalls = 0
            private val DEFAULT = RichWireReply(emptyList(), halfTag = "", endCmType = 0)
            @JvmStatic fun getDefaultInstance(): RichWireReply = DEFAULT
            @JvmStatic fun newBuilder(original: RichWireReply): Builder {
                builderCalls++
                return Builder(original)
            }

            @JvmStatic fun parseFrom(bytes: ByteArray): RichWireReply =
                DataInputStream(ByteArrayInputStream(bytes)).use { s ->
                    val halfTag = s.readUTF()
                    val endCmType = s.readInt()
                    val count = s.readInt()
                    val list = List(count) {
                        val cardIndex = s.readLong()
                        val relatePresent = s.readBoolean()
                        val relate = if (s.readBoolean()) {
                            val type = RichCardType.entries[s.readInt()]
                            val cardCase = RichCardCase.entries[s.readInt()]
                            val avPresent = s.readBoolean()
                            val cmPresent = s.readBoolean()
                            val cmStockPresent = s.readBoolean()
                            val cmCard = if (s.readBoolean()) {
                                RichCmCard(s.readBoolean(), s.readInt(), s.readBoolean())
                            } else null
                            RichRelateCard(type, cardCase, avPresent, cmPresent, cmStockPresent, cmCard)
                        } else null
                        RichEndPageCard(cardIndex, relatePresent, relate)
                    }
                    RichWireReply(list, halfTag, endCmType)
                }
        }
    }

    class RichRequest

    class RichMoss {
        fun executeViewEndPage(request: RichRequest): RichWireReply = RichWireReply.getDefaultInstance()
    }

    class RichAdTransformer {
        fun accepts(card: RichRelateCard, fromDetails: Boolean) = card.type == RichCardType.CM && !fromDetails
    }

    private object DummyWireStrategy : SerializationStrategy<Any>

    private class EndPageWireDescriptor(
        pkg: String,
        svc: String,
        mtd: String
    ) : Descriptor(pkg, svc, mtd, Any::class, DummyWireStrategy) {
        override fun toString(): String = "kmp.Descriptor@${Integer.toHexString(System.identityHashCode(this))}"
    }

    private enum class Theseus2Kind { CARD_TYPE_UNKNOWN, AV, BANGUMI, CM, HISTORY_AV }

    private class Theseus2Card(
        val kind: Theseus2Kind,
        val payload: Oneof? = null
    ) {
        abstract class Oneof
        class AvOneof : Oneof()
        class CmOneof : Oneof()
    }

    private class Theseus2AmbiguousCard(
        val first: Theseus2Kind,
        val second: Theseus2Kind
    )

    private class Theseus2ThrowingCard(private val unreadable: Boolean) {
        fun readKind(): Theseus2Kind {
            check(!unreadable)
            return Theseus2Kind.CM
        }
    }

    private class Theseus2SlotsHost {
        fun a(card: Theseus2Card, fromDetails: Boolean): Boolean =
            !fromDetails && card.kind == Theseus2Kind.CM
    }

    private class Theseus2ThrowingSlotsHost {
        fun a(card: Theseus2ThrowingCard, fromDetails: Boolean): Boolean = !fromDetails
    }

    private class Theseus2AmbiguousSlotsHost {
        fun a(card: Theseus2Card, flag: Boolean): Boolean = !flag
        fun b(card: Theseus2Card, flag: Boolean): Boolean = flag
    }

    private fun richHostLoader(): ClassLoader {
        val bindings = mapOf(
            PlayerEndPageRecommendLocator.REPLY to RichWireReply::class.java,
            PlayerEndPageRecommendLocator.MOSS to RichMoss::class.java,
            PlayerEndPageRecommendLocator.REQUEST to RichRequest::class.java,
            "com.bapis.bilibili.app.viewunite.v1.ViewEndPageCard" to RichEndPageCard::class.java,
            "com.bapis.bilibili.app.viewunite.common.RelateCard" to RichRelateCard::class.java,
            "com.bapis.bilibili.app.viewunite.common.RelateCardType" to RichCardType::class.java
        )
        return object : ClassLoader(loader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> =
                bindings[name] ?: super.loadClass(name, resolve)
        }
    }

    @Test fun pureNormalVideosArePreservedWithoutCopyOrAppliedEvidence() {
        RichWireReply.builderCalls = 0
        val access = PlayerEndPageRecommendLocator.resolve(RichWireReply::class.java, RichMoss::class.java, RichRequest::class.java, null)
        val type = requireNotNull(PlayerEndPageAdLocator.cardType(RichRelateCard::class.java, RichCardType::class.java))
        val policy = requireNotNull(PlayerEndPageAdResponse.resolve(access, RichEndPageCard::class.java, type))
        val av1 = RichEndPageCard(1, true, RichRelateCard.normalAv())
        val av2 = RichEndPageCard(3, true, RichRelateCard.normalAv())
        val bangumi = RichEndPageCard(4, true, RichRelateCard(RichCardType.BANGUMI, RichCardCase.BANGUMI, false, false))
        val history = RichEndPageCard(6, true, RichRelateCard(RichCardType.HISTORY_AV, RichCardCase.HISTORY_AV, false, false))
        val original = RichWireReply(listOf(av1, av2, bangumi, history), halfTag = "normal-half", endCmType = 0)
        assertNull(policy.clean(original))
        assertEquals(0, RichWireReply.builderCalls)

        val registrar = PlayerPortTestRegistrar()
        val stages = mutableListOf<FeatureRuntimeStage>()
        val host = richHostLoader()
        val env = HookEnvironment("tv.danmaku.bili", host, HookPointRegistry(host), registrar,
            { _, _ -> }, { _, _ -> }, { _, _ -> },
            runtimeEvidence = { _, stage, _ -> stages += stage })
        val gate = requireNotNull(
            PlayerEndPageAdLocator.access(RichAdTransformer::class.java, RichRelateCard::class.java, RichCardType::class.java)
        )
        val installer = PlayerEndPageAdFeatureInstaller(enabled = true, responseEnabled = true) { gate }
        assertEquals(FeatureInstallResult.Installed(2, complete = true), installer.install(env))
        stages.clear()
        val syncId = "$id.response.sync.executeViewEndPage"
        val returned = registrar.invoke(syncId, RichMoss(), arrayOf(RichRequest())) { original } as RichWireReply
        assertSame(original, returned)
        assertEquals(listOf(FeatureRuntimeStage.OBSERVED), stages)
        assertEquals(0, RichWireReply.builderCalls)

        // Renderer gate on RichRelateCard: normal AV untouched, payload-less CM fails open, verified disguised ad blocked.
        val transformer = RichAdTransformer()
        stages.clear()
        assertEquals(false, registrar.invoke(id, transformer, arrayOf(RichRelateCard.normalAv(), false)) { false })
        assertTrue(stages.isEmpty())
        val payloadlessCm = RichRelateCard(RichCardType.CM, RichCardCase.CARD_NOT_SET, avPresent = false, cmPresent = false)
        assertEquals(true, registrar.invoke(id, transformer, arrayOf(payloadlessCm, false)) { true })
        assertEquals(listOf(FeatureRuntimeStage.OBSERVED), stages)
        stages.clear()
        assertEquals(false, registrar.invoke(id, transformer, arrayOf(RichRelateCard.disguisedAd(), false)) { true })
        assertEquals(listOf(FeatureRuntimeStage.OBSERVED, FeatureRuntimeStage.APPLIED), stages)
    }

    @Test fun mixedNormalAndDisguisedAdsRemoveOnlyVerifiedAdsAndPreserveNormalVideosAndUnrelatedFields() {
        RichWireReply.builderCalls = 0
        val access = PlayerEndPageRecommendLocator.resolve(RichWireReply::class.java, null, null, null)
        val type = requireNotNull(PlayerEndPageAdLocator.cardType(RichRelateCard::class.java, RichCardType::class.java))
        val policy = requireNotNull(PlayerEndPageAdResponse.resolve(access, RichEndPageCard::class.java, type))
        val av1 = RichEndPageCard(1, true, RichRelateCard.normalAv())
        val disguised = RichEndPageCard(2, true, RichRelateCard.disguisedAd())
        val standard = RichEndPageCard(3, true, RichRelateCard.standardAd())
        val stock = RichEndPageCard(4, true, RichRelateCard.cmStockAd())
        val av2 = RichEndPageCard(5, true, RichRelateCard.normalAv())
        val history = RichEndPageCard(6, true, RichRelateCard(RichCardType.HISTORY_AV, RichCardCase.HISTORY_AV, false, false))
        val original = RichWireReply(
            cards = listOf(av1, disguised, standard, stock, av2, history),
            halfTag = "preserve-half",
            endCmType = 2
        )

        val cleaned = requireNotNull(policy.clean(original))
        val copy = cleaned.reply as RichWireReply
        assertNotSame(original, copy)
        assertEquals(3, cleaned.removed)
        assertEquals(listOf(av1, av2, history), copy.getRelatesList())
        assertEquals(listOf(1L, 5L, 6L), copy.getRelatesList().map(RichEndPageCard::cardIndex))
        assertEquals("preserve-half", copy.halfTag)
        assertEquals(2, copy.endCmType)
        assertEquals(6, original.getRelatesCount())
        assertTrue(RichWireReply.getDefaultInstance().getRelatesList().isEmpty())
        assertNull(policy.clean(copy))
        assertNull(policy.clean(RichWireReply.getDefaultInstance()))
    }

    @Test fun pureDisguisedAdAndKmpWireRoundTripPreserveNormalVideosAndUnrelatedFields() {
        val access = PlayerEndPageRecommendLocator.resolve(RichWireReply::class.java, null, null, null)
        val type = requireNotNull(PlayerEndPageAdLocator.cardType(RichRelateCard::class.java, RichCardType::class.java))
        val policy = requireNotNull(PlayerEndPageAdResponse.resolve(access, RichEndPageCard::class.java, type))
        val pureAds = RichWireReply(
            cards = listOf(
                RichEndPageCard(1, true, RichRelateCard.disguisedAd()),
                RichEndPageCard(2, true, RichRelateCard.standardAd())
            ),
            halfTag = "pure-ad-half",
            endCmType = 1
        )
        val cleanedPure = requireNotNull(policy.clean(pureAds))
        val pureCopy = cleanedPure.reply as RichWireReply
        assertEquals(2, cleanedPure.removed)
        assertTrue(pureCopy.getRelatesList().isEmpty())
        assertEquals("pure-ad-half", pureCopy.halfTag)
        assertEquals(1, pureCopy.endCmType)
        assertEquals(2, pureAds.getRelatesCount())

        val wireMethod = GrpcEngine::class.java.getDeclaredMethod(
            "a",
            KmpWireService::class.java,
            Descriptor::class.java,
            ByteArray::class.java,
            KmpWireHandler::class.java,
            Any::class.java
        )
        val wirePoint = KmpGrpcWireAdapter.point(wireMethod)
        val host = richHostLoader()
        val registrar = PlayerPortTestRegistrar()
        val stages = mutableListOf<Pair<FeatureRuntimeStage, Int>>()
        val env = HookEnvironment("tv.danmaku.bili", host, HookPointRegistry(host), registrar,
            { _, _ -> }, { _, _ -> }, { _, _ -> },
            runtimeEvidence = { _, stage, count -> stages += stage to count })
        val installer = PlayerEndPageAdFeatureInstaller(
            enabled = true,
            responseEnabled = true,
            kmpGrpcWireEngineProvider = { wirePoint },
            resolve = { null }
        )
        assertTrue(installer.install(env) is FeatureInstallResult.Installed)
        assertEquals(1, registrar.registrationAttempts.count { it.first == "kmp.grpc.wire.channel" })

        val descriptor = EndPageWireDescriptor("bilibili.app.viewunite.v1", "View", "ViewEndPage")
        fun sendWire(reply: RichWireReply): RichWireReply {
            var delivered: ByteArray? = null
            val handler = object : KmpWireHandler {
                override fun onNext(bytes: ByteArray?) { delivered = bytes }
                override fun onCompleted() = Unit
                override fun onError(error: KMossException) = Unit
            }
            registrar.invoke(
                "kmp.grpc.wire.channel",
                GrpcEngine(emptyList()),
                arrayOf(KmpWireService("host"), descriptor, ByteArray(0), handler, null)
            ) { passed ->
                (passed[3] as KmpWireHandler).onNext(reply.toByteArray())
                null
            }
            return RichWireReply.parseFrom(requireNotNull(delivered))
        }

        // 1) Pure normal KMP response stays untouched with zero APPLIED.
        stages.clear()
        val normalReply = RichWireReply(listOf(RichEndPageCard(1, true, RichRelateCard.normalAv())), "normal", 0)
        assertEquals(normalReply, sendWire(normalReply))
        assertTrue(stages.none { it.first == FeatureRuntimeStage.APPLIED })

        // 2) Mixed KMP response drops disguised ad and keeps normal video + unrelated fields.
        stages.clear()
        val mixedReply = RichWireReply(
            listOf(
                RichEndPageCard(1, true, RichRelateCard.disguisedAd()),
                RichEndPageCard(2, true, RichRelateCard.normalAv())
            ),
            "mixed-half",
            1
        )
        val wireMixedOut = sendWire(mixedReply)
        assertEquals(listOf(RichEndPageCard(2, true, RichRelateCard.normalAv())), wireMixedOut.getRelatesList())
        assertEquals("mixed-half", wireMixedOut.halfTag)
        assertEquals(1, wireMixedOut.endCmType)
        assertEquals(listOf(FeatureRuntimeStage.OBSERVED, FeatureRuntimeStage.APPLIED), stages.map { it.first })
        assertEquals(1, stages.last().second)

        // 3) Pure ad KMP response empties relates cleanly without corrupting unrelated fields.
        stages.clear()
        val wirePureOut = sendWire(pureAds)
        assertTrue(wirePureOut.getRelatesList().isEmpty())
        assertEquals("pure-ad-half", wirePureOut.halfTag)
        assertEquals(2, stages.last().second)
    }

    @Test fun ambiguousPayloadlessAndConflictingCardsFailOpenNeverMisclassifyingNormalVideos() {
        RichWireReply.builderCalls = 0
        val access = PlayerEndPageRecommendLocator.resolve(RichWireReply::class.java, null, null, null)
        val type = requireNotNull(PlayerEndPageAdLocator.cardType(RichRelateCard::class.java, RichCardType::class.java))
        val policy = requireNotNull(PlayerEndPageAdResponse.resolve(access, RichEndPageCard::class.java, type))

        val absentRelate = RichEndPageCard(1, relatePresent = false, relateCard = RichRelateCard.disguisedAd())
        val conflictingAvCase = RichEndPageCard(
            2, true, RichRelateCard(RichCardType.CM, RichCardCase.AV, avPresent = true, cmPresent = false)
        )
        val conflictingBangumiCase = RichEndPageCard(
            3, true, RichRelateCard(RichCardType.CM, RichCardCase.BANGUMI, avPresent = false, cmPresent = true,
                cmCard = RichCmCard(sourceContentPresent = true, natureAd = 1))
        )
        val payloadlessCm = RichEndPageCard(
            4, true, RichRelateCard(RichCardType.CM, RichCardCase.CARD_NOT_SET, avPresent = false, cmPresent = false, cmStockPresent = false)
        )
        val emptyCmPayload = RichEndPageCard(
            5, true, RichRelateCard(RichCardType.CM, RichCardCase.CM, avPresent = false, cmPresent = true, cmStockPresent = false,
                cmCard = RichCmCard(sourceContentPresent = false, natureAd = 0, livePresent = false))
        )
        val reply = RichWireReply(
            listOf(absentRelate, conflictingAvCase, conflictingBangumiCase, payloadlessCm, emptyCmPayload),
            halfTag = "fail-open",
            endCmType = 0
        )

        assertFalse(type.isAd(null))
        assertFalse(type.isAd("not-a-relate-card"))
        assertNull(policy.clean(reply))
        assertEquals(0, RichWireReply.builderCalls)
    }

    @Test fun theseus2AndroidEndPageSlotsDropsOnlyVerifiedCmAndPreservesNormalVideos() {
        assertNull(
            PlayerEndPageAdLocator.theseus2Access(
                Theseus2AmbiguousSlotsHost::class.java,
                Theseus2Card::class.java,
                Theseus2Kind::class.java
            )
        )
        assertNull(
            PlayerEndPageAdLocator.theseus2CardType(
                Theseus2AmbiguousCard::class.java,
                Theseus2Kind::class.java
            )
        )
        val t2Gate = requireNotNull(
            PlayerEndPageAdLocator.theseus2Access(
                Theseus2SlotsHost::class.java,
                Theseus2Card::class.java,
                Theseus2Kind::class.java
            )
        )
        val legacyGate = requireNotNull(
            PlayerEndPageAdLocator.access(AdTransformer::class.java, Card::class.java, Kind::class.java)
        )

        // Both legacy and 9.23 theseus2 present -> complete 2/2 renderer coverage; double install stays idempotent.
        val registrar = PlayerPortTestRegistrar()
        val stages = mutableListOf<Pair<FeatureRuntimeStage, Int>>()
        var reported: FeatureInstallResult? = null
        val env = HookEnvironment("tv.danmaku.bili", loader, HookPointRegistry(loader), registrar,
            { _, _ -> }, { _, _ -> }, { _, _ -> },
            capabilityEvidence = { _, result -> reported = result },
            runtimeEvidence = { _, stage, count -> stages += stage to count })
        val dualInstaller = PlayerEndPageAdFeatureInstaller(
            enabled = true,
            responseEnabled = false,
            resolveTheseus2 = { t2Gate },
            hasTheseus2Host = { true },
            resolve = { legacyGate }
        )
        assertEquals(FeatureInstallResult.Installed(2, complete = true), dualInstaller.install(env))
        assertEquals(FeatureInstallResult.Installed(2, complete = true), reported)
        assertEquals(FeatureInstallResult.Installed(2, complete = true), dualInstaller.install(env))
        assertEquals(1, registrar.registrationAttempts.count { it.first == id })
        assertEquals(1, registrar.registrationAttempts.count { it.first == "$id.theseus2" })

        // Failed theseus2 resolution remains in denominator (partial 1/2).
        val partialReg = PlayerPortTestRegistrar()
        val partialEnv = HookEnvironment("tv.danmaku.bili", loader, HookPointRegistry(loader), partialReg,
            { _, _ -> }, { _, _ -> }, { _, _ -> })
        val partialInstaller = PlayerEndPageAdFeatureInstaller(
            enabled = true,
            responseEnabled = false,
            resolveTheseus2 = { null },
            hasTheseus2Host = { true },
            resolve = { legacyGate }
        )
        assertEquals(FeatureInstallResult.Installed(1, complete = false), partialInstaller.install(partialEnv))

        // Runtime filtering on AndroidEndPageSlots: verified CM dropped; AV / payload-less CM / fromDetails preserved.
        stages.clear()
        val slots = Theseus2SlotsHost()
        fun acceptsAdSlot(card: Theseus2Card, fromDetails: Boolean): Boolean =
            registrar.invoke("$id.theseus2", slots, arrayOf(card, fromDetails)) {
                slots.a(card, fromDetails)
            } as Boolean

        val normalAv = Theseus2Card(Theseus2Kind.AV, Theseus2Card.AvOneof())
        val verifiedCm = Theseus2Card(Theseus2Kind.CM, Theseus2Card.CmOneof())
        val payloadlessCm = Theseus2Card(Theseus2Kind.CM, payload = null)
        val bangumi = Theseus2Card(Theseus2Kind.BANGUMI, null)

        // Normal videos are accepted by untouched normal transformer (j) and never blocked by ad slot hook.
        val rendered = listOf(normalAv, verifiedCm, payloadlessCm, bangumi).filter { card ->
            card.kind == Theseus2Kind.AV || card.kind == Theseus2Kind.BANGUMI || acceptsAdSlot(card, false)
        }
        assertEquals(listOf(normalAv, payloadlessCm, bangumi), rendered)
        assertEquals(
            listOf(FeatureRuntimeStage.OBSERVED, FeatureRuntimeStage.APPLIED, FeatureRuntimeStage.OBSERVED),
            stages.map { it.first }
        )
        assertEquals(1, stages[1].second)

        // fromDetails=true already returns false -> zero runtime noise.
        stages.clear()
        assertFalse(acceptsAdSlot(verifiedCm, true))
        assertTrue(stages.isEmpty())

        // Read failure on theseus2 card reports ERROR and fails open.
        val throwGate = requireNotNull(
            PlayerEndPageAdLocator.theseus2Access(
                Theseus2ThrowingSlotsHost::class.java,
                Theseus2ThrowingCard::class.java,
                Theseus2Kind::class.java
            )
        )
        val errReg = PlayerPortTestRegistrar()
        val errStages = mutableListOf<FeatureRuntimeStage>()
        val errEnv = HookEnvironment("tv.danmaku.bili", loader, HookPointRegistry(loader), errReg,
            { _, _ -> }, { _, _ -> }, { _, _ -> },
            runtimeEvidence = { _, stage, _ -> errStages += stage })
        val t2OnlyInstaller = PlayerEndPageAdFeatureInstaller(
            enabled = true,
            responseEnabled = false,
            resolveTheseus2 = { throwGate },
            hasTheseus2Host = { true },
            resolve = { null }
        )
        assertEquals(FeatureInstallResult.Installed(1, complete = true), t2OnlyInstaller.install(errEnv))
        errStages.clear()
        val throwingHost = Theseus2ThrowingSlotsHost()
        assertEquals(
            true,
            errReg.invoke("$id.theseus2", throwingHost, arrayOf(Theseus2ThrowingCard(unreadable = true), false)) { true }
        )
        assertEquals(listOf(FeatureRuntimeStage.OBSERVED, FeatureRuntimeStage.ERROR), errStages)
    }

    interface AsyncEndPageHandler {
        fun onNext(value: RichWireReply)
        fun onCompleted()
        fun onError(error: Throwable)
    }

    class AsyncRichMoss {
        fun executeViewEndPage(request: RichRequest): RichWireReply = RichWireReply.getDefaultInstance()
        @Suppress("UNUSED_PARAMETER")
        fun viewEndPage(request: RichRequest, handler: AsyncEndPageHandler) = Unit
    }

    @Test fun asyncJavaViewEndPageRemovesDisguisedAdsAndPreservesNormalVideos() {
        val bindings = mapOf(
            PlayerEndPageRecommendLocator.REPLY to RichWireReply::class.java,
            PlayerEndPageRecommendLocator.MOSS to AsyncRichMoss::class.java,
            PlayerEndPageRecommendLocator.REQUEST to RichRequest::class.java,
            PlayerEndPageRecommendLocator.HANDLER to AsyncEndPageHandler::class.java,
            "com.bapis.bilibili.app.viewunite.v1.ViewEndPageCard" to RichEndPageCard::class.java,
            "com.bapis.bilibili.app.viewunite.common.RelateCard" to RichRelateCard::class.java,
            "com.bapis.bilibili.app.viewunite.common.RelateCardType" to RichCardType::class.java
        )
        val host = object : ClassLoader(loader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> =
                bindings[name] ?: super.loadClass(name, resolve)
        }
        val registrar = PlayerPortTestRegistrar()
        val stages = mutableListOf<FeatureRuntimeStage>()
        val env = HookEnvironment("tv.danmaku.bili", host, HookPointRegistry(host), registrar,
            { _, _ -> }, { _, _ -> }, { _, _ -> },
            runtimeEvidence = { _, stage, _ -> stages += stage })
        val gate = requireNotNull(
            PlayerEndPageAdLocator.access(RichAdTransformer::class.java, RichRelateCard::class.java, RichCardType::class.java)
        )
        val installer = PlayerEndPageAdFeatureInstaller(enabled = true, responseEnabled = true) { gate }
        // 1 renderer gate + 1 Java sync + 1 Java async = 3 hooks, complete = true.
        assertEquals(FeatureInstallResult.Installed(3, complete = true), installer.install(env))
        val asyncId = "$id.response.async"
        assertTrue(asyncId in registrar.hooks)

        var delivered: RichWireReply? = null
        var completed = 0
        val delegate = object : AsyncEndPageHandler {
            override fun onNext(value: RichWireReply) { delivered = value }
            override fun onCompleted() { completed++ }
            override fun onError(error: Throwable) = throw error
        }
        val av = RichEndPageCard(1, true, RichRelateCard.normalAv())
        val ad = RichEndPageCard(2, true, RichRelateCard.disguisedAd())
        val original = RichWireReply(listOf(av, ad), halfTag = "async-keep", endCmType = 1)
        stages.clear()
        registrar.invoke(asyncId, AsyncRichMoss(), arrayOf(RichRequest(), delegate)) { passed ->
            val proxy = passed[1] as AsyncEndPageHandler
            assertNotSame(delegate, proxy)
            proxy.onNext(original)
            proxy.onCompleted()
            null
        }
        val received = requireNotNull(delivered)
        assertNotSame(original, received)
        assertEquals(listOf(av), received.getRelatesList())
        assertEquals("async-keep", received.halfTag)
        assertEquals(1, completed)
        assertEquals(listOf(FeatureRuntimeStage.OBSERVED, FeatureRuntimeStage.APPLIED), stages)
    }
}
