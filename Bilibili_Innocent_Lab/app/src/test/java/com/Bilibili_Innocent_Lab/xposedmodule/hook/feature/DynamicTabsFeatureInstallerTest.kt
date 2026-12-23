// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.content.ContextWrapper
import android.view.View
import android.widget.FrameLayout
import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.bapis.bilibili.app.dynamic.v2.DynScreenTab
import com.bapis.bilibili.app.dynamic.v2.DynTab
import com.bapis.bilibili.app.dynamic.v2.DynTabReply
import com.bapis.bilibili.app.dynamic.v2.DynTabReq
import com.bapis.bilibili.app.dynamic.v2.DynamicMoss
import com.bilibili.lib.moss.api.MossResponseHandler
import kmpfixture.modern.Descriptor
import kmpfixture.modern.GrpcEngine
import kmpfixture.modern.Handler
import kmpfixture.modern.KMossException
import kmpfixture.modern.Service
import kotlinx.serialization.SerializationStrategy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DynamicTabsFeatureInstallerTest {

    private object DummyStrategy : SerializationStrategy<Any>

    private fun environment(
        registrar: PlayerPortTestRegistrar,
        evidence: MutableList<Pair<String, FeatureRuntimeStage>> = mutableListOf(),
        statuses: MutableMap<String, String> = linkedMapOf(),
        errors: MutableList<String> = mutableListOf()
    ): HookEnvironment = HookEnvironment(
        processName = "tv.danmaku.bili",
        classLoader = javaClass.classLoader,
        hookPoints = HookPointRegistry(javaClass.classLoader),
        registrar = registrar,
        logInfo = { _, _ -> },
        logError = { key, _ -> errors += key },
        reportStatus = { k, v -> statuses[k] = v },
        runtimeEvidence = { id, stage, _ -> evidence += id to stage }
    )

    private fun wireEnginePoint(): VersionAdapter.HookPoint {
        val method = GrpcEngine::class.java.declaredMethods.single { it.name == "a" }
        return VersionAdapter.HookPoint(
            className = GrpcEngine::class.java.name,
            methodName = method.name,
            paramClassNames = method.parameterTypes.map { it.name }
        )
    }

    @Test
    fun `prefer video rewrites screenTab defaultTab copy-on-change and leaves single-container dynTab intact`() {
        val rewriter = requireNotNull(DynamicTabReplyRewriter.resolve(javaClass.classLoader!!))
        val allTab = DynScreenTab(title = "全部", name = "all", defaultTab = true, titleExtra = "keep")
        val videoTab = DynScreenTab(title = "视频", name = "video", defaultTab = false, titleExtra = "v-extra")
        val cityTab = DynScreenTab(title = "同城", name = "city", defaultTab = false)
        val containerDynTab = DynTab(
            title = "动态",
            anchor = "all",
            uri = "bilibili://following/mediator/all",
            defaultTab = true
        )
        val original = DynTabReply(
            screenTabs = listOf(allTab, videoTab, cityTab),
            dynTabs = listOf(containerDynTab),
            abTestVars = mapOf("k" to "v")
        )

        val first = rewriter.rewrite(original, hideCity = false, hideSchool = false, preferVideo = true)
        assertNull(first.error)
        assertTrue(first.changed)
        assertTrue(first.videoPreferred)
        assertFalse(first.removedCity)
        assertFalse(first.removedSchool)

        val updated = first.reply as DynTabReply
        assertNotSame(original, updated)
        assertEquals(mapOf("k" to "v"), updated.abTestVars)
        assertEquals(listOf(false, true, false), updated.screenTabs.map { it.defaultTab })
        assertEquals(listOf("keep", "v-extra", ""), updated.screenTabs.map { it.titleExtra })
        // 现代单容器 dynTab 不含独立视频页签，必须保持原样不清空 defaultTab。
        assertSame(containerDynTab, updated.dynTabs.single())
        assertTrue(updated.dynTabs.single().defaultTab)
        // 原对象未被原地修改。
        assertTrue(original.screenTabs[0].defaultTab)
        assertFalse(original.screenTabs[1].defaultTab)
        // 幂等性：再次改写无变化且返回同一对象引用。
        val second = rewriter.rewrite(updated, hideCity = false, hideSchool = false, preferVideo = true)
        assertFalse(second.changed)
        assertSame(updated, second.reply)
        // 不碰默认单例。
        val defaultResult = rewriter.rewrite(DynTabReply.getDefaultInstance(), true, true, true)
        assertFalse(defaultResult.changed)
        assertSame(DynTabReply.getDefaultInstance(), defaultResult.reply)
    }

    @Test
    fun `prefer video matches KMP videos tab name and legacy top-level dynTab video`() {
        val rewriter = requireNotNull(DynamicTabReplyRewriter.resolve(javaClass.classLoader!!))
        val reply = DynTabReply(
            screenTabs = listOf(
                DynScreenTab(title = "综合", name = "all", defaultTab = true),
                DynScreenTab(title = "投稿", name = "videos", defaultTab = false)
            ),
            dynTabs = listOf(
                DynTab(title = "综合", anchor = "all", uri = "bilibili://following/home_tab_all", defaultTab = true),
                DynTab(title = "视频", anchor = "video", uri = "bilibili://following/home_tab_video", defaultTab = false)
            )
        )

        val outcome = rewriter.rewrite(reply, hideCity = false, hideSchool = false, preferVideo = true)
        assertTrue(outcome.changed)
        assertTrue(outcome.videoPreferred)
        val updated = outcome.reply as DynTabReply
        assertEquals(listOf(false, true), updated.screenTabs.map { it.defaultTab })
        assertEquals(listOf(false, true), updated.dynTabs.map { it.defaultTab })
    }

    @Test
    fun `hide city and school removes entries, promotes fallback default when needed, and never empties list`() {
        val rewriter = requireNotNull(DynamicTabReplyRewriter.resolve(javaClass.classLoader!!))
        val cityDefault = DynTabReply(
            screenTabs = listOf(
                DynScreenTab(title = "全部", name = "all", defaultTab = false),
                DynScreenTab(title = "同城", name = "same_city", defaultTab = true),
                DynScreenTab(title = "校园", name = "campus", defaultTab = false)
            )
        )
        val promoted = rewriter.rewrite(cityDefault, hideCity = true, hideSchool = true, preferVideo = false)
        assertTrue(promoted.changed)
        assertTrue(promoted.removedCity)
        assertTrue(promoted.removedSchool)
        assertFalse(promoted.videoPreferred)
        val kept = (promoted.reply as DynTabReply).screenTabs
        assertEquals(listOf("all"), kept.map { it.name })
        assertTrue(kept.single().defaultTab)

        // 全部被过滤时必须故障开放，保留原列表不清空。
        val onlyHidden = DynTabReply(
            screenTabs = listOf(
                DynScreenTab(title = "同城", name = "city", defaultTab = true),
                DynScreenTab(title = "校园", name = "school", defaultTab = false)
            )
        )
        val safe = rewriter.rewrite(onlyHidden, hideCity = true, hideSchool = true, preferVideo = false)
        assertFalse(safe.changed)
        assertSame(onlyHidden, safe.reply)
    }

    @Test
    fun `build failure or corrupt readback fails open without mutating original`() {
        val rewriter = requireNotNull(DynamicTabReplyRewriter.resolve(javaClass.classLoader!!))
        val tabs = listOf(
            DynScreenTab(title = "全部", name = "all", defaultTab = true),
            DynScreenTab(title = "视频", name = "video", defaultTab = false)
        )
        val failing = DynTabReply(screenTabs = tabs, failBuild = true)
        val failOutcome = rewriter.rewrite(failing, hideCity = false, hideSchool = false, preferVideo = true)
        assertFalse(failOutcome.changed)
        assertNotNull(failOutcome.error)
        assertSame(failing, failOutcome.reply)

        val corrupt = DynTabReply(screenTabs = tabs, corruptBuild = true)
        val corruptOutcome = rewriter.rewrite(corrupt, hideCity = false, hideSchool = false, preferVideo = true)
        assertFalse(corruptOutcome.changed)
        assertNotNull(corruptOutcome.error)
        assertSame(corrupt, corruptOutcome.reply)
    }

    @Test
    fun `installer covers java sync, java async, disk cache parseFrom, and KMP wire simultaneously without raw conflict`() {
        val registrar = PlayerPortTestRegistrar()
        val evidence = mutableListOf<Pair<String, FeatureRuntimeStage>>()
        val statuses = linkedMapOf<String, String>()
        val installer = DynamicTabsFeatureInstaller(
            hideCity = true,
            hideSchool = false,
            preferVideo = true,
            point = null,
            kmpGrpcWireEngine = wireEnginePoint()
        )
        val env = environment(registrar, evidence, statuses)

        val installResult = installer.install(env)
        assertTrue(installResult is FeatureInstallResult.Installed)
        assertTrue((installResult as FeatureInstallResult.Installed).complete)
        assertEquals("success", statuses["dynamic_tabs_status"])
        assertTrue(registrar.hooks.containsKey("dynamic.tabs.moss.sync.executeDynTab"))
        assertTrue(registrar.hooks.containsKey("dynamic.tabs.moss.async.dynTab"))
        assertTrue(registrar.hooks.containsKey("dynamic.tabs.cache.parse"))
        assertTrue(registrar.hooks.containsKey("kmp.grpc.wire.channel"))

        val baseReply = DynTabReply(
            screenTabs = listOf(
                DynScreenTab(title = "全部", name = "all", defaultTab = true),
                DynScreenTab(title = "视频", name = "video", defaultTab = false),
                DynScreenTab(title = "同城", name = "city", defaultTab = false)
            ),
            dynTabs = listOf(DynTab(title = "动态", anchor = "all", defaultTab = true)),
            abTestVars = mapOf("exp" to "1")
        )

        // 1. Java 同步通道 executeDynTab
        val syncUpdated = registrar.invoke(
            "dynamic.tabs.moss.sync.executeDynTab",
            DynamicMoss(),
            arrayOf<Any?>(DynTabReq())
        ) { baseReply } as DynTabReply
        assertEquals(listOf("all", "video"), syncUpdated.screenTabs.map { it.name })
        assertEquals(listOf(false, true), syncUpdated.screenTabs.map { it.defaultTab })

        // 2. Java 异步通道 dynTab
        var asyncDelivered: DynTabReply? = null
        val asyncHandler = object : MossResponseHandler {
            override fun onNext(reply: Any?) {
                asyncDelivered = reply as? DynTabReply
            }
            override fun onCompleted() = Unit
            override fun onError(error: Throwable) = Unit
        }
        registrar.invoke(
            "dynamic.tabs.moss.async.dynTab",
            DynamicMoss(),
            arrayOf<Any?>(DynTabReq(), asyncHandler)
        ) { callArgs ->
            (callArgs[1] as MossResponseHandler).onNext(baseReply)
            null
        }
        assertEquals(listOf("all", "video"), asyncDelivered?.screenTabs?.map { it.name })
        assertEquals(listOf(false, true), asyncDelivered?.screenTabs?.map { it.defaultTab })

        // 3. 冷启本地缓存 DynTabReply.parseFrom([B)：普通作用域改写，raw 作用域放行原对象
        val cacheUpdated = registrar.invoke(
            "dynamic.tabs.cache.parse",
            null,
            arrayOf<Any?>(baseReply.toByteArray())
        ) { baseReply } as DynTabReply
        assertEquals(listOf(false, true), cacheUpdated.screenTabs.map { it.defaultTab })

        val rawCacheResult = KotlinMossChannel.raw {
            registrar.invoke(
                "dynamic.tabs.cache.parse",
                null,
                arrayOf<Any?>(baseReply.toByteArray())
            ) { baseReply }
        }
        assertSame(baseReply, rawCacheResult)

        // 4. KMP 线格式通道（同时验证 parseFrom raw 作用域隔离不会吞掉 wire 改写）
        val descriptor = Descriptor("bilibili.app.dynamic.v2", "Dynamic", "DynTab", DynTabReq::class, DummyStrategy)
        var deliveredWireBytes: ByteArray? = null
        val hostDelegate = object : Handler {
            override fun onNext(bytes: ByteArray?) {
                deliveredWireBytes = bytes
            }
            override fun onCompleted() = Unit
            override fun onError(error: KMossException) = Unit
        }
        registrar.invoke(
            "kmp.grpc.wire.channel",
            GrpcEngine(emptyList()),
            arrayOf<Any?>(Service("grpc.biliapi.net"), descriptor, ByteArray(0), hostDelegate, null)
        ) { callArgs ->
            val wrappedHandler = callArgs[3] as Handler
            assertNotSame(hostDelegate, wrappedHandler)
            wrappedHandler.onNext(baseReply.toByteArray())
            null
        }
        val rawDelivered = requireNotNull(deliveredWireBytes)
        val decoded = KotlinMossChannel.raw { DynTabReply.parseFrom(rawDelivered) }
        assertEquals(listOf("all", "video"), decoded.screenTabs.map { it.name })
        assertEquals(listOf(false, true), decoded.screenTabs.map { it.defaultTab })
        assertEquals(mapOf("exp" to "1"), decoded.abTestVars)
        assertTrue(decoded.dynTabs.single().defaultTab)

        assertTrue((DynamicTabsFeatureInstaller.ID to FeatureRuntimeStage.ADAPTED) in evidence)
        assertTrue(("dynamic_video_tab_preferred" to FeatureRuntimeStage.APPLIED) in evidence)
        assertTrue(("dynamic_city_tab_hidden" to FeatureRuntimeStage.APPLIED) in evidence)
    }

    private class FakeTab(private val pos: Int, var selected: Boolean = false) {
        var selectCalls = 0
        fun getPosition(): Int = pos
        fun isSelected(): Boolean = selected
        fun select() {
            selected = true
            selectCalls++
        }
    }

    private class FakeTabLayout(var tabAtPos: Any?) : FrameLayout(ContextWrapper(null)) {
        var attached = false
        val attachListeners = mutableListOf<OnAttachStateChangeListener>()
        val animQueue = mutableListOf<Runnable>()
        val postQueue = mutableListOf<Runnable>()

        override fun isAttachedToWindow(): Boolean = attached
        override fun addOnAttachStateChangeListener(listener: OnAttachStateChangeListener) {
            attachListeners += listener
        }
        override fun removeOnAttachStateChangeListener(listener: OnAttachStateChangeListener) {
            attachListeners -= listener
        }
        override fun postOnAnimation(action: Runnable) {
            animQueue += action
        }
        override fun post(action: Runnable): Boolean {
            postQueue += action
            return true
        }
        @Suppress("UNUSED_PARAMETER")
        fun getTabAt(position: Int): Any? = tabAtPos
    }

    @Test
    fun `video tab preference retries after window attach and drops stale tab safely`() {
        val preference = DynamicVideoTabPreference()
        val videoTab = FakeTab(pos = 1, selected = false)
        val layout = FakeTabLayout(videoTab)
        var selectedCount = 0
        var error: Throwable? = null

        // 添加页签时尚未附着窗口：不应立即放弃，应挂一次性 attach 监听，且重复调度幂等。
        preference.schedule(layout, videoTab, onSelected = { selectedCount++ }, onError = { error = it })
        preference.schedule(layout, videoTab, onSelected = { selectedCount++ }, onError = { error = it })
        assertEquals(1, layout.attachListeners.size)
        assertEquals(0, videoTab.selectCalls)

        layout.attached = true
        layout.attachListeners.toList().forEach { it.onViewAttachedToWindow(layout) }
        assertTrue("attach listener should unregister itself", layout.attachListeners.isEmpty())
        assertEquals(1, layout.animQueue.size)

        layout.animQueue.removeAt(0).run()
        assertEquals(1, layout.postQueue.size)
        layout.postQueue.removeAt(0).run()

        assertNull(error)
        assertEquals(1, videoTab.selectCalls)
        assertTrue(videoTab.selected)
        assertEquals(1, selectedCount)

        // 若回调执行前宿主已重建并替换 Tab，旧 Tab 不应触发 select。
        val staleTab = FakeTab(pos = 1, selected = false)
        val rebuiltLayout = FakeTabLayout(FakeTab(pos = 1, selected = false)).apply { attached = true }
        var staleSelected = 0
        preference.schedule(rebuiltLayout, staleTab, onSelected = { staleSelected++ }, onError = { error = it })
        rebuiltLayout.animQueue.removeAt(0).run()
        rebuiltLayout.postQueue.removeAt(0).run()
        assertNull(error)
        assertEquals(0, staleTab.selectCalls)
        assertEquals(0, staleSelected)
    }
}
