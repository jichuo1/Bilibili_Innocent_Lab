// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import com.Bilibili_Innocent_Lab.xposedmodule.contract.after
import com.Bilibili_Innocent_Lab.xposedmodule.contract.before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 商单跳过（详情页与 Story 共用）的源码契约护栏：
 * - 宿主窗口点击、调度器任务与动态代理必须过 HostThreadGuard 且未处理方法按返回类型给零值；
 * - 详情页与 Story 的 seek 必须共用命名常量 `ACCURATE_SEEK = true`；
 * - Story 不走 DEX 辅助、不碰 Theseus 家族名、共用详情页仓库并按准入门控绑定。
 */
class SponsorBlockWiringContractTest {

    @Test
    fun `detail and story host stack entries stay guarded and proxies return typed defaults`() {
        val overlay = SourceContract.read("hook/feature/sponsor/SponsorHintOverlay.kt")
        assertTrue(overlay.contains("setOnClickListener { HostThreadGuard.run(\"sponsorblock.hint.click\")"))
        assertTrue(overlay.contains("setOnClickListener { HostThreadGuard.run(\"sponsorblock.hint.dismiss\")"))
        assertTrue(overlay.contains("HostThreadGuard.run(\"sponsorblock.hint.layout\")"))
        assertTrue(overlay.contains("SponsorHintLayoutPolicy.resolve("))
        assertTrue(overlay.contains("findPortraitVideoBottomInRoot(root)"))
        assertTrue(overlay.contains("fun updateSeekBarClearTop("))
        assertTrue(overlay.contains("detachLayoutListener()"))
        assertFalse(overlay.contains("setOnClickListener { if (shown == hint) action(hint) }"))

        for (path in listOf("hook/feature/sponsor/SponsorPlayerSessions.kt", "hook/feature/sponsor/StorySponsorSessions.kt")) {
            val proxy = SourceContract.read(path).after("Proxy.newProxyInstance(").before("val ")
            assertTrue(path, proxy.contains("hostProxyDefaultValue(method.returnType)"))
            assertFalse(path, proxy.contains("else -> null"))
            assertFalse(path, Regex("\\n\\s+null\\n\\s+\\}").containsMatchIn(proxy))
        }

        val sessions = SourceContract.read("hook/feature/sponsor/SponsorPlayerSessions.kt")
        assertTrue(sessions.contains("HostThreadGuard.runnable(\"sponsorblock.main\""))
        assertTrue(sessions.contains("HostThreadGuard.runnable(\"sponsorblock.timer\""))
        assertTrue(sessions.contains("HostThreadGuard.run(\"sponsorblock.observer\")"))
        assertTrue(sessions.contains("HostThreadGuard.run(\"sponsorblock.unregister\")"))
        assertTrue(sessions.contains("session.controller.dismissHint()"))
        assertFalse(sessions.contains("handler.post {"))
        assertFalse(sessions.contains("Runnable(block)"))

        val access = SourceContract.read("hook/adapter/SponsorPlayerAccess.kt")
        assertTrue(access.contains("fun isPlayableInterface("))
        assertTrue(access.contains("fun resolveRunSurface("))
        assertTrue(access.contains("fun resolveContinuationOwnerField("))
        for (hardcoded in listOf("\"hcg2\"", "\"nmq2\"", "\"bpq2\"", "\"spq2\"")) {
            assertFalse("SponsorPlayerAccess must not hardcode $hardcoded", access.contains(hardcoded))
        }
    }

    @Test
    fun `detail and story seeks pass the named accurate seek constant never literal false`() {
        val access = SourceContract.read("hook/adapter/SponsorPlayerAccess.kt")
        val detail = SourceContract.read("hook/feature/sponsor/SponsorPlayerSessions.kt")
        val story = SourceContract.read("hook/feature/sponsor/StorySponsorSessions.kt")

        assertTrue(access.contains("const val ACCURATE_SEEK = true"))
        assertFalse(access.contains("const val ACCURATE_SEEK = false"))

        val detailSeek = detail.after("override fun seek(").before("fun start()")
        assertTrue(detailSeek.contains("access.seek.invoke(wrapper, targetMs, SponsorPlayerAccess.ACCURATE_SEEK)"))
        assertFalse(detailSeek.contains("targetMs, false"))

        val storySeek = story.after("override fun seek(targetMs: Int)").before("fun start()")
        assertTrue(storySeek.contains("access.core.seek.invoke(it, targetMs, SponsorPlayerAccess.ACCURATE_SEEK)"))
        assertFalse(storySeek.contains("targetMs, false"))
    }

    @Test
    fun `story sponsor resolves without dex assist, shares detail repository, and gates item binding`() {
        val installer = SourceContract.read("hook/feature/SponsorBlockStoryFeatureInstaller.kt")
        val sessions = SourceContract.read("hook/feature/sponsor/StorySponsorSessions.kt")
        val access = SourceContract.read("hook/adapter/SponsorStoryAccess.kt")
        val core = SourceContract.read("hook/adapter/SponsorCoreApi.kt")
        val session = SourceContract.read("hook/feature/sponsor/StorySponsorSession.kt")

        for (source in listOf(installer, sessions, access, core, session)) {
            for (forbidden in listOf("DexKit", "DexMeguviz", "DexRefHookBridge", "DexAssist")) {
                assertFalse(forbidden, source.contains(forbidden))
            }
            assertFalse(source.contains("com.bilibili.ship.theseus"))
            assertFalse(source.contains("getDeclaredMethod")); assertFalse(source.contains("Class.forName"))
        }
        assertTrue(access.contains("KavaMemberLookup as Lookup")); assertTrue(core.contains("KavaMemberLookup as Lookup"))
        assertTrue(installer.contains("registrationStarted.compareAndSet(false, true)"))
        assertTrue(installer.contains("reportStatus(STATUS, MISSING)"))

        assertTrue(sessions.contains("HostThreadGuard.runnable(\"sponsorblock_story.main\""))
        assertTrue(sessions.contains("HostThreadGuard.runnable(\"sponsorblock_story.timer\""))
        assertTrue(sessions.contains("HostThreadGuard.run(\"sponsorblock_story.observer\")"))
        assertTrue(sessions.contains("HostThreadGuard.run(\"sponsorblock_story.unregister\")"))
        assertTrue(sessions.contains("shell.session.dismissHint()"))
        assertFalse(sessions.contains("handler.post { "))
        assertFalse(sessions.contains("handler.post(Runnable"))

        // 宿主直接调用这个代理，框架的 PROTECTIVE 兜不住；规范见 FeatureHostGuardAndContainmentContractTest。
        val proxy = sessions.after("Proxy.newProxyInstance(").before("val target = core.get()")
        assertTrue(proxy.contains("hostProxyDefaultValue(method.returnType)"))
        assertFalse(proxy.contains("else -> null")); assertFalse(proxy.contains("\n                        null\n"))

        val ids = Regex("\"\\\$hookIdPrefix\\.[a-z.]+(\\\$[a-z]+)?\"").findAll(sessions).map { it.value }.toList()
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(sessions.contains("\"\$hookIdPrefix.create\"")); assertTrue(sessions.contains("\"\$hookIdPrefix.pager\""))
        assertTrue(sessions.contains("access.isStoryActivity(activity)"))
        assertTrue(sessions.contains("unbind(owner)\n        val shell = Shell(owner, core, activity)"))

        // 中立交接对象严禁引入 Android / Theseus / Dex 符号，避免污染 Story 边界。
        val handoffSource = SourceContract.read("hook/feature/sponsor/SponsorDetailHandoff.kt")
        for (forbidden in listOf("android.", "theseus", "DexKit", "DexMeguviz", "DexAssist", "SponsorPlayerAccess")) {
            assertFalse("SponsorDetailHandoff must stay neutral: $forbidden", handoffSource.contains(forbidden))
        }
        assertTrue(access.contains("AdInfoPayloadInspector.resolve("))
        assertTrue(access.contains("StoryTransparentActivity"))
        assertTrue(access.contains("fun isStoryActivity("))
        assertTrue(installer.contains("FeatureScopedRegistrar(environment.registrar.rootRegistrar, SponsorBlockFeatureInstaller.ID)"))
        assertTrue(installer.contains("if (detailHandoffOnly) {"))
        assertTrue(installer.contains("return FeatureInstallResult.Skipped(\"disabled\")"))
        assertTrue(installer.contains("hookIdPrefix = \"\${SponsorBlockFeatureInstaller.ID}.story_handoff\""))

        val hook = SourceContract.read("hook/HookEntry.kt")
        assertTrue(hook.contains("repository = { sponsorRepository.value }"))
        assertEquals(2, Regex("repository = \\{ sponsorRepository\\.value \\}").findAll(hook).count())
        assertTrue(hook.contains("sponsorInstaller,\n                    sponsorStoryInstaller,"))
        assertTrue(hook.contains("enabled = sponsorEnabled && hookConfig.getBoolean(FeaturePreferences.SPONSORBLOCK_STORY, false)"))
        assertTrue(hook.contains("detailHandoffEnabled = sponsorEnabled"))
        assertTrue(hook.contains("detailHandoff = sponsorDetailHandoff"))
        assertTrue(hook.contains("if (!hostPlugins.hasAuthorizedSession())"))
        assertTrue(hook.contains("sharedPluginPipeline.addFirstContentFilterListener"))
        assertTrue(hook.contains("sharedPluginPipeline.addFirstDanmakuFilterListener"))

        assertTrue(session.contains("if (detailHandoffOnly && !detailHandoffMatched)"))
        assertTrue(session.contains("diagnostic(\"bind.denied.handoff-only\", \"\")"))
        assertTrue(session.contains("if (!handoffAuthorized && !free && !budget.tryAcquire())"))
        assertTrue(session.contains("StorySponsorGate.evaluate(playable, loaded, host.details(), detailHandoffMatched)"))
        assertTrue(session.contains("SponsorPlaybackController(verdict.video"))
        assertTrue(session.contains("TAIL_GUARD_MS"))
        assertTrue(session.contains("executing()\n            host.seek(targetMs)"))

        // 永久拒绝按已装载条目编号记住，暂未就绪的拒绝每次进度回调都要重判。
        val reconcile = session.after("private fun reconcile()").before("private fun bind(")
        assertTrue(reconcile.contains("if (loaded != null && loaded == rejected) return"))
        assertTrue(reconcile.contains("if (verdict.final) rejected = loaded"))
        assertTrue(session.after("fun itemChanged()").before("fun seekStarted(").contains("rejected = null"))
        assertTrue(SourceContract.read("hook/feature/sponsor/StorySponsorGate.kt").contains("\"blocked-detail\""))
    }

    @Test
    fun `app removes hardcoded dead sponsorblock host and routes queries through official plugin bridge`() {
        for ((relPath, raw) in SourceContract.allMainKotlinSources()) {
            assertFalse(
                "Main source '$relPath' must not hardcode shut-down www.bsbsb.top endpoint",
                raw.contains("www.bsbsb.top")
            )
        }
        val hook = SourceContract.read("hook/HookEntry.kt")
        assertTrue(hook.contains("PluginBackedSponsorSegmentSource(sponsorStore)"))
        assertFalse(hook.contains("SponsorBlockClient("))

        val installer = SourceContract.read("hook/feature/SponsorBlockFeatureInstaller.kt")
        assertTrue(installer.contains("PluginBackedSponsorSegmentSource(null)"))

        val bootstrap = SourceContract.read("plugin/runtime/PluginBootstrap.kt")
        assertTrue(bootstrap.contains("OFFICIAL_SPONSORBLOCK_PLUGIN_ID"))
        assertTrue(bootstrap.contains("extractPluginStringSettings(pluginId, settingsSnapshot)"))
        assertTrue(bootstrap.contains("SponsorBlockProviderBridge.markBootstrapSettled()"))

        val coordinator = SourceContract.read("plugin/runtime/HostPluginCoordinator.kt")
        assertTrue(coordinator.contains("SponsorBlockProviderBridge.markBootstrapSettled()"))
    }

    @Test
    fun `seekbar highlight overlay stays guarded, weak-referenced, and routes jumps through accurate seek`() {
        val seekOverlay = SourceContract.read("hook/feature/sponsor/SponsorSeekBarOverlay.kt")
        assertTrue(seekOverlay.contains("HostThreadGuard.call(\"sponsorblock.seekbar.predraw\", true)"))
        assertTrue(seekOverlay.contains("HostThreadGuard.run(\"sponsorblock.marker.click\")"))
        assertTrue(seekOverlay.contains("WeakReference(root)"))
        assertTrue(seekOverlay.contains("WeakReference<AbsSeekBar>(null)"))
        assertTrue(seekOverlay.contains("WeakReference<FrameLayout>(null)"))
        assertTrue(seekOverlay.contains("WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()"))
        assertTrue(seekOverlay.contains("CornerPathEffect("))
        assertTrue(seekOverlay.contains("MarkerRippleMaskDrawable"))
        assertFalse(seekOverlay.contains("android.widget.TextView"))
        assertTrue(seekOverlay.contains("findDirectChildBranchIndex(root, seekBar)"))
        assertTrue(seekOverlay.contains("isSeekBarCurrentlyVisible(current, root)"))
        assertTrue(seekOverlay.contains("view !is RatingBar"))
        assertTrue(seekOverlay.contains("collectClassHierarchy(view, candidateClassChain)"))
        assertTrue(seekOverlay.contains("collectAncestorContext("))
        assertTrue(seekOverlay.contains("isCompactIconSiblingHudParent("))
        assertTrue(seekOverlay.contains("resolveCachedResourceEntryName("))
        assertTrue(seekOverlay.contains("highlightDrawable.clearSpans()"))
        assertTrue(seekOverlay.contains("SponsorSeekBarLayoutPolicy.SeekBarCandidateContext("))
        for (forbidden in listOf("DexKit", "DexMeguviz", "DexAssist", "getDeclaredMethod", "Class.forName")) {
            assertFalse("SponsorSeekBarOverlay must not reference $forbidden", seekOverlay.contains(forbidden))
        }

        val seekPolicy = SourceContract.read("hook/feature/sponsor/SponsorSeekBarLayoutPolicy.kt")
        assertTrue(seekPolicy.contains("data class SeekBarCandidateContext("))
        assertTrue(seekPolicy.contains("dedicatedPlaybackWidgetScore("))
        assertTrue(seekPolicy.contains("isLikelyTransientLevelHud("))
        assertTrue(seekPolicy.contains("isPlaybackQualifiedResourceId("))
        assertTrue(seekPolicy.contains("removePrefix(\"tv.danmaku.\")"))
        assertTrue(seekPolicy.contains("isShortObfuscatedClassName("))
        val scoreBody = seekPolicy.after("fun seekBarCandidateScore(candidate: SeekBarCandidateContext): Int").before("fun seekBarCandidateScore(")
        assertTrue(scoreBody.contains("return -1"))
        assertFalse("seekBarCandidateScore must not fall back to unconditional acceptance", scoreBody.contains("else -> 10"))
        assertFalse("seekBarCandidateScore must not match broad package substring 'player'", seekPolicy.contains("\"player\" in lowerClass"))

        val controller = SourceContract.read("hook/feature/sponsor/SponsorPlaybackController.kt")
        val jumpBody = controller.after("fun jumpToMarker(").before("fun seekStarted(")
        assertTrue(jumpBody.contains("policy.requestMarkerJump(targetMs, range, isStart, now())?.let { send(it, automatic = false) }"))

        val hook = SourceContract.read("hook/HookEntry.kt")
        assertTrue(hook.contains("FeaturePreferences.SPONSORBLOCK_SEEKBAR_HIGHLIGHT, true"))
    }
}
