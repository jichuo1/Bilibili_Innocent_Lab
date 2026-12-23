// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin

import com.Bilibili_Innocent_Lab.xposedmodule.hook.config.LiveDanmakuRules
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.DanmakuPurifyFeatureInstaller
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.freecopy.FreeCopyRuntimeConfig
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability.HostCapabilityCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.catalog.CoreFeatureConflictCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.conflict.FeatureSuppressionRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.conflict.PluginConflictArbitrator
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.InMemoryBootLedgerStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginBootLedger
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.TierCPluginRuntime
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginGrantStore
import com.bilab.plugin.api.model.ConflictResolutionMode
import com.bilab.plugin.api.model.HostAppInfo
import com.bilab.plugin.api.model.OnDemandPermissionRequest
import com.bilab.plugin.api.model.PermissionApplyTiming
import com.bilab.plugin.api.model.PermissionRequestOutcome
import com.bilab.plugin.api.model.PluginCapabilityAccessMode
import com.bilab.plugin.api.model.PluginManifest
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginSettingExportPolicy
import com.bilab.plugin.api.model.PluginSettingField
import com.bilab.plugin.api.model.PluginSettingSchema
import com.bilab.plugin.api.model.PluginTier
import com.bilab.plugin.api.spi.BilPlugin
import com.bilab.plugin.api.spi.PluginHostContext
import com.bilab.plugin.api.spi.PluginSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicBoolean

class PluginWave7ConflictAndPermissionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun hotGatePilotsSuppressHostFeaturesAndAutoReleaseOnTierCUnloadOrRevoke() {
        val registry = FeatureSuppressionRegistry()
        val grantStore = PluginGrantStore(tempFolder.newFolder("grants-w7"), enforcePosixPermissions = false)
        val pkgHash = "b".repeat(64)
        val signerHash = "c".repeat(64)
        val pluginId = "com.bilab.plugin.hotpilot"

        grantStore.recordGrant(
            pluginId = pluginId,
            versionCode = 1,
            packageSha256 = pkgHash,
            tier = PluginTier.SIGNED_CODE,
            verifiedSignerSha256 = signerHash,
            permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK)
        )

        val arbitrator = PluginConflictArbitrator(
            suppressionRegistry = registry,
            grantStore = grantStore,
            clockMillis = { 123456L }
        )

        val prevChecker = FreeCopyRuntimeConfig.coreSuppressionChecker
        val prevCommentOn = FreeCopyRuntimeConfig.runtimeCommentFreeCopyEnabled
        val prevDescOn = FreeCopyRuntimeConfig.runtimeDescriptionFreeCopyEnabled
        try {
            FreeCopyRuntimeConfig.runtimeCommentFreeCopyEnabled = true
            FreeCopyRuntimeConfig.runtimeDescriptionFreeCopyEnabled = true
            FreeCopyRuntimeConfig.coreSuppressionChecker = registry::isSuppressed

            val danmakuInstaller = DanmakuPurifyFeatureInstaller(
                weightFilterEnabled = true,
                minimumWeight = 3,
                removeVipColorful = true,
                isMainThread = { false },
                liveRules = { LiveDanmakuRules(minimum = 3, colorful = true) },
                coreSuppressionChecker = registry::isSuppressed
            )

            assertTrue(FreeCopyRuntimeConfig.isCommentFreeCopyActive())
            assertTrue(FreeCopyRuntimeConfig.isDescriptionFreeCopyActive())
            assertTrue(danmakuInstaller.effectiveLiveRules().colorful)

            val response = arbitrator.arbitrate(
                request = OnDemandPermissionRequest(
                    pluginId = pluginId,
                    capabilityId = "host.wire.grpc",
                    accessMode = PluginCapabilityAccessMode.WRITE,
                    reason = "take_over_hot_pilots",
                    takeOverCoreFeatureIds = setOf(
                        "free_copy.comment",
                        "free_copy.description",
                        "danmaku.vip_gradient_purify"
                    )
                ),
                declaredPermissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK),
                declaredCapabilities = setOf("host.wire.grpc")
            )

            assertEquals(PermissionRequestOutcome.GRANTED_HOT, response.outcome)
            assertEquals(PermissionApplyTiming.IMMEDIATE, response.applyTiming)
            assertEquals(ConflictResolutionMode.PLUGIN_TAKES_OVER_HOT, response.conflictMode)
            assertEquals(
                setOf("free_copy.comment", "free_copy.description", "danmaku.vip_gradient_purify"),
                response.suppressedFeatureIds
            )
            assertTrue(response.restartRequiredFeatureIds.isEmpty())

            assertFalse(FreeCopyRuntimeConfig.isCommentFreeCopyActive())
            assertFalse(FreeCopyRuntimeConfig.isDescriptionFreeCopyActive())
            assertFalse(danmakuInstaller.effectiveLiveRules().colorful)

            val runtime = TierCPluginRuntime(
                bootLedger = PluginBootLedger(InMemoryBootLedgerStore()),
                suppressionRegistry = registry,
                classLoaderFactory = { manifest, _, parent -> IsolatedWave7Loader(manifest.entryClass!!, parent) }
            )
            val manifest = PluginManifest(
                id = pluginId,
                versionCode = 1,
                versionName = "1.0.0",
                displayName = "Hot Pilot",
                tier = PluginTier.SIGNED_CODE,
                minHostVersionCode = 9000000L,
                maxHostVersionCode = 9999999L,
                permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK),
                entryClass = Wave7PilotPlugin::class.java.name
            )
            assertNotNull(
                runtime.activateManifest(
                    manifest = manifest,
                    hostAppInfo = HostAppInfo("tv.danmaku.bili", 9_210_000L, "9.21.0", "tv.danmaku.bili", "arm64-v8a")
                )
            )

            assertTrue(runtime.unload(pluginId))
            assertFalse(registry.isSuppressed("free_copy.comment"))
            assertFalse(registry.isSuppressed("free_copy.description"))
            assertFalse(registry.isSuppressed("danmaku.vip_gradient_purify"))
            assertTrue(FreeCopyRuntimeConfig.isCommentFreeCopyActive())
            assertTrue(FreeCopyRuntimeConfig.isDescriptionFreeCopyActive())
            assertTrue(danmakuInstaller.effectiveLiveRules().colorful)

            // Re-acquire and verify revokeActivePlugin also releases leases even without active record
            assertNotNull(registry.suppress("free_copy.comment", pluginId))
            assertTrue(registry.isSuppressed("free_copy.comment"))
            runtime.revokeActivePlugin(pluginId)
            assertFalse(registry.isSuppressed("free_copy.comment"))
        } finally {
            FreeCopyRuntimeConfig.coreSuppressionChecker = prevChecker
            FreeCopyRuntimeConfig.runtimeCommentFreeCopyEnabled = prevCommentOn
            FreeCopyRuntimeConfig.runtimeDescriptionFreeCopyEnabled = prevDescOn
        }
    }

    @Test
    fun coldOnlyForbiddenUnmappedAndL3CapabilitiesArbitrateFailClosed() {
        val registry = FeatureSuppressionRegistry()
        val arbitrator = PluginConflictArbitrator(suppressionRegistry = registry)
        val pluginId = "com.bilab.plugin.arb"

        // 1. FORBIDDEN feature cannot be suppressed directly or via arbitrator
        assertNull(registry.suppress(CoreFeatureConflictCatalog.forbiddenIds().first(), pluginId))
        val forbiddenId = CoreFeatureConflictCatalog.forbiddenIds().first()
        val forbiddenResp = arbitrator.arbitrate(
            request = OnDemandPermissionRequest(
                pluginId = pluginId,
                capabilityId = "host.comment.observe",
                accessMode = PluginCapabilityAccessMode.OBSERVE,
                takeOverCoreFeatureIds = setOf(forbiddenId)
            )
        )
        assertEquals(PermissionRequestOutcome.FORBIDDEN, forbiddenResp.outcome)
        assertEquals(ConflictResolutionMode.DENIED_CORE_IMMUTABLE, forbiddenResp.conflictMode)
        assertFalse(registry.isSuppressed(forbiddenId))

        // 2. Unmapped unknown core feature must also fail closed as FORBIDDEN
        val unknownResp = arbitrator.arbitrate(
            request = OnDemandPermissionRequest(
                pluginId = pluginId,
                capabilityId = "host.comment.observe",
                takeOverCoreFeatureIds = setOf("unknown.core.feature")
            )
        )
        assertEquals(PermissionRequestOutcome.FORBIDDEN, unknownResp.outcome)

        // 3. COLD_ONLY feature forces RESTART_REQUIRED without hot suppression
        val coldOnlySpec = CoreFeatureConflictCatalog.allSpecs().first {
            it.featureId !in CoreFeatureConflictCatalog.hotGatePilotIds() &&
                !CoreFeatureConflictCatalog.isForbidden(it.featureId)
        }
        val coldResp = arbitrator.arbitrate(
            request = OnDemandPermissionRequest(
                pluginId = pluginId,
                capabilityId = "host.comment.observe",
                takeOverCoreFeatureIds = setOf(coldOnlySpec.featureId)
            )
        )
        assertEquals(PermissionRequestOutcome.GRANTED_RESTART_REQUIRED, coldResp.outcome)
        assertEquals(PermissionApplyTiming.RESTART_REQUIRED, coldResp.applyTiming)
        assertEquals(ConflictResolutionMode.RESTART_REQUIRED, coldResp.conflictMode)
        assertTrue(coldOnlySpec.featureId in coldResp.restartRequiredFeatureIds)
        assertTrue(coldResp.suppressedFeatureIds.isEmpty())

        // 4. L3 native capability cannot be hot-granted (forces RESTART_REQUIRED)
        val l3Resp = arbitrator.arbitrate(
            request = OnDemandPermissionRequest(
                pluginId = pluginId,
                capabilityId = "host.media.audio_ort",
                accessMode = PluginCapabilityAccessMode.WRITE
            )
        )
        assertEquals(PermissionRequestOutcome.GRANTED_RESTART_REQUIRED, l3Resp.outcome)
        assertEquals(PermissionApplyTiming.RESTART_REQUIRED, l3Resp.applyTiming)

        // 5. Verify host.wire.grpc writeEnabledInCurrentWave and settings exportPolicy/schemaVersion
        assertEquals(true, HostCapabilityCatalog.spec("host.wire.grpc")?.writeEnabledInCurrentWave)
        val schema = PluginSettingSchema(
            pluginId = pluginId,
            schemaVersion = 2,
            fields = listOf(
                PluginSettingField.TextField(
                    key = "plg.$pluginId.secret",
                    title = "Secret",
                    exportPolicy = PluginSettingExportPolicy.EXPORT_NEVER
                )
            )
        )
        assertTrue(schema.validate().isEmpty())
    }

    private class IsolatedWave7Loader(
        private val targetClassName: String,
        parent: ClassLoader
    ) : ClassLoader(parent) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            val simpleName = SimpleWave7Session::class.java.name
            if (name == targetClassName ||
                name.startsWith("$targetClassName$") ||
                name == simpleName ||
                name.startsWith("$simpleName$")
            ) {
                findLoadedClass(name)?.let { return it }
                val res = name.replace('.', '/') + ".class"
                val bytes = requireNotNull(
                    PluginWave7ConflictAndPermissionTest::class.java.classLoader?.getResourceAsStream(res)
                ).use { it.readBytes() }
                return defineClass(name, bytes, 0, bytes.size).also {
                    if (resolve) resolveClass(it)
                }
            }
            return super.loadClass(name, resolve)
        }
    }
}

internal class Wave7PilotPlugin : BilPlugin {
    override val manifest: PluginManifest = PluginManifest(
        id = "com.bilab.plugin.hotpilot",
        versionCode = 1,
        versionName = "1.0.0",
        displayName = "Hot Pilot",
        tier = PluginTier.SIGNED_CODE,
        permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK),
        entryClass = Wave7PilotPlugin::class.java.name
    )

    override fun onLoad(host: PluginHostContext): PluginSession = SimpleWave7Session(manifest.id)
}

private class SimpleWave7Session(override val pluginId: String) : PluginSession {
    private val active = AtomicBoolean(true)
    override val isActive: Boolean get() = active.get()
    override fun close() {
        active.set(false)
    }
}
