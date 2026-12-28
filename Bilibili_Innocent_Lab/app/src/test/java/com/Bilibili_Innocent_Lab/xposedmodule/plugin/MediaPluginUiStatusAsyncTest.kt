// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin

import android.content.Context
import android.content.ContextWrapper
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexCodec
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexDocument
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginIndexEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginDiagnosticEntry
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeDiagnosticsSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.diagnostics.PluginRuntimeStatus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginStatusSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiChangeBus
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiState
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiStatus
import com.bilab.plugin.api.model.PluginQuarantineReason
import com.bilab.plugin.api.model.PluginTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class MediaPluginUiStatusAsyncTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun inspectAsyncWithQueryRunsInspectionOffCallerThreadOnDaemonWorker() {
        val callerThread = Thread.currentThread()
        val inspectThreadRef = AtomicReference<Thread?>()
        val deliveredRef = AtomicReference<MediaPluginStatusSnapshot?>()
        val latch = CountDownLatch(1)

        MediaPluginUiStatus.inspectAsyncWithQuery(
            pluginId = OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID,
            queryDiagnostics = { onSnapshot -> onSnapshot(null) },
            inspectSnapshot = {
                inspectThreadRef.set(Thread.currentThread())
                MediaPluginStatusSnapshot(
                    pluginId = OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID,
                    state = MediaPluginUiState.READY,
                    versionName = "1.0.0",
                    runtimeAbi = "arm64-v8a"
                )
            },
            onResult = { snapshot ->
                deliveredRef.set(snapshot)
                latch.countDown()
            }
        )

        assertTrue("inspectAsyncWithQuery timed out", latch.await(5, TimeUnit.SECONDS))
        val workerThread = inspectThreadRef.get()
        assertNotEquals("Inspection must not run synchronously on the caller thread", callerThread, workerThread)
        assertEquals("bil-plugin-ui-status", workerThread?.name)
        assertTrue("Background inspect worker must be daemon", workerThread?.isDaemon == true)

        val delivered = deliveredRef.get()
        assertEquals(OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID, delivered?.pluginId)
        assertEquals(MediaPluginUiState.READY, delivered?.state)
        assertEquals("1.0.0", delivered?.versionName)
        assertEquals("arm64-v8a", delivered?.runtimeAbi)
    }

    @Test
    fun inspectAsyncWithQueryDeliversFallbackWhenInspectThrows() {
        val deliveredRef = AtomicReference<MediaPluginStatusSnapshot?>()
        val latch = CountDownLatch(1)

        MediaPluginUiStatus.inspectAsyncWithQuery(
            pluginId = OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID,
            queryDiagnostics = { onSnapshot -> onSnapshot(null) },
            inspectSnapshot = { throw IllegalStateException("corrupted repository index") },
            onResult = { snapshot ->
                deliveredRef.set(snapshot)
                latch.countDown()
            }
        )

        assertTrue("fallback callback timed out", latch.await(5, TimeUnit.SECONDS))
        val delivered = deliveredRef.get()
        assertEquals(OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID, delivered?.pluginId)
        assertEquals(MediaPluginUiState.NOT_INSTALLED, delivered?.state)
        assertEquals("IllegalStateException", delivered?.inspectError)
        assertTrue(delivered?.isTransientError == true)
        assertFalse(delivered?.allowsFeatureSelection == true)
        assertFalse(delivered?.canGuideToPluginManager == true)
    }

    @Test
    fun inspectAsyncWithQueryDeliversFallbackWhenQueryOrExecutorThrows() {
        val queryFailureDelivered = AtomicReference<MediaPluginStatusSnapshot?>()
        MediaPluginUiStatus.inspectAsyncWithQuery(
            pluginId = OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID,
            queryDiagnostics = { throw SecurityException("query failed") },
            inspectSnapshot = { error("must not run when query fails") },
            onResult = { queryFailureDelivered.set(it) }
        )
        val queryFailure = queryFailureDelivered.get()
        assertEquals(OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID, queryFailure?.pluginId)
        assertEquals(MediaPluginUiState.NOT_INSTALLED, queryFailure?.state)
        assertEquals("SecurityException", queryFailure?.inspectError)
        assertTrue(queryFailure?.isTransientError == true)
        assertFalse(queryFailure?.allowsFeatureSelection == true)
        assertFalse(queryFailure?.canGuideToPluginManager == true)

        val rejectedDelivered = AtomicReference<MediaPluginStatusSnapshot?>()
        val rejectingExecutor = Executor { throw RejectedExecutionException("executor saturated") }
        MediaPluginUiStatus.inspectAsyncWithQuery(
            pluginId = OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID,
            queryDiagnostics = { onSnapshot -> onSnapshot(null) },
            inspectSnapshot = { error("must not run when rejected") },
            onResult = { rejectedDelivered.set(it) },
            executor = rejectingExecutor
        )
        val rejected = rejectedDelivered.get()
        assertEquals(OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID, rejected?.pluginId)
        assertEquals(MediaPluginUiState.NOT_INSTALLED, rejected?.state)
        assertEquals("RejectedExecutionException", rejected?.inspectError)
        assertTrue(rejected?.isTransientError == true)
        assertFalse(rejected?.allowsFeatureSelection == true)
        assertFalse(rejected?.canGuideToPluginManager == true)
    }

    @Test
    fun inspectAsyncWithQuerySurvivesCallbackFailureForSubsequentRequests() {
        val firstInvoked = CountDownLatch(1)
        val secondDelivered = AtomicReference<MediaPluginStatusSnapshot?>()
        val secondDone = CountDownLatch(1)

        MediaPluginUiStatus.inspectAsyncWithQuery(
            pluginId = OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID,
            queryDiagnostics = { onSnapshot -> onSnapshot(null) },
            inspectSnapshot = {
                MediaPluginStatusSnapshot(
                    pluginId = OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID,
                    state = MediaPluginUiState.DISABLED
                )
            },
            onResult = {
                firstInvoked.countDown()
                throw RuntimeException("simulated detached callback failure")
            }
        )

        assertTrue("first callback timed out", firstInvoked.await(5, TimeUnit.SECONDS))

        MediaPluginUiStatus.inspectAsyncWithQuery(
            pluginId = OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID,
            queryDiagnostics = { onSnapshot -> onSnapshot(null) },
            inspectSnapshot = {
                MediaPluginStatusSnapshot(
                    pluginId = OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID,
                    state = MediaPluginUiState.INSTALLED_RESTART_REQUIRED,
                    versionName = "1.0.0"
                )
            },
            onResult = { snapshot ->
                secondDelivered.set(snapshot)
                secondDone.countDown()
            }
        )

        assertTrue("second inspection timed out after prior callback failure", secondDone.await(5, TimeUnit.SECONDS))
        val second = secondDelivered.get()
        assertEquals(MediaPluginUiState.INSTALLED_RESTART_REQUIRED, second?.state)
        assertEquals("1.0.0", second?.versionName)
        assertNull(second?.inspectError)
        assertFalse(second?.isTransientError == true)
    }

    @Test
    fun mediaPluginUiStateAndSnapshotMatrixEnforceSingleSourceOfTruth() {
        val expected = mapOf(
            MediaPluginUiState.READY to (true to false),
            MediaPluginUiState.INSTALLED_RESTART_REQUIRED to (true to false),
            MediaPluginUiState.NOT_INSTALLED to (false to true),
            MediaPluginUiState.DISABLED to (false to true),
            MediaPluginUiState.QUARANTINED to (false to true),
            MediaPluginUiState.ABI_UNSUPPORTED to (false to false)
        )
        assertEquals(expected.keys, MediaPluginUiState.entries.toSet())
        expected.forEach { (state, flags) ->
            val (allows, canGuide) = flags
            assertEquals("$state allowsFeatureSelection", allows, state.allowsFeatureSelection)
            assertEquals("$state canGuideToPluginManager", canGuide, state.canGuideToPluginManager)

            val clean = MediaPluginStatusSnapshot(OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID, state)
            assertFalse(clean.isTransientError)
            assertEquals("$state clean allows", allows, clean.allowsFeatureSelection)
            assertEquals("$state clean guide", canGuide, clean.canGuideToPluginManager)

            val transient = clean.copy(inspectError = "IOException")
            assertTrue(transient.isTransientError)
            assertFalse("$state transient must not allow selection", transient.allowsFeatureSelection)
            assertFalse("$state transient must not guide to manager", transient.canGuideToPluginManager)
        }
    }

    @Test
    fun inspectResolvesEnabledHostDisabledAsRestartRequiredEmptyAbiAsUnsupportedAndCorruptIndexAsTransient() {
        val noBackupDir = tempFolder.newFolder("plugin-status-ctx")
        val fakeContext = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = noBackupDir
            override fun getFilesDir(): File = noBackupDir
        }
        val repoRoot = File(noBackupDir, "bilab_plugins")
        val storeDir = File(repoRoot, "store").apply { mkdirs() }
        val pluginDir = File(storeDir, "packages/$OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID").apply { mkdirs() }
        val payload = "dummy-bilp-bytes".toByteArray(Charsets.UTF_8)
        val sha256 = sha256Hex(payload)
        File(pluginDir, "1-$sha256.bilp").writeBytes(payload)

        val indexDoc = PluginIndexDocument(
            revision = 1L,
            entries = listOf(
                PluginIndexEntry(
                    pluginId = OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID,
                    versionCode = 1,
                    versionName = "1.0.0",
                    tier = PluginTier.SIGNED_CODE,
                    enabled = true,
                    packageSha256 = sha256
                )
            )
        )
        val indexFile = File(storeDir, "plugin_index.json")
        indexFile.writeText(PluginIndexCodec.encodeJson(indexDoc), Charsets.UTF_8)

        fun snapshotWithHostStatus(status: PluginRuntimeStatus, reason: PluginQuarantineReason? = null) =
            PluginRuntimeDiagnosticsSnapshot(
                capturedAtEpochMs = 1_000L,
                plugins = listOf(
                    PluginDiagnosticEntry(
                        pluginId = OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID,
                        tier = PluginTier.SIGNED_CODE,
                        status = status,
                        quarantineReason = reason
                    )
                )
            )

        // Enabled in repo + stale host DISABLED/UNLOADED -> INSTALLED_RESTART_REQUIRED (never misreported DISABLED).
        val hostDisabled = MediaPluginUiStatus.inspect(
            context = fakeContext,
            pluginId = OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID,
            runtimeAbi = "arm64-v8a",
            diagnosticsSnapshot = snapshotWithHostStatus(PluginRuntimeStatus.DISABLED),
            requireNativeAbi = true
        )
        assertEquals(MediaPluginUiState.INSTALLED_RESTART_REQUIRED, hostDisabled.state)
        assertTrue(hostDisabled.allowsFeatureSelection)
        assertFalse(hostDisabled.canGuideToPluginManager)
        assertNull(hostDisabled.inspectError)

        val hostUnloaded = MediaPluginUiStatus.inspect(
            context = fakeContext,
            pluginId = OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID,
            runtimeAbi = "arm64-v8a",
            diagnosticsSnapshot = snapshotWithHostStatus(PluginRuntimeStatus.UNLOADED),
            requireNativeAbi = true
        )
        assertEquals(MediaPluginUiState.INSTALLED_RESTART_REQUIRED, hostUnloaded.state)

        val hostActive = MediaPluginUiStatus.inspect(
            context = fakeContext,
            pluginId = OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID,
            runtimeAbi = "arm64-v8a",
            diagnosticsSnapshot = snapshotWithHostStatus(PluginRuntimeStatus.ACTIVE),
            requireNativeAbi = true
        )
        assertEquals(MediaPluginUiState.READY, hostActive.state)
        assertTrue(hostActive.allowsFeatureSelection)

        val hostQuarantined = MediaPluginUiStatus.inspect(
            context = fakeContext,
            pluginId = OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID,
            runtimeAbi = "arm64-v8a",
            diagnosticsSnapshot = snapshotWithHostStatus(
                PluginRuntimeStatus.QUARANTINED,
                reason = PluginQuarantineReason.BOOT_CRASH_LOOP
            ),
            requireNativeAbi = true
        )
        assertEquals(MediaPluginUiState.QUARANTINED, hostQuarantined.state)
        assertEquals(PluginQuarantineReason.BOOT_CRASH_LOOP, hostQuarantined.quarantineReason)
        assertFalse(hostQuarantined.allowsFeatureSelection)
        assertTrue(hostQuarantined.canGuideToPluginManager)

        // requireNativeAbi = true with null or blank ABI fails closed to ABI_UNSUPPORTED.
        for (missingAbi in listOf<String?>(null, "", "   ")) {
            val unsupported = MediaPluginUiStatus.inspect(
                context = fakeContext,
                pluginId = OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID,
                runtimeAbi = missingAbi,
                diagnosticsSnapshot = null,
                requireNativeAbi = true
            )
            assertEquals("ABI=$missingAbi", MediaPluginUiState.ABI_UNSUPPORTED, unsupported.state)
            assertFalse("ABI=$missingAbi allows", unsupported.allowsFeatureSelection)
            assertFalse("ABI=$missingAbi guide", unsupported.canGuideToPluginManager)
        }

        // Pure-DEX plugins (requireNativeAbi = false) remain unaffected when ABI is absent.
        val nonNativeOk = MediaPluginUiStatus.inspect(
            context = fakeContext,
            pluginId = OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID,
            runtimeAbi = null,
            diagnosticsSnapshot = null,
            requireNativeAbi = false
        )
        assertEquals(MediaPluginUiState.INSTALLED_RESTART_REQUIRED, nonNativeOk.state)

        // Corrupted repository index yields transient error without masquerading as confirmed NOT_INSTALLED.
        indexFile.writeText("{corrupt", Charsets.UTF_8)
        val corrupt = MediaPluginUiStatus.inspect(
            context = fakeContext,
            pluginId = OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID,
            runtimeAbi = "arm64-v8a",
            diagnosticsSnapshot = null,
            requireNativeAbi = true
        )
        assertTrue(corrupt.isTransientError)
        assertNotNull(corrupt.inspectError)
        assertFalse(corrupt.allowsFeatureSelection)
        assertFalse(corrupt.canGuideToPluginManager)
    }

    @Test
    fun mediaPluginUiChangeBusIsolatesPluginsFoldsEvictionsAndSurvivesFaults() {
        MediaPluginUiChangeBus.resetForTest()
        try {
            assertEquals(0L, MediaPluginUiChangeBus.currentRevision())
            assertEquals(0L, MediaPluginUiChangeBus.currentRevision("plugin.a"))

            val hitsA = AtomicInteger(0)
            val hitsB = AtomicInteger(0)
            val hitsGlobal = AtomicInteger(0)
            val throwingSub = MediaPluginUiChangeBus.subscribe("plugin.a") {
                throw IllegalStateException("listener boom")
            }
            val subA = MediaPluginUiChangeBus.subscribe("plugin.a") { hitsA.incrementAndGet() }
            val subB = MediaPluginUiChangeBus.subscribe("plugin.b") { hitsB.incrementAndGet() }
            val subGlobal = MediaPluginUiChangeBus.subscribe(null) { hitsGlobal.incrementAndGet() }

            MediaPluginUiChangeBus.notifyChanged("plugin.a")
            val revA = MediaPluginUiChangeBus.currentRevision("plugin.a")
            assertEquals(1L, revA)
            assertEquals(0L, MediaPluginUiChangeBus.currentRevision("plugin.b"))
            assertEquals(1L, MediaPluginUiChangeBus.currentRevision())
            assertEquals(1, hitsA.get())
            assertEquals(0, hitsB.get())
            assertEquals(1, hitsGlobal.get())

            MediaPluginUiChangeBus.notifyChanged("plugin.b")
            assertEquals(1L, MediaPluginUiChangeBus.currentRevision("plugin.a"))
            assertEquals(2L, MediaPluginUiChangeBus.currentRevision("plugin.b"))
            assertEquals(1, hitsA.get())
            assertEquals(1, hitsB.get())
            assertEquals(2, hitsGlobal.get())

            MediaPluginUiChangeBus.notifyChanged(null)
            assertEquals(3L, MediaPluginUiChangeBus.currentRevision("plugin.a"))
            assertEquals(3L, MediaPluginUiChangeBus.currentRevision("plugin.b"))
            assertEquals(3L, MediaPluginUiChangeBus.currentRevision())
            assertEquals(2, hitsA.get())
            assertEquals(2, hitsB.get())
            assertEquals(3, hitsGlobal.get())

            // Idempotent close stops further notifications immediately.
            subA.close()
            subA.close()
            throwingSub.close()
            MediaPluginUiChangeBus.notifyChanged("plugin.a")
            MediaPluginUiChangeBus.notifyChanged(null)
            assertEquals(2, hitsA.get())
            assertEquals(3, hitsB.get())
            assertEquals(5, hitsGlobal.get())

            subB.close()
            subGlobal.close()

            // Eviction beyond MAX_TRACKED_PLUGIN_REVISIONS (64) folds evicted revision into globalChangeRevision.
            MediaPluginUiChangeBus.resetForTest()
            for (i in 0..64) {
                MediaPluginUiChangeBus.notifyChanged("plugin.evict.$i")
            }
            assertEquals(65L, MediaPluginUiChangeBus.currentRevision())
            assertTrue(
                "Oldest evicted plugin must retain folded dirty revision >= 1",
                MediaPluginUiChangeBus.currentRevision("plugin.evict.0") >= 1L
            )
            assertTrue(
                "Unseen plugin also observes folded global floor >= 1",
                MediaPluginUiChangeBus.currentRevision("plugin.unseen") >= 1L
            )
        } finally {
            MediaPluginUiChangeBus.resetForTest()
        }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
