// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability.HostCapabilityCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadIndex
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPayloadKind
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.VerifiedBilpBundle
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginTrustOrigin
import com.Bilibili_Innocent_Lab.xposedmodule.ui.overlay.ReplyTopologyPanelStrings
import com.bilab.plugin.api.model.CapabilityVersionRange
import com.bilab.plugin.api.model.PluginCapabilityAccessMode
import com.bilab.plugin.api.model.PluginCapabilityRequirement
import com.bilab.plugin.api.model.PluginManifest
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginProcessScope
import com.bilab.plugin.api.model.PluginTier
import com.bilab.plugin.api.spi.PluginCommentProbeCancellation
import com.bilab.plugin.api.spi.PluginCommentProbeFailure
import com.bilab.plugin.api.spi.PluginCommentProbeResult
import com.bilab.plugin.api.spi.PluginCommentProbeTarget
import com.bilab.plugin.api.spi.PluginCommentThreadHealth
import com.bilab.plugin.api.spi.PluginCommentVisibilityClient
import com.bilab.plugin.api.spi.PluginCommentVisibilityVerdict
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentVisibilityPluginProviderTest {

    @Test
    fun hostCapabilityCatalogRegistersObservePureDexEvidenceCapability() {
        val spec = requireNotNull(HostCapabilityCatalog.spec(CAPABILITY_COMMENT_VISIBILITY_EVIDENCE))
        assertEquals(1, spec.descriptor.version)
        assertEquals(setOf(PluginCapabilityAccessMode.OBSERVE), spec.descriptor.supportedAccessModes)
        assertEquals(setOf(PluginProcessScope.MAIN), spec.descriptor.supportedProcesses)
        assertEquals(PluginPermission.L1_CONTENT_FILTER, spec.descriptor.requiredPermission)
        assertFalse(spec.descriptor.requiresNativePayload)
    }

    @Test
    fun atomicValidatorAcceptsOfficialPureDexBundleAndRejectsTamperedOrWriteVariants() {
        val valid = sampleBundle()
        assertTrue(CommentVisibilityAtomicValidator.validateBundle(valid).valid)

        val wrongId = sampleBundle(pluginId = "com.example.other")
        assertFalse(CommentVisibilityAtomicValidator.validateBundle(wrongId).valid)

        val thirdParty = sampleBundle(trustOrigin = PluginTrustOrigin.EXTERNAL_SIGNED)
        assertFalse(CommentVisibilityAtomicValidator.validateBundle(thirdParty).valid)

        val writeMode = sampleBundle(accessMode = PluginCapabilityAccessMode.WRITE)
        assertFalse(CommentVisibilityAtomicValidator.validateBundle(writeMode).valid)

        val nativeEntry = sampleBundle(includeNative = true)
        assertFalse(CommentVisibilityAtomicValidator.validateBundle(nativeEntry).valid)

        val missingDex = sampleBundle(includeDex = false)
        assertFalse(CommentVisibilityAtomicValidator.validateBundle(missingDex).valid)
    }

    @Test
    fun sanitizeResultClampsBoundsAndPreservesRootFlag() {
        val target = PluginCommentProbeTarget(1L, 100L, 200L, 200L, seenInCurrentView = true, filteredLocally = true)
        val sanitized = BilpCommentVisibilityPluginProvider.sanitizeResult(
            target,
            PluginCommentProbeResult(
                verdict = PluginCommentVisibilityVerdict.PUBLIC_VISIBLE,
                freshnessWindowMs = 999_999_999L,
                coveredPages = 999,
                totalExpectedPages = -5,
                isRootComment = false,
                filteredLocally = true,
                probeStrategy = "x".repeat(200)
            )
        )
        assertEquals(3_600_000L, sanitized.freshnessWindowMs)
        assertEquals(64, sanitized.coveredPages)
        assertEquals(null, sanitized.totalExpectedPages)
        assertTrue(sanitized.isRootComment)
        assertEquals(64, sanitized.probeStrategy.length)
    }

    @Test
    fun parseHttpReplyAddReceiptExtractsAcceptedSelfOnlyAndRejectedMetadataSafely() {
        val acceptedRoot = CommentVisibilitySendFeatureInstaller.parseHttpReplyAddReceipt(
            rawJson = """{"code":0,"data":{"rpid":555001,"root":0,"parent":0,"dialog":0,"reply":{"rpid":555001,"oid":170001,"type":1,"reply_control":{"invisible":false}}}}""",
            fallbackType = 1L,
            fallbackOid = 170001L
        )
        assertNotNull(acceptedRoot)
        assertEquals(555001L, acceptedRoot!!.targetRpid)
        assertEquals(555001L, acceptedRoot.rootRpid)
        assertEquals(170001L, acceptedRoot.oid)
        assertTrue(acceptedRoot.accepted)
        assertNull(acceptedRoot.platformMarkedInvisible)

        val selfOnlySub = CommentVisibilitySendFeatureInstaller.parseHttpReplyAddReceipt(
            rawJson = """{"code":0,"data":{"rpid":555009,"root":555001,"parent":555002,"dialog":555002,"reply":{"rpid":555009,"reply_control":{"invisible":true}}}}""",
            fallbackType = 1L,
            fallbackOid = 170001L
        )
        assertNotNull(selfOnlySub)
        assertEquals(555001L, selfOnlySub!!.rootRpid)
        assertEquals(555002L, selfOnlySub.parentRpid)
        assertEquals(555002L, selfOnlySub.dialogId)
        assertEquals(true, selfOnlySub.platformMarkedInvisible)

        val rejected = CommentVisibilitySendFeatureInstaller.parseHttpReplyAddReceipt(
            rawJson = """{"code":12016,"message":"comment blocked"}""",
            fallbackType = 1L,
            fallbackOid = 170001L,
            fallbackRoot = 555001L
        )
        assertNotNull(rejected)
        assertFalse(rejected!!.accepted)
        assertEquals(12016, rejected.platformCode)
        assertEquals(555001L, rejected.rootRpid)

        assertNull(
            CommentVisibilitySendFeatureInstaller.parseHttpReplyAddReceipt(
                rawJson = "{broken",
                fallbackType = 1L,
                fallbackOid = 170001L
            )
        )
        assertNull(
            CommentVisibilitySendFeatureInstaller.parseHttpReplyAddReceipt(
                rawJson = "a".repeat(70_000),
                fallbackType = 1L,
                fallbackOid = 170001L
            )
        )
        assertNull(
            CommentVisibilitySendFeatureInstaller.parseHttpReplyAddReceipt(
                rawJson = "\u001f\u008bnot-json-gzip",
                fallbackType = 1L,
                fallbackOid = 170001L
            )
        )

        // When reply JSON has default/zero type=0, fall back to positive request fallbackType instead of keeping 0.
        val zeroTypeFallback = CommentVisibilitySendFeatureInstaller.parseHttpReplyAddReceipt(
            rawJson = """{"code":0,"data":{"rpid":555010,"reply":{"rpid":555010,"oid":170001,"type":0}}}""",
            fallbackType = 11L,
            fallbackOid = 170001L
        )
        assertNotNull(zeroTypeFallback)
        assertEquals(11L, zeroTypeFallback!!.replyType)

        // Reject when both response and fallback type are <= 0.
        assertNull(
            CommentVisibilitySendFeatureInstaller.parseHttpReplyAddReceipt(
                rawJson = """{"code":0,"data":{"rpid":555010,"reply":{"rpid":555010,"oid":170001,"type":0}}}""",
                fallbackType = 0L,
                fallbackOid = 170001L
            )
        )
    }

    private open class FakeKBusinessException(private val errCode: Int) : RuntimeException("biz $errCode") {
        fun getCode(): Int = errCode
    }

    private class FakeNestedBusinessSubException(errCode: Int) : FakeKBusinessException(errCode)

    private open class FakeKMossException(message: String) : RuntimeException(message)

    private class FakeObfuscatedKMossSub(private val errCode: Int) : FakeKMossException("kmoss $errCode") {
        fun getCode(): Int = errCode
    }

    @Test
    fun extractBusinessErrorCodeAndToastContextFallbackWorkSafely() {
        assertEquals(12016, CommentVisibilitySendFeatureInstaller.extractBusinessErrorCode(FakeKBusinessException(12016)))
        assertEquals(12051, CommentVisibilitySendFeatureInstaller.extractBusinessErrorCode(RuntimeException("wrap", FakeNestedBusinessSubException(12051))))
        assertEquals(12025, CommentVisibilitySendFeatureInstaller.extractBusinessErrorCode(FakeObfuscatedKMossSub(12025)))
        assertNull(CommentVisibilitySendFeatureInstaller.extractBusinessErrorCode(FakeKMossException("transport only")))
        assertNull(CommentVisibilitySendFeatureInstaller.extractBusinessErrorCode(FakeKBusinessException(0)))
        assertNull(CommentVisibilitySendFeatureInstaller.extractBusinessErrorCode(java.io.IOException("network timeout")))

        val fakeApp = android.app.Application()
        CommentVisibilityAutoProbeCoordinator.attachApplication(fakeApp)
        assertEquals(fakeApp, CommentVisibilityAutoProbeCoordinator.resolveToastContext())

        // Deferred bootstrap reprobe bridge on CommentVisibilityProviderBridge
        CommentVisibilityProviderBridge.reset()
        try {
            var reprobeCalls = 0
            CommentVisibilityProviderBridge.registerDeferredReprobe { reprobeCalls++ }
            CommentVisibilityProviderBridge.markBootstrapSettled(unavailable = true)
            assertTrue(CommentVisibilityProviderBridge.isBootstrapUnavailable())
            assertTrue(CommentVisibilityProviderBridge.requestDeferredReprobe())
            assertEquals(1, reprobeCalls)
            CommentVisibilityProviderBridge.markBootstrapSettled(unavailable = false)
            assertFalse(CommentVisibilityProviderBridge.isBootstrapUnavailable())
            assertFalse(CommentVisibilityProviderBridge.requestDeferredReprobe())
            assertEquals(1, reprobeCalls)
        } finally {
            CommentVisibilityProviderBridge.reset()
        }
    }

    @Test
    fun autoProbeCoordinatorFormatsInitialDegradedRecoveredAndQuietNotices() {
        val zh = ReplyTopologyPanelStrings::class.java
            .getDeclaredField("SIMPLIFIED_CHINESE")
            .apply { isAccessible = true }
            .get(null) as ReplyTopologyPanelStrings

        val initialPublic = PluginCommentProbeResult(
            verdict = PluginCommentVisibilityVerdict.PUBLIC_VISIBLE,
            threadHealth = PluginCommentThreadHealth.SELECTION_ONLY
        )
        val initialNotice = CommentVisibilityAutoProbeCoordinator.formatAutoProbeNotice(zh, initialPublic, isRecheck = false)
        assertNotNull(initialNotice)
        assertTrue(initialNotice!!.startsWith(zh.probeAutoPrefix))
        assertTrue(initialNotice.contains("精选评论区"))
        assertTrue(CommentVisibilityAutoProbeCoordinator.shouldScheduleRecheck(initialPublic))

        val degraded = PluginCommentProbeResult(
            verdict = PluginCommentVisibilityVerdict.NOT_SEEN_IN_COMPLETE_SCAN,
            previousVerdict = PluginCommentVisibilityVerdict.PUBLIC_VISIBLE
        )
        assertEquals(
            zh.probeAutoRecheckDegraded,
            CommentVisibilityAutoProbeCoordinator.formatAutoProbeNotice(zh, degraded, isRecheck = true)
        )
        val degradedManual = ReplyTopologyCoordinator.formatVisibilityProbeMessage(zh, degraded)
        assertTrue(degradedManual.contains(zh.probeRecheckDegradedSuffix))

        val recovered = PluginCommentProbeResult(
            verdict = PluginCommentVisibilityVerdict.PUBLIC_VISIBLE,
            previousVerdict = PluginCommentVisibilityVerdict.NOT_SEEN_IN_COMPLETE_SCAN
        )
        assertEquals(
            zh.probeAutoRecheckRecovered,
            CommentVisibilityAutoProbeCoordinator.formatAutoProbeNotice(zh, recovered, isRecheck = true)
        )

        val unchanged = PluginCommentProbeResult(
            verdict = PluginCommentVisibilityVerdict.PUBLIC_VISIBLE,
            previousVerdict = PluginCommentVisibilityVerdict.PUBLIC_VISIBLE
        )
        assertNull(CommentVisibilityAutoProbeCoordinator.formatAutoProbeNotice(zh, unchanged, isRecheck = true))

        assertFalse(
            CommentVisibilityAutoProbeCoordinator.shouldScheduleRecheck(
                PluginCommentProbeResult(verdict = PluginCommentVisibilityVerdict.SEND_REJECTED)
            )
        )
    }

    @Test
    fun providerParsesAutoSettingsWithoutLoadingDexAndDegradesGracefullyOnLinkageError() {
        val dummyFile = File("nonexistent.bilp")
        val provider = BilpCommentVisibilityPluginProvider(
            bundle = sampleBundle(),
            packageFile = dummyFile,
            pluginCacheRoot = File(System.getProperty("java.io.tmpdir"), "bil_cv_provider_test"),
            moduleVersion = "1.2.7",
            pluginSettings = mapOf(
                "plg.com.bilab.plugin.comment.visibility.auto_check_on_send" to "false",
                "plg.com.bilab.plugin.comment.visibility.recheck_delay" to "180 秒"
            )
        )
        assertFalse(provider.isAutoCheckOnSendEnabled())
        assertEquals(180_000L, provider.delayedRecheckDelayMillis())

        val defaultsProvider = BilpCommentVisibilityPluginProvider(
            bundle = sampleBundle(),
            packageFile = dummyFile,
            pluginCacheRoot = File(System.getProperty("java.io.tmpdir"), "bil_cv_provider_test"),
            moduleVersion = "1.2.7",
            pluginSettings = emptyMap()
        )
        assertTrue(defaultsProvider.isAutoCheckOnSendEnabled())
        assertEquals(60_000L, defaultsProvider.delayedRecheckDelayMillis())

        val legacyClient = object : PluginCommentVisibilityClient {
            override fun probe(
                target: PluginCommentProbeTarget,
                cancellation: PluginCommentProbeCancellation
            ): PluginCommentProbeResult = PluginCommentProbeResult(PluginCommentVisibilityVerdict.PUBLIC_VISIBLE)

            override fun isAutoCheckOnSendEnabled(): Boolean {
                throw NoSuchMethodError("legacy bilp")
            }

            override fun delayedRecheckDelayMillis(): Long {
                throw AbstractMethodError("legacy bilp")
            }

            override fun close() = Unit
        }
        val activeField = BilpCommentVisibilityPluginProvider::class.java
            .getDeclaredField("activeClient")
            .apply { isAccessible = true }
        activeField.set(defaultsProvider, legacyClient)
        assertTrue(defaultsProvider.isAutoCheckOnSendEnabled())
        assertEquals(60_000L, defaultsProvider.delayedRecheckDelayMillis())
    }

    @Test
    fun selfAuthorResolverMatchesOnlyOwnMidOrSelfSentRpidsAndCapsMemory() {
        CommentVisibilitySelfAuthorResolver.clearForTest()
        try {
            assertFalse(CommentVisibilitySelfAuthorResolver.isSelfAuthored(authorMid = 12345L, rpid = 9001L, selfMid = 0L))
            assertFalse(CommentVisibilitySelfAuthorResolver.isSelfAuthored(authorMid = 12345L, rpid = 9001L, selfMid = 99999L))
            assertTrue(CommentVisibilitySelfAuthorResolver.isSelfAuthored(authorMid = 12345L, rpid = 9001L, selfMid = 12345L))

            CommentVisibilitySelfAuthorResolver.recordSelfSentRpid(9002L)
            assertTrue(CommentVisibilitySelfAuthorResolver.isSelfAuthored(authorMid = 0L, rpid = 9002L, selfMid = 0L))
            assertTrue(9002L in CommentVisibilitySelfAuthorResolver.snapshotSelfSentRpids())

            for (i in 1L..80L) {
                CommentVisibilitySelfAuthorResolver.recordSelfSentRpid(10_000L + i)
            }
            assertEquals(64, CommentVisibilitySelfAuthorResolver.snapshotSelfSentRpids().size)
            assertFalse(CommentVisibilitySelfAuthorResolver.isSelfSentRpid(9002L))
            assertTrue(CommentVisibilitySelfAuthorResolver.isSelfSentRpid(10_080L))
        } finally {
            CommentVisibilitySelfAuthorResolver.clearForTest()
        }
    }

    @Test
    fun bridgeInstallsAndClearsProviderCleanly() {
        val fake = object : CommentVisibilityPluginProvider {
            override val state = CommentVisibilityProviderState.READY
            override fun probe(
                target: PluginCommentProbeTarget,
                cancellation: PluginCommentProbeCancellation
            ) = PluginCommentProbeResult(PluginCommentVisibilityVerdict.PUBLIC_VISIBLE)
        }
        try {
            CommentVisibilityProviderBridge.install(fake)
            assertNotNull(CommentVisibilityProviderBridge.activeProvider())
        } finally {
            CommentVisibilityProviderBridge.install(null)
        }
        assertEquals(null, CommentVisibilityProviderBridge.activeProvider())
    }

    @Test
    fun formatterProducesHonestLocalizedMessagesAcrossVerdicts() {
        val zh = ReplyTopologyPanelStrings::class.java
            .getDeclaredField("SIMPLIFIED_CHINESE")
            .apply { isAccessible = true }
            .get(null) as ReplyTopologyPanelStrings

        val notSeenSelf = ReplyTopologyCoordinator.formatVisibilityProbeMessage(
            zh,
            PluginCommentProbeResult(
                verdict = PluginCommentVisibilityVerdict.NOT_SEEN_IN_COMPLETE_SCAN,
                seenInCurrentView = true,
                filteredLocally = true,
                completeScan = true
            )
        )
        assertTrue(notSeenSelf.contains("完整匿名扫描未见"))
        assertTrue(notSeenSelf.contains("本地规则过滤"))

        val rateLimited = ReplyTopologyCoordinator.formatVisibilityProbeMessage(
            zh,
            PluginCommentProbeResult(
                verdict = PluginCommentVisibilityVerdict.INSUFFICIENT_EVIDENCE,
                failure = PluginCommentProbeFailure.RATE_LIMITED
            )
        )
        assertTrue(rateLimited.contains("风控或限流"))

        val incomplete = ReplyTopologyCoordinator.formatVisibilityProbeMessage(
            zh,
            PluginCommentProbeResult(
                verdict = PluginCommentVisibilityVerdict.INSUFFICIENT_EVIDENCE,
                failure = PluginCommentProbeFailure.NONE,
                coveredPages = 10,
                totalExpectedPages = 15,
                completeScan = false
            )
        )
        assertTrue(incomplete.contains("10/15"))
    }

    private fun sampleBundle(
        pluginId: String = OFFICIAL_COMMENT_VISIBILITY_PLUGIN_ID,
        trustOrigin: PluginTrustOrigin = PluginTrustOrigin.OFFICIAL_SIGNED,
        accessMode: PluginCapabilityAccessMode = PluginCapabilityAccessMode.OBSERVE,
        includeDex: Boolean = true,
        includeNative: Boolean = false
    ): VerifiedBilpBundle {
        val manifest = PluginManifest(
            id = pluginId,
            versionCode = 1,
            versionName = "1.0.0",
            displayName = "评论可见性核验",
            tier = PluginTier.SIGNED_CODE,
            minApiLevel = 2,
            maxApiLevel = 2,
            minHostVersionCode = 1L,
            permissions = setOf(PluginPermission.L1_CONTENT_FILTER),
            entryClass = "com.bilab.plugin.comment.visibility.CommentVisibilityPluginEntry",
            requires = listOf(
                PluginCapabilityRequirement(
                    capabilityId = CAPABILITY_COMMENT_VISIBILITY_EVIDENCE,
                    versionRange = CapabilityVersionRange(1, 1),
                    accessMode = accessMode,
                    optional = false
                )
            ),
            targetProcesses = setOf(PluginProcessScope.MAIN)
        )
        val entries = buildList {
            if (includeDex) {
                add(
                    BilpPayloadEntry(
                        path = "payloads/host.comment.visibility_evidence/comment_visibility.dex",
                        capabilityId = CAPABILITY_COMMENT_VISIBILITY_EVIDENCE,
                        kind = BilpPayloadKind.DEX,
                        abi = null,
                        sha256 = "a".repeat(64),
                        size = 1024L
                    )
                )
            }
            if (includeNative) {
                add(
                    BilpPayloadEntry(
                        path = "payloads/host.comment.visibility_evidence/lib/arm64-v8a/libfake.so",
                        capabilityId = CAPABILITY_COMMENT_VISIBILITY_EVIDENCE,
                        kind = BilpPayloadKind.NATIVE_LIB,
                        abi = "arm64-v8a",
                        sha256 = "b".repeat(64),
                        size = 1024L
                    )
                )
            }
        }
        return VerifiedBilpBundle(
            manifest = manifest,
            formatVersion = 2,
            packageSha256 = "c".repeat(64),
            verifiedSignerKeyId = "bilab-root-ecdsa-p256-v1",
            trustOrigin = trustOrigin,
            payloadIndex = BilpPayloadIndex(formatVersion = 2, entries = entries)
        )
    }
}
