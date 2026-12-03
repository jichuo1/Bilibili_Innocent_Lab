package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import org.junit.Assert.*
import org.junit.Test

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
}
