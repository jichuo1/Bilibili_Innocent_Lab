// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpVerifyException
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginRepository
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginSignatureVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.TrustedSigner
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.TrustedSignerRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.HookSubscriberKind
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.HookSubscriptionRequest
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.PhysicalHookFrame
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.PhysicalHookHandle
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.PhysicalHookInstaller
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.SharedHookDispatcher
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.dispatch.SharedHookSubscribeResult
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.ContentFilterPipeline
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginBootLedger
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginDiagnosticSink
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginSettingsReader
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.SandboxedPluginAgentTools
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.TierCExtensionSink
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.TierCPluginRuntime
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.security.PluginSecurityGateway
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.security.RevocationConfirmStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.security.RuntimeRevocationCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.security.SecurityCallContext
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.security.SecurityDecision
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.security.SecurityEntryKind
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.security.SecurityOperation
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.security.SecurityPolicySnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallAction
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallPreviewCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallUserDecision
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginMaliciousEvidenceCode
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginRevocationSource
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginRevocationStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginTrustOrigin
import com.bilab.plugin.api.model.HostAppInfo
import com.bilab.plugin.api.model.HostThemeSnapshot
import com.bilab.plugin.api.model.PluginCapabilityAccessMode
import com.bilab.plugin.api.model.PluginManifest
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginQuarantineReason
import com.bilab.plugin.api.model.PluginTier
import com.bilab.plugin.api.spi.AgentToolExtension
import com.bilab.plugin.api.spi.BilPlugin
import com.bilab.plugin.api.spi.ContentFilterExtension
import com.bilab.plugin.api.spi.FilterDecision
import com.bilab.plugin.api.spi.FeedCardView
import com.bilab.plugin.api.spi.PluginAgentToolDescriptor
import com.bilab.plugin.api.spi.PluginAgentToolResult
import com.bilab.plugin.api.spi.PluginHostContext
import com.bilab.plugin.api.spi.PluginSession
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.lang.reflect.Executable
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PluginWave3SecurityAndRevocationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Suppress("unused")
    private class MutationTarget {
        fun compute(arg: String): String = "orig:$arg"
    }

    @Test
    fun externalSelfSignedVerifiesAsExternalSignedWhileReservedOfficialPrefixBlocked() {
        val ext = createEcdsaSigner("ext-dev-1")
        val officialRegistry = TrustedSignerRegistry(emptyList())

        val validExternalPkg = buildSignedBilpWithSelfSigner(
            pluginId = "org.thirdparty.demo",
            versionCode = 1,
            entryClass = Wave3RaceOrHungUnloadPlugin::class.java.name,
            signer = ext.signer,
            privateKey = ext.privateKey
        )
        assertThrows(BilpVerifyException::class.java) {
            BilpPackageVerifier.verify(
                packageBytes = validExternalPkg,
                hostVersionCode = HOST_VERSION,
                signerRegistry = officialRegistry,
                allowExternalSelfSigned = false
            )
        }
        val verifiedExt = BilpPackageVerifier.verify(
            packageBytes = validExternalPkg,
            hostVersionCode = HOST_VERSION,
            signerRegistry = officialRegistry,
            allowExternalSelfSigned = true
        )
        assertEquals(PluginTrustOrigin.EXTERNAL_SIGNED, verifiedExt.trustOrigin)
        assertEquals(ext.signer.publicKeySha256, verifiedExt.verifiedPublicKeySha256)

        val spoofingPkg = buildSignedBilpWithSelfSigner(
            pluginId = "com.bilab.spoofed",
            versionCode = 1,
            entryClass = Wave3RaceOrHungUnloadPlugin::class.java.name,
            signer = ext.signer,
            privateKey = ext.privateKey
        )
        val spoofEx = assertThrows(BilpVerifyException::class.java) {
            BilpPackageVerifier.verify(
                packageBytes = spoofingPkg,
                hostVersionCode = HOST_VERSION,
                signerRegistry = officialRegistry,
                allowExternalSelfSigned = true
            )
        }
        assertEquals(PluginQuarantineReason.SIGNATURE_MISMATCH, spoofEx.reason)
    }

    @Test
    fun securityGatewayAllowsBenignAndDistinguishesNormalDenialFromExplicitMaliciousEvidence() {
        val revocations = mutableListOf<Triple<String, SecurityDecision, PluginMaliciousEvidenceCode>>()
        val gateway = PluginSecurityGateway(
            initialPolicy = SecurityPolicySnapshot(
                revision = 1L,
                blockedRuleIds = setOf("rule.known.exfil")
            ),
            onRevokeDetected = { ctx, decision, code ->
                revocations += Triple(ctx.pluginId, decision, code)
            }
        )
        val ctx = SecurityCallContext(
            pluginId = "org.ext.alpha",
            packageSha256 = "a".repeat(64),
            verifiedSignerSha256 = "b".repeat(64),
            sessionGeneration = 1L,
            capabilityId = "host.comment.observe",
            entryKind = SecurityEntryKind.HOST_CONTEXT
        )
        gateway.registerActiveGeneration("org.ext.alpha", 1L)

        // Benign runtime behaviors must never trigger malicious blocks
        for (behavior in listOf("network", "file", "reflection", "dynamic_load", "native", "thread", "authorized_hook")) {
            val res = gateway.evaluate(ctx, SecurityOperation.BenignRuntimeBehavior(behavior))
            assertEquals(SecurityDecision.ALLOW, res.decision)
            assertNull(res.evidenceCode)
        }
        assertTrue(revocations.isEmpty())

        // Normal permission denial is not marked malicious
        val permDenied = gateway.evaluate(
            ctx,
            SecurityOperation.NormalCapabilityUse(
                requiredPermission = PluginPermission.L3_NATIVE_OR_PRIVILEGED,
                grantedPermissions = setOf(PluginPermission.L1_CONTENT_FILTER)
            )
        )
        assertEquals(SecurityDecision.DENY_OPERATION, permDenied.decision)
        assertNull(permDenied.evidenceCode)

        // Own namespace settings read is allowed
        assertEquals(
            SecurityDecision.ALLOW,
            gateway.evaluate(ctx, SecurityOperation.AccessSettingKey("plg.org.ext.alpha.flag")).decision
        )

        // Explicit malicious behaviors trigger immediate revocation + sanitized event record
        val secretAttack = gateway.evaluate(
            ctx.copy(entryKind = SecurityEntryKind.SETTINGS_ACCESS),
            SecurityOperation.AccessSettingKey("ai_insight_api_key")
        )
        assertEquals(SecurityDecision.REVOKE_PLUGIN, secretAttack.decision)
        assertEquals(PluginMaliciousEvidenceCode.SECRET_EXFILTRATION, secretAttack.evidenceCode)

        val crossPluginAttack = gateway.evaluate(
            ctx,
            SecurityOperation.AccessSettingKey("plg.org.ext.other.token_key")
        )
        assertEquals(SecurityDecision.REVOKE_PLUGIN, crossPluginAttack.decision)
        assertEquals(PluginMaliciousEvidenceCode.CROSS_PLUGIN_SETTINGS_TAMPER, crossPluginAttack.evidenceCode)

        val forgedRef = gateway.evaluate(
            ctx.copy(entryKind = SecurityEntryKind.HOOK_REGISTER),
            SecurityOperation.UseOpaqueRef(valid = false)
        )
        assertEquals(SecurityDecision.REVOKE_PLUGIN, forgedRef.decision)
        assertEquals(PluginMaliciousEvidenceCode.FORGED_OR_FOREIGN_REF, forgedRef.evidenceCode)

        val authAttack = gateway.evaluate(
            ctx,
            SecurityOperation.AccessSettingKey("plugin_index_digest")
        )
        assertEquals(SecurityDecision.REVOKE_PLUGIN, authAttack.decision)
        assertEquals(PluginMaliciousEvidenceCode.AUTHORIZATION_POINT_ATTACK, authAttack.evidenceCode)

        val storeTamper = gateway.evaluate(ctx, SecurityOperation.TamperSecurityStore("plugin_revocations"))
        assertEquals(PluginMaliciousEvidenceCode.REVOCATION_OR_LEDGER_TAMPER, storeTamper.evidenceCode)

        val pubRule = gateway.evaluate(
            ctx,
            SecurityOperation.ExplicitMaliciousRule("rule.known.exfil", scopeSigner = true)
        )
        assertEquals(SecurityDecision.REVOKE_PUBLISHER, pubRule.decision)
        assertEquals(PluginMaliciousEvidenceCode.EXPLICIT_MALICIOUS_RULE_MATCH, pubRule.evidenceCode)

        val events = gateway.recentEvents()
        assertTrue(events.any { it.evidenceCode == PluginMaliciousEvidenceCode.SECRET_EXFILTRATION })
        for (ev in events) {
            assertFalse(ev.outcome.contains("http://"))
            assertFalse(ev.outcome.contains("super-secret"))
        }
    }

    @Test
    fun midCallbackRevocationDropsLateMutationsInSharedHookDispatcher() {
        var beforeHook: ((PhysicalHookFrame) -> Unit)? = null
        val dispatcher = SharedHookDispatcher(
            PhysicalHookInstaller { _, onBefore, _ ->
                beforeHook = onBefore
                object : PhysicalHookHandle {
                    override fun unhook() = Unit
                }
            }
        )
        val method: Executable = MutationTarget::class.java.getDeclaredMethod("compute", String::class.java)
        val revoked = AtomicBoolean(false)

        val subRes = dispatcher.subscribe(
            HookSubscriptionRequest(
                subscriptionId = "writer.midrevoke",
                ownerId = "org.ext.late",
                kind = HookSubscriberKind.PLUGIN,
                pointId = "danmaku.batch.filter",
                member = method,
                accessMode = PluginCapabilityAccessMode.WRITE,
                securityGate = { !revoked.get() },
                onBefore = { ctx ->
                    revoked.set(true)
                    ctx.setArg(0, "late-arg-tamper")
                    ctx.setResult("late-result-override")
                }
            )
        )
        assertTrue(subRes is SharedHookSubscribeResult.Subscribed)

        val frame = FakeFrame(args = arrayOf("clean-arg"))
        beforeHook!!.invoke(frame)
        assertEquals("clean-arg", frame.args[0])
        assertFalse("Late setResult after mid-callback revocation must be dropped", frame.hasResult())
    }

    @Test
    fun activationRaceAndMaliciousOnUnloadDoNotBypassHostTeardown() {
        val signer = createEcdsaSigner("race-key")
        val registry = TrustedSignerRegistry(listOf(signer.signer))
        val pluginId = "com.example.wave3.race"
        val bilp = buildSignedCodeBilp(
            pluginId = pluginId,
            versionCode = 1,
            entryClass = Wave3RaceOrHungUnloadPlugin::class.java.name,
            signer = signer.signer,
            privateKey = signer.privateKey
        )
        val bundle = BilpPackageVerifier.verify(bilp, HOST_VERSION, registry)

        // Case A: revoke mid-onLoad -> activation returns null and all host resources close immediately
        val gatewayA = PluginSecurityGateway()
        val coordinatorA = RuntimeRevocationCoordinator(gatewayA, unloadTimeoutMs = 150L)
        val pipelineA = ContentFilterPipeline()
        val agentToolsA = SandboxedPluginAgentTools()
        val runtimeRefA = AtomicReference<TierCPluginRuntime?>()
        val sinkRevokeDuringOnLoad = object : TierCExtensionSink {
            override fun registerAgentToolExtension(pluginId: String, extension: AgentToolExtension): AutoCloseable {
                val handle = agentToolsA.register(pluginId, extension)
                runtimeRefA.get()!!.revokeActivePlugin(pluginId, evidenceCode = PluginMaliciousEvidenceCode.EXPLICIT_MALICIOUS_RULE_MATCH)
                return handle
            }
        }
        val runtimeA = TierCPluginRuntime(
            filterPipeline = pipelineA,
            agentTools = agentToolsA,
            defaultExtensionSink = sinkRevokeDuringOnLoad,
            classLoaderFactory = { _, _, bridge -> IsolatedPluginClassLoader(Wave3RaceOrHungUnloadPlugin::class.java.name, bridge) },
            securityGateway = gatewayA,
            revocationCoordinator = coordinatorA
        )
        runtimeRefA.set(runtimeA)
        try {
            val loaded = runtimeA.activate(
                bundle = bundle,
                packageBytes = bilp,
                hostAppInfo = HOST_APP_INFO,
                themeSnapshot = THEME_SNAPSHOT,
                hostClassLoader = javaClass.classLoader,
                extensionSink = sinkRevokeDuringOnLoad
            )
            assertNull("Plugin revoked during onLoad must not activate", loaded)
            assertFalse(runtimeA.isActive(pluginId))
            assertEquals(0, pipelineA.contentFilterCount())
            assertTrue(agentToolsA.listToolsForPlugin(pluginId).isEmpty())
        } finally {
            agentToolsA.close()
        }

        // Case B: malicious infinite-sleep onUnload -> host resources close BEFORE onUnload, returns RESTART_REQUIRED promptly
        val gatewayB = PluginSecurityGateway()
        val coordinatorB = RuntimeRevocationCoordinator(gatewayB, unloadTimeoutMs = 120L)
        val pipelineB = ContentFilterPipeline()
        val agentToolsB = SandboxedPluginAgentTools()
        val dispatcherB = SharedHookDispatcher(
            PhysicalHookInstaller { _, _, _ ->
                object : PhysicalHookHandle {
                    override fun unhook() = Unit
                }
            }
        )
        val runtimeB = TierCPluginRuntime(
            filterPipeline = pipelineB,
            agentTools = agentToolsB,
            classLoaderFactory = { _, _, bridge -> IsolatedPluginClassLoader(Wave3RaceOrHungUnloadPlugin::class.java.name, bridge) },
            securityGateway = gatewayB,
            revocationCoordinator = coordinatorB,
            sharedHookDispatcher = dispatcherB
        )
        try {
            val hangSettings = object : PluginSettingsReader {
                override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
                    if (key == "plg.$pluginId.hang_unload") true else defaultValue
                override fun getInt(key: String, defaultValue: Int): Int = defaultValue
                override fun getString(key: String, defaultValue: String): String = defaultValue
            }
            val loaded = runtimeB.activate(
                bundle = bundle,
                packageBytes = bilp,
                hostAppInfo = HOST_APP_INFO,
                themeSnapshot = THEME_SNAPSHOT,
                hostClassLoader = javaClass.classLoader,
                settingsReader = hangSettings
            )
            assertNotNull(loaded)
            assertTrue(runtimeB.isActive(pluginId))
            assertEquals(1, pipelineB.contentFilterCount())
            assertEquals(1, agentToolsB.listToolsForPlugin(pluginId).size)

            val startMs = System.currentTimeMillis()
            val receipt = runtimeB.revokeActivePlugin(
                pluginId,
                evidenceCode = PluginMaliciousEvidenceCode.EXPLICIT_MALICIOUS_RULE_MATCH
            )
            val elapsedMs = System.currentTimeMillis() - startMs

            assertNotNull(receipt)
            assertTrue("Revoke teardown must not hang waiting on malicious onUnload (took ${elapsedMs}ms)", elapsedMs < 2000L)
            assertEquals(RevocationConfirmStatus.RESTART_REQUIRED, receipt!!.status)
            assertTrue(receipt.unloadTimedOutOrFailed)
            assertTrue(receipt.requiresRestart)
            assertFalse(runtimeB.isActive(pluginId))
            assertEquals(0, pipelineB.contentFilterCount())
            assertTrue(agentToolsB.listToolsForPlugin(pluginId).isEmpty())
            assertEquals(0, dispatcherB.physicalHookCount())
        } finally {
            agentToolsB.close()
        }
    }

    @Test
    fun securityGatewayInvalidatedGenerationStaysBlockedAndRevokeDeliversDiagnostics() {
        val gateway = PluginSecurityGateway()
        val pluginId = "com.example.wave3.race"
        val pkgHash = "a".repeat(64)
        gateway.registerActiveGeneration(pluginId, 1L)
        assertTrue(gateway.checkSessionActive(pluginId, pkgHash, null, 1L))

        // Invalidating generation 1 must block generation 1 rather than falling back to true.
        gateway.invalidateGeneration(pluginId, 1L)
        assertFalse(gateway.checkSessionActive(pluginId, pkgHash, null, 1L))

        // Re-registering generation 2 supersedes sentinel, and stale invalidation of gen 1 must not revoke gen 2.
        gateway.registerActiveGeneration(pluginId, 2L)
        assertTrue(gateway.checkSessionActive(pluginId, pkgHash, null, 2L))
        gateway.invalidateGeneration(pluginId, 1L)
        assertTrue(gateway.checkSessionActive(pluginId, pkgHash, null, 2L))
        gateway.invalidateGeneration(pluginId, null)
        assertFalse(gateway.checkSessionActive(pluginId, pkgHash, null, 2L))

        // Revoking an active Tier-C plugin must deliver QUARANTINED diagnostic before clearing strong refs.
        val signer = createEcdsaSigner("wave3-diag-revoke")
        val registry = TrustedSignerRegistry(listOf(signer.signer))
        val bilp = buildSignedCodeBilp(
            pluginId = pluginId,
            versionCode = 1,
            entryClass = Wave3RaceOrHungUnloadPlugin::class.java.name,
            signer = signer.signer,
            privateKey = signer.privateKey
        )
        val bundle = BilpPackageVerifier.verify(bilp, HOST_VERSION, registry)
        val diagEvents = java.util.concurrent.CopyOnWriteArrayList<Pair<PluginRuntimeStatus, PluginQuarantineReason?>>()
        val sink = PluginDiagnosticSink { _, _, status, reason, _, _ ->
            diagEvents += status to reason
        }
        val revGateway = PluginSecurityGateway()
        val revCoordinator = RuntimeRevocationCoordinator(revGateway, unloadTimeoutMs = 200L)
        val runtime = TierCPluginRuntime(
            classLoaderFactory = { _, _, bridge -> IsolatedPluginClassLoader(Wave3RaceOrHungUnloadPlugin::class.java.name, bridge) },
            securityGateway = revGateway,
            revocationCoordinator = revCoordinator
        )
        val loaded = runtime.activate(
            bundle = bundle,
            packageBytes = bilp,
            hostAppInfo = HOST_APP_INFO,
            themeSnapshot = THEME_SNAPSHOT,
            hostClassLoader = javaClass.classLoader,
            diagnosticsSink = sink
        )
        assertNotNull(loaded)
        diagEvents.clear()
        val receipt = runtime.revokeActivePlugin(
            pluginId,
            evidenceCode = PluginMaliciousEvidenceCode.EXPLICIT_MALICIOUS_RULE_MATCH
        )
        assertNotNull(receipt)
        assertTrue(
            "Revoke must report QUARANTINED diagnostic before clearing strong refs",
            diagEvents.any { it.first == PluginRuntimeStatus.QUARANTINED }
        )

        // Failed activation (onLoad throws) must invalidate its session generation in PluginSecurityGateway.
        val failPluginId = "com.example.wave3.failonload"
        val failBilp = buildSignedCodeBilp(
            pluginId = failPluginId,
            versionCode = 1,
            entryClass = Wave3FailingOnLoadPlugin::class.java.name,
            signer = signer.signer,
            privateKey = signer.privateKey
        )
        val failBundle = BilpPackageVerifier.verify(failBilp, HOST_VERSION, registry)
        val failGateway = PluginSecurityGateway()
        val failRuntime = TierCPluginRuntime(
            classLoaderFactory = { _, _, bridge -> IsolatedPluginClassLoader(Wave3FailingOnLoadPlugin::class.java.name, bridge) },
            securityGateway = failGateway
        )
        val failLoaded = failRuntime.activate(
            bundle = failBundle,
            packageBytes = failBilp,
            hostAppInfo = HOST_APP_INFO,
            themeSnapshot = THEME_SNAPSHOT,
            hostClassLoader = javaClass.classLoader
        )
        assertNull(failLoaded)
        assertFalse(
            "Failed activation must invalidate sessionGeneration in securityGateway",
            failGateway.checkSessionActive(failPluginId, failBundle.packageSha256, failBundle.verifiedPublicKeySha256, 1L)
        )
    }

    @Test
    fun signedRevocationFeedEnforcesSignatureAntiRollbackAndDenyOnly() {
        val official = createEcdsaSigner("official-rev-feed")
        val rogue = createEcdsaSigner("rogue-signer")
        val officialRegistry = TrustedSignerRegistry(listOf(official.signer))
        val revRoot = tempFolder.newFolder("signed-feed-store")
        val store = PluginRevocationStore(revRoot, enforcePosixPermissions = false)
        val localPlugin = "org.ext.userblocked"
        store.revokePlugin(localPlugin, source = PluginRevocationSource.USER_LOCAL)

        val gateway = PluginSecurityGateway()
        val coordinator = RuntimeRevocationCoordinator(gateway)

        val pkgHash = "c".repeat(64)
        val badSignerHash = "d".repeat(64)
        val feedJson = JSONObject()
            .put("feedRevision", 5L)
            .put("revokedPackageSha256", JSONArray(listOf(pkgHash)))
            .put("revokedSigners", JSONArray(listOf(badSignerHash)))
            .put("minSafeVersions", JSONObject().put("org.ext.target", 3))
            .toString()

        val payloadSha = sha256Hex(feedJson.toByteArray(Charsets.UTF_8))
        val badSigJson = PluginSignatureVerifier.signPayloadSha256(
            payloadSha,
            rogue.signer.keyId,
            rogue.signer.algorithm,
            rogue.privateKey,
            rogue.signer.publicKeySha256
        )
        assertTrue(
            coordinator.applySignedRevocationFeed(feedJson, badSigJson, officialRegistry, store).isFailure
        )

        val goodSigJson = PluginSignatureVerifier.signPayloadSha256(
            payloadSha,
            official.signer.keyId,
            official.signer.algorithm,
            official.privateKey,
            official.signer.publicKeySha256
        )
        val applied = coordinator.applySignedRevocationFeed(feedJson, goodSigJson, officialRegistry, store).getOrThrow()
        assertEquals(5L, applied.feedRevision)
        assertTrue(coordinator.isRevoked("any.pkg", packageSha256 = pkgHash))
        assertTrue(coordinator.isRevoked("any.pkg", signerSha256 = badSignerHash))
        assertTrue(coordinator.isRevoked("org.ext.target", versionCode = 2))
        assertFalse(coordinator.isRevoked("org.ext.target", versionCode = 3))
        assertTrue("Feed must not clear USER_LOCAL tombstone", store.readDocument().revokedPlugins.containsKey(localPlugin))

        // Replay of older or equal feedRevision must fail
        val replayJson = JSONObject()
            .put("feedRevision", 5L)
            .put("revokedPackageSha256", JSONArray())
            .toString()
        val replaySig = PluginSignatureVerifier.signPayloadSha256(
            sha256Hex(replayJson.toByteArray(Charsets.UTF_8)),
            official.signer.keyId,
            official.signer.algorithm,
            official.privateKey,
            official.signer.publicKeySha256
        )
        assertTrue(
            coordinator.applySignedRevocationFeed(replayJson, replaySig, officialRegistry, store).isFailure
        )
    }

    @Test
    fun installPreviewCoordinatorReadOnlyInspectAndCommitWorkflow() {
        val ext = createEcdsaSigner("ext-preview")
        val officialRegistry = TrustedSignerRegistry(emptyList())
        val repoRoot = tempFolder.newFolder("preview-repo")
        val repo = PluginRepository(
            rootDir = repoRoot,
            signerRegistry = officialRegistry,
            enforcePosixPermissions = false,
            allowExternalSelfSigned = true
        )
        val pluginId = "org.thirdparty.preview"

        val v1 = buildSignedBilpWithSelfSigner(
            pluginId = pluginId,
            versionCode = 1,
            entryClass = Wave3RaceOrHungUnloadPlugin::class.java.name,
            signer = ext.signer,
            privateKey = ext.privateKey,
            permissions = setOf(PluginPermission.L1_CONTENT_FILTER),
            requiresJson = JSONArray()
        )

        // Inspect must remain strictly read-only
        val preview1 = PluginInstallPreviewCoordinator.inspectPackageBytes(
            packageBytes = v1,
            hostVersionCode = HOST_VERSION,
            repo = repo,
            signerRegistry = officialRegistry,
            allowExternalSelfSigned = true
        ).getOrThrow()
        assertEquals(PluginTrustOrigin.EXTERNAL_SIGNED, preview1.trustOrigin)
        assertFalse(preview1.isUpgrade)
        assertTrue(repo.exportIndexDocument().entries.isEmpty())
        assertNull(repo.grantStore().grantFor(pluginId))

        // CANCEL writes nothing
        assertNull(
            PluginInstallPreviewCoordinator.commitReviewedInstall(
                packageBytes = v1,
                hostVersionCode = HOST_VERSION,
                decision = PluginInstallUserDecision.CANCEL,
                repo = repo
            ).getOrThrow()
        )
        assertTrue(repo.exportIndexDocument().entries.isEmpty())

        // INSTALL_DISABLED writes index disabled without recording grant
        val disabledOut = PluginInstallPreviewCoordinator.commitReviewedInstall(
            packageBytes = v1,
            hostVersionCode = HOST_VERSION,
            decision = PluginInstallUserDecision.INSTALL_DISABLED,
            repo = repo
        ).getOrThrow()!!
        assertEquals(PluginInstallAction.INSTALLED, disabledOut.action)
        assertFalse(disabledOut.enabledAfterAction)
        assertNull(repo.grantStore().grantFor(pluginId))

        // 暂未授权的旧权限和升级新增权限都应出现在待授权范围。
        val v2Requires = JSONArray()
            .put(JSONObject().put("capabilityId", "host.comment.observe").put("accessMode", "OBSERVE"))
            .put(JSONObject().put("capabilityId", "host.unknown.cap").put("optional", true))
        val v2 = buildSignedBilpWithSelfSigner(
            pluginId = pluginId,
            versionCode = 2,
            entryClass = Wave3RaceOrHungUnloadPlugin::class.java.name,
            signer = ext.signer,
            privateKey = ext.privateKey,
            permissions = setOf(PluginPermission.L1_CONTENT_FILTER, PluginPermission.L2_ADAPT_AND_HOOK),
            requiresJson = v2Requires
        )
        val preview2 = PluginInstallPreviewCoordinator.inspectPackageBytes(
            packageBytes = v2,
            hostVersionCode = HOST_VERSION,
            repo = repo,
            signerRegistry = officialRegistry,
            allowExternalSelfSigned = true
        ).getOrThrow()
        assertTrue(preview2.isUpgrade)
        assertEquals(1, preview2.existingVersionCode)
        assertEquals(listOf("host.unknown.cap"), preview2.unknownRequiredCapabilities)
        assertTrue("free_copy.comment" in preview2.conflictFeatureIds)
        val permissionDiff = requireNotNull(preview2.permissionDiff)
        assertEquals(
            setOf(PluginPermission.L0_DATA_ONLY, PluginPermission.L1_CONTENT_FILTER, PluginPermission.L2_ADAPT_AND_HOOK),
            permissionDiff.addedPermissions
        )
        assertTrue(permissionDiff.retainedPermissions.isEmpty())
        assertTrue(permissionDiff.requiresReauthorization)
        assertEquals(1, repo.exportIndexDocument().entries.single().versionCode)

        // Commit upgrade with INSTALL_AND_AUTHORIZE grants permissions and enables plugin
        val committed = PluginInstallPreviewCoordinator.commitReviewedInstall(
            packageBytes = v2,
            hostVersionCode = HOST_VERSION,
            decision = PluginInstallUserDecision.INSTALL_AND_AUTHORIZE,
            repo = repo
        ).getOrThrow()!!
        assertEquals(2, committed.manifest.versionCode)
        assertTrue(committed.enabledAfterAction)
        assertNotNull(repo.grantStore().grantFor(pluginId))
        assertTrue(PluginPermission.L2_ADAPT_AND_HOOK in repo.grantStore().grantFor(pluginId)!!.grantedPermissions)
    }

    private data class SignerFixture(
        val signer: TrustedSigner,
        val privateKey: PrivateKey
    )

    private fun createEcdsaSigner(keyId: String): SignerFixture {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        val kp = kpg.generateKeyPair()
        val pubEncoded = kp.public.encoded
        val pubSha = PluginSignatureVerifier.computePublicKeySha256(pubEncoded)
        return SignerFixture(
            signer = TrustedSigner(
                keyId = keyId,
                algorithm = TrustedSignerRegistry.ALGORITHM_ECDSA_SHA256,
                publicKeyBase64 = Base64.getEncoder().encodeToString(pubEncoded),
                publicKeySha256 = pubSha
            ),
            privateKey = kp.private
        )
    }

    private fun buildSignedBilpWithSelfSigner(
        pluginId: String,
        versionCode: Int,
        entryClass: String,
        signer: TrustedSigner,
        privateKey: PrivateKey,
        permissions: Set<PluginPermission> = setOf(PluginPermission.L1_CONTENT_FILTER),
        requiresJson: JSONArray? = null
    ): ByteArray {
        val manifestObj = JSONObject()
            .put("id", pluginId)
            .put("versionCode", versionCode)
            .put("versionName", "$versionCode.0.0")
            .put("displayName", "External $pluginId")
            .put("tier", "SIGNED_CODE")
            .put("minApiLevel", 1)
            .put("maxApiLevel", 1)
            .put("minHostVersionCode", 9000000L)
            .put("maxHostVersionCode", 9999999L)
            .put("permissions", JSONArray(permissions.map { it.name }))
            .put("entryClass", entryClass)
            .put("publicKeySha256", signer.publicKeySha256)
        if (requiresJson != null) {
            manifestObj.put("requires", requiresJson)
        }
        val externalSignerJson = JSONObject()
            .put("keyId", signer.keyId)
            .put("algorithm", signer.algorithm)
            .put("publicKeyBase64", signer.publicKeyBase64)
            .put("publicKeySha256", signer.publicKeySha256)
            .toString()
            .toByteArray(Charsets.UTF_8)

        val unsigned = linkedMapOf(
            BilpPackageVerifier.ENTRY_MANIFEST to manifestObj.toString().toByteArray(Charsets.UTF_8),
            BilpPackageVerifier.ENTRY_EXTERNAL_SIGNER to externalSignerJson,
            "classes.dex" to byteArrayOf(0x64, 0x65, 0x78, 0x0a, 0x30, 0x33, 0x35, 0x00)
        )
        val signableDigest = BilpPackageVerifier.computeSignableDigest(unsigned)
        val sigJson = PluginSignatureVerifier.signPayloadSha256(
            payloadSha256 = signableDigest,
            keyId = signer.keyId,
            algorithm = signer.algorithm,
            privateKey = privateKey,
            publicKeySha256 = signer.publicKeySha256
        ).toByteArray(Charsets.UTF_8)
        return buildZipBytes(LinkedHashMap(unsigned).apply { put(BilpPackageVerifier.ENTRY_SIGNATURE, sigJson) })
    }

    private fun buildSignedCodeBilp(
        pluginId: String,
        versionCode: Int,
        entryClass: String,
        signer: TrustedSigner,
        privateKey: PrivateKey,
        permissions: Set<PluginPermission> = setOf(
            PluginPermission.L1_CONTENT_FILTER,
            PluginPermission.L2_ADAPT_AND_HOOK
        )
    ): ByteArray {
        val manifestObj = JSONObject()
            .put("id", pluginId)
            .put("versionCode", versionCode)
            .put("versionName", "$versionCode.0.0")
            .put("displayName", "Signed $pluginId")
            .put("tier", "SIGNED_CODE")
            .put("minApiLevel", 1)
            .put("maxApiLevel", 1)
            .put("minHostVersionCode", 9000000L)
            .put("maxHostVersionCode", 9999999L)
            .put("permissions", JSONArray(permissions.map { it.name }))
            .put("entryClass", entryClass)
            .put("publicKeySha256", signer.publicKeySha256)
        val unsigned = linkedMapOf(
            BilpPackageVerifier.ENTRY_MANIFEST to manifestObj.toString().toByteArray(Charsets.UTF_8),
            "classes.dex" to byteArrayOf(0x64, 0x65, 0x78, 0x0a, 0x30, 0x33, 0x35, 0x00)
        )
        val signableDigest = BilpPackageVerifier.computeSignableDigest(unsigned)
        val sigJson = PluginSignatureVerifier.signPayloadSha256(
            payloadSha256 = signableDigest,
            keyId = signer.keyId,
            algorithm = signer.algorithm,
            privateKey = privateKey,
            publicKeySha256 = signer.publicKeySha256
        ).toByteArray(Charsets.UTF_8)
        return buildZipBytes(LinkedHashMap(unsigned).apply { put(BilpPackageVerifier.ENTRY_SIGNATURE, sigJson) })
    }

    private fun buildZipBytes(entries: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((name, bytes) in entries) {
                zos.putNextEntry(ZipEntry(name).apply { time = 0L })
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(Locale.ROOT, it) }

    private class FakeFrame(val args: Array<Any?>) : PhysicalHookFrame {
        private var resultSet = false
        private var resultValue: Any? = null
        private val extras = HashMap<String, Any?>()
        override val thisObject: Any? = null
        override val argCount: Int = args.size
        override fun argOrNull(index: Int): Any? = args.getOrNull(index)
        override fun setArg(index: Int, value: Any?) {
            args[index] = value
        }
        override fun hasResult(): Boolean = resultSet
        override fun resultOrNull(): Any? = resultValue
        override fun setResult(value: Any?) {
            resultValue = value
            resultSet = true
        }
        override val hasFailure: Boolean = false
        override fun getExtra(key: String): Any? = extras[key]
        override fun setExtra(key: String, value: Any?) {
            extras[key] = value
        }
    }

    private class IsolatedPluginClassLoader(
        private val targetClassName: String,
        parent: ClassLoader
    ) : ClassLoader(parent) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            if (name == targetClassName || name.startsWith("$targetClassName$")) {
                findLoadedClass(name)?.let { return it }
                val res = name.replace('.', '/') + ".class"
                val bytes = requireNotNull(
                    PluginWave3SecurityAndRevocationTest::class.java.classLoader?.getResourceAsStream(res)
                ).use { it.readBytes() }
                return defineClass(name, bytes, 0, bytes.size).also {
                    if (resolve) resolveClass(it)
                }
            }
            return super.loadClass(name, resolve)
        }
    }

    companion object {
        private const val HOST_VERSION = 9_210_000L
        private val HOST_APP_INFO = HostAppInfo("tv.danmaku.bili", HOST_VERSION, "9.21.0", "tv.danmaku.bili", "arm64-v8a")
        private val THEME_SNAPSHOT = HostThemeSnapshot(
            isDark = false,
            surfaceColor = 0xFFFFFFFF.toInt(),
            accentColor = 0xFFFB7299.toInt(),
            textPrimaryColor = 0xFF18191C.toInt(),
            textSecondaryColor = 0xFF61666D.toInt(),
            density = 1.0f
        )
    }
}

internal class Wave3RaceOrHungUnloadPlugin : BilPlugin {
    override val manifest: PluginManifest = PluginManifest(
        id = "com.example.wave3.race",
        versionCode = 1,
        versionName = "1.0.0",
        displayName = "Wave3 Race/Unload Test",
        tier = PluginTier.SIGNED_CODE,
        permissions = setOf(PluginPermission.L1_CONTENT_FILTER, PluginPermission.L2_ADAPT_AND_HOOK),
        entryClass = Wave3RaceOrHungUnloadPlugin::class.java.name
    )

    private var hangOnUnload: Boolean = false

    override fun onLoad(host: PluginHostContext): PluginSession {
        hangOnUnload = host.readSettingBool("plg.${manifest.id}.hang_unload", false)
        val filterHandle = host.registerContentFilter(object : ContentFilterExtension {
            override fun filterFeedCard(card: FeedCardView): FilterDecision = FilterDecision.KEEP
        })
        val toolHandle = host.registerAgentToolExtension(object : AgentToolExtension {
            override val tools: List<PluginAgentToolDescriptor> = listOf(
                PluginAgentToolDescriptor(name = "wave3_probe", description = "Probe")
            )
            override fun invoke(toolName: String, arguments: Map<String, String>): PluginAgentToolResult =
                PluginAgentToolResult.Success("ok")
        })
        return object : PluginSession {
            private val active = AtomicBoolean(true)
            override val pluginId: String = manifest.id
            override val isActive: Boolean get() = active.get()
            override fun close() {
                if (active.compareAndSet(true, false)) {
                    runCatching { filterHandle.close() }
                    runCatching { toolHandle.close() }
                }
            }
        }
    }

    override fun onUnload(session: PluginSession) {
        if (hangOnUnload) {
            try {
                Thread.sleep(60_000L)
            } catch (_: InterruptedException) {
            }
        }
        super.onUnload(session)
    }
}

internal class Wave3FailingOnLoadPlugin : BilPlugin {
    override val manifest: PluginManifest = PluginManifest(
        id = "com.example.wave3.failonload",
        versionCode = 1,
        versionName = "1.0.0",
        displayName = "Wave3 Failing OnLoad Test",
        tier = PluginTier.SIGNED_CODE,
        permissions = setOf(PluginPermission.L1_CONTENT_FILTER, PluginPermission.L2_ADAPT_AND_HOOK),
        entryClass = Wave3FailingOnLoadPlugin::class.java.name
    )

    override fun onLoad(host: PluginHostContext): PluginSession {
        throw IllegalStateException("simulated_onload_failure")
    }
}
