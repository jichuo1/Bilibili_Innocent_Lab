// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import com.Bilibili_Innocent_Lab.xposedmodule.contract.after
import com.Bilibili_Innocent_Lab.xposedmodule.contract.before
import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookEntrySource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B 站 9.23.0（9230300）评论区长按防变黑与二级回复抽屉进场动画恢复的源码契约护栏：
 * 1. `CommentComposeCopyBridge` 仅在评论自由复制启用时短路长按高亮协程并返回宿主 `kotlin.Unit.INSTANCE`，
 *    不污染 `complete` 覆盖分母，且绝不触碰轻点/锚点高亮；
 * 2. `FreeCopyGestureState.clearPressedChain` 仅清视觉按压态与 drawable 动画，不新增 `.cancelLongPress()`；
 * 3. `CommentComposeSubPageAnimBridge` 挂接于 `HookEntry` 主进程块内，热路径零 DEX/反射扫描、弱引用一次性标记、
 *    尊重 `swipeReporter` / 宿主自带动画 / `ANIMATOR_DURATION_SCALE` 且日志不泄露异常原文。
 */
class CommentComposeInteraction923ContractTest {

    @Test
    fun `compose long-press highlight guard preserves host unit, switch gate, and tap or anchor highlights`() {
        val bridge = SourceContract.read("hook/feature/CommentComposeCopyBridge.kt")

        val installTail = bridge
            .after("if (renderInstalled == 0 || actionInstalled == 0) return missing(\"registration-failed\")")
            .before("internal fun installLongPressHighlightGuard(")
        assertTrue(installTail.contains("val highlightInstalled = installLongPressHighlightGuard(environment, loader)"))
        assertTrue(installTail.contains("complete = renderInstalled == renderExpected && actionInstalled == dispatchers.size"))

        val guardHook = bridge
            .after("internal fun installLongPressHighlightGuard(")
            .before("private companion object")
        assertTrue(guardHook.contains("\"free.copy.compose.longpress_highlight\""))
        assertTrue(guardHook.contains("if (!enabled()) return@before"))
        assertTrue(guardHook.contains("result = resolved.hostUnit"))

        val guardObject = bridge.after("internal object ComposeLongPressHighlightGuard")
        assertTrue("覆盖 9.21-9.23 协程类名", guardObject.contains("onCardLongPress\\\$1\\\$1\\\$2"))
        assertTrue("覆盖 9.11-9.17 协程类名", guardObject.contains("onCardLongPress\\\$1\\\$1\\\$1"))
        assertTrue("预解析宿主 kotlin.Unit.INSTANCE 防跨 ClassLoader 异常", guardObject.contains("resolveHostUnit(loader)"))
        assertTrue("歧义必须 fail-closed", guardObject.contains("return matched.singleOrNull()"))
        assertTrue("结构核验 Animatable + int 时长", guardObject.contains("androidx.compose.animation.core.Animatable"))
        assertTrue(guardObject.contains("Int::class.javaPrimitiveType"))
        assertFalse("不得触碰轻点高亮协程", guardObject.contains("onCardTap"))
        assertFalse("不得触碰锚点跳转高亮协程", guardObject.contains("CardContainer"))
    }

    @Test
    fun `legacy free-copy gesture clears pressed state visually without adding cancelLongPress`() {
        val gesture = HookEntrySource.file("hook/feature/freecopy/FreeCopyGestureState.kt")
        val code = HookEntrySource.code(gesture)

        val longPressFn = HookEntrySource.function(
            "tryHandleActiveCommentLongPress",
            listOf("hook/feature/freecopy/FreeCopyGestureState.kt" to gesture)
        )
        assertTrue(
            "触发自由复制弹窗前先清视觉按压态",
            longPressFn.indexOf("clearPressedChain(v, commentTouchRootRef?.get())") in
                0 until longPressFn.indexOf("FreeCopyPopupBridge.showFreeCopyPopup(v, text)")
        )

        val clearChainFn = HookEntrySource.function(
            "clearPressedChain",
            listOf("hook/feature/freecopy/FreeCopyGestureState.kt" to gesture)
        )
        assertTrue(clearChainFn.contains("node.isPressed = false"))
        assertTrue(clearChainFn.contains("node.background?.jumpToCurrentState()"))
        assertTrue(clearChainFn.contains("node.foreground?.jumpToCurrentState()"))
        assertTrue(clearChainFn.contains("depth < 16"))
        assertFalse("禁止在清按压态链路中调用 cancelLongPress", clearChainFn.contains("cancelLongPress"))

        val dispatchFn = HookEntrySource.function(
            "handleDispatchTouchEvent",
            listOf("hook/feature/freecopy/FreeCopyGestureState.kt" to gesture)
        )
        val consumedUp = dispatchFn
            .after("val root = commentTouchRootRef?.get()")
            .before("return false")
        assertTrue(consumedUp.contains("clearCommentTouchSession(resetHandled = !handled)"))
        assertTrue(consumedUp.contains("clearPressedChain(v, root)"))
        assertEquals(
            "FreeCopyGestureState 全文件仅保留原有 1 处 cancelLongPress",
            1,
            Regex("""\.cancelLongPress\(\)""").findAll(code).count()
        )
    }

    @Test
    fun `compose subpage enter animation bridge mounts in main process with weak one-shot and stand-down guards`() {
        val hookEntry = HookEntrySource.hookEntry()
        assertTrue(
            hookEntry.contains("import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.freecopy.CommentComposeSubPageAnimBridge")
        )
        val mainProcessBlock = hookEntry
            .after("RoamingCompatHook.onApplicationAttach(")
            .after("if (processName == TARGET_PACKAGE) {")
            .before("HostRuntimeDiagnosticsBridge.recordInstallation(")
        assertTrue(mainProcessBlock.contains("CommentComposeSubPageAnimBridge.install(hookEnvironment)"))

        val bridge = SourceContract.read("hook/feature/freecopy/CommentComposeSubPageAnimBridge.kt")
        val code = HookEntrySource.code(bridge)
        assertTrue(code.contains("SubPageSwipeDismissContainerKt\\\$SubPageSwipeDismissContainer\\\$3\\\$1\\\$1"))
        assertTrue(code.contains("Collections.synchronizedMap(WeakHashMap())"))
        assertTrue(code.contains("resolveHierarchyMethod("))
        assertTrue(code.contains("abi.swipeReporterField != null && abi.swipeReporterField.get(dismissState) != null"))
        assertTrue(code.contains("if (currentOffset != 0f || currentTarget != null)"))
        assertTrue(code.contains("Settings.Global.ANIMATOR_DURATION_SCALE"))
        assertTrue("须解析容器真实测量高度以消除屏外空跑", code.contains("androidx.compose.runtime.MutableIntState"))
        assertTrue("须通过 OnPreDraw 等真实测量后再起跑进场曲线", code.contains("OnPreDrawListener"))
        assertTrue("须同时覆盖 9.11(Z1) 与 9.24(b0) 等字母+数字混淆类", code.contains("for (digit in '0'..'2')"))
        assertTrue("须挂接顶栏关闭与 SectionStore 关闭拦截以实现连贯收回", code.contains("TOP_BAR_HOOK_ID"))
        assertTrue(code.contains("SECTION_CLOSE_HOOK_ID"))
        assertTrue("须挂接主评论页与多标签视口补偿桥以消除重挂载背景跳变", code.contains("COMMENT_PAGE_VIEWPORT_HOOK_ID"))
        assertTrue(code.contains("COMMENT_PAGER_VIEWPORT_HOOK_ID"))
        assertTrue("主评论页补偿须以 defaultBits topBar 位精准排除 SubPageRoute 抽屉", code.contains("COMMENT_PAGE_TOPBAR_DEFAULT_BIT"))
        assertTrue("进退场曲线须基于 LumenSpring + Choreographer 驱动", code.contains("LumenSpring"))
        assertTrue(code.contains("Choreographer"))
        assertTrue("须全帧先 postFrame 后 flush 且对单帧 dt 设上限与墙钟双兜底", code.contains("MAX_FRAME_STEP_SEC"))
        assertTrue(code.contains("MIN_WALL_SAFETY_CAP_MS"))
        assertTrue(code.contains("runSpringMotionLoop"))
        assertTrue(code.contains("totalSpringElapsedSec"))
        assertTrue(code.contains("segmentElapsedSec"))
        assertTrue("须通过 ENTERING OnPreDraw 守恒屏幕坐标并复用视口回调吸收后置 reparent", code.contains("syncEnterScreenTopOnPreDraw"))
        assertTrue(code.contains("notifyLateOverlayReparent"))
        assertTrue(code.contains("observeEnterFrameSync"))
        assertTrue("视口补偿须使用闭区间 LCA 且排除窗口根容器", code.contains("findLcaIndex"))
        assertTrue(code.contains("isWindowRoot("))
        assertTrue(code.contains("endIndexInclusive"))
        assertTrue("直点子回复预定位须按结构范围解析并包裹于 Snapshot.withoutReadObservation", code.contains("ANCHOR_PRE_ALIGN_HOOK_ID"))
        assertTrue(code.contains("COMMENT_LIST_PANE_COROUTINE_MAX_INDEX"))
        assertTrue(code.contains("resolveAnchorPreAlignAbi"))
        assertTrue(code.contains("environment.registrar.constructor("))
        assertTrue(code.contains("withoutReadObservation"))
        assertTrue(code.contains("withoutReadObservationBlock"))
        assertTrue(code.contains("requestScrollToItem"))
        assertTrue(code.contains("PAGE_TYPE_DETAIL"))
        assertTrue("短列表回拉防重须使用 WeakHashMap<Any, Long> 弱键持有", code.contains("preAlignedAnchors: MutableMap<Any, Long>"))
        assertTrue("浮空 VTO merge 后须先 removeOnPreDrawListener 去重再 add 防双监听泄漏", code.contains("currentVto.removeOnPreDrawListener(preDraw)"))
        assertTrue("resolveOverlayHostTopPx 回退分支须核对 startIndex 而非旧 ComposeView[0]", code.contains("startIndex in currentAncestors.indices"))
        assertTrue("B2-Pre 须拦截 <= 0L 的无效或合成头 ID", code.contains("anchorId <= 0L"))
        assertFalse("严禁硬编码 9.11-9.23 锚点协程编号 \$5\$1 防跨代漂移", code.contains("CommentListPane\\\$5\\\$1"))
        assertFalse("严禁硬编码 9.24 锚点协程编号 \$6\$1 防未来漂移", code.contains("CommentListPane\\\$6\\\$1"))
        assertFalse("LumenSpring 构造要求 dampingRatio < 1f，禁止设为 1f", code.contains("SHEET_SPRING_DAMPING_RATIO = 1"))
        assertTrue("离窗监听须主线程 1-hop 复核防同步重挂载误杀", code.contains("mainHandler.post("))
        assertTrue("视口补偿跟踪器须以 WeakHashMap 弱引用持有避免泄漏 View", code.contains("viewportTrackers: MutableMap<View, ViewportCompensationTracker>"))
        assertTrue(code.contains("CloseDetailPage"))
        assertTrue(code.contains("CloseDialogPage"))
        assertTrue("关闭放行须使用 ThreadLocal 防重入且绝不死循环", code.contains("bypassCloseIntercept"))
        assertTrue("每会话值对象不得强引用 View，须以 WeakReference 持有", code.contains("anchorViewRef: WeakReference<View>"))
        assertTrue("动画与监听出口须受 HostThreadGuard 保护", code.contains("HostThreadGuard.run("))
        assertFalse("进场目标不得传入 shouldDismiss=true", code.contains("releaseTargetCtor.newInstance(0f, true)"))
        assertFalse("诊断日志不得拼接原始异常文本", bridge.contains(": \$error"))

        val beforeCallback = bridge.after("before {").before("FeatureInstallResult.Installed(")
        for (forbidden in HOT_PATH_FORBIDDEN_OPS) {
            assertFalse("热路径回调不得包含 $forbidden", beforeCallback.contains(forbidden))
        }
    }

    private companion object {
        val HOT_PATH_FORBIDDEN_OPS = listOf(
            "classOrNull", "declaredFields", "declaredMethods", "getBoolean",
            "DexKit", "DexMeguviz", "DexRefHookBridge", "DexAssist"
        )
    }
}
