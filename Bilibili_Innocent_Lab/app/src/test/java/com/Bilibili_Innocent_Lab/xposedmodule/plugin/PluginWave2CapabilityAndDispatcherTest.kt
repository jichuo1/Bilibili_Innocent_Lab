// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptAssistGate.Attempt
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptCoverage
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptPlan
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.AdaptPlanner
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.PointFamily
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.SyncLocatorRun
import com.Bilibili_Innocent_Lab.xposedmodule.hook.config.SnapshotHookConfigSource
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability.FamilyReadiness
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability.HostHookPointCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability.HostPointSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability.PluginPreflight
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability.PluginPreflightCandidate
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.HookSubscriberKind
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.HookSubscriptionRequest
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.PhysicalHookFrame
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.PhysicalHookHandle
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.PhysicalHookInstaller
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.SharedHookDispatcher
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.SharedHookSubscribeResult
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginHookBridge
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.SandboxedPluginHookRegistrar
import com.bilab.plugin.api.model.CapabilityVersionRange
import com.bilab.plugin.api.model.PluginCapabilityAccessMode
import com.bilab.plugin.api.model.PluginCapabilityFailureReason
import com.bilab.plugin.api.model.PluginCapabilityRequirement
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginProcessScope
import com.bilab.plugin.api.model.PluginQuarantineReason
import com.bilab.plugin.api.model.PluginTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Executable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class PluginWave2CapabilityAndDispatcherTest {

    @Suppress("unused")
    private class DispatcherSampleTarget {
        fun handleItem(label: String): String = "orig:$label"
        fun observeMine(id: Int): Int = id
    }

    @Test
    fun twoPluginsRequestingSameFamilyLocateOnceAndNeverEnableCoreFlag() {
        val coreConfig = SnapshotHookConfigSource(emptyMap(), revision = 42L)
        val corePlan = AdaptPlanner.build(coreConfig)
        assertFalse(corePlan.needs(PointFamily.VIDEO_RELATE))

        val candidates = listOf(
            PluginPreflightCandidate(
                pluginId = "com.example.relate1",
                versionCode = 1,
                packageSha256 = "a".repeat(64),
                tier = PluginTier.SIGNED_CODE,
                enabled = true,
                grantedPermissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK),
                requires = listOf(
                    PluginCapabilityRequirement(
                        capabilityId = "host.detail.relate.observe",
                        versionRange = CapabilityVersionRange(1, 1),
                        accessMode = PluginCapabilityAccessMode.OBSERVE
                    )
                )
            ),
            PluginPreflightCandidate(
                pluginId = "com.example.relate2",
                versionCode = 1,
                packageSha256 = "b".repeat(64),
                tier = PluginTier.SIGNED_CODE,
                enabled = true,
                grantedPermissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK),
                requires = listOf(
                    PluginCapabilityRequirement(
                        capabilityId = "host.detail.relate.observe",
                        versionRange = CapabilityVersionRange(1, 1),
                        accessMode = PluginCapabilityAccessMode.OBSERVE
                    )
                )
            )
        )

        val preflight = PluginPreflight.evaluate(
            candidates = candidates,
            processScope = PluginProcessScope.MAIN,
            coreConfigRevision = coreConfig.revision,
            pluginIndexDigest = "digest-v1"
        )
        assertEquals(
            setOf("plugin:com.example.relate1:host.detail.relate.observe", "plugin:com.example.relate2:host.detail.relate.observe"),
            preflight.demand.familyRequests[PointFamily.VIDEO_RELATE]?.toSet()
        )
        assertTrue(preflight.demand.requestRevision.length == 64)

        val mergedPlan = AdaptPlanner.buildWithDemand(coreConfig, preflight.demand.familyRequests)
        assertTrue(mergedPlan.needs(PointFamily.VIDEO_RELATE))
        assertEquals(
            setOf(
                "plugin:com.example.relate1:host.detail.relate.observe",
                "plugin:com.example.relate2:host.detail.relate.observe"
            ),
            mergedPlan.requestedBy(PointFamily.VIDEO_RELATE).toSet()
        )
        assertFalse(coreConfig.getBoolean("video_relate_filter_enabled", false))

        val locateInvocations = AtomicInteger(0)
        val syncRun = SyncLocatorRun(mergedPlan)
        val result = syncRun.locate(PointFamily.VIDEO_RELATE) {
            locateInvocations.incrementAndGet()
            "located-relate-point"
        }
        assertEquals("located-relate-point", result)
        assertEquals(1, locateInvocations.get())
    }

    @Test
    fun mineComponentsClosureIncludesMineEntryInPlanWithoutIssuingMineEntryPoints() {
        val coreConfig = SnapshotHookConfigSource(emptyMap(), revision = 1L)
        val preflight = PluginPreflight.evaluate(
            candidates = listOf(
                PluginPreflightCandidate(
                    pluginId = "com.example.mineobserver",
                    versionCode = 1,
                    packageSha256 = "c".repeat(64),
                    tier = PluginTier.SIGNED_CODE,
                    enabled = true,
                    grantedPermissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK),
                    requires = listOf(PluginCapabilityRequirement("host.mine.components.observe"))
                )
            ),
            coreConfigRevision = coreConfig.revision
        )
        assertTrue(PointFamily.MINE_COMPONENTS in preflight.demand.closureFamilies)
        assertTrue(PointFamily.MINE_ENTRY in preflight.demand.closureFamilies)

        val mergedPlan = preflight.demand.applyToPlan(AdaptPlanner.build(coreConfig))
        assertTrue(mergedPlan.needs(PointFamily.MINE_ENTRY))
        assertTrue(mergedPlan.needs(PointFamily.MINE_COMPONENTS))

        val mineMethod = DispatcherSampleTarget::class.java.getDeclaredMethod("observeMine", Int::class.javaPrimitiveType)
        val snapshot = HostPointSnapshot(
            explicitReadiness = mapOf(
                PointFamily.MINE_COMPONENTS to FamilyReadiness.READY,
                PointFamily.MINE_ENTRY to FamilyReadiness.READY
            ),
            resolvedMembers = mapOf(
                "mine.components.item" to mineMethod,
                "mine.entry.anchor" to mineMethod
            )
        )
        val registrar = SandboxedPluginHookRegistrar("com.example.mineobserver", PluginHookBridge.NO_OP)
        try {
            val allowedRef = snapshot.issueOpaqueMemberRef(registrar, "host.mine.components.observe", "mine.components.item")
            assertNotNull(allowedRef)
            val leakedEntryRef = snapshot.issueOpaqueMemberRef(registrar, "host.mine.components.observe", "mine.entry.anchor")
            assertNull("MINE_ENTRY anchor must never be issued to MINE_COMPONENTS capability", leakedEntryRef)
            assertThrows(SecurityException::class.java) {
                HostHookPointCatalog.requireExportable("mine.entry.anchor")
            }
        } finally {
            registrar.close()
        }
    }

    @Test
    fun unknownCapabilityFailsClosedAndExcludedPluginsNeverEnterDemand() {
        val candidates = listOf(
            PluginPreflightCandidate(
                pluginId = "com.example.unknownreq",
                versionCode = 1,
                packageSha256 = "1".repeat(64),
                tier = PluginTier.SIGNED_CODE,
                enabled = true,
                grantedPermissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK),
                requires = listOf(
                    PluginCapabilityRequirement("host.home.banner.observe"),
                    PluginCapabilityRequirement("host.unknown.secret", optional = false)
                )
            ),
            PluginPreflightCandidate(
                pluginId = "com.example.disabled",
                versionCode = 1,
                packageSha256 = "2".repeat(64),
                tier = PluginTier.SIGNED_CODE,
                enabled = false,
                grantedPermissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK),
                requires = listOf(PluginCapabilityRequirement("host.home.tabs.observe"))
            ),
            PluginPreflightCandidate(
                pluginId = "com.example.quarantined",
                versionCode = 1,
                packageSha256 = "3".repeat(64),
                tier = PluginTier.SIGNED_CODE,
                enabled = true,
                quarantineReason = PluginQuarantineReason.BOOT_CRASH_LOOP,
                grantedPermissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK),
                requires = listOf(PluginCapabilityRequirement("host.home.story_feed.observe"))
            ),
            PluginPreflightCandidate(
                pluginId = "com.example.incompatible",
                versionCode = 1,
                packageSha256 = "4".repeat(64),
                tier = PluginTier.SIGNED_CODE,
                enabled = true,
                hostVersionCompatible = false,
                grantedPermissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK),
                requires = listOf(PluginCapabilityRequirement("host.splash.ads.observe"))
            )
        )

        val result = PluginPreflight.evaluate(candidates)
        assertEquals(PluginCapabilityFailureReason.HOST_POINT_MISSING, result.rejectedPlugins["com.example.unknownreq"])
        assertEquals(PluginCapabilityFailureReason.DISABLED, result.rejectedPlugins["com.example.disabled"])
        assertEquals(PluginCapabilityFailureReason.QUARANTINED, result.rejectedPlugins["com.example.quarantined"])
        assertEquals(PluginCapabilityFailureReason.API_INCOMPATIBLE, result.rejectedPlugins["com.example.incompatible"])
        assertTrue(result.demand.familyRequests.isEmpty())
    }

    @Test
    fun hostPointSnapshotEnforcesCoverageProofAndReadinessStates() {
        val baseWithLegacyBanner = VersionAdapter.AdaptResult(
            biliVersionCode = 9210000,
            ts = 1L,
            commentLow = null, commentHigh = null, mineEntry = null,
            pause = VersionAdapter.PausePoints(emptyList(), null, null, null),
            banner = VersionAdapter.BannerPoint("com.Banner", emptyList()),
            homeTopBar = null, mineVip = null, blockUpdate = null,
            dynamicTabs = null, fullNumbers = null, playerPortrait = null,
            playerInteractiveOverlays = null, pgcAutoActivityPopup = null, playerStatusBar = null,
            homeRecommendFeed = null, videoRelate = null, homeTabs = null, homeComponents = null,
            mineComponents = null, mineAccountMine = null, storyFeed = null, bottomBar = null,
            playerQuality = null, teenagersMode = null, commentPurify = null, commentFilter = null,
            commentTopology = null, commentSection = null, splashAds = null,
            hostFingerprint = "fp",
            protocolFingerprint = "proto",
            diagnostics = emptyList(),
            coverage = null
        )

        // Coverage == null: legacy non-null field MUST NOT be considered ready
        val noCoverageSnapshot = HostPointSnapshot(adaptResult = baseWithLegacyBanner)
        assertEquals(FamilyReadiness.NOT_REQUESTED, noCoverageSnapshot.readinessOf(PointFamily.BANNER))
        val restartCheck = noCoverageSnapshot.evaluateCapabilityReadiness("host.home.banner.observe")
        assertFalse(restartCheck.ready)
        assertEquals(PluginCapabilityFailureReason.RESTART_REQUIRED, restartCheck.failureReason)

        // Attempt.NOT_REQUESTED in coverage must still stay NOT_REQUESTED
        val prunedSnapshot = HostPointSnapshot(
            adaptResult = baseWithLegacyBanner.copy(
                coverage = AdaptCoverage(mapOf(PointFamily.BANNER to Attempt.NOT_REQUESTED))
            )
        )
        assertEquals(FamilyReadiness.NOT_REQUESTED, prunedSnapshot.readinessOf(PointFamily.BANNER))

        // CONCLUSIVE_MISSING and RETRYABLE stay distinct and not ready
        val missingSnapshot = HostPointSnapshot(
            adaptResult = baseWithLegacyBanner.copy(
                banner = null,
                coverage = AdaptCoverage(
                    mapOf(
                        PointFamily.BANNER to Attempt.CONCLUSIVE_MISSING,
                        PointFamily.HOME_TABS to Attempt.RETRYABLE
                    )
                )
            )
        )
        assertEquals(FamilyReadiness.CONCLUSIVE_MISSING, missingSnapshot.readinessOf(PointFamily.BANNER))
        assertEquals(FamilyReadiness.RETRYABLE, missingSnapshot.readinessOf(PointFamily.HOME_TABS))
        assertEquals(
            PluginCapabilityFailureReason.HOST_POINT_MISSING,
            missingSnapshot.evaluateCapabilityReadiness("host.home.banner.observe").failureReason
        )

        // Attempt.FOUND with present point -> READY
        val readySnapshot = HostPointSnapshot(
            adaptResult = baseWithLegacyBanner.copy(
                coverage = AdaptCoverage(mapOf(PointFamily.BANNER to Attempt.FOUND))
            )
        )
        assertEquals(FamilyReadiness.READY, readySnapshot.readinessOf(PointFamily.BANNER))
        val readyEval = readySnapshot.evaluateCapabilityReadiness("host.home.banner.observe")
        assertTrue(readyEval.ready)
        assertNull(readyEval.failureReason)
    }

    @Test
    fun sharedHookDispatcherMultiplexesSinglePhysicalHookArbitratesWritersAndIsolatesFaults() {
        val physicalInstallCount = AtomicInteger(0)
        val physicalUnhookCount = AtomicInteger(0)
        var installedBefore: ((PhysicalHookFrame) -> Unit)? = null
        var installedAfter: ((PhysicalHookFrame) -> Unit)? = null

        val installer = PhysicalHookInstaller { _, onBefore, onAfter ->
            physicalInstallCount.incrementAndGet()
            installedBefore = onBefore
            installedAfter = onAfter
            object : PhysicalHookHandle {
                override fun unhook() {
                    physicalUnhookCount.incrementAndGet()
                }
            }
        }
        val dispatcher = SharedHookDispatcher(installer)
        val targetMethod: Executable =
            DispatcherSampleTarget::class.java.getDeclaredMethod("handleItem", String::class.java)

        val coreObservedArgs = mutableListOf<String>()
        val coreHandle = (dispatcher.subscribe(
            HookSubscriptionRequest(
                subscriptionId = "core.feed",
                ownerId = "core",
                kind = HookSubscriberKind.CORE_FEATURE,
                pointId = "feed.recommend.card",
                member = targetMethod,
                accessMode = PluginCapabilityAccessMode.OBSERVE,
                onBefore = { ctx -> coreObservedArgs += ctx.argOrNull(0).toString() }
            )
        ) as SharedHookSubscribeResult.Subscribed).handle

        val observerPluginHandle = (dispatcher.subscribe(
            HookSubscriptionRequest(
                subscriptionId = "plugin.obs1",
                ownerId = "obs1",
                kind = HookSubscriberKind.PLUGIN,
                pointId = "feed.recommend.card",
                member = targetMethod,
                accessMode = PluginCapabilityAccessMode.OBSERVE,
                priority = 100,
                onBefore = { ctx ->
                    ctx.setArg(0, "observer-hijack-arg")
                    ctx.setResult("observer-hijack-result")
                }
            )
        ) as SharedHookSubscribeResult.Subscribed).handle

        val faultReported = AtomicBoolean(false)
        var healthyPluginCalls = 0
        val faultyPluginHandle = (dispatcher.subscribe(
            HookSubscriptionRequest(
                subscriptionId = "plugin.faulty",
                ownerId = "faulty",
                kind = HookSubscriberKind.PLUGIN,
                pointId = "feed.recommend.card",
                member = targetMethod,
                accessMode = PluginCapabilityAccessMode.OBSERVE,
                onFault = { faultReported.set(true) },
                onBefore = { throw IllegalStateException("plugin crash") }
            )
        ) as SharedHookSubscribeResult.Subscribed).handle

        val healthyPluginHandle = (dispatcher.subscribe(
            HookSubscriptionRequest(
                subscriptionId = "plugin.healthy",
                ownerId = "healthy",
                kind = HookSubscriberKind.PLUGIN,
                pointId = "feed.recommend.card",
                member = targetMethod,
                accessMode = PluginCapabilityAccessMode.OBSERVE,
                onBefore = { healthyPluginCalls++ }
            )
        ) as SharedHookSubscribeResult.Subscribed).handle

        assertEquals(1, physicalInstallCount.get())
        assertEquals(1, dispatcher.physicalHookCount())
        assertEquals(4, dispatcher.subscriberCount(targetMethod))

        val frame1 = FakePhysicalFrame(args = arrayOf("clean-input"))
        installedBefore!!.invoke(frame1)
        installedAfter!!.invoke(frame1)

        assertTrue(faultReported.get())
        assertEquals("clean-input", frame1.args[0])
        assertFalse(frame1.hasResult())
        assertEquals(listOf("clean-input"), coreObservedArgs)
        assertEquals(1, healthyPluginCalls)
        assertFalse("Faulting plugin must be auto-unsubscribed", faultyPluginHandle.isActive)
        assertEquals(3, dispatcher.subscriberCount(targetMethod))

        // Competing single writers reject with POINT_BUSY
        val writer1 = (dispatcher.subscribe(
            HookSubscriptionRequest(
                subscriptionId = "writer.single1",
                ownerId = "w1",
                kind = HookSubscriberKind.PLUGIN,
                pointId = "danmaku.batch.filter",
                member = targetMethod,
                accessMode = PluginCapabilityAccessMode.WRITE,
                allowOrderedWriteChain = false
            )
        ) as SharedHookSubscribeResult.Subscribed).handle
        val busy = dispatcher.subscribe(
            HookSubscriptionRequest(
                subscriptionId = "writer.single2",
                ownerId = "w2",
                kind = HookSubscriberKind.PLUGIN,
                pointId = "danmaku.batch.filter",
                member = targetMethod,
                accessMode = PluginCapabilityAccessMode.WRITE,
                allowOrderedWriteChain = false
            )
        )
        assertTrue(busy is SharedHookSubscribeResult.Rejected)
        assertEquals(
            PluginCapabilityFailureReason.POINT_BUSY,
            (busy as SharedHookSubscribeResult.Rejected).reason
        )
        writer1.close()

        // Ordered chained writers execute deterministically by descending priority
        val writeOrder = mutableListOf<String>()
        val chainHigh = (dispatcher.subscribe(
            HookSubscriptionRequest(
                subscriptionId = "writer.chain.high",
                ownerId = "chainHigh",
                kind = HookSubscriberKind.PLUGIN,
                pointId = "danmaku.batch.filter",
                member = targetMethod,
                accessMode = PluginCapabilityAccessMode.WRITE,
                priority = 20,
                allowOrderedWriteChain = true,
                onBefore = { ctx ->
                    writeOrder += "high"
                    ctx.setArg(0, "step1")
                }
            )
        ) as SharedHookSubscribeResult.Subscribed).handle
        val chainLow = (dispatcher.subscribe(
            HookSubscriptionRequest(
                subscriptionId = "writer.chain.low",
                ownerId = "chainLow",
                kind = HookSubscriberKind.PLUGIN,
                pointId = "danmaku.batch.filter",
                member = targetMethod,
                accessMode = PluginCapabilityAccessMode.WRITE,
                priority = 10,
                allowOrderedWriteChain = true,
                onBefore = { ctx ->
                    writeOrder += "low"
                    ctx.setResult("final:${ctx.argOrNull(0)}")
                }
            )
        ) as SharedHookSubscribeResult.Subscribed).handle

        val frame2 = FakePhysicalFrame(args = arrayOf("raw"))
        installedBefore!!.invoke(frame2)
        assertEquals(listOf("high", "low"), writeOrder)
        assertEquals("final:step1", frame2.resultOrNull())
        assertEquals(1, physicalInstallCount.get())

        coreHandle.close()
        observerPluginHandle.close()
        healthyPluginHandle.close()
        chainHigh.close()
        chainLow.close()
        assertEquals(0, dispatcher.physicalHookCount())
        assertEquals(1, physicalUnhookCount.get())
    }

    @Test
    fun closingCapabilityLeaseImmediatelyUnhooksSharedDispatcherAndBlocksFurtherRegistration() {
        val physicalInstallCount = AtomicInteger(0)
        val physicalUnhookCount = AtomicInteger(0)
        var installedBefore: ((PhysicalHookFrame) -> Unit)? = null
        val dispatcher = SharedHookDispatcher { _, onBefore, _ ->
            physicalInstallCount.incrementAndGet()
            installedBefore = onBefore
            object : com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.PhysicalHookHandle {
                override fun unhook() {
                    physicalUnhookCount.incrementAndGet()
                }
            }
        }
        val handleMethod = DispatcherSampleTarget::class.java.getDeclaredMethod("handleItem", String::class.java)
        val observeMethod = DispatcherSampleTarget::class.java.getDeclaredMethod("observeMine", Int::class.javaPrimitiveType)
        val snapshot = HostPointSnapshot(
            explicitReadiness = mapOf(PointFamily.VIDEO_RELATE to FamilyReadiness.READY),
            resolvedMembers = mapOf(
                "danmaku.batch.filter" to handleMethod,
                "detail.relate.item" to observeMethod
            )
        )
        val published = AtomicReference(HostPointSnapshot())
        val runtime = com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.TierCPluginRuntime(
            bootLedger = com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginBootLedger(
                com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.InMemoryBootLedgerStore()
            ),
            sharedHookDispatcher = dispatcher,
            hostPointSnapshots = published,
            classLoaderFactory = { manifest, _, parent -> Wave2IsolatedLoader(manifest.entryClass!!, parent) }
        )
        val manifest = com.bilab.plugin.api.model.PluginManifest(
            id = "com.bilab.wave2.lease",
            versionCode = 1,
            versionName = "1.0.0",
            displayName = "Wave2 Lease",
            tier = PluginTier.SIGNED_CODE,
            minHostVersionCode = 9_000_000L,
            maxHostVersionCode = 9_999_999L,
            permissions = setOf(PluginPermission.L1_CONTENT_FILTER, PluginPermission.L2_ADAPT_AND_HOOK),
            entryClass = Wave2LeasePlugin::class.java.name,
            requires = listOf(
                PluginCapabilityRequirement("host.danmaku.batch", accessMode = PluginCapabilityAccessMode.WRITE),
                PluginCapabilityRequirement("host.detail.relate.observe", accessMode = PluginCapabilityAccessMode.OBSERVE)
            )
        )
        val loaded = runtime.activateManifest(
            manifest = manifest,
            hostAppInfo = com.bilab.plugin.api.model.HostAppInfo(
                "tv.danmaku.bili",
                9_210_000L,
                "9.21.0",
                "tv.danmaku.bili",
                "arm64-v8a"
            ),
            hookBridge = com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginHookBridge.fromSharedDispatcher(dispatcher)
        )
        assertNotNull(loaded)
        val registrar = loaded!!.hostContext.hookRegistrar!!

        val client = loaded.hostContext.capabilityClient
        assertTrue(client.prepare("host.detail.relate.observe") is com.bilab.plugin.api.model.CapabilityPrepareResult.Failed)
        published.set(snapshot)
        assertTrue(client.prepare("host.detail.relate.observe") is com.bilab.plugin.api.model.CapabilityPrepareResult.Ready)

        val writeAcquire = loaded.hostContext.capabilityClient.acquire(
            "host.danmaku.batch",
            PluginCapabilityAccessMode.WRITE
        ) as com.bilab.plugin.api.model.CapabilityAcquireResult.Acquired
        val writeRef = writeAcquire.handle.resolvedPoint("danmaku.batch.filter")!!
        val activeHook = registrar.register(
            "h1",
            writeRef,
            object : com.bilab.plugin.api.spi.PluginHookCallback {
                override fun before(context: com.bilab.plugin.api.spi.HookCallbackContext) {
                    context.setResult("plugin:" + context.argOrNull(0))
                }
            }
        )
        assertTrue(activeHook.isActive)
        assertEquals(1, physicalInstallCount.get())
        val frame = FakePhysicalFrame(arrayOf("dm"))
        installedBefore!!.invoke(frame)
        assertEquals("plugin:dm", frame.resultOrNull())

        writeAcquire.handle.close()
        assertFalse(activeHook.isActive)
        assertEquals(1, physicalUnhookCount.get())
        assertEquals(0, dispatcher.physicalHookCount())

        val secondWriter = dispatcher.subscribe(
            com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.HookSubscriptionRequest(
                subscriptionId = "writer2",
                ownerId = "other.plugin",
                kind = com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.HookSubscriberKind.PLUGIN,
                pointId = "danmaku.batch.filter",
                member = handleMethod,
                accessMode = PluginCapabilityAccessMode.WRITE
            )
        ) as com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.SharedHookSubscribeResult.Subscribed
        secondWriter.handle.close()
        assertEquals(2, physicalInstallCount.get())

        val closedLeaseHook = registrar.register(
            "h2",
            writeRef,
            object : com.bilab.plugin.api.spi.PluginHookCallback {}
        )
        assertFalse(closedLeaseHook.isActive)
        assertEquals(2, physicalInstallCount.get())

        val obsAcquire = loaded.hostContext.capabilityClient.acquire(
            "host.detail.relate.observe",
            PluginCapabilityAccessMode.OBSERVE
        ) as com.bilab.plugin.api.model.CapabilityAcquireResult.Acquired
        published.set(HostPointSnapshot())
        assertTrue(client.prepare("host.detail.relate.observe") is com.bilab.plugin.api.model.CapabilityPrepareResult.Failed)
        val obsRef = obsAcquire.handle.resolvedPoint("detail.relate.item")!!
        assertFalse(registrar.registerReplaceConstant("r1", obsRef, 99).isActive)
        assertThrows(IllegalArgumentException::class.java) {
            registrar.registerReplaceConstant("   ", obsRef, 99)
        }
        obsAcquire.handle.close()
        runtime.unloadAll()
    }

    @Test
    fun wireCapabilityFailsClosedUntilHostEnablesWireExtensions() {
        val wireCandidate = PluginPreflightCandidate(
            pluginId = "com.bilab.wave2.wire",
            versionCode = 1,
            packageSha256 = "w".repeat(64),
            tier = PluginTier.SIGNED_CODE,
            enabled = true,
            grantedPermissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK),
            requires = listOf(PluginCapabilityRequirement("host.wire.grpc", accessMode = PluginCapabilityAccessMode.WRITE))
        )
        val defaultPreflight = PluginPreflight.evaluate(listOf(wireCandidate))
        assertEquals(PluginCapabilityFailureReason.HOST_POINT_MISSING, defaultPreflight.rejectedPlugins["com.bilab.wave2.wire"])
        assertFalse(defaultPreflight.demand.toAuxiliaryDemand().kmpGrpcWireRequested)

        val enabledPreflight = PluginPreflight.evaluate(listOf(wireCandidate), supportsWireExtensions = true)
        assertTrue("host.wire.grpc" in (enabledPreflight.acceptedCapabilitiesByPlugin["com.bilab.wave2.wire"] ?: emptySet()))
        assertTrue(enabledPreflight.demand.toAuxiliaryDemand().kmpGrpcWireRequested)

        val runtime = com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.TierCPluginRuntime(
            bootLedger = com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginBootLedger(
                com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.InMemoryBootLedgerStore()
            ),
            classLoaderFactory = { manifest, _, parent -> Wave2IsolatedLoader(manifest.entryClass!!, parent) }
        )
        val loaded = runtime.activateManifest(
            manifest = com.bilab.plugin.api.model.PluginManifest(
                id = "com.bilab.wave2.wire",
                versionCode = 1,
                versionName = "1.0.0",
                displayName = "Wave2 Wire",
                tier = PluginTier.SIGNED_CODE,
                minHostVersionCode = 9_000_000L,
                maxHostVersionCode = 9_999_999L,
                permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK),
                entryClass = Wave2WirePlugin::class.java.name,
                requires = listOf(PluginCapabilityRequirement("host.wire.grpc", accessMode = PluginCapabilityAccessMode.WRITE))
            ),
            hostAppInfo = com.bilab.plugin.api.model.HostAppInfo(
                "tv.danmaku.bili",
                9_210_000L,
                "9.21.0",
                "tv.danmaku.bili",
                "arm64-v8a"
            )
        )
        assertNotNull(loaded)
        val prep = loaded!!.hostContext.capabilityClient.prepare("host.wire.grpc")
            as com.bilab.plugin.api.model.CapabilityPrepareResult.Failed
        assertEquals(PluginCapabilityFailureReason.HOST_POINT_MISSING, prep.reason)
        assertThrows(UnsupportedOperationException::class.java) {
            loaded.hostContext.registerWireExtension(
                object : com.bilab.plugin.api.spi.WireExtension {
                    override val supportedPaths: Set<String> = setOf("/test")
                    override fun onPacket(packet: com.bilab.plugin.api.spi.WirePacketInfo) =
                        com.bilab.plugin.api.spi.WireTransformResult.Unchanged
                }
            )
        }
        runtime.unloadAll()
    }

    private class Wave2IsolatedLoader(
        private val targetClassName: String,
        parent: ClassLoader
    ) : ClassLoader(parent) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            val sessionName = Wave2EmptySession::class.java.name
            if (name == targetClassName || name == sessionName) {
                findLoadedClass(name)?.let { return it }
                val res = name.replace('.', '/') + ".class"
                val bytes = requireNotNull(
                    PluginWave2CapabilityAndDispatcherTest::class.java.classLoader?.getResourceAsStream(res)
                ).use { it.readBytes() }
                return defineClass(name, bytes, 0, bytes.size).also {
                    if (resolve) resolveClass(it)
                }
            }
            return super.loadClass(name, resolve)
        }
    }

    @Test
    fun revokedFirstSubscriberAndItsReplacementShareOnePendingInstall() {
        val installing = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val installs = AtomicInteger()
        val releases = AtomicInteger()
        val target = DispatcherSampleTarget::class.java.getDeclaredMethod("handleItem", String::class.java)
        val dispatcher = SharedHookDispatcher(PhysicalHookInstaller { _, _, _ ->
            installs.incrementAndGet()
            installing.countDown()
            check(finish.await(10, TimeUnit.SECONDS))
            object : PhysicalHookHandle { override fun unhook() { releases.incrementAndGet() } }
        })
        fun request(id: String) = HookSubscriptionRequest(id, id, HookSubscriberKind.PLUGIN, "point", target)
        val workers = Executors.newFixedThreadPool(2)
        try {
            val first = workers.submit<SharedHookSubscribeResult> { dispatcher.subscribe(request("first")) }
            assertTrue(installing.await(10, TimeUnit.SECONDS))
            assertEquals(1, dispatcher.unsubscribeOwner("first"))
            val second = workers.submit<SharedHookSubscribeResult> { dispatcher.subscribe(request("next")) }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (dispatcher.subscriberCount(target) == 0 && System.nanoTime() < deadline) Thread.yield()
            assertEquals(1, dispatcher.subscriberCount(target))
            finish.countDown()
            assertTrue(first.get(10, TimeUnit.SECONDS) is SharedHookSubscribeResult.Rejected)
            val active = (second.get(10, TimeUnit.SECONDS) as SharedHookSubscribeResult.Subscribed).handle
            assertEquals(1, installs.get())
            assertTrue(active.isActive)
            assertEquals(1, dispatcher.subscriberCount(target))
            active.close()
            assertEquals(1, releases.get())
            assertEquals(0, dispatcher.physicalHookCount())
        } finally {
            finish.countDown()
            workers.shutdownNow()
        }
    }

    @Test
    fun failedPhysicalInstallationLeavesNoSlotAndCanBeRetried() {
        val target = DispatcherSampleTarget::class.java.getDeclaredMethod("observeMine", Int::class.javaPrimitiveType)
        val request = HookSubscriptionRequest("plugin.id", "plugin.id", HookSubscriberKind.PLUGIN, "point", target)
        val attempts = AtomicInteger()
        lateinit var dispatcher: SharedHookDispatcher
        dispatcher = SharedHookDispatcher(PhysicalHookInstaller { _, _, _ ->
            if (attempts.incrementAndGet() == 1) {
                val reentrant = dispatcher.subscribe(request) as SharedHookSubscribeResult.Rejected
                assertEquals(PluginCapabilityFailureReason.POINT_BUSY, reentrant.reason)
                error("installation failed")
            }
            object : PhysicalHookHandle { override fun unhook() = Unit }
        })
        assertThrows(IllegalStateException::class.java) { dispatcher.subscribe(request) }
        assertEquals(0, dispatcher.physicalHookCount())
        val handle = (dispatcher.subscribe(request) as SharedHookSubscribeResult.Subscribed).handle
        assertTrue(handle.isActive)
        handle.close()
        assertEquals(2, attempts.get())
    }

    @Test
    fun aNewSubscriberDoesNotReceiveTheAfterPhaseOfAnOlderCall() {
        lateinit var before: (PhysicalHookFrame) -> Unit
        lateinit var after: (PhysicalHookFrame) -> Unit
        val dispatcher = SharedHookDispatcher(PhysicalHookInstaller { _, b, a ->
            before = b
            after = a
            object : PhysicalHookHandle { override fun unhook() = Unit }
        })
        val target = DispatcherSampleTarget::class.java.getDeclaredMethod("observeMine", Int::class.javaPrimitiveType)
        val received = mutableListOf<String>()
        fun subscribe(id: String) = dispatcher.subscribe(HookSubscriptionRequest(id, id, HookSubscriberKind.PLUGIN,
            "point", target, onAfter = { received += id }))
        subscribe("first")
        val inFlight = FakePhysicalFrame(arrayOf(1))
        before(inFlight)
        subscribe("late")
        after(inFlight)
        assertEquals(listOf("first"), received)
        val next = FakePhysicalFrame(arrayOf(2))
        before(next)
        after(next)
        assertEquals(listOf("first", "first", "late"), received)
    }

    private class FakePhysicalFrame(
        val args: Array<Any?>
    ) : PhysicalHookFrame {
        private var resultAssigned = false
        private var resultVal: Any? = null
        private val extras = HashMap<String, Any?>()

        override val thisObject: Any? = null
        override val argCount: Int = args.size
        override fun argOrNull(index: Int): Any? = args.getOrNull(index)
        override fun setArg(index: Int, value: Any?) {
            args[index] = value
        }
        override fun hasResult(): Boolean = resultAssigned
        override fun resultOrNull(): Any? = resultVal
        override fun setResult(value: Any?) {
            resultVal = value
            resultAssigned = true
        }
        override val hasFailure: Boolean = false
        override fun getExtra(key: String): Any? = extras[key]
        override fun setExtra(key: String, value: Any?) {
            extras[key] = value
        }
    }
}

internal class Wave2LeasePlugin : com.bilab.plugin.api.spi.BilPlugin {
    override val manifest = com.bilab.plugin.api.model.PluginManifest(
        id = "com.bilab.wave2.lease",
        versionCode = 1,
        versionName = "1.0.0",
        displayName = "Wave2 Lease",
        tier = PluginTier.SIGNED_CODE,
        permissions = setOf(PluginPermission.L1_CONTENT_FILTER, PluginPermission.L2_ADAPT_AND_HOOK),
        entryClass = Wave2LeasePlugin::class.java.name
    )

    override fun onLoad(host: com.bilab.plugin.api.spi.PluginHostContext): com.bilab.plugin.api.spi.PluginSession =
        Wave2EmptySession(manifest.id)
}

internal class Wave2WirePlugin : com.bilab.plugin.api.spi.BilPlugin {
    override val manifest = com.bilab.plugin.api.model.PluginManifest(
        id = "com.bilab.wave2.wire",
        versionCode = 1,
        versionName = "1.0.0",
        displayName = "Wave2 Wire",
        tier = PluginTier.SIGNED_CODE,
        permissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK),
        entryClass = Wave2WirePlugin::class.java.name
    )

    override fun onLoad(host: com.bilab.plugin.api.spi.PluginHostContext): com.bilab.plugin.api.spi.PluginSession =
        Wave2EmptySession(manifest.id)
}

internal class Wave2EmptySession(override val pluginId: String) : com.bilab.plugin.api.spi.PluginSession {
    override val isActive: Boolean = true
    override fun close() = Unit
}
