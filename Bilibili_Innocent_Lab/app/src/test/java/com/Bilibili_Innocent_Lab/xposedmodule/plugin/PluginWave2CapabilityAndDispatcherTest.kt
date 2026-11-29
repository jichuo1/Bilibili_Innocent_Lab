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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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
