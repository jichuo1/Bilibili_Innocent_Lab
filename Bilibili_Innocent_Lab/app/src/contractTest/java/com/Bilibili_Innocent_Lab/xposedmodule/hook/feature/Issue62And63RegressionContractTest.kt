// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import com.Bilibili_Innocent_Lab.xposedmodule.contract.after
import com.Bilibili_Innocent_Lab.xposedmodule.contract.before
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #62（主动点开带过滤标签的 Story 稿件防“视频不见了”）与
 * Issue #63（平板横屏分栏 / Compose 自由复制气泡定位防大幅偏移）源码契约护栏。
 */
class Issue62And63RegressionContractTest {

    @Test
    fun `copy bubble measures body before resolving placement and tracks compose touch weakly`() {
        val bubble = SourceContract.read("hook/hostui/overlays/HostCopyBubble.kt")
        val showBody = bubble.after("fun show()").before("private fun prepareWindow(")
        val measureIndex = showBody.indexOf("body.measure(")
        val resolveIndex = showBody.indexOf("HostCopyBubblePlacement.resolve(")
        assertTrue("HostCopyBubble.show 必须先 measure 再计算水平与箭头定位", measureIndex in 0 until resolveIndex)
        assertTrue(showBody.contains("HostCopyBubblePlacement.maxContentWidth("))
        assertTrue(showBody.contains("resolveAnchorInHostWindow("))
        assertTrue(showBody.contains("bubbleWidth = measuredWidth"))

        val composeBridge = SourceContract.read("hook/feature/CommentComposeCopyBridge.kt")
        val tracker = composeBridge.after("internal object ComposeTouchAnchorTracker")
        assertTrue("Compose 触点追踪必须仅持 WeakReference<View>", tracker.contains("WeakReference<View>"))
        assertTrue("Compose 触点钩子必须受 enabled() 门控", tracker.contains("if (!enabled()) return@before"))
        assertFalse("Compose 触点追踪禁止硬编码宿主版本号", Regex("92[0-9]{5}").containsMatchIn(tracker))
    }

    @Test
    fun `story purify protects explicitly opened target lazily with bounded weak session store`() {
        val installer = SourceContract.read("hook/feature/StoryPurifyFeatureInstaller.kt")
        val filterBody = installer.after("private fun filter(").before("private fun shouldRemoveItem(")
        val removeIdx = filterBody.indexOf("shouldRemoveItem(")
        val matchIdx = filterBody.indexOf("identity.matches(")
        assertTrue("必须先判规则命中再惰性核对打开目标，常规条目零身份反射", removeIdx in 0 until matchIdx)
        assertTrue("FilteredListMemo 必须传入随目标切换的 snapshot.memoRules", filterBody.contains("snapshot.memoRules"))

        val tracker = SourceContract.read("hook/feature/StoryOpenedTargetTracker.kt")
        assertTrue("复用 HomeVerticalDetailRoutePolicy 单一真源", tracker.contains("HomeVerticalDetailRoutePolicy."))
        assertTrue("仅持弱引用防 Activity 泄漏", tracker.contains("WeakReference<Any>"))
        assertTrue("会话表必须有界", tracker.contains("MAX_SESSIONS"))
        assertFalse("禁止硬编码版本码或单版特判", Regex("versionCode|9250300|9240[0-9]{3}").containsMatchIn(tracker))

        val routing = SourceContract.read("hook/feature/HomeVerticalDetailRouting.kt")
        val storyActivityFn = routing.after("fun isStoryActivityClassName(").before("fun extractFromSpmid(")
        assertTrue("覆盖 9.26+ Compose Story 入口 Activity", storyActivityFn.contains("StoryVideoCmpActivity"))
    }
}
