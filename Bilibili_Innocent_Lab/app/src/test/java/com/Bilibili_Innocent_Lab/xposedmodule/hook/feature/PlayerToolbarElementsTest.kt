// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.DiagnosticCapabilityCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.DiagnosticFeatureCategory
import com.Bilibili_Innocent_Lab.xposedmodule.diagnostics.DiagnosticFeatureRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.ImportEffect
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.SettingValue
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.SettingsCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.SettingsActionCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.SettingsUiCatalog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerToolbarElementsTest {

    // 模拟 8.84 qs3.a：a(Object)=抑制, b()=flow, c(Object)=解除
    private abstract class LegacySuppressorBase {
        private val reasons = HashSet<Any>()
        private val state = MutableStateFlow(false)
        private val flow: StateFlow<Boolean> = state.asStateFlow()

        fun a(reason: Any) {
            reasons.add(reason)
            state.value = reasons.isNotEmpty()
        }

        fun b(): StateFlow<Boolean> = flow

        fun c(reason: Any) {
            reasons.remove(reason)
            state.value = reasons.isNotEmpty()
        }
    }

    private class FakeLegacyListenRepo : LegacySuppressorBase()

    private abstract class MiddleLegacyBase : LegacySuppressorBase()
    private class MultiHopLegacyRepo : MiddleLegacyBase()

    // 模拟 9.24 wnq2/xnq2 倒序混淆：a(Object)=解除, b(Object)=抑制
    private abstract class ReversedSuppressorBase {
        val reasons = HashSet<Any>()
        val state = MutableStateFlow(false)
        val flow: StateFlow<Boolean> = state.asStateFlow()

        fun a(reason: Any) {
            reasons.remove(reason)
            state.value = reasons.isNotEmpty()
        }

        fun b(reason: Any) {
            reasons.add(reason)
            state.value = reasons.isNotEmpty()
        }
    }

    private class FakeTheseus2CastRepo : ReversedSuppressorBase()

    // 模拟异常/歧义基类：缺少 StateFlow 字段，必须 fail-closed
    private abstract class MissingFlowBase {
        val reasons = HashSet<Any>()
        val state = MutableStateFlow(false)
        fun a(reason: Any) { reasons.add(reason) }
    }

    private class FakeMissingFlowRepo : MissingFlowBase()

    // 模拟坏实现：只写 Set 不更新 MutableStateFlow，必须拒绝缓存
    private abstract class BrokenFlowBase {
        val reasons = HashSet<Any>()
        val state = MutableStateFlow(false)
        val flow: StateFlow<Boolean> = state.asStateFlow()
        fun a(reason: Any) { reasons.add(reason) }
        fun b(reason: Any) { reasons.remove(reason) }
    }

    private class FakeBrokenFlowRepo : BrokenFlowBase()

    // 模拟无抑制器基类（如直接继承 Object）
    private class PlainObjectRepo

    @Test
    fun `codec preserves canonical order, deduplicates, and ignores unknown ids`() {
        assertEquals(4, PlayerToolbarElement.entries.size)
        val parsed = PlayerToolbarElement.parse("MINI_PLAYER, unknown, cast_screen, LISTEN, cast_screen")
        assertEquals(
            setOf(
                PlayerToolbarElement.LISTEN,
                PlayerToolbarElement.CAST_SCREEN,
                PlayerToolbarElement.MINI_PLAYER
            ),
            parsed
        )
        assertEquals("listen,cast_screen,mini_player", PlayerToolbarElement.encode(parsed))
        assertEquals(
            "listen,cast_screen,home,mini_player",
            PlayerToolbarElement.normalize("home,mini_player,bad,cast_screen,listen")
        )
        assertTrue(PlayerToolbarElement.parse("").isEmpty())
    }

    @Test
    fun `targets cover both theseus and theseus2 families and never touch back button`() {
        assertEquals(PlayerToolbarElement.entries.toSet(), PlayerToolbarControlTargets.TARGET_CLASSES.keys)
        PlayerToolbarControlTargets.TARGET_CLASSES.forEach { (element, classes) ->
            assertTrue("$element must cover theseus v1", classes.any { it.startsWith("com.bilibili.ship.theseus.") })
            assertTrue("$element must cover theseus2 v2", classes.any { it.startsWith("com.bilibili.ship.theseus2.") })
            assertTrue(classes.none { it.contains("ToolbarBackRepository") })
            assertTrue(classes.none { it.contains("MenuService") })
        }
    }

    @Test
    fun `suppressor resolves semantically across method orderings and survives host reason churn`() {
        val legacySpec = requireNotNull(PlayerToolbarControlTargets.resolveSuppressorBase(FakeLegacyListenRepo::class.java))
        assertNotNull(legacySpec.mutableFlowGetter)
        val legacyRepo = FakeLegacyListenRepo()
        assertEquals(
            PlayerToolbarControlTargets.SuppressOutcome.SUPPRESSED,
            PlayerToolbarControlTargets.applySuppression(legacyRepo, legacySpec)
        )
        assertEquals("a", legacySpec.resolvedMethod?.name)
        assertTrue(legacyRepo.b().value)
        // 幂等重复调用不重复上报
        assertEquals(
            PlayerToolbarControlTargets.SuppressOutcome.ALREADY_SUPPRESSED,
            PlayerToolbarControlTargets.applySuppression(legacyRepo, legacySpec)
        )
        // 宿主添加再移除自己的抑制键不会解除模块屏蔽
        legacyRepo.a("listenModeSuppressor")
        legacyRepo.c("listenModeSuppressor")
        assertTrue(legacyRepo.b().value)

        // 倒序混淆基类（a=undo, b=do）仍能精确识别出 b 并使第二个实例直接走缓存
        val reversedSpec = requireNotNull(PlayerToolbarControlTargets.resolveSuppressorBase(FakeTheseus2CastRepo::class.java))
        val first = FakeTheseus2CastRepo()
        assertEquals(
            PlayerToolbarControlTargets.SuppressOutcome.SUPPRESSED,
            PlayerToolbarControlTargets.applySuppression(first, reversedSpec)
        )
        assertEquals("b", reversedSpec.resolvedMethod?.name)
        assertTrue(first.flow.value)
        first.b("ToolbarCastScreenRepository.unsupported")
        first.a("ToolbarCastScreenRepository.unsupported")
        assertTrue(first.flow.value)

        val second = FakeTheseus2CastRepo()
        assertEquals(
            PlayerToolbarControlTargets.SuppressOutcome.SUPPRESSED,
            PlayerToolbarControlTargets.applySuppression(second, reversedSpec)
        )
        assertTrue(second.flow.value)
    }

    @Test
    fun `suppressor fails closed when base structure or flow transition is invalid`() {
        assertNull(PlayerToolbarControlTargets.resolveSuppressorBase(PlainObjectRepo::class.java))
        assertNull(PlayerToolbarControlTargets.resolveSuppressorBase(FakeMissingFlowRepo::class.java))

        val brokenSpec = requireNotNull(PlayerToolbarControlTargets.resolveSuppressorBase(FakeBrokenFlowRepo::class.java))
        assertNotNull(brokenSpec.mutableFlowGetter)
        val broken = FakeBrokenFlowRepo()
        assertEquals(
            PlayerToolbarControlTargets.SuppressOutcome.ERROR,
            PlayerToolbarControlTargets.applySuppression(broken, brokenSpec)
        )
        assertNull(brokenSpec.resolvedMethod)
        assertFalse(broken.flow.value)
        // Failed probe must clean up the injected token from the host set.
        val brokenSet = brokenSpec.setField.get(broken) as Set<*>
        assertFalse(PlayerToolbarControlTargets.SUPPRESS_TOKEN in brokenSet)

        // Multi-hop inheritance resolves cleanly without requiring direct 1-hop superclass.
        val multiHopSpec = requireNotNull(PlayerToolbarControlTargets.resolveSuppressorBase(MultiHopLegacyRepo::class.java))
        val multiHop = MultiHopLegacyRepo()
        assertEquals(
            PlayerToolbarControlTargets.SuppressOutcome.SUPPRESSED,
            PlayerToolbarControlTargets.applySuppression(multiHop, multiHopSpec)
        )
        assertTrue(multiHop.b().value)
    }

    @Test
    fun `installer preserves dual-family denominator and never masks theseus2 failure with theseus success`() {
        val listenTargets = PlayerToolbarControlTargets.TARGET_CLASSES.getValue(PlayerToolbarElement.LISTEN)
        assertEquals(2, listenTargets.size)
        val v1Name = listenTargets[0]
        val v2Name = listenTargets[1]

        fun makeLoader(mapping: Map<String, Class<*>>): ClassLoader = object : ClassLoader(javaClass.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> =
                mapping[name] ?: if (name.startsWith("com.bilibili.ship.")) throw ClassNotFoundException(name)
                else super.loadClass(name, resolve)
        }

        // Case 1: both theseus & theseus2 present and valid -> 2/2 complete.
        val coveragesFull = mutableListOf<Pair<String, FeatureInstallResult>>()
        val statusesFull = mutableMapOf<String, String>()
        val loaderFull = makeLoader(mapOf(v1Name to FakeLegacyListenRepo::class.java, v2Name to MultiHopLegacyRepo::class.java))
        val envFull = HookEnvironment(
            processName = "tv.danmaku.bili",
            classLoader = loaderFull,
            hookPoints = HookPointRegistry(loaderFull),
            registrar = PlayerPortTestRegistrar(),
            logInfo = { _, _ -> },
            logError = { _, _ -> },
            reportStatus = { k, v -> statusesFull[k] = v },
            postToMain = { it() },
            capabilityEvidence = { id, res -> coveragesFull += id to res }
        )
        val fullRes = PlayerToolbarElementsFeatureInstaller(true, setOf(PlayerToolbarElement.LISTEN)).install(envFull)
        assertTrue(fullRes is FeatureInstallResult.Installed && fullRes.complete && fullRes.hookCount == 2)
        assertEquals("success", statusesFull["player_toolbar_elements_status"])
        assertEquals(listOf(PlayerToolbarElement.LISTEN.capabilityId to FeatureInstallResult.Installed(2, complete = true)), coveragesFull)

        // Case 2: theseus valid, theseus2 present but broken base -> 1/2 partial, NEVER complete=true!
        val coveragesPartial = mutableListOf<Pair<String, FeatureInstallResult>>()
        val statusesPartial = mutableMapOf<String, String>()
        val loaderPartial = makeLoader(mapOf(v1Name to FakeLegacyListenRepo::class.java, v2Name to PlainObjectRepo::class.java))
        val envPartial = HookEnvironment(
            processName = "tv.danmaku.bili",
            classLoader = loaderPartial,
            hookPoints = HookPointRegistry(loaderPartial),
            registrar = PlayerPortTestRegistrar(),
            logInfo = { _, _ -> },
            logError = { _, _ -> },
            reportStatus = { k, v -> statusesPartial[k] = v },
            postToMain = { it() },
            capabilityEvidence = { id, res -> coveragesPartial += id to res }
        )
        val partialRes = PlayerToolbarElementsFeatureInstaller(true, setOf(PlayerToolbarElement.LISTEN)).install(envPartial)
        assertTrue(partialRes is FeatureInstallResult.Installed && !partialRes.complete && partialRes.hookCount == 1)
        assertEquals("partial:1/2", statusesPartial["player_toolbar_elements_status"])
        assertEquals(listOf(PlayerToolbarElement.LISTEN.capabilityId to FeatureInstallResult.Installed(1, complete = false)), coveragesPartial)

        // Case 3: legacy APK where only theseus exists -> 1/1 complete.
        val coveragesLegacy = mutableListOf<Pair<String, FeatureInstallResult>>()
        val loaderLegacy = makeLoader(mapOf(v1Name to FakeLegacyListenRepo::class.java))
        val envLegacy = HookEnvironment(
            processName = "tv.danmaku.bili",
            classLoader = loaderLegacy,
            hookPoints = HookPointRegistry(loaderLegacy),
            registrar = PlayerPortTestRegistrar(),
            logInfo = { _, _ -> },
            logError = { _, _ -> },
            reportStatus = { _, _ -> },
            postToMain = { it() },
            capabilityEvidence = { id, res -> coveragesLegacy += id to res }
        )
        val legacyRes = PlayerToolbarElementsFeatureInstaller(true, setOf(PlayerToolbarElement.LISTEN)).install(envLegacy)
        assertTrue(legacyRes is FeatureInstallResult.Installed && legacyRes.complete && legacyRes.hookCount == 1)
        assertEquals(listOf(PlayerToolbarElement.LISTEN.capabilityId to FeatureInstallResult.Installed(1, complete = true)), coveragesLegacy)
    }

    @Test
    fun `settings catalog, navigation descriptors, and diagnostics leaves stay aligned`() {
        val enabledSpec = requireNotNull(SettingsCatalog.byId[SettingsCatalog.ID_PLAYER_TOOLBAR_ELEMENTS_ENABLED])
        val hiddenSpec = requireNotNull(SettingsCatalog.byId[SettingsCatalog.ID_PLAYER_TOOLBAR_ELEMENTS_HIDDEN])
        assertEquals(FeaturePreferences.PLAYER_TOOLBAR_ELEMENTS_ENABLED, enabledSpec.storageKey)
        assertEquals(FeaturePreferences.PLAYER_TOOLBAR_ELEMENTS_HIDDEN, hiddenSpec.storageKey)
        assertEquals(SettingValue.Bool(false), enabledSpec.defaultValue)
        assertEquals(SettingValue.Text(""), hiddenSpec.defaultValue)
        assertEquals(98, enabledSpec.introducedCatalogVersion)
        assertEquals(98, hiddenSpec.introducedCatalogVersion)
        assertTrue(ImportEffect.RESTART_BILIBILI in enabledSpec.effects)
        assertTrue(ImportEffect.RESTART_BILIBILI in hiddenSpec.effects)

        assertTrue(
            SettingsUiCatalog.descriptors().any {
                it.id == SettingsCatalog.ID_PLAYER_TOOLBAR_ELEMENTS_ENABLED &&
                    it.page == 1 &&
                    it.section == "PURIFICATION_ADVANCED"
            }
        )
        assertTrue(
            SettingsActionCatalog.descriptors().any {
                it.id == SettingsCatalog.ID_PLAYER_TOOLBAR_ELEMENTS_HIDDEN &&
                    it.page == 1 &&
                    it.section == "PURIFICATION_ADVANCED"
            }
        )

        val descriptor = requireNotNull(
            DiagnosticFeatureRegistry.descriptorOrNull(PlayerToolbarElementsFeatureInstaller.ID)
        )
        assertEquals(DiagnosticFeatureCategory.PLAYER_AND_DETAIL, descriptor.category)
        assertTrue(descriptor.runtimeEvidenceExpected)
        assertTrue(PlayerToolbarElementsFeatureInstaller.ID in DiagnosticCapabilityCatalog.splitParents)

        val added = DiagnosticCapabilityCatalog.definitions.filter {
            it.parentId == PlayerToolbarElementsFeatureInstaller.ID && it.introducedCatalogVersion == 54
        }
        assertEquals(
            PlayerToolbarElement.entries.map { it.capabilityId }.toSet(),
            added.map { it.id }.toSet()
        )
        added.forEach { leaf ->
            assertEquals(
                setOf(
                    SettingsCatalog.ID_PLAYER_TOOLBAR_ELEMENTS_ENABLED,
                    SettingsCatalog.ID_PLAYER_TOOLBAR_ELEMENTS_HIDDEN
                ),
                leaf.settingIds
            )
            assertEquals(2, DiagnosticCapabilityCatalog.runtimeSupport(leaf.id))
            assertNotNull(DiagnosticFeatureRegistry.titleResId(leaf.id))
            assertFalse(leaf.id in DiagnosticCapabilityCatalog.splitParents)
        }
    }
}
