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
import org.junit.Assert.*
import org.junit.Test
import tv.danmaku.bili.ui.main2.mine.HomeUserCenterFragment

class MineVipVisibilityTest {
    private class Card(initial: Int) : FrameLayout(ContextWrapper(null)) {
        var current = initial
        var writes = 0
        override fun getVisibility() = current
        override fun setVisibility(value: Int) { current = value; writes++ }
        override fun isAttachedToWindow() = false
        override fun addOnAttachStateChangeListener(listener: OnAttachStateChangeListener) = Unit
    }
    private class Harness(registrar: HookRegistrar = TestHookRegistrar) {
        val evidence = arrayListOf<FeatureRuntimeStage>()
        val environment = HookEnvironment("tv.danmaku.bili", javaClass.classLoader,
            HookPointRegistry(javaClass.classLoader), registrar, { _, _ -> }, { _, message -> fail(message) }, { _, _ -> },
            runtimeEvidence = { _, stage, _ -> evidence += stage })
    }
    fun `host hidden cards never acquire blank space or false applied evidence`() {
        for (initial in listOf(View.GONE, View.INVISIBLE)) {
            val h = Harness(); val card = Card(initial)
            MineVipVisibility(h.environment, true).hide(card)
            assertEquals(initial, card.current)
            assertEquals(0, card.writes)
            assertEquals(listOf(FeatureRuntimeStage.OBSERVED), h.evidence)
        }
    }
    fun `asynchronous host updates stay hidden without reviving a naturally absent card`() {
        val h = Harness(); val card = Card(View.VISIBLE)
        val guard = MineVipVisibility(h.environment, true)
        guard.hide(card); assertEquals(View.INVISIBLE, card.current)
        card.current = View.GONE
        guard.hide(card); assertEquals(View.GONE, card.current)
        card.current = View.VISIBLE
        guard.hide(card); assertEquals(View.INVISIBLE, card.current)
        assertEquals(2, card.writes)
        assertEquals(1, h.evidence.count { it == FeatureRuntimeStage.APPLIED })
    }

    fun `created page hides its bridged binding before resume without hiding the page`() {
        val registrar = PlayerPortTestRegistrar()
        val h = Harness(registrar)
        val point = VersionAdapter.locateMineVip(requireNotNull(javaClass.classLoader))
        assertTrue(MineVipFeatureInstaller(true, false, point).install(h.environment) is FeatureInstallResult.Installed)

        val fragment = HomeUserCenterFragment()
        val page = Card(View.VISIBLE)
        val vip = Card(View.VISIBLE)
        registrar.invoke("mine.vip.on_view_created", fragment, arrayOf(page, null)) {
            fragment.vipManager().bind(vip)
            null
        }
        assertEquals(View.VISIBLE, page.current)
        assertEquals(View.GONE, vip.current)
        assertEquals(listOf(FeatureRuntimeStage.OBSERVED, FeatureRuntimeStage.APPLIED), h.evidence)
    }

    @org.junit.Test
    fun verifyAllCases() {
        fun runIsolated(block: (MineVipVisibilityTest) -> Unit) {
            val s = MineVipVisibilityTest()
            block(s)
        }
        runIsolated { s -> s.`host hidden cards never acquire blank space or false applied evidence`() }
        runIsolated { s -> s.`asynchronous host updates stay hidden without reviving a naturally absent card`() }
        runIsolated { s -> s.`created page hides its bridged binding before resume without hiding the page`() }
    }
}
