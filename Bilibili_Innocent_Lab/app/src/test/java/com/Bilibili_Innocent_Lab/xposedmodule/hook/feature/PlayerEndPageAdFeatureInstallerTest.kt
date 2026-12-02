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
}
