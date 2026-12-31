// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment

import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import com.Bilibili_Innocent_Lab.xposedmodule.contract.after
import com.Bilibili_Innocent_Lab.xposedmodule.contract.before
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentVisibilityWiringContractTest {

    @Test
    fun hostBootstrapCapabilityAndCiWireCommentVisibilityPlugin() {
        val catalog = SourceContract.read("plugin/capability/HostCapabilityCatalog.kt")
        assertTrue(catalog.contains("\"host.comment.visibility_evidence\""))

        val bootstrap = SourceContract.read("plugin/runtime/PluginBootstrap.kt")
        val branch = bootstrap
            .after("OFFICIAL_COMMENT_VISIBILITY_PLUGIN_ID -> {")
            .before("OFFICIAL_VISUAL_SR_CLS_PLUGIN_ID -> {")
        assertTrue(branch.contains("BilpCommentVisibilityPluginProvider("))
        assertTrue(branch.contains("CommentVisibilityProviderBridge.install(provider)"))
        assertTrue(branch.contains("provider.close()"))

        val workflow = SourceContract.readRepoFile("../.github/workflows/build-media-plugins.yml")
        assertTrue(workflow.contains("- comment-visibility"))
        assertTrue(workflow.contains(":plugins:comment-visibility:testDebugUnitTest"))
        assertTrue(workflow.contains(":plugins:comment-visibility:packageBilp"))
        assertTrue(workflow.contains(":plugins:comment-visibility:validateBilp"))
        assertTrue(workflow.contains("\"com.bilab.plugin.comment.visibility\""))
    }

    @Test
    fun replyTopologyWiresProbeActionCancellationAndCleanup() {
        val pager = SourceContract.read("hook/feature/comment/ReplyTopologyPager.kt")
        assertTrue(pager.contains("override fun onNodeVisibilityProbeRequested(rpid: Long)"))
        assertTrue(pager.contains("override fun onNodeVisibilityForceRefreshRequested(rpid: Long)"))
        assertTrue(pager.contains("override fun onNodeVisibilityAppealRequested(rpid: Long)"))
        assertTrue(pager.contains("dialogId = dialogId"))
        assertTrue(pager.contains("canAppealVisibility = result.appealSupported"))
        assertTrue(pager.contains("CommentVisibilitySelfAuthorResolver.isSelfAuthored("))
        assertTrue(pager.contains("CommentVisibilityProviderBridge.activeProvider()"))
        assertTrue(pager.contains("cancelVisibilityProbe(state)"))
        assertTrue(pager.contains("state.visibilityWorker?.shutdownNow()"))
        assertTrue(pager.contains("HostThreadGuard.run(\"comment_visibility.probe\")"))

        val panel = SourceContract.read("ui/overlay/ReplyTopologyPanelView.kt")
        assertTrue(panel.contains("onNodeProbe = { rpid ->"))
        assertTrue(panel.contains("onNodeForceRefresh = { rpid ->"))
        assertTrue(panel.contains("workflowAdapter.updateVisibilityProbeState("))
        assertTrue(panel.contains("onProbeVisibility = { selected -> panelListener?.onNodeVisibilityProbeRequested(selected) }"))
        assertTrue(panel.contains("onForceRefreshVisibility = { selected -> panelListener?.onNodeVisibilityForceRefreshRequested(selected) }"))
        assertTrue(panel.contains("onAppealVisibility = { selected -> panelListener?.onNodeVisibilityAppealRequested(selected) }"))
        assertFalse(panel.contains("private val probeView ="))
        assertTrue(panel.contains("appealView.setOnClickListener(null)"))

        val adapter = SourceContract.read("ui/overlay/ReplyTopologyWorkflowAdapter.kt")
        assertTrue(adapter.contains("HostThreadGuard.run(\"reply_topology.row_probe_visibility\")"))
        assertTrue(adapter.contains("HostThreadGuard.run(\"reply_topology.row_probe_refresh\")"))
        assertTrue(adapter.contains("isSelfAuthored(current.authorMids[graphIndex], holder.boundRpid)"))
        assertTrue(adapter.contains("nodeProbe = null"))
        assertTrue(adapter.contains("nodeForceRefresh = null"))

        val explorer = SourceContract.read("ui/overlay/ReplyTopologyTreeExplorer.kt")
        assertTrue(explorer.contains("HostThreadGuard.run(\"reply_topology.tree_probe_visibility\")"))
        assertTrue(explorer.contains("HostThreadGuard.run(\"reply_topology.tree_probe_refresh\")"))
        assertTrue(explorer.contains("HostThreadGuard.run(\"reply_topology.tree_probe_appeal\")"))
        assertTrue(explorer.contains("isSelfAuthoredNode(value, index)"))
        assertTrue(explorer.contains("probeVisibility = null"))
        assertTrue(explorer.contains("forceRefreshVisibility = null"))
        assertTrue(explorer.contains("appealVisibility = null"))

        val selfResolver = SourceContract.read("hook/feature/comment/CommentVisibilitySelfAuthorResolver.kt")
        assertTrue(selfResolver.contains("com.bilibili.lib.accounts.BiliAccounts"))
        assertFalse(selfResolver.contains("getAccessToken"))
        assertFalse(selfResolver.contains("getAccessKey"))
        assertFalse(selfResolver.contains("getAccountCookie"))
    }

    @Test
    fun hostWiresCrossGenerationSendObserverAndLifecycleSafeAutoProbeCoordinator() {
        val hookEntry = SourceContract.read("hook/HookEntry.kt")
        assertTrue(hookEntry.contains("CommentVisibilitySendFeatureInstaller("))
        assertTrue(hookEntry.contains("featureInstallCoordinator.installAll(listOf(commentVisibilitySendInstaller))"))
        assertTrue(hookEntry.contains("CommentVisibilityAutoProbeCoordinator.attachApplication("))

        val sendInstaller = SourceContract.read("hook/feature/comment/CommentVisibilitySendFeatureInstaller.kt")
        assertTrue(sendInstaller.contains("okhttp3.OkHttpClient"))
        assertTrue(sendInstaller.contains("getInterceptors"))
        assertTrue(sendInstaller.contains("peekBody"))
        assertTrue(sendInstaller.contains("/x/v2/reply/add"))
        assertTrue(sendInstaller.contains("MossRpcChannel.mountAll("))
        assertTrue(sendInstaller.contains("AddReplyReq"))
        assertTrue(sendInstaller.contains("AddReplyResp"))
        assertTrue(sendInstaller.contains("isAutoCheckOnSendEnabled()"))

        val autoCoordinator = SourceContract.read("hook/feature/comment/CommentVisibilityAutoProbeCoordinator.kt")
        assertTrue(autoCoordinator.contains("WeakReference<Activity>"))
        assertTrue(autoCoordinator.contains("WeakReference<Application>"))
        assertTrue(autoCoordinator.contains("fun cancelAllPending()"))
        assertTrue(autoCoordinator.contains("https://www.bilibili.com/h5/comment/appeal"))
        assertTrue(autoCoordinator.contains("PluginCommentProbeMode.POST_SEND_INITIAL"))
        assertTrue(autoCoordinator.contains("PluginCommentProbeMode.POST_SEND_RECHECK"))

        assertTrue(sendInstaller.contains("onErrorWithRequest ="))
        assertTrue(sendInstaller.contains("extractBusinessErrorCode("))
        val interceptorsAfter = sendInstaller
            .after("comment.visibility.http.interceptors")
            .before("private fun proceedSafely(")
        assertFalse(
            "OkHttpClient.interceptors() hook must not early-return on activeProvider() before proxy.intercept()",
            interceptorsAfter.contains("CommentVisibilityProviderBridge.activeProvider()")
        )
        assertTrue(sendInstaller.contains("simple == \"KMossException\""))
        assertTrue(sendInstaller.contains("CommentVisibilityProviderBridge.requestDeferredReprobe()"))
        assertTrue(autoCoordinator.contains("CommentVisibilityProviderBridge.requestDeferredReprobe()"))
        val providerFile = SourceContract.read("hook/feature/comment/CommentVisibilityPluginProvider.kt")
        assertTrue(providerFile.contains("fun requestDeferredReprobe(): Boolean"))
        assertTrue(providerFile.contains("prev != null && prev !== next"))
        val coordinator = SourceContract.read("plugin/runtime/HostPluginCoordinator.kt")
        assertTrue(coordinator.contains("CommentVisibilityProviderBridge.registerDeferredReprobe"))
    }
}
