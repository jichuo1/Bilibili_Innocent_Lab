package com.Bilibili_Innocent_Lab.xposedmodule.plugin

import com.Bilibili_Innocent_Lab.xposedmodule.hook.config.SnapshotHookConfigSource
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.FakeXposedFramework
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernHookRuntime
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.HostPluginCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.settings.remote.RemoteHookConfigContract
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class HostPluginCoordinatorTest {
    @Test
    fun emptyDigestDoesNotCreateAPipelineOrActivateAgentTools() {
        val coordinator = HostPluginCoordinator()
        coordinator.admit(" ", MAIN_PROCESS)
        assertNull(coordinator.prepareContentPipeline())
        assertNull(coordinator.currentAgentTools())
        assertFalse(coordinator.suppressionChecker().invoke("comment.ai_rule"))

        coordinator.admit("a".repeat(64), MAIN_PROCESS)
        assertNotNull(coordinator.prepareContentPipeline())
    }

    @Test
    fun laterConfigurationCannotReplaceTheFirstAdmittedSessionOrPipeline() {
        val coordinator = HostPluginCoordinator()
        coordinator.admit("a".repeat(64), MAIN_PROCESS)
        val pipeline = coordinator.prepareContentPipeline()
        coordinator.admit("b".repeat(64), MEDIA_PROCESS)
        assertNotNull(pipeline)
        assertSame(pipeline, coordinator.prepareContentPipeline())
        assertNull(coordinator.currentAgentTools())
    }

    @Test
    fun mediaProcessNeverPreparesTheSharedMainContentPipeline() {
        val coordinator = HostPluginCoordinator()
        coordinator.admit("a".repeat(64), MEDIA_PROCESS)
        assertNull(coordinator.prepareContentPipeline())

        coordinator.admit("b".repeat(64), MAIN_PROCESS)
        assertNull(coordinator.prepareContentPipeline())
    }

    private fun HostPluginCoordinator.admit(digest: String, process: String) {
        acceptAuthorizedConfig(
            config = SnapshotHookConfigSource(mapOf(RemoteHookConfigContract.KEY_PLUGIN_INDEX_DIGEST to digest), 1L),
            targetPackage = MAIN_PROCESS,
            processName = process,
            hostClassLoader = javaClass.classLoader!!,
            modernRuntime = ModernHookRuntime(FakeXposedFramework().xposed)
        )
    }

    private companion object {
        const val MAIN_PROCESS = "tv.danmaku.bili"
        const val MEDIA_PROCESS = "$MAIN_PROCESS:ijkservice"
    }
}
