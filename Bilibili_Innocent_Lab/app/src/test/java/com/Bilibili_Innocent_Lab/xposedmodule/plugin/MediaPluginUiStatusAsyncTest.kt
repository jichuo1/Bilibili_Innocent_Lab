// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual.OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginStatusSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiState
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.MediaPluginUiStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class MediaPluginUiStatusAsyncTest {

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
        assertEquals(OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID, deliveredRef.get()?.pluginId)
        assertEquals(MediaPluginUiState.NOT_INSTALLED, deliveredRef.get()?.state)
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
        assertEquals(OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID, queryFailureDelivered.get()?.pluginId)
        assertEquals(MediaPluginUiState.NOT_INSTALLED, queryFailureDelivered.get()?.state)

        val rejectedDelivered = AtomicReference<MediaPluginStatusSnapshot?>()
        val rejectingExecutor = Executor { throw RejectedExecutionException("executor saturated") }
        MediaPluginUiStatus.inspectAsyncWithQuery(
            pluginId = OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID,
            queryDiagnostics = { onSnapshot -> onSnapshot(null) },
            inspectSnapshot = { error("must not run when rejected") },
            onResult = { rejectedDelivered.set(it) },
            executor = rejectingExecutor
        )
        assertEquals(OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID, rejectedDelivered.get()?.pluginId)
        assertEquals(MediaPluginUiState.NOT_INSTALLED, rejectedDelivered.get()?.state)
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
        assertEquals(MediaPluginUiState.INSTALLED_RESTART_REQUIRED, secondDelivered.get()?.state)
        assertEquals("1.0.0", secondDelivered.get()?.versionName)
    }
}
