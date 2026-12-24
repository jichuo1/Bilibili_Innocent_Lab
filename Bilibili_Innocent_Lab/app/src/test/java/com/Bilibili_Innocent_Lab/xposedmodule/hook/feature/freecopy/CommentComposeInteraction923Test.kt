// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.freecopy

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.view.View
import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.CommentComposeCopyBridge
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.ComposeLongPressHighlightGuard
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstallResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookRegistrar
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.TestHookRegistrar
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernMemberHookCreator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.invoke
import io.github.libxposed.api.XposedInterface
import java.lang.ref.WeakReference
import java.lang.reflect.Constructor
import java.lang.reflect.Executable
import java.util.WeakHashMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import sun.misc.Unsafe

/**
 * B 站 9.23.0（9230300）评论区两项交互修复的行为单元测试：
 * 1. 长按自由复制触发评论卡片变黑（Compose `CardHighlightState` 长按高亮短路 + 原生 View 按压态清理）；
 * 2. 点击「共 N 条回复 >」二级回复抽屉缺失进场动画恢复（`CommentComposeSubPageAnimBridge`）。
 */
class CommentComposeInteraction923Test {

    // ---- 共用测试夹具 -------------------------------------------------------

    private class RecordedExactHook(
        val id: String,
        val member: Executable,
        val creator: ModernMemberHookCreator
    )

    private class CapturingExactRegistrar(
        private val failNext: Boolean = false
    ) : HookRegistrar by TestHookRegistrar {
        val exactHooks = mutableListOf<RecordedExactHook>()

        override fun exact(
            id: String,
            owner: Class<*>,
            methodName: String,
            vararg parameterTypes: Class<*>,
            block: ModernMemberHookCreator.() -> Unit
        ) {
            if (failNext) error("simulated registrar failure")
            val method = owner.getDeclaredMethod(methodName, *parameterTypes)
            val creator = ModernMemberHookCreator(method).apply(block)
            exactHooks += RecordedExactHook(id, method, creator)
            TestHookRegistrar.exact(id, owner, methodName, *parameterTypes, block = block)
        }

        override fun constructor(
            id: String,
            constructor: Constructor<*>,
            block: ModernMemberHookCreator.() -> Unit
        ) {
            if (failNext) error("simulated registrar failure")
            val creator = ModernMemberHookCreator(constructor).apply(block)
            exactHooks += RecordedExactHook(id, constructor, creator)
            TestHookRegistrar.constructor(id, constructor, block = block)
        }
    }

    private fun invokeHook(
        recorded: RecordedExactHook,
        receiver: Any?,
        args: Array<Any?>,
        original: (Array<Any?>) -> Any?
    ): Any? = recorded.creator.invoke(object : XposedInterface.Chain {
        override fun getExecutable(): Executable = recorded.member
        override fun getThisObject(): Any? = receiver
        override fun getArgs(): List<Any?> = args.toList()
        override fun getArg(index: Int): Any? = args[index]
        override fun proceed(): Any? = original(args)
        override fun proceed(newArgs: Array<Any?>): Any? = original(newArgs)
        override fun proceedWith(thisObject: Any): Any? = original(args)
        override fun proceedWith(thisObject: Any, newArgs: Array<Any?>): Any? = original(newArgs)
    })

    private fun testEnv(
        processName: String = "tv.danmaku.bili",
        loader: ClassLoader? = javaClass.classLoader,
        registrar: HookRegistrar = TestHookRegistrar,
        errors: MutableList<Pair<String, String>> = mutableListOf()
    ): HookEnvironment = HookEnvironment(
        processName = processName,
        classLoader = loader,
        hookPoints = HookPointRegistry(loader),
        registrar = registrar,
        logInfo = { _, _ -> },
        logError = { key, msg -> errors += key to msg },
        reportStatus = { _, _ -> }
    )

    private fun <T> allocateStub(clazz: Class<T>): T {
        val field = Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null) as Unsafe
        @Suppress("UNCHECKED_CAST")
        return unsafe.allocateInstance(clazz) as T
    }

    // ---- 问题 1 夹具：9.11-9.23 Compose 长按高亮协程与原生 View 按压态 --------

    class FakeAnimatable

    class FakeHighlightState(
        @JvmField val durationMs: Int,
        @JvmField val animatable: FakeAnimatable
    )

    class FakeBrokenStateNoDuration(
        @JvmField val animatable: FakeAnimatable
    )

    class FakeBrokenStateNoAnimatable(
        @JvmField val durationMs: Int
    )

    class FakeLongPressHighlight923(
        @JvmField val interactionHighlight: FakeHighlightState
    ) {
        fun invokeSuspend(result: Any?): Any? = "ORIGINAL_HIGHLIGHT_923:$result"
    }

    class FakeLongPressHighlight917(
        @JvmField val a: FakeHighlightState
    ) {
        fun invokeSuspend(result: Any?): Any? = "ORIGINAL_HIGHLIGHT_917:$result"
    }

    class FakeLongPressWrongSignature(
        @JvmField val interactionHighlight: FakeHighlightState
    ) {
        fun invokeSuspend(result: String?): String = "WRONG_SIG:$result"
    }

    class FakeLongPressInvalidState(
        @JvmField val state: FakeBrokenStateNoDuration
    ) {
        fun invokeSuspend(result: Any?): Any? = result
    }

    class FakeLongPressInvalidStateNoAnim(
        @JvmField val state: FakeBrokenStateNoAnimatable
    ) {
        fun invokeSuspend(result: Any?): Any? = result
    }

    class FakeTapHighlightCoroutine(
        @JvmField val interactionHighlight: FakeHighlightState
    ) {
        fun invokeSuspend(result: Any?): Any? = "TAP_HIGHLIGHT:$result"
    }

    class FakeTrackDrawable : Drawable() {
        var jumpCalls: Int = 0
        override fun jumpToCurrentState() {
            jumpCalls++
        }
        override fun draw(canvas: Canvas) = Unit
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSPARENT
    }

    open class FakePressView : View(null) {
        var pressedState: Boolean = false
        var setPressedCalls: Int = 0
        var bgDrawable: Drawable? = null
        var fgDrawable: Drawable? = null
        var throwOnSetPressed: Boolean = false

        override fun isPressed(): Boolean = pressedState
        override fun setPressed(pressed: Boolean) {
            if (throwOnSetPressed) throw IllegalStateException("host setPressed failure")
            setPressedCalls++
            pressedState = pressed
        }
        override fun getBackground(): Drawable? = bgDrawable
        override fun getForeground(): Drawable? = fgDrawable
    }

    // ---- 问题 2 夹具：9.11-9.23 Compose 二级回复抽屉容器 ABI -----------------

    object FakeRuntime {
        interface FakeFloatState {
            fun getFloatValue(): Float
        }

        interface FakeMutableFloatState : FakeFloatState {
            fun setFloatValue(value: Float)
        }

        interface FakeState {
            fun getValue(): Any?
        }

        interface FakeMutableState : FakeState {
            fun setValue(value: Any?)
        }

        interface FakeIntState {
            fun getIntValue(): Int
        }

        interface FakeMutableIntState : FakeIntState {
            fun setIntValue(value: Int)
        }

        class FloatStateImpl(private var value: Float = 0f) : FakeMutableFloatState {
            override fun getFloatValue(): Float = value
            override fun setFloatValue(value: Float) {
                this.value = value
            }
        }

        class ObjectStateImpl(private var value: Any? = null) : FakeMutableState {
            override fun getValue(): Any? = value
            override fun setValue(value: Any?) {
                this.value = value
            }
        }

        class IntStateImpl(var value: Int = 0) : FakeMutableIntState {
            override fun getIntValue(): Int = value
            override fun setIntValue(value: Int) {
                this.value = value
            }
        }
    }

    interface FakeWindowInsets {
        fun getLeft(density: Any, layoutDirection: Any): Int
        fun getTop(density: Any): Int
        fun getRight(density: Any, layoutDirection: Any): Int
        fun getBottom(density: Any): Int
    }

    class FakeWindowInsetsImpl(
        private val left: Int,
        private val top: Int,
        private val right: Int,
        private val bottom: Int
    ) : FakeWindowInsets {
        override fun getLeft(density: Any, layoutDirection: Any): Int = left
        override fun getTop(density: Any): Int = top
        override fun getRight(density: Any, layoutDirection: Any): Int = right
        override fun getBottom(density: Any): Int = bottom
    }

    object FakeSnapshotIntStateKt {
        @JvmStatic
        fun mutableIntStateOf(value: Int): FakeRuntime.FakeMutableIntState =
            FakeRuntime.IntStateImpl(value)
    }

    class FakeSwipeReporter
    class FakeExtraObject
    class FakeModifier
    class FakeComposer
    class FakePageViewModel
    class FakePageViewModel917
    class FakeSectionConfig
    class FakeNestedScrollConnection
    class FakeScrollHandle
    class FakeLazyListState
    interface FakeFunction0 {
        fun invoke(): Any?
    }
    interface FakeFunction1
    interface FakeFunction2
    class FakeDetailDismissLambda(val onInvoke: () -> Unit = {}) : FakeFunction0 {
        override fun invoke(): Any? {
            onInvoke()
            return FakeKotlinUnit.INSTANCE
        }
    }
    class FakeDialogDismissLambda(val onInvoke: () -> Unit = {}) : FakeFunction0 {
        override fun invoke(): Any? {
            onInvoke()
            return FakeKotlinUnit.INSTANCE
        }
    }
    class FakeFunction3
    class FakeComposableLambda

    object FakeCommentPageKt923 {
        @JvmStatic
        @Suppress("UNUSED_PARAMETER")
        fun a(
            viewModel: FakePageViewModel,
            modifier: FakeModifier,
            windowInsets: FakeWindowInsets,
            topBar: FakeFunction2,
            hasInput: Boolean,
            hasOverlay: Boolean,
            nestedScroll: FakeNestedScrollConnection,
            scrollHandle: FakeScrollHandle,
            headerSlot: FakeFunction1,
            listState: FakeLazyListState,
            itemClick: FakeFunction3,
            itemLongClick: FakeFunction2,
            composer: FakeComposer,
            changed: Int,
            changed1: Int,
            defaultBits: Int
        ) = Unit
    }

    object FakeCommentPageKt917 {
        @JvmStatic
        @Suppress("UNUSED_PARAMETER")
        fun a(
            viewModel: FakePageViewModel917,
            modifier: FakeModifier,
            windowInsets: FakeWindowInsets,
            topBar: FakeFunction2,
            hasInput: Boolean,
            hasOverlay: Boolean,
            nestedScroll: FakeNestedScrollConnection,
            scrollHandle: FakeScrollHandle,
            headerSlot: FakeFunction1,
            listState: FakeLazyListState,
            itemClick: FakeFunction3,
            itemLongClick: FakeFunction2,
            composer: FakeComposer,
            changed: Int,
            changed1: Int,
            defaultBits: Int
        ) = Unit
    }

    object FakeCommentSectionPager923 {
        @JvmStatic
        @Suppress("UNUSED_PARAMETER")
        fun a(
            tabs: List<Any>,
            config: FakeSectionConfig,
            windowInsets: FakeWindowInsets,
            vmProvider: FakeFunction1,
            onTabSelect: FakeFunction1,
            onTabExpose: FakeFunction1,
            modifier: FakeModifier,
            topBar: FakeFunction2,
            hasInput: Boolean,
            hasOverlay: Boolean,
            nestedScroll: FakeNestedScrollConnection,
            scrollHandle: FakeScrollHandle,
            composer: FakeComposer,
            changed: Int,
            changed1: Int
        ) = Unit
    }

    private class FakeViewportGeometryReader(
        var displayHeightPx: Int = 2400
    ) : CommentComposeSubPageAnimBridge.ViewportGeometryReader {
        val ancestorsByView = mutableMapOf<View, List<View>>()
        val screenTopByView = mutableMapOf<View, Int>()
        val laidOutByView = mutableMapOf<View, Boolean>()
        val paddingTopByView = mutableMapOf<View, Int>()

        override fun collectAncestors(view: View): List<View> =
            ancestorsByView[view].orEmpty()

        override fun readScreenTopY(view: View): Int? =
            screenTopByView[view]

        override fun isLaidOutAttached(view: View): Boolean =
            laidOutByView[view] ?: false

        override fun readPaddingTop(view: View): Int =
            paddingTopByView[view] ?: 0

        override fun readDisplayHeightPx(view: View): Int = displayHeightPx
    }

    class FakeKotlinUnit private constructor() {
        companion object {
            @JvmField
            val INSTANCE = FakeKotlinUnit()
        }
    }

    class FakeSnapshot {
        companion object {
            var applyCount: Int = 0
            fun sendApplyNotifications() {
                applyCount++
            }
        }
    }

    interface FakeSectionAction

    class FakeCloseDetailAction : FakeSectionAction {
        override fun toString(): String = CommentComposeSubPageAnimBridge.CLOSE_ACTION_DETAIL
    }

    class FakeCloseDialogAction : FakeSectionAction {
        override fun toString(): String = CommentComposeSubPageAnimBridge.CLOSE_ACTION_DIALOG
    }

    class FakeLikeAction : FakeSectionAction {
        override fun toString(): String = "LikeComment(rpid=1)"
    }

    class FakeSectionStore {
        val dispatched = mutableListOf<FakeSectionAction>()
        fun l(action: FakeSectionAction) {
            dispatched += action
        }
    }

    class FakeSectionDispatchCoroutine(
        @JvmField val store: FakeSectionStore,
        @JvmField val intent: FakeSectionAction
    )

    private class FakeMotionDriver : CommentComposeSubPageAnimBridge.DrawerMotionDriver {
        class PendingMeasure(
            val readMeasuredHeight: () -> Int,
            val fallbackStartOffset: Float,
            val onReady: (Float) -> Unit,
            val onAbort: () -> Unit
        ) {
            var cancelled: Boolean = false
            fun triggerReadyWithMeasured() {
                if (cancelled) return
                val measured = readMeasuredHeight()
                onReady(if (measured > 0) measured.toFloat() else fallbackStartOffset)
            }
        }

        class ActiveAnim(
            val fromOffset: Float,
            val toOffset: Float,
            val durationMs: Long,
            val isEnter: Boolean,
            val initialVelocityPxPerSec: Float,
            val onUpdate: (Float, Float) -> Boolean,
            val onEnd: (Boolean) -> Unit
        ) {
            var cancelled: Boolean = false
            var ended: Boolean = false
            var retargetCount: Int = 0
            var lastRetargetOffset: Float? = null
            var lastRetargetVelocity: Float? = null
            var retargetHandler: ((Float, Float) -> CommentComposeSubPageAnimBridge.SpringSample?)? = null

            fun step(offset: Float, velocityPxPerSec: Float = 0f): Boolean {
                if (cancelled || ended) return false
                val keep = onUpdate(offset, velocityPxPerSec)
                if (!keep) {
                    cancelled = true
                }
                return keep
            }

            fun finish() {
                if (cancelled || ended) return
                ended = true
                if (onUpdate(toOffset, 0f)) {
                    onEnd(true)
                } else {
                    onEnd(false)
                }
            }
        }

        class EnterSyncRecord(
            val onPreDraw: () -> Unit,
            val onConfirmedDetach: () -> Unit
        ) {
            var detachVerifyRequests: Int = 0
            var disposed: Boolean = false
        }

        val pendingMeasures = mutableListOf<PendingMeasure>()
        val animations = mutableListOf<ActiveAnim>()
        val detachCallbacks = mutableListOf<() -> Unit>()
        val enterSyncs = mutableListOf<EnterSyncRecord>()
        var failNextAnimate: Boolean = false

        override fun awaitMeasureAndStartEnter(
            anchorView: View,
            readMeasuredHeight: () -> Int,
            fallbackStartOffset: Float,
            onReady: (Float) -> Unit,
            onAbort: () -> Unit
        ): CommentComposeSubPageAnimBridge.MotionHandle {
            val pending = PendingMeasure(readMeasuredHeight, fallbackStartOffset, onReady, onAbort)
            pendingMeasures += pending
            return object : CommentComposeSubPageAnimBridge.MotionHandle {
                override fun cancel() {
                    pending.cancelled = true
                }
            }
        }

        override fun animateOffset(
            anchorView: View,
            fromOffset: Float,
            toOffset: Float,
            durationMs: Long,
            isEnter: Boolean,
            initialVelocityPxPerSec: Float,
            onUpdate: (Float, Float) -> Boolean,
            onEnd: (Boolean) -> Unit
        ): CommentComposeSubPageAnimBridge.MotionHandle {
            if (failNextAnimate) {
                failNextAnimate = false
                error("simulated animateOffset failure")
            }
            val anim = ActiveAnim(
                fromOffset = fromOffset,
                toOffset = toOffset,
                durationMs = durationMs,
                isEnter = isEnter,
                initialVelocityPxPerSec = initialVelocityPxPerSec,
                onUpdate = onUpdate,
                onEnd = onEnd
            )
            animations += anim
            return object : CommentComposeSubPageAnimBridge.MotionHandle {
                override fun cancel() {
                    anim.cancelled = true
                }

                override fun retarget(
                    newOffsetPx: Float,
                    newVelocityPxPerSec: Float
                ): CommentComposeSubPageAnimBridge.SpringSample? {
                    if (anim.cancelled || anim.ended) return null
                    anim.retargetCount++
                    anim.lastRetargetOffset = newOffsetPx
                    anim.lastRetargetVelocity = newVelocityPxPerSec
                    val custom = anim.retargetHandler?.invoke(newOffsetPx, newVelocityPxPerSec)
                    if (custom != null) return custom
                    val settled = anim.isEnter &&
                        newOffsetPx <= CommentComposeSubPageAnimBridge.SETTLE_POSITION_EPSILON_PX &&
                        newVelocityPxPerSec <= 0f
                    return CommentComposeSubPageAnimBridge.SpringSample(
                        offsetPx = if (settled) 0f else newOffsetPx.coerceAtLeast(0f),
                        velocityPxPerSec = if (settled) 0f else newVelocityPxPerSec,
                        settled = settled
                    )
                }
            }
        }

        override fun observeDetach(anchorView: View, onDetach: () -> Unit): () -> Unit {
            detachCallbacks += onDetach
            return { detachCallbacks.remove(onDetach) }
        }

        override fun observeEnterFrameSync(
            anchorView: View,
            onPreDraw: () -> Unit,
            onConfirmedDetach: () -> Unit
        ): CommentComposeSubPageAnimBridge.EnterSyncHandle {
            val record = EnterSyncRecord(onPreDraw, onConfirmedDetach)
            enterSyncs += record
            return object : CommentComposeSubPageAnimBridge.EnterSyncHandle {
                override fun requestDetachVerify() {
                    record.detachVerifyRequests++
                }

                override fun dispose() {
                    record.disposed = true
                }
            }
        }
    }

    class FakeReleaseTarget923(
        @JvmField val targetOffset: Float,
        @JvmField val shouldDismiss: Boolean
    )

    class FakeBadReleaseTarget(
        @JvmField val targetOffset: Float
    )

    /** 9.21-9.23 形状：含可选 swipeReporter 字段 c + MutableFloatState d + MutableIntState e + MutableState f。 */
    class FakeDismissState923(
        @JvmField val c: FakeSwipeReporter?,
        @JvmField val d: FakeRuntime.FakeMutableFloatState,
        @JvmField val e: FakeRuntime.FakeMutableIntState,
        @JvmField val f: FakeRuntime.FakeMutableState
    )

    /** 9.11-9.17 形状：无 swipeReporter 字段，仅含 Compose Runtime 状态字段。 */
    class FakeDismissState911(
        @JvmField val c: FakeRuntime.FakeMutableFloatState,
        @JvmField val d: FakeRuntime.FakeMutableIntState,
        @JvmField val e: FakeRuntime.FakeMutableState
    )

    /** 异常形状：存在 2 个非 Runtime 扩展对象字段，应 fail-closed 拒绝。 */
    class FakeAmbiguousDismissState(
        @JvmField val c1: FakeSwipeReporter?,
        @JvmField val c2: FakeExtraObject?,
        @JvmField val d: FakeRuntime.FakeMutableFloatState,
        @JvmField val f: FakeRuntime.FakeMutableState
    )

    class FakeAnchorCoroutine923(
        @JvmField val dismissState: FakeDismissState923,
        @JvmField val target: FakeReleaseTarget923
    )

    class FakeAnchorCoroutine911(
        @JvmField val dismissState: FakeDismissState911,
        @JvmField val target: FakeReleaseTarget923
    )

    class FakeAnchorCoroutineAmbiguousState(
        @JvmField val dismissState: FakeAmbiguousDismissState,
        @JvmField val target: FakeReleaseTarget923
    )

    class FakeAnchorCoroutineBadTarget(
        @JvmField val dismissState: FakeDismissState923,
        @JvmField val target: FakeBadReleaseTarget
    )

    object FakeContainer923 {
        @JvmStatic
        @Suppress("UNUSED_PARAMETER")
        fun a(
            onDismiss: FakeFunction0,
            bgColor: Long,
            dismissState: FakeDismissState923,
            modifier: FakeModifier,
            content: FakeFunction3,
            composer: FakeComposer,
            changed: Int
        ) = Unit

        @JvmStatic
        @Suppress("UNUSED_PARAMETER")
        fun b(
            title: String,
            onDismiss: FakeFunction0,
            modifier: FakeModifier,
            addStatusBarPadding: Boolean,
            dismissState: FakeDismissState923,
            composer: FakeComposer,
            changed: Int
        ) = Unit
    }

    object FakeContainer923Duplicate {
        @JvmStatic
        @Suppress("UNUSED_PARAMETER")
        fun b(
            onDismiss: FakeFunction0,
            bgColor: Long,
            dismissState: FakeDismissState923,
            modifier: FakeModifier,
            content: FakeFunction3,
            composer: FakeComposer,
            changed: Int
        ) = Unit
    }

    object FakeContainer911 {
        @JvmStatic
        @Suppress("UNUSED_PARAMETER")
        fun a(
            onDismiss: FakeFunction0,
            bgColor: Long,
            dismissState: FakeDismissState911,
            modifier: FakeModifier,
            content: FakeComposableLambda,
            composer: FakeComposer,
            changed: Int,
            defaultBits: Int
        ) = Unit

        @JvmStatic
        @Suppress("UNUSED_PARAMETER")
        fun b(
            title: String,
            onDismiss: FakeFunction0,
            modifier: FakeModifier,
            addStatusBarPadding: Boolean,
            dismissState: FakeDismissState911,
            composer: FakeComposer,
            changed: Int
        ) = Unit
    }

    private fun fakeAbiNames(
        anchorClass: Class<*>,
        commentPageKt: String = "non.existent.CommentPageKt",
        windowInsets: String = "non.existent.WindowInsets",
        snapshotIntStateKt: String = "non.existent.SnapshotIntStateKt"
    ) = CommentComposeSubPageAnimBridge.AbiNames(
        anchorCoroutine = anchorClass.name,
        mutableFloatState = FakeRuntime.FakeMutableFloatState::class.java.name,
        mutableIntState = FakeRuntime.FakeMutableIntState::class.java.name,
        mutableState = FakeRuntime.FakeMutableState::class.java.name,
        modifier = FakeModifier::class.java.name,
        composer = FakeComposer::class.java.name,
        function0 = FakeFunction0::class.java.name,
        function2 = FakeFunction2::class.java.name,
        function3 = FakeFunction3::class.java.name,
        composableLambda = FakeComposableLambda::class.java.name,
        composeRuntimePrefix = "${FakeRuntime::class.java.name}\$",
        sectionStore = FakeSectionStore::class.java.name,
        sectionDispatchCoroutine = FakeSectionDispatchCoroutine::class.java.name,
        kotlinUnit = FakeKotlinUnit::class.java.name,
        snapshotClass = FakeSnapshot::class.java.name,
        snapshotCompanion = FakeSnapshot.Companion::class.java.name,
        commentPageKt = commentPageKt,
        commentSectionPagerAnchor = "non.existent.CommentSectionPagerAnchor",
        windowInsets = windowInsets,
        snapshotIntStateKt = snapshotIntStateKt
    )

    private fun fakeFullViewportAbiNames(
        anchorClass: Class<*>,
        commentPageClass: Class<*> = FakeCommentPageKt923::class.java
    ) = fakeAbiNames(
        anchorClass = anchorClass,
        commentPageKt = commentPageClass.name,
        windowInsets = FakeWindowInsets::class.java.name,
        snapshotIntStateKt = FakeSnapshotIntStateKt::class.java.name
    )

    // ---- 问题 1 测试：Compose 长按高亮短路 + 原生 View 按压态清理 ------------

    @Test
    fun `longPressHighlightGuard resolves 921_923 and 911_917 shapes with host Unit`() {
        val loader = javaClass.classLoader!!

        val resolved923 = ComposeLongPressHighlightGuard.resolve(
            loader = loader,
            candidateClassNames = listOf(
                "non.existent.Candidate",
                FakeLongPressHighlight923::class.java.name
            ),
            animatableClassName = FakeAnimatable::class.java.name
        )
        assertNotNull(resolved923)
        assertEquals(FakeLongPressHighlight923::class.java, resolved923!!.ownerClass)
        assertEquals("invokeSuspend", resolved923.invokeSuspend.name)
        assertSame(Unit, resolved923.hostUnit)

        val resolved917 = ComposeLongPressHighlightGuard.resolve(
            loader = loader,
            candidateClassNames = listOf(FakeLongPressHighlight917::class.java.name),
            animatableClassName = FakeAnimatable::class.java.name
        )
        assertNotNull(resolved917)
        assertEquals(FakeLongPressHighlight917::class.java, resolved917!!.ownerClass)
        assertSame(Unit, resolved917.hostUnit)
    }

    @Test
    fun `longPressHighlightGuard rejects wrong shapes and fails closed on ambiguity`() {
        val loader = javaClass.classLoader!!

        assertNull(
            ComposeLongPressHighlightGuard.resolve(
                loader = loader,
                candidateClassNames = listOf(FakeLongPressWrongSignature::class.java.name),
                animatableClassName = FakeAnimatable::class.java.name
            )
        )
        assertNull(
            ComposeLongPressHighlightGuard.resolve(
                loader = loader,
                candidateClassNames = listOf(FakeLongPressInvalidState::class.java.name),
                animatableClassName = FakeAnimatable::class.java.name
            )
        )
        assertNull(
            ComposeLongPressHighlightGuard.resolve(
                loader = loader,
                candidateClassNames = listOf(FakeLongPressInvalidStateNoAnim::class.java.name),
                animatableClassName = FakeAnimatable::class.java.name
            )
        )
        // 两个候选同时命中时必须 fail-closed 返回 null，不得随机择一。
        assertNull(
            ComposeLongPressHighlightGuard.resolve(
                loader = loader,
                candidateClassNames = listOf(
                    FakeLongPressHighlight923::class.java.name,
                    FakeLongPressHighlight917::class.java.name
                ),
                animatableClassName = FakeAnimatable::class.java.name
            )
        )
        // 仅存在轻点高亮类时，长按候选列表不会误命中。
        assertNull(
            ComposeLongPressHighlightGuard.resolve(
                loader = loader,
                candidateClassNames = listOf("kntr.common.comment.card.ui.CommentCardKt\$CommentCard\$onCardLongPress\$1\$1\$2"),
                animatableClassName = FakeAnimatable::class.java.name
            )
        )
    }

    @Test
    fun `compose copy highlight guard short circuits only when enabled and tolerates registration failure`() {
        val loader = javaClass.classLoader!!
        val target = requireNotNull(
            ComposeLongPressHighlightGuard.resolve(
                loader = loader,
                candidateClassNames = listOf(FakeLongPressHighlight923::class.java.name),
                animatableClassName = FakeAnimatable::class.java.name
            )
        )

        var freeCopyEnabled = true
        val registrar = CapturingExactRegistrar()
        val bridge = CommentComposeCopyBridge(
            enabled = { freeCopyEnabled },
            open = { _, _ -> true }
        )
        val installed = bridge.installLongPressHighlightGuard(
            environment = testEnv(registrar = registrar),
            loader = loader,
            target = target
        )
        assertEquals(1, installed)
        assertEquals(1, registrar.exactHooks.size)
        val hook = registrar.exactHooks.single()
        assertEquals("free.copy.compose.longpress_highlight", hook.id)
        assertEquals(FakeLongPressHighlight923::class.java, hook.member.declaringClass)

        val receiver = FakeLongPressHighlight923(FakeHighlightState(360, FakeAnimatable()))
        var originalCalls = 0

        // 1. 评论自由复制启用时：短路长按高亮协程，直接返回宿主 Unit.INSTANCE，不执行原高亮动画。
        val enabledResult = invokeHook(hook, receiver, arrayOf(Unit)) {
            originalCalls++
            "HOST_RAN"
        }
        assertSame(Unit, enabledResult)
        assertEquals(0, originalCalls)

        // 2. 运行时动态关闭评论自由复制：放行原宿主长按高亮，零副作用。
        freeCopyEnabled = false
        val disabledResult = invokeHook(hook, receiver, arrayOf(Unit)) {
            originalCalls++
            "HOST_RAN"
        }
        assertEquals("HOST_RAN", disabledResult)
        assertEquals(1, originalCalls)

        // 3. 重新启用：立即恢复短路。
        freeCopyEnabled = true
        val reEnabledResult = invokeHook(hook, receiver, arrayOf(Unit)) {
            originalCalls++
            "HOST_RAN"
        }
        assertSame(Unit, reEnabledResult)
        assertEquals(1, originalCalls)

        // 4. 轻点高亮类不受影响（未注册任何针对 FakeTapHighlightCoroutine 的 Hook）。
        assertTrue(registrar.exactHooks.none { it.member.declaringClass == FakeTapHighlightCoroutine::class.java })

        // 5. 注册失败与目标缺失时降级返回 0，不抛出异常。
        val errors = mutableListOf<Pair<String, String>>()
        val failedInstall = bridge.installLongPressHighlightGuard(
            environment = testEnv(registrar = CapturingExactRegistrar(failNext = true), errors = errors),
            loader = loader,
            target = target
        )
        assertEquals(0, failedInstall)
        assertEquals(listOf("free_copy_compose_highlight_register"), errors.map { it.first })
        assertEquals(0, bridge.installLongPressHighlightGuard(testEnv(), loader, target = null))
    }

    @Test
    fun `clearPressedChain clears legacy view pressed state and drawable animations without throwing`() {
        val bg = allocateStub(FakeTrackDrawable::class.java)
        val fg = allocateStub(FakeTrackDrawable::class.java)
        val view = allocateStub(FakePressView::class.java).apply {
            pressedState = true
            bgDrawable = bg
            fgDrawable = fg
        }

        FreeCopyGestureState.clearPressedChain(view, stopAt = view)
        assertFalse(view.pressedState)
        assertEquals(1, view.setPressedCalls)
        assertEquals(1, bg.jumpCalls)
        assertEquals(1, fg.jumpCalls)

        // 再次调用且已非 pressed 时不重复调用 setPressed，仍安全同步 drawable 状态。
        FreeCopyGestureState.clearPressedChain(view, stopAt = view)
        assertEquals(1, view.setPressedCalls)
        assertEquals(2, bg.jumpCalls)
        assertEquals(2, fg.jumpCalls)

        // 宿主自定义 View 在 setPressed 抛异常时必须兜底吞掉，不崩溃宿主。
        val throwingView = allocateStub(FakePressView::class.java).apply {
            pressedState = true
            throwOnSetPressed = true
        }
        FreeCopyGestureState.clearPressedChain(throwingView, stopAt = throwingView)
        assertTrue(throwingView.pressedState)
    }

    // ---- 问题 2 测试：Compose 二级回复抽屉双向过渡动画恢复 -------------------

    @Test
    fun `subPageAnimBridge resolves 922_923 Function3 ABI with height, topBar, sectionStore, and snapshot apply`() {
        val dummyView = allocateStub(FakePressView::class.java)
        val abi = CommentComposeSubPageAnimBridge.resolveAbi(
            loader = javaClass.classLoader!!,
            names = fakeAbiNames(FakeAnchorCoroutine923::class.java),
            candidateOwners = listOf(FakeContainer923::class.java.name),
            viewReader = { dummyView }
        )
        assertNotNull(abi)
        abi!!
        assertEquals(FakeContainer923::class.java, abi.containerMethod.declaringClass)
        assertEquals("a", abi.containerMethod.name)
        assertEquals(7, abi.containerMethod.parameterCount)
        assertEquals(2, abi.dismissStateIndex)
        assertEquals(5, abi.composerIndex)
        assertNotNull("9.22-9.23 应识别 swipeReporter 字段", abi.swipeReporterField)
        assertEquals("c", abi.swipeReporterField!!.name)
        assertNotNull("应解析真实容器高度 MutableIntState 字段", abi.heightField)
        assertEquals("e", abi.heightField!!.name)
        assertEquals(FakeRuntime.FakeIntState::class.java, abi.getIntValue?.declaringClass)
        // 验证通过 BFS 从父接口解析到 FloatState.getFloatValue 与 State.getValue。
        assertEquals(FakeRuntime.FakeFloatState::class.java, abi.getFloatValue.declaringClass)
        assertEquals(FakeRuntime.FakeMutableFloatState::class.java, abi.setFloatValue.declaringClass)
        assertEquals(FakeRuntime.FakeState::class.java, abi.getStateValue.declaringClass)
        assertEquals(FakeRuntime.FakeMutableState::class.java, abi.setStateValue.declaringClass)
        // 验证关闭链路：同属主 TopBar + SectionStore.l + 宿主 Unit + Snapshot.sendApplyNotifications。
        assertEquals("b", abi.topBarMethod?.name)
        assertEquals(FakeFunction0::class.java, abi.hostFunction0Class)
        assertSame(FakeKotlinUnit.INSTANCE, abi.hostUnit)
        assertEquals(FakeSectionStore::class.java, abi.sectionDispatchMethod?.declaringClass)
        assertEquals("l", abi.sectionDispatchMethod?.name)
        assertSame(FakeSnapshot.Companion, abi.snapshotCompanion)
        assertEquals("sendApplyNotifications", abi.sendApplyNotifications?.name)
    }

    @Test
    fun `subPageAnimBridge resolves 911_917 ComposableLambda 8-param ABI without swipeReporter`() {
        val dummyView = allocateStub(FakePressView::class.java)
        val abi = CommentComposeSubPageAnimBridge.resolveAbi(
            loader = javaClass.classLoader!!,
            names = fakeAbiNames(FakeAnchorCoroutine911::class.java),
            candidateOwners = listOf(FakeContainer911::class.java.name),
            viewReader = { dummyView }
        )
        assertNotNull(abi)
        abi!!
        assertEquals(FakeContainer911::class.java, abi.containerMethod.declaringClass)
        assertEquals(8, abi.containerMethod.parameterCount)
        assertNull("9.11-9.17 无 swipeReporter 字段应为 null", abi.swipeReporterField)
        assertNotNull(abi.heightField)
        assertEquals("b", abi.topBarMethod?.name)
        assertEquals("l", abi.sectionDispatchMethod?.name)
    }

    @Test
    fun `subPageAnimBridge resolveAbi fails closed on ambiguity or mismatched shapes`() {
        val loader = javaClass.classLoader!!
        val dummyView = allocateStub(FakePressView::class.java)

        // 两个候选类各有一个匹配的容器方法 -> 歧义，必须返回 null。
        assertNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = loader,
                names = fakeAbiNames(FakeAnchorCoroutine923::class.java),
                candidateOwners = listOf(
                    FakeContainer923::class.java.name,
                    FakeContainer923Duplicate::class.java.name
                ),
                viewReader = { dummyView }
            )
        )

        // DismissState 含超过 1 个非 Runtime 扩展对象字段 -> fail-closed。
        assertNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = loader,
                names = fakeAbiNames(FakeAnchorCoroutineAmbiguousState::class.java),
                candidateOwners = listOf(FakeContainer923::class.java.name),
                viewReader = { dummyView }
            )
        )

        // ReleaseTarget 缺少 (Float, Boolean) 构造器 -> fail-closed。
        assertNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = loader,
                names = fakeAbiNames(FakeAnchorCoroutineBadTarget::class.java),
                candidateOwners = listOf(FakeContainer923::class.java.name),
                viewReader = { dummyView }
            )
        )
    }

    @Test
    fun `prepareEnterAnimation hides first frame, waits for measured container height, and settles smoothly once per state`() {
        FakeSnapshot.Companion.applyCount = 0
        val dummyView = allocateStub(FakePressView::class.java)
        val abi = requireNotNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = javaClass.classLoader!!,
                names = fakeAbiNames(FakeAnchorCoroutine923::class.java),
                candidateOwners = listOf(FakeContainer923::class.java.name),
                viewReader = { dummyView }
            )
        )
        val sessionsMap = WeakHashMap<Any, CommentComposeSubPageAnimBridge.DrawerSession>()
        val activeList = mutableListOf<WeakReference<CommentComposeSubPageAnimBridge.DrawerSession>>()
        val driver = FakeMotionDriver()
        val composer = FakeComposer()

        val offsetState = FakeRuntime.FloatStateImpl(0f)
        val heightState = FakeRuntime.IntStateImpl(0)
        val targetState = FakeRuntime.ObjectStateImpl(null)
        val firstDrawer = FakeDismissState923(null, offsetState, heightState, targetState)

        // 首次进入（首帧测量前）：先置屏外估算高度 2400f 防首帧闪烁，并等待 onSizeChanged 写入真实容器高度。
        val started = CommentComposeSubPageAnimBridge.prepareEnterAnimation(
            abi = abi,
            dismissState = firstDrawer,
            composer = composer,
            sessionsMap = sessionsMap,
            onDismiss = FakeDetailDismissLambda(),
            activeList = activeList,
            animationEnabledProvider = { true },
            startOffsetProvider = { 2400f },
            motionDriver = driver,
            viewInteractiveCheck = { true },
            mainThreadCheck = { true }
        )
        assertTrue(started)
        assertEquals(2400f, offsetState.getFloatValue(), 0.001f)
        assertNull("进场改由自定义平滑驱动器负责，不写宿主刚性 target", targetState.getValue())
        assertEquals(1, driver.pendingMeasures.size)

        // 模拟同帧 layout 完成：真实评论容器高度仅 1420px（低于 16:9 播放器）。
        heightState.value = 1420
        driver.pendingMeasures.single().triggerReadyWithMeasured()
        assertEquals(1, driver.animations.size)
        val enterAnim = driver.animations.single()
        assertTrue(enterAnim.isEnter)
        assertEquals(1420f, enterAnim.fromOffset, 0.001f)
        assertEquals(0f, enterAnim.toOffset, 0.001f)
        assertEquals(CommentComposeSubPageAnimBridge.ENTER_DURATION_MS, enterAnim.durationMs)
        assertEquals(1420f, offsetState.getFloatValue(), 0.001f)

        // 推进至中段 420f 并触发 Compose 重组：同一 dismissState 必须跳过，不重置进度。
        assertTrue(enterAnim.step(420f))
        assertEquals(420f, offsetState.getFloatValue(), 0.001f)
        assertTrue("每帧更新应刷新 Snapshot 通知避免 1 帧滞后", FakeSnapshot.Companion.applyCount > 0)
        val repeated = CommentComposeSubPageAnimBridge.onContainerCompose(
            abi = abi,
            dismissState = firstDrawer,
            composer = composer,
            sessionsMap = sessionsMap,
            activeList = activeList,
            animationEnabledProvider = { true },
            startOffsetProvider = { 2400f },
            motionDriver = driver,
            viewInteractiveCheck = { true },
            mainThreadCheck = { true }
        )
        assertFalse(repeated)
        assertEquals(420f, offsetState.getFloatValue(), 0.001f)

        // 完成进场：落位 0f，状态转为 OPEN。
        enterAnim.finish()
        assertEquals(0f, offsetState.getFloatValue(), 0.001f)
        assertEquals(CommentComposeSubPageAnimBridge.SessionPhase.OPEN, sessionsMap[firstDrawer]?.phase)

        // 关闭重开新实例且已有测量高度：直接从真实高度 1280f 起跑。
        val secondOffset = FakeRuntime.FloatStateImpl(0f)
        val secondHeight = FakeRuntime.IntStateImpl(1280)
        val secondTarget = FakeRuntime.ObjectStateImpl(null)
        val secondDrawer = FakeDismissState923(null, secondOffset, secondHeight, secondTarget)
        val reopened = CommentComposeSubPageAnimBridge.prepareEnterAnimation(
            abi = abi,
            dismissState = secondDrawer,
            composer = composer,
            sessionsMap = sessionsMap,
            onDismiss = FakeDetailDismissLambda(),
            activeList = activeList,
            animationEnabledProvider = { true },
            startOffsetProvider = { 2400f },
            motionDriver = driver,
            viewInteractiveCheck = { true },
            mainThreadCheck = { true }
        )
        assertTrue(reopened)
        assertEquals("组合期不得直起，应统一待 onPreDraw 起跑", 1, driver.animations.size)
        driver.pendingMeasures.last().triggerReadyWithMeasured()
        assertEquals(2, driver.animations.size)
        assertEquals(1280f, driver.animations.last().fromOffset, 0.001f)
    }

    @Test
    fun `enter animation yields immediately when user gesture or host target takes over`() {
        val dummyView = allocateStub(FakePressView::class.java)
        val abi = requireNotNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = javaClass.classLoader!!,
                names = fakeAbiNames(FakeAnchorCoroutine923::class.java),
                candidateOwners = listOf(FakeContainer923::class.java.name),
                viewReader = { dummyView }
            )
        )
        val sessionsMap = WeakHashMap<Any, CommentComposeSubPageAnimBridge.DrawerSession>()
        val activeList = mutableListOf<WeakReference<CommentComposeSubPageAnimBridge.DrawerSession>>()
        val driver = FakeMotionDriver()
        val offsetState = FakeRuntime.FloatStateImpl(0f)
        val heightState = FakeRuntime.IntStateImpl(1400)
        val targetState = FakeRuntime.ObjectStateImpl(null)
        val drawer = FakeDismissState923(null, offsetState, heightState, targetState)

        assertTrue(
            CommentComposeSubPageAnimBridge.prepareEnterAnimation(
                abi = abi,
                dismissState = drawer,
                composer = FakeComposer(),
                sessionsMap = sessionsMap,
                activeList = activeList,
                animationEnabledProvider = { true },
                startOffsetProvider = { 1400f },
                motionDriver = driver,
                viewInteractiveCheck = { true },
                mainThreadCheck = { true }
            )
        )
        driver.pendingMeasures.single().triggerReadyWithMeasured()
        val enterAnim = driver.animations.single()
        assertTrue(enterAnim.step(900f))

        // 模拟用户手指介入下拉，直接改写宿主位移为 650f -> 进场动画立刻取消让位。
        offsetState.setFloatValue(650f)
        assertFalse(enterAnim.step(700f))
        assertTrue(enterAnim.cancelled)
        assertEquals(650f, offsetState.getFloatValue(), 0.001f)
        assertEquals(CommentComposeSubPageAnimBridge.SessionPhase.OPEN, sessionsMap[drawer]?.phase)
    }

    @Test
    fun `topBar dismiss proxy is cached per session, animates coherently, and absorbs duplicate taps`() {
        val dummyView = allocateStub(FakePressView::class.java)
        val abi = requireNotNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = javaClass.classLoader!!,
                names = fakeAbiNames(FakeAnchorCoroutine923::class.java),
                candidateOwners = listOf(FakeContainer923::class.java.name),
                viewReader = { dummyView }
            )
        )
        val sessionsMap = WeakHashMap<Any, CommentComposeSubPageAnimBridge.DrawerSession>()
        val activeList = mutableListOf<WeakReference<CommentComposeSubPageAnimBridge.DrawerSession>>()
        val driver = FakeMotionDriver()
        val offsetState = FakeRuntime.FloatStateImpl(0f)
        val heightState = FakeRuntime.IntStateImpl(1400)
        val targetState = FakeRuntime.ObjectStateImpl(null)
        val drawer = FakeDismissState923(null, offsetState, heightState, targetState)

        assertTrue(
            CommentComposeSubPageAnimBridge.prepareEnterAnimation(
                abi = abi,
                dismissState = drawer,
                composer = FakeComposer(),
                sessionsMap = sessionsMap,
                onDismiss = FakeDetailDismissLambda(),
                activeList = activeList,
                animationEnabledProvider = { true },
                startOffsetProvider = { 1400f },
                motionDriver = driver,
                viewInteractiveCheck = { true },
                mainThreadCheck = { true }
            )
        )
        driver.pendingMeasures.single().triggerReadyWithMeasured()
        driver.animations.single().finish()

        var originalDismissCalls = 0
        val originalOnDismiss = FakeDetailDismissLambda { originalDismissCalls++ }

        val wrapped1 = CommentComposeSubPageAnimBridge.wrapTopBarDismissIfNeeded(
            abi = abi,
            dismissState = drawer,
            originalOnDismiss = originalOnDismiss,
            sessionsMap = sessionsMap,
            activeList = activeList,
            animationEnabledProvider = { true },
            startOffsetProvider = { 1400f },
            motionDriver = driver,
            viewInteractiveCheck = { true },
            mainThreadCheck = { true }
        ) as FakeFunction0
        val wrapped2 = CommentComposeSubPageAnimBridge.wrapTopBarDismissIfNeeded(
            abi = abi,
            dismissState = drawer,
            originalOnDismiss = originalOnDismiss,
            sessionsMap = sessionsMap,
            activeList = activeList,
            animationEnabledProvider = { true },
            startOffsetProvider = { 1400f },
            motionDriver = driver,
            viewInteractiveCheck = { true },
            mainThreadCheck = { true }
        )
        assertSame("同会话同回调必须复用代理实例，避免额外 Compose 重组", wrapped1, wrapped2)

        // 点击顶栏 ×：启动收回动画，期间不提前调用原关闭回调；连点吸收。
        assertSame(FakeKotlinUnit.INSTANCE, wrapped1.invoke())
        assertEquals(0, originalDismissCalls)
        assertEquals(2, driver.animations.size)
        val exitAnim = driver.animations.last()
        assertFalse(exitAnim.isEnter)
        assertEquals(0f, exitAnim.fromOffset, 0.001f)
        assertEquals(1400f, exitAnim.toOffset, 0.001f)
        assertEquals(CommentComposeSubPageAnimBridge.EXIT_DURATION_MS, exitAnim.durationMs)

        // 连点第二次 ×：保持同一收回动画，不重开也不提前提交。
        assertSame(FakeKotlinUnit.INSTANCE, wrapped1.invoke())
        assertEquals(2, driver.animations.size)
        assertEquals(0, originalDismissCalls)

        // 收回动画结束：精准提交一次原关闭回调。
        exitAnim.step(900f)
        assertEquals(900f, offsetState.getFloatValue(), 0.001f)
        exitAnim.finish()
        assertEquals(1400f, offsetState.getFloatValue(), 0.001f)
        assertEquals(1, originalDismissCalls)
        assertEquals(CommentComposeSubPageAnimBridge.SessionPhase.DISMISSED, sessionsMap[drawer]?.phase)
    }

    @Test
    fun `sectionStore close handles back press, mid-enter reversal, nested drawers, gesture pass-through, and detach safety`() {
        CommentComposeSubPageAnimBridge.clearRuntimeStateForTest()
        val dummyView = allocateStub(FakePressView::class.java)
        val abi = requireNotNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = javaClass.classLoader!!,
                names = fakeAbiNames(FakeAnchorCoroutine923::class.java),
                candidateOwners = listOf(FakeContainer923::class.java.name),
                viewReader = { dummyView }
            )
        )
        val sessionsMap = WeakHashMap<Any, CommentComposeSubPageAnimBridge.DrawerSession>()
        val activeList = mutableListOf<WeakReference<CommentComposeSubPageAnimBridge.DrawerSession>>()
        val driver = FakeMotionDriver()
        val store = FakeSectionStore()

        // 1. 非关闭动作不拦截。
        assertEquals(
            CommentComposeSubPageAnimBridge.CLOSE_KIND_OTHER,
            CommentComposeSubPageAnimBridge.classifyCloseAction(FakeLikeAction())
        )
        assertEquals(
            CommentComposeSubPageAnimBridge.CLOSE_KIND_DETAIL,
            CommentComposeSubPageAnimBridge.classifyCloseAction(FakeCloseDetailAction())
        )
        assertEquals(
            CommentComposeSubPageAnimBridge.CLOSE_KIND_DIALOG,
            CommentComposeSubPageAnimBridge.classifyCloseAction(FakeCloseDialogAction())
        )

        // 2. 进场中途（仅展开一半 700/1400）按系统返回键：无缝从 700f 反向收回至 1400f，时长按剩余比例缩短为 110ms。
        val detailOffset = FakeRuntime.FloatStateImpl(0f)
        val detailHeight = FakeRuntime.IntStateImpl(1400)
        val detailTarget = FakeRuntime.ObjectStateImpl(null)
        val detailDrawer = FakeDismissState923(null, detailOffset, detailHeight, detailTarget)
        assertTrue(
            CommentComposeSubPageAnimBridge.prepareEnterAnimation(
                abi = abi,
                dismissState = detailDrawer,
                composer = FakeComposer(),
                sessionsMap = sessionsMap,
                onDismiss = FakeDetailDismissLambda(),
                activeList = activeList,
                animationEnabledProvider = { true },
                startOffsetProvider = { 1400f },
                motionDriver = driver,
                viewInteractiveCheck = { true },
                mainThreadCheck = { true }
            )
        )
        driver.pendingMeasures.last().triggerReadyWithMeasured()
        val enterAnim = driver.animations.last()
        enterAnim.step(700f, velocityPxPerSec = -3600f)
        assertEquals(700f, detailOffset.getFloatValue(), 0.001f)

        val closeDetailAction = FakeCloseDetailAction()
        assertTrue(
            CommentComposeSubPageAnimBridge.interceptSectionClose(
                abi = abi,
                sectionStore = store,
                action = closeDetailAction,
                closeKind = CommentComposeSubPageAnimBridge.CLOSE_KIND_DETAIL,
                activeList = activeList,
                animationEnabledProvider = { true },
                startOffsetProvider = { 1400f },
                motionDriver = driver,
                viewInteractiveCheck = { true },
                mainThreadCheck = { true }
            )
        )
        assertTrue("进场动画应被优雅取消并无缝接管", enterAnim.cancelled)
        assertEquals(0, store.dispatched.size)
        val reverseAnim = driver.animations.last()
        assertFalse(reverseAnim.isEnter)
        assertEquals(700f, reverseAnim.fromOffset, 0.001f)
        assertEquals(1400f, reverseAnim.toOffset, 0.001f)
        assertEquals(CommentComposeSubPageAnimBridge.MIN_EXIT_DURATION_MS, reverseAnim.durationMs)
        assertEquals(
            CommentComposeSubPageAnimBridge.computeReversalInitialVelocity(
                CommentComposeSubPageAnimBridge.SessionPhase.ENTERING,
                -3600f
            ),
            reverseAnim.initialVelocityPxPerSec,
            0.001f
        )
        reverseAnim.finish()
        assertEquals(listOf<FakeSectionAction>(closeDetailAction), store.dispatched)

        // 3. 嵌套抽屉（先开 Detail，再叠开 Dialog）：按返回先收 Dialog，再按返回收 Detail。
        store.dispatched.clear()
        val nestedDetailOffset = FakeRuntime.FloatStateImpl(0f)
        val nestedDetail = FakeDismissState923(null, nestedDetailOffset, FakeRuntime.IntStateImpl(1400), FakeRuntime.ObjectStateImpl(null))
        val nestedDialogOffset = FakeRuntime.FloatStateImpl(0f)
        val nestedDialog = FakeDismissState923(null, nestedDialogOffset, FakeRuntime.IntStateImpl(1400), FakeRuntime.ObjectStateImpl(null))

        CommentComposeSubPageAnimBridge.prepareEnterAnimation(
            abi, nestedDetail, FakeComposer(), sessionsMap, FakeDetailDismissLambda(), activeList,
            { true }, { 1400f }, driver, { true }, { true }
        )
        driver.pendingMeasures.last().triggerReadyWithMeasured()
        driver.animations.last().finish()
        CommentComposeSubPageAnimBridge.prepareEnterAnimation(
            abi, nestedDialog, FakeComposer(), sessionsMap, FakeDialogDismissLambda(), activeList,
            { true }, { 1400f }, driver, { true }, { true }
        )
        driver.pendingMeasures.last().triggerReadyWithMeasured()
        driver.animations.last().finish()

        val closeDialogAction = FakeCloseDialogAction()
        assertTrue(
            CommentComposeSubPageAnimBridge.interceptSectionClose(
                abi, store, closeDialogAction, CommentComposeSubPageAnimBridge.CLOSE_KIND_DIALOG,
                activeList, { true }, { 1400f }, driver, { true }, { true }
            )
        )
        driver.animations.last().finish()
        assertEquals(1400f, nestedDialogOffset.getFloatValue(), 0.001f)
        assertEquals("底层 Detail 不得被误移动", 0f, nestedDetailOffset.getFloatValue(), 0.001f)
        assertEquals(listOf<FakeSectionAction>(closeDialogAction), store.dispatched)

        // 再关底层 Detail，并模拟动画中途离窗：必须立即提交一次关闭，绝不卡死。
        assertTrue(
            CommentComposeSubPageAnimBridge.interceptSectionClose(
                abi, store, closeDetailAction, CommentComposeSubPageAnimBridge.CLOSE_KIND_DETAIL,
                activeList, { true }, { 1400f }, driver, { true }, { true }
            )
        )
        assertEquals(1, store.dispatched.size)
        driver.detachCallbacks.last().invoke()
        assertEquals(2, store.dispatched.size)
        assertSame(closeDetailAction, store.dispatched.last())

        // 4. 宿主手势下滑完成（target != null）：直接放行不二次动画。
        val swipeOffset = FakeRuntime.FloatStateImpl(0f)
        val swipeTarget = FakeRuntime.ObjectStateImpl(null)
        val swipeDrawer = FakeDismissState923(null, swipeOffset, FakeRuntime.IntStateImpl(1400), swipeTarget)
        CommentComposeSubPageAnimBridge.prepareEnterAnimation(
            abi, swipeDrawer, FakeComposer(), sessionsMap, FakeDetailDismissLambda(), activeList,
            { true }, { 1400f }, driver, { true }, { true }
        )
        driver.pendingMeasures.last().triggerReadyWithMeasured()
        driver.animations.last().finish()
        swipeTarget.setValue(FakeReleaseTarget923(1400f, true))
        swipeOffset.setFloatValue(1400f)
        assertFalse(
            "宿主手势已持有 releaseTarget 时必须直接放行",
            CommentComposeSubPageAnimBridge.interceptSectionClose(
                abi, store, closeDetailAction, CommentComposeSubPageAnimBridge.CLOSE_KIND_DETAIL,
                activeList, { true }, { 1400f }, driver, { true }, { true }
            )
        )

        // 5. 驱动器无法启动收回动画时必须 fail-open 返回 false，避免吞掉宿主原始关闭调用。
        val failOpenOffset = FakeRuntime.FloatStateImpl(0f)
        val failOpenDrawer = FakeDismissState923(null, failOpenOffset, FakeRuntime.IntStateImpl(1400), FakeRuntime.ObjectStateImpl(null))
        CommentComposeSubPageAnimBridge.prepareEnterAnimation(
            abi, failOpenDrawer, FakeComposer(), sessionsMap, FakeDetailDismissLambda(), activeList,
            { true }, { 1400f }, driver, { true }, { true }
        )
        driver.pendingMeasures.last().triggerReadyWithMeasured()
        driver.animations.last().finish()
        val throwingDriver = object : CommentComposeSubPageAnimBridge.DrawerMotionDriver by driver {
            override fun animateOffset(
                anchorView: android.view.View,
                fromOffset: Float,
                toOffset: Float,
                durationMs: Long,
                isEnter: Boolean,
                initialVelocityPxPerSec: Float,
                onUpdate: (Float, Float) -> Boolean,
                onEnd: (Boolean) -> Unit
            ): CommentComposeSubPageAnimBridge.MotionHandle = throw IllegalStateException("motion-driver-unavailable")
        }
        val dispatchedBefore = store.dispatched.size
        assertFalse(
            "animateOffset 抛异常时必须 fail-open 返回 false",
            CommentComposeSubPageAnimBridge.interceptSectionClose(
                abi, store, closeDetailAction, CommentComposeSubPageAnimBridge.CLOSE_KIND_DETAIL,
                activeList, { true }, { 1400f }, throwingDriver, { true }, { true }
            )
        )
        assertEquals("fail-open 时不通过反射重复提交", dispatchedBefore, store.dispatched.size)
    }

    @Test
    fun `prepareEnterAnimation stands down for swipeReporter, preAnimated host, disabled anim, or invalid height`() {
        val dummyView = allocateStub(FakePressView::class.java)
        val abi = requireNotNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = javaClass.classLoader!!,
                names = fakeAbiNames(FakeAnchorCoroutine923::class.java),
                candidateOwners = listOf(FakeContainer923::class.java.name),
                viewReader = { dummyView }
            )
        )
        val sessionsMap = WeakHashMap<Any, CommentComposeSubPageAnimBridge.DrawerSession>()
        val activeList = mutableListOf<WeakReference<CommentComposeSubPageAnimBridge.DrawerSession>>()
        val driver = FakeMotionDriver()
        val composer = FakeComposer()

        // 1. 存在外部 swipeReporter（如独立 DetailScene）：让位，避免向外部容器上报伪下滑进度。
        val reportedOffset = FakeRuntime.FloatStateImpl(0f)
        val reportedTarget = FakeRuntime.ObjectStateImpl(null)
        val reportedState = FakeDismissState923(
            FakeSwipeReporter(),
            reportedOffset,
            FakeRuntime.IntStateImpl(),
            reportedTarget
        )
        assertFalse(
            CommentComposeSubPageAnimBridge.prepareEnterAnimation(
                abi, reportedState, composer, sessionsMap, null, activeList, { true }, { 1200f }, driver, { true }, { true }
            )
        )
        assertEquals(0f, reportedOffset.getFloatValue(), 0.001f)
        assertNull(reportedTarget.getValue())

        // 2. 宿主自身已设置非零初始位移：让位，绝不覆盖宿主未来官方进场动画。
        val preOffset = FakeRuntime.FloatStateImpl(600f)
        val preOffsetTarget = FakeRuntime.ObjectStateImpl(null)
        val preOffsetState = FakeDismissState923(null, preOffset, FakeRuntime.IntStateImpl(), preOffsetTarget)
        assertFalse(
            CommentComposeSubPageAnimBridge.prepareEnterAnimation(
                abi, preOffsetState, composer, sessionsMap, null, activeList, { true }, { 1200f }, driver, { true }, { true }
            )
        )
        assertEquals(600f, preOffset.getFloatValue(), 0.001f)
        assertNull(preOffsetTarget.getValue())

        // 3. 宿主自身已设置目标动画：让位。
        val existingTarget = FakeReleaseTarget923(100f, false)
        val preTargetOffset = FakeRuntime.FloatStateImpl(0f)
        val preTargetVal = FakeRuntime.ObjectStateImpl(existingTarget)
        val preTargetState = FakeDismissState923(null, preTargetOffset, FakeRuntime.IntStateImpl(), preTargetVal)
        assertFalse(
            CommentComposeSubPageAnimBridge.prepareEnterAnimation(
                abi, preTargetState, composer, sessionsMap, null, activeList, { true }, { 1200f }, driver, { true }, { true }
            )
        )
        assertEquals(0f, preTargetOffset.getFloatValue(), 0.001f)
        assertSame(existingTarget, preTargetVal.getValue())

        // 4. 系统动画缩放为 0（尊重无障碍关闭动画设置）：让位。
        val disabledAnimOffset = FakeRuntime.FloatStateImpl(0f)
        val disabledAnimTarget = FakeRuntime.ObjectStateImpl(null)
        val disabledAnimState = FakeDismissState923(null, disabledAnimOffset, FakeRuntime.IntStateImpl(), disabledAnimTarget)
        assertFalse(
            CommentComposeSubPageAnimBridge.prepareEnterAnimation(
                abi, disabledAnimState, composer, sessionsMap, null, activeList, { false }, { 1200f }, driver, { true }, { true }
            )
        )
        assertEquals(0f, disabledAnimOffset.getFloatValue(), 0.001f)
        assertNull(disabledAnimTarget.getValue())

        // 5. 无效起点高度（0 / 负数 / NaN / null）：让位。
        for (invalid in listOf(0f, -12f, Float.NaN, null)) {
            val badOffset = FakeRuntime.FloatStateImpl(0f)
            val badTarget = FakeRuntime.ObjectStateImpl(null)
            val badState = FakeDismissState923(null, badOffset, FakeRuntime.IntStateImpl(), badTarget)
            assertFalse(
                CommentComposeSubPageAnimBridge.prepareEnterAnimation(
                    abi, badState, composer, sessionsMap, null, activeList, { true }, { invalid }, driver, { true }, { true }
                )
            )
            assertEquals(0f, badOffset.getFloatValue(), 0.001f)
            assertNull(badTarget.getValue())
        }
        assertTrue("全部让位场景不得启动任何动画", driver.animations.isEmpty())
    }

    @Test
    fun `resolveStartOffsetPx, computeCloseDurationMs, and install guards handle heights, subprocesses, and non-compose hosts`() {
        assertEquals(1200f, CommentComposeSubPageAnimBridge.resolveStartOffsetPx(1200, 2400)!!, 0.001f)
        assertEquals(2400f, CommentComposeSubPageAnimBridge.resolveStartOffsetPx(3000, 2400)!!, 0.001f)
        assertEquals(1300f, CommentComposeSubPageAnimBridge.resolveStartOffsetPx(0, 2000)!!, 0.001f)
        assertNull(CommentComposeSubPageAnimBridge.resolveStartOffsetPx(0, 0))
        assertNull(CommentComposeSubPageAnimBridge.resolveStartOffsetPx(-10, -20))

        assertEquals(
            CommentComposeSubPageAnimBridge.EXIT_DURATION_MS,
            CommentComposeSubPageAnimBridge.computeCloseDurationMs(0f, 1400f)
        )
        assertEquals(
            CommentComposeSubPageAnimBridge.MIN_EXIT_DURATION_MS,
            CommentComposeSubPageAnimBridge.computeCloseDurationMs(1200f, 1400f)
        )
        assertEquals(
            154L,
            CommentComposeSubPageAnimBridge.computeCloseDurationMs(420f, 1400f)
        )

        val subProcessResult = CommentComposeSubPageAnimBridge.install(
            testEnv(processName = "tv.danmaku.bili:web")
        )
        assertEquals(FeatureInstallResult.Skipped("non-main-process"), subProcessResult)

        val missingAnchorResult = CommentComposeSubPageAnimBridge.install(
            testEnv(processName = "tv.danmaku.bili")
        )
        assertEquals(FeatureInstallResult.Skipped("not-applicable-host"), missingAnchorResult)
    }

    @Test
    fun `viewport compensation ABI resolves 917_923 CommentPageKt and CommentSectionPager shapes and degrades cleanly`() {
        val dummyView = allocateStub(FakePressView::class.java)
        val loader = javaClass.classLoader!!

        val full923 = requireNotNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = loader,
                names = fakeFullViewportAbiNames(FakeAnchorCoroutine923::class.java, FakeCommentPageKt923::class.java),
                candidateOwners = listOf(FakeContainer923::class.java.name),
                candidatePagerOwners = listOf(FakeCommentSectionPager923::class.java.name),
                viewReader = { dummyView }
            )
        )
        assertTrue("完整形状应启用背景视口补偿 ABI", full923.hasViewportCompensationAbi())
        assertEquals(FakeCommentPageKt923::class.java, full923.commentPageMethod?.declaringClass)
        assertEquals(FakeCommentSectionPager923::class.java, full923.commentSectionPagerMethod?.declaringClass)
        assertEquals(FakeWindowInsets::class.java, full923.windowInsetsClass)
        assertEquals("mutableIntStateOf", full923.mutableIntStateOfMethod?.name)
        assertEquals("setIntValue", full923.setIntValue?.name)

        // 9.17 变体：viewmodel/b 类型不同仍按结构匹配解析。
        val full917 = requireNotNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = loader,
                names = fakeFullViewportAbiNames(FakeAnchorCoroutine911::class.java, FakeCommentPageKt917::class.java),
                candidateOwners = listOf(FakeContainer911::class.java.name),
                candidatePagerOwners = emptyList(),
                viewReader = { dummyView }
            )
        )
        assertTrue(full917.hasViewportCompensationAbi())
        assertEquals(FakeCommentPageKt917::class.java, full917.commentPageMethod?.declaringClass)
        assertNull("无多 Tab Pager 类时可选字段安全降级为 null", full917.commentSectionPagerMethod)

        // 缺少 WindowInsets / CommentPageKt 时基础抽屉动画 ABI 仍完整可用。
        val minimal = requireNotNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = loader,
                names = fakeAbiNames(FakeAnchorCoroutine923::class.java),
                candidateOwners = listOf(FakeContainer923::class.java.name),
                viewReader = { dummyView }
            )
        )
        assertFalse(minimal.hasViewportCompensationAbi())
        assertNull(minimal.commentPageMethod)
    }

    @Test
    fun `viewport compensation proxy caches per view and tracks multi-level reparenting synchronously without jump`() {
        FakeSnapshot.Companion.applyCount = 0
        val anchorView = allocateStub(FakePressView::class.java)
        val composeView = allocateStub(FakePressView::class.java)
        val normalParent = allocateStub(FakePressView::class.java)
        val viewPager = allocateStub(FakePressView::class.java)
        val decorView = allocateStub(FakePressView::class.java)
        val overlayWrapper = allocateStub(FakePressView::class.java)
        val overlayContainer = allocateStub(FakePressView::class.java)

        val abi = requireNotNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = javaClass.classLoader!!,
                names = fakeFullViewportAbiNames(FakeAnchorCoroutine923::class.java),
                candidateOwners = listOf(FakeContainer923::class.java.name),
                candidatePagerOwners = listOf(FakeCommentSectionPager923::class.java.name),
                viewReader = { anchorView }
            )
        )

        val geometry = FakeViewportGeometryReader(displayHeightPx = 3168)
        geometry.ancestorsByView[anchorView] = listOf(composeView, normalParent, viewPager, decorView)
        geometry.screenTopByView[anchorView] = 942
        geometry.screenTopByView[composeView] = 942
        geometry.screenTopByView[normalParent] = 942
        geometry.screenTopByView[viewPager] = 942
        geometry.screenTopByView[decorView] = 0
        geometry.laidOutByView[anchorView] = true
        geometry.laidOutByView[composeView] = true
        geometry.laidOutByView[normalParent] = true
        geometry.laidOutByView[viewPager] = true
        geometry.laidOutByView[decorView] = true

        val trackers = WeakHashMap<View, CommentComposeSubPageAnimBridge.ViewportCompensationTracker>()
        val origInsets = FakeWindowInsetsImpl(left = 4, top = 12, right = 6, bottom = 28)
        val density = Any()
        val dir = Any()

        val proxy1 = CommentComposeSubPageAnimBridge.wrapViewportWindowInsetsIfNeeded(
            abi = abi,
            anchorView = anchorView,
            originalInsets = origInsets,
            trackersMap = trackers,
            geometry = geometry,
            attachListeners = false
        ) as FakeWindowInsets
        val proxy2 = CommentComposeSubPageAnimBridge.wrapViewportWindowInsetsIfNeeded(
            abi = abi,
            anchorView = anchorView,
            originalInsets = origInsets,
            trackersMap = trackers,
            geometry = geometry,
            attachListeners = false
        ) as FakeWindowInsets
        assertSame("同 View 同原始 WindowInsets 必须复用代理实例，避免额外 Compose 重组", proxy1, proxy2)

        // 正常状态：四边原样透传（补偿为 0）。
        assertEquals(4, proxy1.getLeft(density, dir))
        assertEquals(12, proxy1.getTop(density))
        assertEquals(6, proxy1.getRight(density, dir))
        assertEquals(28, proxy1.getBottom(density))

        // null 原始 insets 同样可生成稳定代理并按 0 基底叠加补偿。
        val nullProxy1 = CommentComposeSubPageAnimBridge.wrapViewportWindowInsetsIfNeeded(
            abi = abi,
            anchorView = anchorView,
            originalInsets = null,
            trackersMap = trackers,
            geometry = geometry,
            attachListeners = false
        ) as FakeWindowInsets
        val nullProxy2 = CommentComposeSubPageAnimBridge.wrapViewportWindowInsetsIfNeeded(
            abi = abi,
            anchorView = anchorView,
            originalInsets = null,
            trackersMap = trackers,
            geometry = geometry,
            attachListeners = false
        ) as FakeWindowInsets
        assertSame(nullProxy1, nullProxy2)
        assertEquals(0, nullProxy1.getTop(density))

        val tracker = requireNotNull(trackers[anchorView])

        // 模拟打开二级回复前页面微滚了 18px（normalParent 与 anchorView 均下移到 960px），
        // 随后宿主 Liss2.invoke(true) 将 composeView 移入尚未 layout 的 Ltss2(overlayWrapper) -> overlayContainer(810px)。
        geometry.screenTopByView[anchorView] = 960
        geometry.screenTopByView[normalParent] = 960
        CommentComposeSubPageAnimBridge.onViewportDetached(tracker, anchorView, geometry)
        assertEquals(960, tracker.lastNormalAnchorTopPx)

        geometry.ancestorsByView[anchorView] = listOf(composeView, overlayWrapper, overlayContainer, decorView)
        geometry.laidOutByView[anchorView] = false
        geometry.laidOutByView[composeView] = false
        geometry.laidOutByView[overlayWrapper] = false
        geometry.laidOutByView[overlayContainer] = true
        geometry.screenTopByView[overlayContainer] = 810
        geometry.paddingTopByView[overlayContainer] = 0

        val appliesBeforeAttach = FakeSnapshot.Companion.applyCount
        CommentComposeSubPageAnimBridge.onViewportAttached(abi, tracker, anchorView, geometry)
        assertTrue("重挂载瞬间须同步刷新 Snapshot，零延迟补偿", FakeSnapshot.Companion.applyCount > appliesBeforeAttach)
        assertEquals("原 top(12) + 差值(960-810=150) = 162", 162, proxy1.getTop(density))
        assertEquals(150, nullProxy1.getTop(density))
        assertEquals("其余三边保持不变", 28, proxy1.getBottom(density))

        // 叠层完成真实 layout（假设 overlayWrapper 有 6px 顶边距，anchorView 实际位于 816px）：自动精确自校正至 144px。
        geometry.laidOutByView[anchorView] = true
        geometry.laidOutByView[composeView] = true
        geometry.laidOutByView[overlayWrapper] = true
        geometry.screenTopByView[anchorView] = 816
        CommentComposeSubPageAnimBridge.onViewportLayoutChanged(abi, tracker, anchorView, geometry)
        assertEquals(12 + 144, proxy1.getTop(density))

        // 叠层状态下再发生 detach（如关闭抽屉开始归位）不得把 816px 误写为正常基线。
        CommentComposeSubPageAnimBridge.onViewportDetached(tracker, anchorView, geometry)
        assertEquals(960, tracker.lastNormalAnchorTopPx)

        // 宿主 Liss2.invoke(false) 将 composeView 归位回 normalParent：同步归零补偿，无跳变。
        geometry.ancestorsByView[anchorView] = listOf(composeView, normalParent, viewPager, decorView)
        geometry.screenTopByView[anchorView] = 960
        val appliesBeforeReturn = FakeSnapshot.Companion.applyCount
        CommentComposeSubPageAnimBridge.onViewportAttached(abi, tracker, anchorView, geometry)
        assertTrue(FakeSnapshot.Companion.applyCount > appliesBeforeReturn)
        assertEquals(12, proxy1.getTop(density))
        assertEquals(0, nullProxy1.getTop(density))
        assertFalse(tracker.reparented)

        // 边界钳制与位掩码判定测试：
        // - 单 Tab 主评论页（0xf08）启用补偿，SubPageRoute 抽屉（0x380）与多 Tab 内页（0xf02）精准放行不补偿；
        assertTrue(CommentComposeSubPageAnimBridge.shouldCompensateCommentPage(0xf08))
        assertFalse(CommentComposeSubPageAnimBridge.shouldCompensateCommentPage(0x380))
        assertFalse(CommentComposeSubPageAnimBridge.shouldCompensateCommentPage(0xf02))
        assertEquals(0xf08, CommentComposeSubPageAnimBridge.clearInsetsDefaultBit(0xf0c))
        assertEquals(0x1000008, CommentComposeSubPageAnimBridge.clearInsetsChangedBits(0x1000188))
        // - 同高/下移（如 Theseus2 纯 Compose 无重挂载）恒为 0；超大异常差值按屏高 35% 钳制。
        assertEquals(0, CommentComposeSubPageAnimBridge.computeOverlayTopCompensationPx(942, 942, 3168))
        assertEquals(0, CommentComposeSubPageAnimBridge.computeOverlayTopCompensationPx(800, 942, 3168))
        assertEquals(132, CommentComposeSubPageAnimBridge.computeOverlayTopCompensationPx(942, 810, 3168))
        assertEquals(
            (2000 * 0.35f).toInt(),
            CommentComposeSubPageAnimBridge.computeOverlayTopCompensationPx(1800, 0, 2000)
        )
    }

    @Test
    fun `lumenSpring sheet motion provides smooth enter launch, crisp exit, C1 reversal, and safety cap`() {
        // 1. 进场弹簧：首帧初始步进消除死帧且不过冲、不出现旧版 43% 首帧跳变，平滑落位 0f。
        val enter = CommentComposeSubPageAnimBridge.createSheetSpringMotion(
            fromOffset = 1400f,
            toOffset = 0f,
            isEnter = true
        )
        val enterLaunch = enter.sample(CommentComposeSubPageAnimBridge.ENTER_INITIAL_STEP_SECONDS)
        val launchProgress = (1400f - enterLaunch.offsetPx) / 1400f
        assertTrue("进场首帧步进应自然起步（1%~10%），实际=${launchProgress}", launchProgress in 0.01f..0.10f)
        assertTrue("进场首帧速度应向上（< 0）", enterLaunch.velocityPxPerSec < 0f)
        assertFalse(enterLaunch.settled)

        var prevOffset = enterLaunch.offsetPx
        var settledAtSec = -1f
        for (ms in 16..520 step 8) {
            val s = enter.sample(ms / 1000f)
            assertTrue("进场位移不得越过顶边(<0f)", s.offsetPx >= 0f)
            assertTrue("进场位移应平滑单调逼近 0f", s.offsetPx <= prevOffset + 0.5f)
            prevOffset = s.offsetPx
            if (s.settled) {
                settledAtSec = ms / 1000f
                assertEquals(0f, s.offsetPx, 0.001f)
                break
            }
        }
        assertTrue("进场弹簧应在 0.45s 内自然落位，实际=$settledAtSec", settledAtSec in 0.18f..0.45f)

        // 2. 退场弹簧：16ms 立即响应（无旧版 44ms 僵直），带自然向下动量在 ~200ms 内利落滑出底边。
        val exit = CommentComposeSubPageAnimBridge.createSheetSpringMotion(
            fromOffset = 0f,
            toOffset = 1400f,
            isEnter = false
        )
        val exit16ms = exit.sample(0.016f)
        assertTrue("退场 16ms 应已有明显起步位移(>40px)，实际=${exit16ms.offsetPx}", exit16ms.offsetPx > 40f)
        assertTrue(exit16ms.velocityPxPerSec > 0f)

        var exitSettledAtSec = -1f
        for (ms in 16..380 step 8) {
            val s = exit.sample(ms / 1000f)
            if (s.settled) {
                exitSettledAtSec = ms / 1000f
                assertEquals(1400f, s.offsetPx, 0.001f)
                assertTrue("滑出底边时保持自然向下动量", s.velocityPxPerSec >= 0f)
                break
            }
        }
        assertTrue("退场弹簧应在 0.14s~0.28s 利落滑出，实际=$exitSettledAtSec", exitSettledAtSec in 0.14f..0.28f)

        // 3. 进场中途折返：C1 速度连续承接（阻尼折返），不卡死且顺利落位底边。
        val carryVel = CommentComposeSubPageAnimBridge.computeReversalInitialVelocity(
            CommentComposeSubPageAnimBridge.SessionPhase.ENTERING,
            -4000f
        )
        assertEquals(-1400f, carryVel, 0.001f)
        assertEquals(
            0f,
            CommentComposeSubPageAnimBridge.computeReversalInitialVelocity(
                CommentComposeSubPageAnimBridge.SessionPhase.OPEN,
                -4000f
            ),
            0.001f
        )
        val reversal = CommentComposeSubPageAnimBridge.createSheetSpringMotion(
            fromOffset = 700f,
            toOffset = 1400f,
            isEnter = false,
            initialVelocityPxPerSec = carryVel
        )
        val zeroVelReversal = CommentComposeSubPageAnimBridge.createSheetSpringMotion(
            fromOffset = 700f,
            toOffset = 1400f,
            isEnter = false,
            initialVelocityPxPerSec = 0f
        )
        val revAt0 = reversal.sample(0f)
        assertEquals("t=0 须精确承接连续初始速度（C1 连续）", carryVel, revAt0.velocityPxPerSec, 1f)
        val revAt2ms = reversal.sample(0.002f)
        assertTrue("折返初期（2ms）顺势平滑减速而非瞬时跳变", revAt2ms.offsetPx < 700f && revAt2ms.offsetPx >= 0f)
        val revAt16ms = reversal.sample(0.016f)
        val zeroAt16ms = zeroVelReversal.sample(0.016f)
        assertTrue("携带向上余速折返在 16ms 位移更柔和", revAt16ms.offsetPx < zeroAt16ms.offsetPx)
        val revEnd = reversal.sample(CommentComposeSubPageAnimBridge.MAX_EXIT_DURATION_MS / 1000f)
        assertTrue(revEnd.settled)
        assertEquals(1400f, revEnd.offsetPx, 0.001f)
    }

    // ---- 瑕疵 A（A1–A8）与瑕疵 B（B1–B7）新增夹具与确定性行为测试 ------------

    private class TestViewportGeometry(
        var displayHeightPx: Int = 2400
    ) : CommentComposeSubPageAnimBridge.ViewportGeometryReader {
        val ancestorsByView = mutableMapOf<View, List<View>>()
        val screenTopByView = mutableMapOf<View, Int>()
        val laidOutByView = mutableMapOf<View, Boolean>()
        val paddingTopByView = mutableMapOf<View, Int>()
        val windowRoots = mutableSetOf<View>()

        override fun collectAncestors(view: View): List<View> = ancestorsByView[view].orEmpty()
        override fun readScreenTopY(view: View): Int? = screenTopByView[view]
        override fun isLaidOutAttached(view: View): Boolean = laidOutByView[view] ?: false
        override fun readPaddingTop(view: View): Int = paddingTopByView[view] ?: 0
        override fun readDisplayHeightPx(view: View): Int = displayHeightPx
        override fun isWindowRoot(view: View): Boolean = view in windowRoots
    }

    private class RecordingFrameScheduler(
        var currentNanos: Long = 100_000_000L
    ) : CommentComposeSubPageAnimBridge.FrameScheduler {
        val events = mutableListOf<String>()
        var cancelledCount: Int = 0
        private var pendingCallback: ((Long) -> Unit)? = null

        val hasPendingFrame: Boolean
            get() = pendingCallback != null

        override fun postFrame(callback: (Long) -> Unit): () -> Unit {
            events += "POST_FRAME"
            pendingCallback = callback
            return {
                if (pendingCallback === callback) {
                    pendingCallback = null
                    cancelledCount++
                }
            }
        }

        override fun nowNanos(): Long = currentNanos

        fun dispatchNextFrame(deltaNanos: Long) {
            currentNanos += deltaNanos
            val cb = pendingCallback ?: return
            pendingCallback = null
            cb(currentNanos)
        }
    }

    enum class FakePageType { LIST, DETAIL, DIALOG }

    class FakePageInfo(@JvmField val pageType: FakePageType)

    class FakePageStore(@JvmField val pageInfo: FakePageInfo)

    enum class FakeCardType { ROOT, HEADER, SUB_REPLY }

    interface FakeCardModel {
        fun getType(): FakeCardType
        fun c(): Long
    }

    class FakeCardModelImpl(
        private val cardType: FakeCardType,
        private val id: Long
    ) : FakeCardModel {
        override fun getType(): FakeCardType = cardType
        override fun c(): Long = id
    }

    enum class FakeDividerStyle { NONE }
    enum class FakeBackgroundShape { RECT }
    enum class FakeHighlightAnim { NONE }

    /** 精确复刻 9.11–9.24 DecoratedCard 6 字段形状，含干扰字段 `e: Long`（非 cardId）。 */
    class FakeDecoratedCard(
        @JvmField val a: FakeCardModel,
        @JvmField val b: FakeDividerStyle = FakeDividerStyle.NONE,
        @JvmField val c: FakeBackgroundShape = FakeBackgroundShape.RECT,
        @JvmField val d: FakeHighlightAnim = FakeHighlightAnim.NONE,
        @JvmField val e: Long = 999999L,
        @JvmField val f: Boolean = false
    )

    interface FakePageState {
        fun a(): List<FakeDecoratedCard>
    }

    class FakeDetailPageState(
        private val cards: List<FakeDecoratedCard>
    ) : FakePageState {
        override fun a(): List<FakeDecoratedCard> = cards
    }

    interface FakeContinuation

    class FakeContinuationImpl : FakeContinuation

    class FakeSnapshotWithReadGuard {
        companion object Companion {
            var applyCount: Int = 0
            var withoutReadCount: Int = 0
            var inWithoutRead: Boolean = false
            var currentDepth: Int = 0
            var maxDepth: Int = 0

            fun reset() {
                applyCount = 0
                withoutReadCount = 0
                inWithoutRead = false
                currentDepth = 0
                maxDepth = 0
            }

            fun sendApplyNotifications() {
                applyCount++
            }

            fun withoutReadObservation(block: FakeFunction0): Any? {
                withoutReadCount++
                currentDepth++
                if (currentDepth > maxDepth) maxDepth = currentDepth
                val prev = inWithoutRead
                inWithoutRead = true
                return try {
                    block.invoke()
                } finally {
                    inWithoutRead = prev
                    currentDepth--
                }
            }
        }
    }

    class FakeSnapshotMissingWithoutRead {
        companion object Companion {
            fun sendApplyNotifications() = Unit
        }
    }

    class FakeAnchorLazyListState(
        var firstIndex: Int = 0,
        var firstOffset: Int = 0,
        var scrolling: Boolean = false,
        var requireWithoutReadObservation: Boolean = false,
        var shortListPullBackToZero: Boolean = false
    ) {
        val requestedScrolls = mutableListOf<Pair<Int, Int>>()

        fun getFirstVisibleItemIndex(): Int {
            if (requireWithoutReadObservation) {
                assertTrue(
                    "getFirstVisibleItemIndex 须在 withoutReadObservation 内调用",
                    FakeSnapshotWithReadGuard.inWithoutRead
                )
            }
            return firstIndex
        }

        fun getFirstVisibleItemScrollOffset(): Int {
            if (requireWithoutReadObservation) {
                assertTrue(
                    "getFirstVisibleItemScrollOffset 须在 withoutReadObservation 内调用",
                    FakeSnapshotWithReadGuard.inWithoutRead
                )
            }
            return firstOffset
        }

        fun isScrollInProgress(): Boolean {
            if (requireWithoutReadObservation) {
                assertTrue(
                    "isScrollInProgress 须在 withoutReadObservation 内调用",
                    FakeSnapshotWithReadGuard.inWithoutRead
                )
            }
            return scrolling
        }

        fun requestScrollToItem(index: Int, scrollOffset: Int) {
            if (requireWithoutReadObservation) {
                assertTrue(
                    "requestScrollToItem 须在 withoutReadObservation 内调用",
                    FakeSnapshotWithReadGuard.inWithoutRead
                )
            }
            requestedScrolls += index to scrollOffset
            if (!shortListPullBackToZero) {
                firstIndex = index
                firstOffset = scrollOffset
            }
        }
    }

    class FakeLazyListStateMissingRequestScroll(
        var firstIndex: Int = 0,
        var firstOffset: Int = 0,
        var scrolling: Boolean = false
    ) {
        fun getFirstVisibleItemIndex(): Int = firstIndex
        fun getFirstVisibleItemScrollOffset(): Int = firstOffset
        fun isScrollInProgress(): Boolean = scrolling
    }

    class FakeBooleanMutableState(
        private var flag: Boolean,
        private val requireWithoutReadObservation: Boolean = false
    ) : FakeRuntime.FakeMutableState {
        override fun getValue(): Any {
            if (requireWithoutReadObservation) {
                assertTrue(
                    "hasLocatedAnchor 须在 withoutReadObservation 内读取",
                    FakeSnapshotWithReadGuard.inWithoutRead
                )
            }
            return flag
        }

        override fun setValue(value: Any?) {
            flag = (value as? Boolean) ?: false
        }
    }

    class FakeCommentListPaneCoroutine923(
        @JvmField val `$anchorCardIdValue`: Long?,
        @JvmField val `$hasLocatedAnchor$delegate`: FakeRuntime.FakeMutableState,
        @JvmField val `$listState`: FakeAnchorLazyListState,
        @JvmField val `$store`: FakePageStore,
        @JvmField val `$pageState`: FakePageState,
        @Suppress("UNUSED_PARAMETER") continuation: FakeContinuation?
    )

    class FakeCommentListPaneCoroutine924(
        @JvmField val `$anchorCardIdValue`: Long?,
        @JvmField val `$hasLocatedAnchor$delegate`: FakeRuntime.FakeMutableState,
        @JvmField val `$listState`: FakeAnchorLazyListState,
        @JvmField val `$store`: FakePageStore,
        @JvmField val `$pageState`: FakePageState,
        @Suppress("UNUSED_PARAMETER") continuation: FakeContinuation?
    )

    class FakeCommentListPaneCoroutineFuture(
        @JvmField val `$anchorCardIdValue`: Long?,
        @JvmField val `$hasLocatedAnchor$delegate`: FakeRuntime.FakeMutableState,
        @JvmField val `$listState`: FakeAnchorLazyListState,
        @JvmField val `$store`: FakePageStore,
        @JvmField val `$pageState`: FakePageState,
        @Suppress("UNUSED_PARAMETER") continuation: FakeContinuation?
    )

    class FakeCommentListPaneCoroutineMissingRequest(
        @JvmField val `$anchorCardIdValue`: Long?,
        @JvmField val `$hasLocatedAnchor$delegate`: FakeRuntime.FakeMutableState,
        @JvmField val `$listState`: FakeLazyListStateMissingRequestScroll,
        @JvmField val `$store`: FakePageStore,
        @JvmField val `$pageState`: FakePageState,
        @Suppress("UNUSED_PARAMETER") continuation: FakeContinuation?
    )

    private fun fakeAnchorAbiNames(
        snapshotClass: Class<*> = FakeSnapshotWithReadGuard::class.java,
        snapshotCompanion: Class<*> = FakeSnapshotWithReadGuard.Companion::class.java,
        lazyListStateClass: Class<*> = FakeAnchorLazyListState::class.java
    ) = CommentComposeSubPageAnimBridge.AbiNames(
        anchorCoroutine = FakeAnchorCoroutine923::class.java.name,
        mutableFloatState = FakeRuntime.FakeMutableFloatState::class.java.name,
        mutableIntState = FakeRuntime.FakeMutableIntState::class.java.name,
        mutableState = FakeRuntime.FakeMutableState::class.java.name,
        modifier = FakeModifier::class.java.name,
        composer = FakeComposer::class.java.name,
        function0 = FakeFunction0::class.java.name,
        function2 = FakeFunction2::class.java.name,
        function3 = FakeFunction3::class.java.name,
        composableLambda = FakeComposableLambda::class.java.name,
        composeRuntimePrefix = "${FakeRuntime::class.java.name}\$",
        sectionStore = FakeSectionStore::class.java.name,
        sectionDispatchCoroutine = FakeSectionDispatchCoroutine::class.java.name,
        kotlinUnit = FakeKotlinUnit::class.java.name,
        snapshotClass = snapshotClass.name,
        snapshotCompanion = snapshotCompanion.name,
        commentPageKt = "non.existent.CommentPageKt",
        commentSectionPagerAnchor = "non.existent.CommentSectionPagerAnchor",
        windowInsets = "non.existent.WindowInsets",
        snapshotIntStateKt = "non.existent.SnapshotIntStateKt",
        decoratedCardClass = FakeDecoratedCard::class.java.name,
        cardTypeClass = FakeCardType::class.java.name,
        pageTypeClass = FakePageType::class.java.name,
        lazyListStateClass = lazyListStateClass.name,
        continuationClass = FakeContinuation::class.java.name
    )

    @Test
    fun `A1 enter preDraw screen-top sync preserves C0 position and C1 velocity across mid-enter reparent`() {
        val anchorView = allocateStub(FakePressView::class.java)
        val geometry = TestViewportGeometry(displayHeightPx = 2400).apply {
            laidOutByView[anchorView] = true
            screenTopByView[anchorView] = 960
        }
        val abi = requireNotNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = javaClass.classLoader!!,
                names = fakeAbiNames(FakeAnchorCoroutine923::class.java),
                candidateOwners = listOf(FakeContainer923::class.java.name),
                viewReader = { anchorView }
            )
        )
        val sessionsMap = WeakHashMap<Any, CommentComposeSubPageAnimBridge.DrawerSession>()
        val activeList = mutableListOf<WeakReference<CommentComposeSubPageAnimBridge.DrawerSession>>()
        val driver = FakeMotionDriver()
        val offsetState = FakeRuntime.FloatStateImpl(0f)
        val heightState = FakeRuntime.IntStateImpl(1400)
        val targetState = FakeRuntime.ObjectStateImpl(null)
        val drawer = FakeDismissState923(null, offsetState, heightState, targetState)

        assertTrue(
            CommentComposeSubPageAnimBridge.prepareEnterAnimation(
                abi = abi,
                dismissState = drawer,
                composer = FakeComposer(),
                sessionsMap = sessionsMap,
                activeList = activeList,
                animationEnabledProvider = { true },
                startOffsetProvider = { 1400f },
                motionDriver = driver,
                viewInteractiveCheck = { true },
                mainThreadCheck = { true },
                geometry = geometry,
                viewAttachedCheck = { true }
            )
        )
        driver.pendingMeasures.single().triggerReadyWithMeasured()
        val enterAnim = driver.animations.single()
        val syncRecord = driver.enterSyncs.single()
        assertTrue(enterAnim.step(700f, velocityPxPerSec = -2400f))
        val screenTopBefore = 960f + offsetState.getFloatValue()

        // 模拟 Theseus Liss2(true) 在 ENTERING 中途将 ComposeView 顶边上移 132px（960 -> 828）。
        geometry.screenTopByView[anchorView] = 828
        val appliesBefore = FakeSnapshot.Companion.applyCount
        syncRecord.onPreDraw()

        assertEquals(1, enterAnim.retargetCount)
        assertEquals(832f, enterAnim.lastRetargetOffset!!, 0.001f)
        assertEquals(-2400f, enterAnim.lastRetargetVelocity!!, 0.001f)
        assertEquals(832f, offsetState.getFloatValue(), 0.001f)
        assertEquals("屏幕绝对顶边须严格 C0 连续（误差 <= 1px）", screenTopBefore, 828f + offsetState.getFloatValue(), 1f)
        assertTrue("同帧重映射须 flushSnapshot", FakeSnapshot.Companion.applyCount > appliesBefore)

        // 同坐标再次 onPreDraw 应为空操作，不重复重映射。
        syncRecord.onPreDraw()
        assertEquals(1, enterAnim.retargetCount)
    }

    @Test
    fun `A2 retarget keeps monotonic global budget, settles immediately on negative-clamped zero, and ignores IME or detached spikes`() {
        // 1. 反复 retarget 不得无限续命：segmentElapsed 重置而 totalElapsed 单调受 maxDurationSec 约束。
        val motion = CommentComposeSubPageAnimBridge.createSheetSpringMotion(
            fromOffset = 1400f,
            toOffset = 0f,
            isEnter = true
        )
        var settledAtStep = -1
        for (i in 1..20) {
            val s = motion.advance(0.05f)
            if (s.settled) {
                settledAtStep = i
                assertEquals(0f, s.offsetPx, 0.001f)
                break
            }
            val retargeted = motion.retarget(newOffsetPx = 500f, newVelocityPxPerSec = -600f)
            assertEquals("retarget 后局部段时长清零", 0f, motion.segmentElapsedSeconds, 0.0001f)
            assertTrue("全局总时长保持单调累计", motion.totalElapsedSeconds >= i * 0.05f - 0.001f)
            if (retargeted.settled) {
                settledAtStep = i
                break
            }
        }
        assertTrue("多次 retarget 必须在 maxDurationSec(0.52s) 内收敛，实际步数=$settledAtStep", settledAtStep in 1..12)

        // 2. 容器下移把 offset 钳为 0 且速度继续向上（<= 0）时立刻落定，不入负半轴空转。
        val negClamp = CommentComposeSubPageAnimBridge.createSheetSpringMotion(
            fromOffset = 600f,
            toOffset = 0f,
            isEnter = true
        )
        negClamp.advance(0.032f)
        val clamped = negClamp.retarget(newOffsetPx = -40f, newVelocityPxPerSec = -1800f)
        assertTrue("钳至 0 且负速须立即 settle", clamped.settled)
        assertEquals(0f, clamped.offsetPx, 0.001f)
        assertEquals(0f, clamped.velocityPxPerSec, 0.001f)

        // 3. 键盘 IME（top 不变）与离窗/超大异常 top 跳变（> 45% 屏高）须全部忽略。
        val anchorView = allocateStub(FakePressView::class.java)
        val geometry = TestViewportGeometry(displayHeightPx = 2400).apply {
            laidOutByView[anchorView] = true
            screenTopByView[anchorView] = 960
        }
        val abi = requireNotNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = javaClass.classLoader!!,
                names = fakeAbiNames(FakeAnchorCoroutine923::class.java),
                candidateOwners = listOf(FakeContainer923::class.java.name),
                viewReader = { anchorView }
            )
        )
        val sessionsMap = WeakHashMap<Any, CommentComposeSubPageAnimBridge.DrawerSession>()
        val activeList = mutableListOf<WeakReference<CommentComposeSubPageAnimBridge.DrawerSession>>()
        val driver = FakeMotionDriver()
        val drawer = FakeDismissState923(
            null,
            FakeRuntime.FloatStateImpl(0f),
            FakeRuntime.IntStateImpl(1400),
            FakeRuntime.ObjectStateImpl(null)
        )
        CommentComposeSubPageAnimBridge.prepareEnterAnimation(
            abi, drawer, FakeComposer(), sessionsMap, null, activeList,
            { true }, { 1400f }, driver, { true }, { true }, geometry, { true }
        )
        driver.pendingMeasures.single().triggerReadyWithMeasured()
        val enterAnim = driver.animations.single()
        enterAnim.step(500f, -1500f)
        val session = requireNotNull(sessionsMap[drawer])

        // IME 仅改底高，top 仍为 960 -> 不触发。
        assertFalse(CommentComposeSubPageAnimBridge.syncEnterScreenTopOnPreDraw(abi, session, geometry, activeList))
        // 离窗瞬间 screenTop = 0（delta = 960），isLaidOutAttached = false -> 不触发。
        geometry.laidOutByView[anchorView] = false
        geometry.screenTopByView[anchorView] = 0
        assertFalse(CommentComposeSubPageAnimBridge.syncEnterScreenTopOnPreDraw(abi, session, geometry, activeList))
        // 即使 laidOut=true，超过 45% 屏高（1080px）的异常跳变也不触发。
        geometry.laidOutByView[anchorView] = true
        geometry.screenTopByView[anchorView] = -300
        assertFalse(CommentComposeSubPageAnimBridge.syncEnterScreenTopOnPreDraw(abi, session, geometry, activeList))
        assertEquals(0, enterAnim.retargetCount)
    }

    @Test
    fun `A3 late overlay reparent in OPEN phase absorbs once without hijacking active user drag`() {
        val anchorView = allocateStub(FakePressView::class.java)
        val geometry = TestViewportGeometry(displayHeightPx = 2400).apply {
            laidOutByView[anchorView] = true
            screenTopByView[anchorView] = 960
        }
        val abi = requireNotNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = javaClass.classLoader!!,
                names = fakeAbiNames(FakeAnchorCoroutine923::class.java),
                candidateOwners = listOf(FakeContainer923::class.java.name),
                viewReader = { anchorView }
            )
        )
        val sessionsMap = WeakHashMap<Any, CommentComposeSubPageAnimBridge.DrawerSession>()
        val activeList = mutableListOf<WeakReference<CommentComposeSubPageAnimBridge.DrawerSession>>()
        val driver = FakeMotionDriver()
        val offsetState = FakeRuntime.FloatStateImpl(0f)
        val targetState = FakeRuntime.ObjectStateImpl(null)
        val drawer = FakeDismissState923(null, offsetState, FakeRuntime.IntStateImpl(1400), targetState)

        CommentComposeSubPageAnimBridge.prepareEnterAnimation(
            abi, drawer, FakeComposer(), sessionsMap, null, activeList,
            { true }, { 1400f }, driver, { true }, { true }, geometry, { true }
        )
        driver.pendingMeasures.single().triggerReadyWithMeasured()
        driver.animations.single().finish()
        assertEquals(CommentComposeSubPageAnimBridge.SessionPhase.OPEN, sessionsMap[drawer]?.phase)

        // 1. 首次后置 reparent 落入 OPEN（无手势、offset==0）：一次性短弹簧吸收 132px -> 0f。
        geometry.screenTopByView[anchorView] = 828
        assertTrue(
            CommentComposeSubPageAnimBridge.notifyLateOverlayReparent(
                abi = abi,
                anchorView = anchorView,
                deltaPx = 132,
                expectedOverlayTopPx = 828,
                activeList = activeList,
                animationEnabledProvider = { true },
                motionDriver = driver,
                viewInteractiveCheck = { true },
                mainThreadCheck = { true },
                geometry = geometry,
                viewAttachedCheck = { true }
            )
        )
        assertEquals(2, driver.animations.size)
        assertEquals(132f, driver.animations.last().fromOffset, 0.001f)
        assertEquals(0f, driver.animations.last().toOffset, 0.001f)
        driver.animations.last().finish()
        assertEquals(0f, offsetState.getFloatValue(), 0.001f)

        // 2. 同一会话第二次 reparent 通知不再重复触发。
        assertFalse(
            CommentComposeSubPageAnimBridge.notifyLateOverlayReparent(
                abi = abi,
                anchorView = anchorView,
                deltaPx = 132,
                expectedOverlayTopPx = 828,
                activeList = activeList,
                animationEnabledProvider = { true },
                motionDriver = driver,
                viewInteractiveCheck = { true },
                mainThreadCheck = { true },
                geometry = geometry,
                viewAttachedCheck = { true }
            )
        )

        // 3. 新会话用户已开始下拉拖拽（offset = 64f > slop）：绝不劫持手势。
        val dragOffset = FakeRuntime.FloatStateImpl(0f)
        val dragDrawer = FakeDismissState923(null, dragOffset, FakeRuntime.IntStateImpl(1400), FakeRuntime.ObjectStateImpl(null))
        CommentComposeSubPageAnimBridge.prepareEnterAnimation(
            abi, dragDrawer, FakeComposer(), sessionsMap, null, activeList,
            { true }, { 1400f }, driver, { true }, { true }, geometry, { true }
        )
        driver.pendingMeasures.last().triggerReadyWithMeasured()
        driver.animations.last().finish()
        dragOffset.setFloatValue(64f)
        assertFalse(
            CommentComposeSubPageAnimBridge.notifyLateOverlayReparent(
                abi = abi,
                anchorView = anchorView,
                deltaPx = 132,
                expectedOverlayTopPx = 828,
                activeList = activeList,
                animationEnabledProvider = { true },
                motionDriver = driver,
                viewInteractiveCheck = { true },
                mainThreadCheck = { true },
                geometry = geometry,
                viewAttachedCheck = { true }
            )
        )
        assertEquals(64f, dragOffset.getFloatValue(), 0.001f)
    }

    @Test
    fun `A4 provisional offscreen offset hides header above stale height and all abnormal exits fail-open to zero`() {
        // 1. 首帧藏屏外高度不小于 displayHeight，防止 reparent 前旧高度 H_normal 露出抽屉顶栏。
        assertEquals(
            2400f,
            CommentComposeSubPageAnimBridge.resolveProvisionalOffscreenOffsetPx(0, 1400f, 2400)!!,
            0.001f
        )
        assertEquals(
            2400f,
            CommentComposeSubPageAnimBridge.resolveProvisionalOffscreenOffsetPx(1400, 1400f, 2400)!!,
            0.001f
        )
        assertEquals(
            2600f,
            CommentComposeSubPageAnimBridge.resolveProvisionalOffscreenOffsetPx(2600, 1400f, 2400)!!,
            0.001f
        )

        val anchorView = allocateStub(FakePressView::class.java)
        val geometry = TestViewportGeometry(displayHeightPx = 2400).apply {
            laidOutByView[anchorView] = true
            screenTopByView[anchorView] = 960
        }
        val abi = requireNotNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = javaClass.classLoader!!,
                names = fakeAbiNames(FakeAnchorCoroutine923::class.java),
                candidateOwners = listOf(FakeContainer923::class.java.name),
                viewReader = { anchorView }
            )
        )
        val sessionsMap = WeakHashMap<Any, CommentComposeSubPageAnimBridge.DrawerSession>()
        val activeList = mutableListOf<WeakReference<CommentComposeSubPageAnimBridge.DrawerSession>>()
        val driver = FakeMotionDriver()

        // 2. pendingMeasure onAbort -> 归零 0f。
        val abortOffset = FakeRuntime.FloatStateImpl(0f)
        val abortDrawer = FakeDismissState923(null, abortOffset, FakeRuntime.IntStateImpl(0), FakeRuntime.ObjectStateImpl(null))
        assertTrue(
            CommentComposeSubPageAnimBridge.prepareEnterAnimation(
                abi, abortDrawer, FakeComposer(), sessionsMap, null, activeList,
                { true }, { 1400f }, driver, { true }, { true }, geometry, { true }
            )
        )
        assertEquals("等待测量期抽屉须完整藏在屏底外", 2400f, abortOffset.getFloatValue(), 0.001f)
        driver.pendingMeasures.last().onAbort()
        assertEquals("abortPendingEnter 必须 fail-open 归零防隐身抽屉", 0f, abortOffset.getFloatValue(), 0.001f)

        // 3. animateOffset 抛异常 -> 归零 0f。
        val failOffset = FakeRuntime.FloatStateImpl(0f)
        val failDrawer = FakeDismissState923(null, failOffset, FakeRuntime.IntStateImpl(1400), FakeRuntime.ObjectStateImpl(null))
        assertTrue(
            CommentComposeSubPageAnimBridge.prepareEnterAnimation(
                abi, failDrawer, FakeComposer(), sessionsMap, null, activeList,
                { true }, { 1400f }, driver, { true }, { true }, geometry, { true }
            )
        )
        driver.failNextAnimate = true
        driver.pendingMeasures.last().triggerReadyWithMeasured()
        assertEquals("animateOffset 异常必须 fail-open 归零", 0f, failOffset.getFloatValue(), 0.001f)

        // 4. 同槽驱逐（新抽屉替换仍在 PENDING_ENTER 的旧抽屉）-> 被驱逐旧抽屉须归零 0f。
        val staleOffset = FakeRuntime.FloatStateImpl(0f)
        val staleDrawer = FakeDismissState923(null, staleOffset, FakeRuntime.IntStateImpl(0), FakeRuntime.ObjectStateImpl(null))
        assertTrue(
            CommentComposeSubPageAnimBridge.prepareEnterAnimation(
                abi, staleDrawer, FakeComposer(), sessionsMap, FakeDetailDismissLambda(), activeList,
                { true }, { 1400f }, driver, { true }, { true }, geometry, { true }
            )
        )
        assertEquals(2400f, staleOffset.getFloatValue(), 0.001f)
        val freshOffset = FakeRuntime.FloatStateImpl(0f)
        val freshDrawer = FakeDismissState923(null, freshOffset, FakeRuntime.IntStateImpl(1400), FakeRuntime.ObjectStateImpl(null))
        assertTrue(
            CommentComposeSubPageAnimBridge.prepareEnterAnimation(
                abi, freshDrawer, FakeComposer(), sessionsMap, FakeDetailDismissLambda(), activeList,
                { true }, { 1400f }, driver, { true }, { true }, geometry, { true }
            )
        )
        assertEquals("被同槽驱逐的旧 PENDING_ENTER 会话须归零", 0f, staleOffset.getFloatValue(), 0.001f)
    }

    @Test
    fun `A5 runSpringMotionLoop posts frame before flush on every frame, clamps jank dt before scale, and honors wall cap`() {
        // 1. 刷新率、dt 夹紧与 scale 先后顺序、墙钟硬上限。
        assertEquals(1f / 120f, CommentComposeSubPageAnimBridge.computeVsyncPeriodSeconds(120f), 0.0001f)
        assertEquals(1f / 60f, CommentComposeSubPageAnimBridge.computeVsyncPeriodSeconds(0f), 0.0001f)
        assertEquals(1f / 240f, CommentComposeSubPageAnimBridge.computeVsyncPeriodSeconds(480f), 0.0001f)
        assertEquals(1f / 30f, CommentComposeSubPageAnimBridge.computeVsyncPeriodSeconds(15f), 0.0001f)

        assertEquals(
            CommentComposeSubPageAnimBridge.MAX_FRAME_STEP_SEC,
            CommentComposeSubPageAnimBridge.computeNextSpringStepSeconds(0.150f, 1.0f),
            0.0001f
        )
        assertEquals(
            CommentComposeSubPageAnimBridge.MAX_FRAME_STEP_SEC / 0.5f,
            CommentComposeSubPageAnimBridge.computeNextSpringStepSeconds(0.150f, 0.5f),
            0.0001f
        )
        assertEquals(
            CommentComposeSubPageAnimBridge.MAX_FRAME_STEP_SEC / 2.0f,
            CommentComposeSubPageAnimBridge.computeNextSpringStepSeconds(0.150f, 2.0f),
            0.0001f
        )
        assertEquals(1500L, CommentComposeSubPageAnimBridge.computeWallSafetyCapMs(520L, 1.0f))
        assertEquals(2600L, CommentComposeSubPageAnimBridge.computeWallSafetyCapMs(520L, 2.0f))

        // 2. 全帧 V_0..V_N 先 POST_FRAME 再 ON_UPDATE（彻底消灭 Choreographer FIFO 倒挂）且 150ms 卡顿不瞬砸 0f。
        val scheduler = RecordingFrameScheduler()
        val offsets = mutableListOf<Float>()
        var endedNormally: Boolean? = null
        CommentComposeSubPageAnimBridge.runSpringMotionLoop(
            fromOffset = 1400f,
            toOffset = 0f,
            isEnter = true,
            initialVelocityPxPerSec = 0f,
            durationScale = 1.0f,
            refreshRateHz = 60f,
            frameScheduler = scheduler,
            onUpdate = { offsetPx, _ ->
                scheduler.events += "ON_UPDATE"
                offsets += offsetPx
                true
            },
            onEnd = { endedNormally = it }
        )
        // V_0：先 POST_FRAME 再 ON_UPDATE。
        assertEquals(listOf("POST_FRAME", "ON_UPDATE"), scheduler.events)
        // V_1（16ms）
        scheduler.dispatchNextFrame(16_666_667L)
        assertEquals(listOf("POST_FRAME", "ON_UPDATE", "POST_FRAME", "ON_UPDATE"), scheduler.events)
        // V_2 模拟 150ms 曝光循环主线程卡顿：应被夹至 34ms，绝不单帧砸到 0f。
        scheduler.dispatchNextFrame(150_000_000L)
        assertTrue("150ms 卡顿后位移应平滑未瞬砸 0f，实际=${offsets.last()}", offsets.last() > 100f)
        assertNull(endedNormally)
        // V_2 依然严格保持 POST_FRAME 在 ON_UPDATE 之前。
        assertEquals(
            listOf("POST_FRAME", "ON_UPDATE", "POST_FRAME", "ON_UPDATE", "POST_FRAME", "ON_UPDATE"),
            scheduler.events
        )

        // 3. 墙钟超过硬上限（1500ms）：即使只经过少量低帧率帧也必须落位 0f 并正常结束。
        scheduler.dispatchNextFrame(2_000_000_000L)
        assertEquals(true, endedNormally)
        assertEquals(0f, offsets.last(), 0.001f)
        assertFalse(scheduler.hasPendingFrame)

        // 4. onUpdate 返回 false（手势接管）时必须立刻取消已预排的下一帧回调。
        val cancelScheduler = RecordingFrameScheduler()
        var cancelEnd: Boolean? = null
        var stepCount = 0
        CommentComposeSubPageAnimBridge.runSpringMotionLoop(
            fromOffset = 1400f,
            toOffset = 0f,
            isEnter = true,
            initialVelocityPxPerSec = 0f,
            durationScale = 1.0f,
            refreshRateHz = 60f,
            frameScheduler = cancelScheduler,
            onUpdate = { _, _ ->
                stepCount++
                stepCount < 2
            },
            onEnd = { cancelEnd = it }
        )
        cancelScheduler.dispatchNextFrame(16_666_667L)
        assertEquals(false, cancelEnd)
        assertFalse("手势接管后不得遗留待执行帧回调", cancelScheduler.hasPendingFrame)
        assertTrue(cancelScheduler.cancelledCount >= 1)
    }

    @Test
    fun `A6 enter 1-hop detach guard survives transient reparent, cleans up on true detach, and falls back when backgrounded`() {
        val anchorView = allocateStub(FakePressView::class.java)
        val geometry = TestViewportGeometry(displayHeightPx = 2400).apply {
            laidOutByView[anchorView] = true
            screenTopByView[anchorView] = 960
        }
        val abi = requireNotNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = javaClass.classLoader!!,
                names = fakeAbiNames(FakeAnchorCoroutine923::class.java),
                candidateOwners = listOf(FakeContainer923::class.java.name),
                viewReader = { anchorView }
            )
        )
        val sessionsMap = WeakHashMap<Any, CommentComposeSubPageAnimBridge.DrawerSession>()
        val activeList = mutableListOf<WeakReference<CommentComposeSubPageAnimBridge.DrawerSession>>()
        val driver = FakeMotionDriver()
        val offsetState = FakeRuntime.FloatStateImpl(0f)
        val drawer = FakeDismissState923(null, offsetState, FakeRuntime.IntStateImpl(1400), FakeRuntime.ObjectStateImpl(null))
        var attached = true
        var interactive = true

        CommentComposeSubPageAnimBridge.prepareEnterAnimation(
            abi, drawer, FakeComposer(), sessionsMap, null, activeList,
            { true }, { 1400f }, driver, { interactive }, { true }, geometry, { attached }
        )
        driver.pendingMeasures.single().triggerReadyWithMeasured()
        val enterAnim = driver.animations.single()
        val syncRecord = driver.enterSyncs.single()
        assertTrue(enterAnim.step(800f, -2000f))

        // 1. 瞬态重挂载离窗（attached=false, interactive=false）：不硬置 0f，继续保活并请求 1-hop 复核。
        attached = false
        interactive = false
        assertTrue("瞬态 detach 不得立刻截断进场动画", enterAnim.step(740f, -1900f))
        assertEquals(1, syncRecord.detachVerifyRequests)
        assertEquals("瞬态 detach 期间不得硬写 0f", 800f, offsetState.getFloatValue(), 0.001f)

        // 同步重挂载完成恢复 attached=true：继续流畅滑行。
        attached = true
        interactive = true
        assertTrue(enterAnim.step(600f, -1800f))
        assertEquals(600f, offsetState.getFloatValue(), 0.001f)

        // 2. 1-hop 确认真离窗：取消动画、释放 sync 监听、归零 0f 并标记 DISMISSED。
        attached = false
        interactive = false
        syncRecord.onConfirmedDetach()
        assertTrue(enterAnim.cancelled)
        assertTrue(syncRecord.disposed)
        assertEquals(0f, offsetState.getFloatValue(), 0.001f)
        assertEquals(CommentComposeSubPageAnimBridge.SessionPhase.DISMISSED, sessionsMap[drawer]?.phase)

        // 3. 仍在窗口但不可交互（退后台：attached=true, interactive=false）-> 立即落 0f 转 OPEN。
        val bgOffset = FakeRuntime.FloatStateImpl(0f)
        val bgDrawer = FakeDismissState923(null, bgOffset, FakeRuntime.IntStateImpl(1400), FakeRuntime.ObjectStateImpl(null))
        attached = true
        interactive = true
        CommentComposeSubPageAnimBridge.prepareEnterAnimation(
            abi, bgDrawer, FakeComposer(), sessionsMap, null, activeList,
            { true }, { 1400f }, driver, { interactive }, { true }, geometry, { attached }
        )
        driver.pendingMeasures.last().triggerReadyWithMeasured()
        val bgAnim = driver.animations.last()
        assertTrue(bgAnim.step(900f, -1500f))
        interactive = false
        assertFalse(bgAnim.step(850f, -1400f))
        assertEquals(0f, bgOffset.getFloatValue(), 0.001f)
        assertEquals(CommentComposeSubPageAnimBridge.SessionPhase.OPEN, sessionsMap[bgDrawer]?.phase)
    }

    @Test
    fun `A7 viewportCompensationTracker uses inclusive LCA on tablet landscape without piercing window root or poisoning baseline`() {
        val anchorView = allocateStub(FakePressView::class.java)
        val composeView = allocateStub(FakePressView::class.java)
        val normalParent = allocateStub(FakePressView::class.java)
        val viewPager = allocateStub(FakePressView::class.java)
        val overlayLcaContainer = allocateStub(FakePressView::class.java)
        val tss2Wrapper = allocateStub(FakePressView::class.java)
        val contentRoot = allocateStub(FakePressView::class.java)
        val decorView = allocateStub(FakePressView::class.java)

        val abi = requireNotNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = javaClass.classLoader!!,
                names = fakeFullViewportAbiNames(FakeAnchorCoroutine923::class.java),
                candidateOwners = listOf(FakeContainer923::class.java.name),
                viewReader = { anchorView }
            )
        )
        val geometry = TestViewportGeometry(displayHeightPx = 2400).apply {
            windowRoots += setOf(contentRoot, decorView)
            ancestorsByView[anchorView] = listOf(composeView, normalParent, viewPager, overlayLcaContainer, contentRoot, decorView)
            listOf(anchorView, composeView, normalParent, viewPager, overlayLcaContainer, contentRoot, decorView).forEach {
                laidOutByView[it] = true
            }
            screenTopByView[anchorView] = 942
            screenTopByView[composeView] = 942
            screenTopByView[normalParent] = 942
            screenTopByView[viewPager] = 942
            screenTopByView[overlayLcaContainer] = 810
            screenTopByView[contentRoot] = 0
            screenTopByView[decorView] = 0
        }
        val trackers = WeakHashMap<View, CommentComposeSubPageAnimBridge.ViewportCompensationTracker>()
        val proxy = CommentComposeSubPageAnimBridge.wrapViewportWindowInsetsIfNeeded(
            abi = abi,
            anchorView = anchorView,
            originalInsets = FakeWindowInsetsImpl(0, 10, 0, 20),
            trackersMap = trackers,
            geometry = geometry,
            attachListeners = false
        ) as FakeWindowInsets
        val tracker = requireNotNull(trackers[anchorView])
        val originalNormalCount = tracker.normalAncestors.size

        // 1. 平板/横屏/播单拓扑：overlayLcaContainer 本身即 LCA，闭区间须命中并立刻补偿 132px + 触发回调。
        CommentComposeSubPageAnimBridge.onViewportDetached(tracker, anchorView, geometry)
        geometry.ancestorsByView[anchorView] = listOf(composeView, tss2Wrapper, overlayLcaContainer, contentRoot, decorView)
        geometry.laidOutByView[anchorView] = false
        geometry.laidOutByView[composeView] = false
        geometry.laidOutByView[tss2Wrapper] = false
        val reparentEvents = mutableListOf<Pair<Int, Int>>()
        CommentComposeSubPageAnimBridge.onViewportAttached(abi, tracker, anchorView, geometry) { delta, top ->
            reparentEvents += delta to top
        }
        assertTrue(tracker.reparented)
        assertEquals(10 + 132, proxy.getTop(Any()))
        assertEquals(listOf(132 to 810), reparentEvents)

        // 2. 若 LCA 也尚未 layout：绝不穿透至 top=0 的 contentRoot/decorView 过补，且祖先已分叉时绝不覆写 normalAncestors。
        val tracker2 = CommentComposeSubPageAnimBridge.ViewportCompensationTracker(FakeRuntime.IntStateImpl(0))
        geometry.ancestorsByView[anchorView] = listOf(composeView, normalParent, viewPager, overlayLcaContainer, contentRoot, decorView)
        geometry.laidOutByView[anchorView] = true
        geometry.laidOutByView[overlayLcaContainer] = true
        geometry.screenTopByView[anchorView] = 942
        CommentComposeSubPageAnimBridge.onViewportLayoutChanged(abi, tracker2, anchorView, geometry)
        assertEquals(originalNormalCount, tracker2.normalAncestors.size)
        CommentComposeSubPageAnimBridge.onViewportDetached(tracker2, anchorView, geometry)

        geometry.ancestorsByView[anchorView] = listOf(composeView, tss2Wrapper, overlayLcaContainer, contentRoot, decorView)
        geometry.laidOutByView[anchorView] = false
        geometry.laidOutByView[composeView] = false
        geometry.laidOutByView[tss2Wrapper] = false
        geometry.laidOutByView[overlayLcaContainer] = false
        CommentComposeSubPageAnimBridge.onViewportAttached(abi, tracker2, anchorView, geometry)
        assertEquals("未 layout 叠层绝不能穿透窗口根容器产生过补", 0, tracker2.lastWrittenCompPx)
        assertEquals("分叉后绝不能覆写 normalAncestors 基线", originalNormalCount, tracker2.normalAncestors.size)

        // layout 完成后即使之前 reparented=false，检测到已分叉仍能精准补算 132px 而不污染基线。
        geometry.laidOutByView[anchorView] = true
        geometry.laidOutByView[overlayLcaContainer] = true
        geometry.screenTopByView[anchorView] = 810
        CommentComposeSubPageAnimBridge.onViewportLayoutChanged(abi, tracker2, anchorView, geometry)
        assertTrue(tracker2.reparented)
        assertEquals(132, tracker2.lastWrittenCompPx)
        assertEquals(originalNormalCount, tracker2.normalAncestors.size)
    }

    @Test
    fun `A8 rapid open close reopen and mid-enter reversal keep clean session isolation`() {
        val anchorView = allocateStub(FakePressView::class.java)
        val geometry = TestViewportGeometry(displayHeightPx = 2400).apply {
            laidOutByView[anchorView] = true
            screenTopByView[anchorView] = 960
        }
        val abi = requireNotNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = javaClass.classLoader!!,
                names = fakeAbiNames(FakeAnchorCoroutine923::class.java),
                candidateOwners = listOf(FakeContainer923::class.java.name),
                viewReader = { anchorView }
            )
        )
        val sessionsMap = WeakHashMap<Any, CommentComposeSubPageAnimBridge.DrawerSession>()
        val activeList = mutableListOf<WeakReference<CommentComposeSubPageAnimBridge.DrawerSession>>()
        val driver = FakeMotionDriver()
        val store = FakeSectionStore()

        // 第 1 次极速打开未及测量就被第 2 次打开顶掉 -> 第 1 次归零，第 2 次正常起跑。
        val o1 = FakeRuntime.FloatStateImpl(0f)
        val d1 = FakeDismissState923(null, o1, FakeRuntime.IntStateImpl(0), FakeRuntime.ObjectStateImpl(null))
        CommentComposeSubPageAnimBridge.prepareEnterAnimation(
            abi, d1, FakeComposer(), sessionsMap, FakeDetailDismissLambda(), activeList,
            { true }, { 1400f }, driver, { true }, { true }, geometry, { true }
        )
        val o2 = FakeRuntime.FloatStateImpl(0f)
        val d2 = FakeDismissState923(null, o2, FakeRuntime.IntStateImpl(1400), FakeRuntime.ObjectStateImpl(null))
        CommentComposeSubPageAnimBridge.prepareEnterAnimation(
            abi, d2, FakeComposer(), sessionsMap, FakeDetailDismissLambda(), activeList,
            { true }, { 1400f }, driver, { true }, { true }, geometry, { true }
        )
        assertEquals(0f, o1.getFloatValue(), 0.001f)
        driver.pendingMeasures.last().triggerReadyWithMeasured()
        val anim2 = driver.animations.last()
        anim2.step(640f, velocityPxPerSec = -3000f)

        // 中途反向关闭 -> C1 速度衔接并收尾提交关闭，再立刻第 3 次打开互不串扰。
        val closeAction = FakeCloseDetailAction()
        assertTrue(
            CommentComposeSubPageAnimBridge.interceptSectionClose(
                abi, store, closeAction, CommentComposeSubPageAnimBridge.CLOSE_KIND_DETAIL,
                activeList, { true }, { 1400f }, driver, { true }, { true }
            )
        )
        assertTrue(anim2.cancelled)
        val reverseAnim = driver.animations.last()
        assertEquals(640f, reverseAnim.fromOffset, 0.001f)
        assertTrue(reverseAnim.initialVelocityPxPerSec < 0f)
        reverseAnim.finish()
        assertEquals(1, store.dispatched.size)

        val o3 = FakeRuntime.FloatStateImpl(0f)
        val d3 = FakeDismissState923(null, o3, FakeRuntime.IntStateImpl(1400), FakeRuntime.ObjectStateImpl(null))
        assertTrue(
            CommentComposeSubPageAnimBridge.prepareEnterAnimation(
                abi, d3, FakeComposer(), sessionsMap, FakeDetailDismissLambda(), activeList,
                { true }, { 1400f }, driver, { true }, { true }, geometry, { true }
            )
        )
        driver.pendingMeasures.last().triggerReadyWithMeasured()
        driver.animations.last().finish()
        assertEquals(0f, o3.getFloatValue(), 0.001f)
        assertEquals(CommentComposeSubPageAnimBridge.SessionPhase.OPEN, sessionsMap[d3]?.phase)
    }

    @Test
    fun `B1 anchor pre-align locates detail target inside withoutReadObservation ignoring decoy DecoratedCard long field`() {
        FakeSnapshotWithReadGuard.reset()
        val dummyView = allocateStub(FakePressView::class.java)
        val abi = requireNotNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = javaClass.classLoader!!,
                names = fakeAnchorAbiNames(),
                candidateOwners = listOf(FakeContainer923::class.java.name),
                viewReader = { dummyView },
                candidateAnchorCoroutines = listOf(FakeCommentListPaneCoroutine923::class.java.name)
            )
        )
        val anchorAbi = requireNotNull(abi.anchorPreAlignAbi)

        val cards = listOf(
            // 干扰：card[0].e == 555L，但真实 CardModel ID 为 100L！绝不能误中 index 0。
            FakeDecoratedCard(FakeCardModelImpl(FakeCardType.ROOT, 100L), e = 555L),
            FakeDecoratedCard(FakeCardModelImpl(FakeCardType.HEADER, -100L), e = 555L),
            // 目标：card[2] 真实 CardModel ID 为 555L，e 为干扰值 111L。
            FakeDecoratedCard(FakeCardModelImpl(FakeCardType.SUB_REPLY, 555L), e = 111L)
        )
        val listState = FakeAnchorLazyListState(requireWithoutReadObservation = true)
        val hasLocated = FakeBooleanMutableState(false, requireWithoutReadObservation = true)
        val coroutine = FakeCommentListPaneCoroutine923(
            `$anchorCardIdValue` = 555L,
            `$hasLocatedAnchor$delegate` = hasLocated,
            `$listState` = listState,
            `$store` = FakePageStore(FakePageInfo(FakePageType.DETAIL)),
            `$pageState` = FakeDetailPageState(cards),
            continuation = null
        )
        val preAlignedMap = WeakHashMap<Any, Long>()

        assertTrue(
            CommentComposeSubPageAnimBridge.preAlignDetailAnchorIfNeeded(
                abi = anchorAbi,
                coroutineInstance = coroutine,
                continuationArg = null,
                preAlignedMap = preAlignedMap,
                mainThreadCheck = { true }
            )
        )
        assertEquals("须经 Snapshot.withoutReadObservation 包裹防 RecomposeScope 污染", 1, FakeSnapshotWithReadGuard.withoutReadCount)
        assertFalse("退出 withoutReadObservation 后标志须恢复", FakeSnapshotWithReadGuard.inWithoutRead)
        assertEquals(listOf(2 to 0), listState.requestedScrolls)
        assertEquals(555L, preAlignedMap[listState])

        // 同步验证 install() 通过 HookRegistrar.constructor 注册了 ANCHOR_PRE_ALIGN_HOOK_ID。
        CommentComposeSubPageAnimBridge.clearRuntimeStateForTest()
        try {
            val registrar = CapturingExactRegistrar()
            val installResult = CommentComposeSubPageAnimBridge.install(
                environment = testEnv(registrar = registrar),
                abi = abi
            )
            assertTrue(installResult is FeatureInstallResult.Installed)
            val ctorHook = registrar.exactHooks.firstOrNull { it.id == CommentComposeSubPageAnimBridge.ANCHOR_PRE_ALIGN_HOOK_ID }
            assertNotNull("应通过 constructor 注册 B2-Pre 锚点预定位挂钩", ctorHook)
        } finally {
            CommentComposeSubPageAnimBridge.clearRuntimeStateForTest()
        }
    }

    @Test
    fun `B2 anchor pre-align skips empty skeleton without poisoning dedup map, skips missing anchor and index zero`() {
        FakeSnapshotWithReadGuard.reset()
        val dummyView = allocateStub(FakePressView::class.java)
        val anchorAbi = requireNotNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = javaClass.classLoader!!,
                names = fakeAnchorAbiNames(),
                candidateOwners = listOf(FakeContainer923::class.java.name),
                viewReader = { dummyView },
                candidateAnchorCoroutines = listOf(FakeCommentListPaneCoroutine923::class.java.name)
            )?.anchorPreAlignAbi
        )
        val listState = FakeAnchorLazyListState(requireWithoutReadObservation = true)
        val hasLocated = FakeBooleanMutableState(false, requireWithoutReadObservation = true)
        val store = FakePageStore(FakePageInfo(FakePageType.DETAIL))
        val preAlignedMap = WeakHashMap<Any, Long>()

        // 1. 骨架空态：跳过且严禁写入去重表。
        val emptyCoro = FakeCommentListPaneCoroutine923(555L, hasLocated, listState, store, FakeDetailPageState(emptyList()), null)
        assertFalse(CommentComposeSubPageAnimBridge.preAlignDetailAnchorIfNeeded(anchorAbi, emptyCoro, null, preAlignedMap) { true })
        assertTrue("骨架空态不得污染去重表", preAlignedMap.isEmpty())
        assertEquals("空列表须在进 withoutReadObservation 前短路", 0, FakeSnapshotWithReadGuard.withoutReadCount)

        // 2. 目标被删（index == -1）：静默跳过不抛错。
        val missingCards = listOf(
            FakeDecoratedCard(FakeCardModelImpl(FakeCardType.ROOT, 100L)),
            FakeDecoratedCard(FakeCardModelImpl(FakeCardType.SUB_REPLY, 200L))
        )
        val missingCoro = FakeCommentListPaneCoroutine923(999L, hasLocated, listState, store, FakeDetailPageState(missingCards), null)
        assertFalse(CommentComposeSubPageAnimBridge.preAlignDetailAnchorIfNeeded(anchorAbi, missingCoro, null, preAlignedMap) { true })
        assertTrue(listState.requestedScrolls.isEmpty())

        // 3. 目标就在 index == 0：无需滚动。
        val zeroCoro = FakeCommentListPaneCoroutine923(100L, hasLocated, listState, store, FakeDetailPageState(missingCards), null)
        assertFalse(CommentComposeSubPageAnimBridge.preAlignDetailAnchorIfNeeded(anchorAbi, zeroCoro, null, preAlignedMap) { true })
        assertTrue(listState.requestedScrolls.isEmpty())

        // 4. 随后真实数据到达（index == 2）：成功对齐。
        val loadedCards = listOf(
            FakeDecoratedCard(FakeCardModelImpl(FakeCardType.ROOT, 100L)),
            FakeDecoratedCard(FakeCardModelImpl(FakeCardType.HEADER, -100L)),
            FakeDecoratedCard(FakeCardModelImpl(FakeCardType.SUB_REPLY, 555L))
        )
        val loadedCoro = FakeCommentListPaneCoroutine923(555L, hasLocated, listState, store, FakeDetailPageState(loadedCards), null)
        assertTrue(CommentComposeSubPageAnimBridge.preAlignDetailAnchorIfNeeded(anchorAbi, loadedCoro, null, preAlignedMap) { true })
        assertEquals(listOf(2 to 0), listState.requestedScrolls)
    }

    @Test
    fun `B3 anchor pre-align handles both slow 2s network arrival and 0ms cached first frame without blocking drawer enter`() {
        FakeSnapshotWithReadGuard.reset()
        val anchorView = allocateStub(FakePressView::class.java)
        val geometry = TestViewportGeometry(displayHeightPx = 2400).apply {
            laidOutByView[anchorView] = true
            screenTopByView[anchorView] = 960
        }
        val abi = requireNotNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = javaClass.classLoader!!,
                names = fakeAnchorAbiNames(),
                candidateOwners = listOf(FakeContainer923::class.java.name),
                viewReader = { anchorView },
                candidateAnchorCoroutines = listOf(FakeCommentListPaneCoroutine923::class.java.name)
            )
        )
        val anchorAbi = requireNotNull(abi.anchorPreAlignAbi)
        val sessionsMap = WeakHashMap<Any, CommentComposeSubPageAnimBridge.DrawerSession>()
        val activeList = mutableListOf<WeakReference<CommentComposeSubPageAnimBridge.DrawerSession>>()
        val driver = FakeMotionDriver()
        val store = FakePageStore(FakePageInfo(FakePageType.DETAIL))
        val loadedCards = listOf(
            FakeDecoratedCard(FakeCardModelImpl(FakeCardType.ROOT, 100L)),
            FakeDecoratedCard(FakeCardModelImpl(FakeCardType.HEADER, -100L)),
            FakeDecoratedCard(FakeCardModelImpl(FakeCardType.SUB_REPLY, 200L)),
            FakeDecoratedCard(FakeCardModelImpl(FakeCardType.SUB_REPLY, 300L)),
            FakeDecoratedCard(FakeCardModelImpl(FakeCardType.SUB_REPLY, 400L))
        )

        // 场景 1：慢网（2 秒后到达）—— 抽屉先独立完成进场（绝不阻塞等网络），数据到达首帧即直达 index=4。
        val slowOffset = FakeRuntime.FloatStateImpl(0f)
        val slowDrawer = FakeDismissState923(null, slowOffset, FakeRuntime.IntStateImpl(1400), FakeRuntime.ObjectStateImpl(null))
        val slowList = FakeAnchorLazyListState(requireWithoutReadObservation = true)
        val slowMap = WeakHashMap<Any, Long>()
        assertTrue(
            CommentComposeSubPageAnimBridge.prepareEnterAnimation(
                abi, slowDrawer, FakeComposer(), sessionsMap, null, activeList,
                { true }, { 1400f }, driver, { true }, { true }, geometry, { true }
            )
        )
        val skeletonCoro = FakeCommentListPaneCoroutine923(400L, FakeBooleanMutableState(false), slowList, store, FakeDetailPageState(emptyList()), null)
        assertFalse(CommentComposeSubPageAnimBridge.preAlignDetailAnchorIfNeeded(anchorAbi, skeletonCoro, null, slowMap) { true })
        driver.pendingMeasures.last().triggerReadyWithMeasured()
        driver.animations.last().finish()
        assertEquals(0f, slowOffset.getFloatValue(), 0.001f)
        // 2 秒后网络到达：直接定位到 index=4。
        val arrivedCoro = FakeCommentListPaneCoroutine923(400L, FakeBooleanMutableState(false, true), slowList, store, FakeDetailPageState(loadedCards), null)
        assertTrue(CommentComposeSubPageAnimBridge.preAlignDetailAnchorIfNeeded(anchorAbi, arrivedCoro, null, slowMap) { true })
        assertEquals(listOf(4 to 0), slowList.requestedScrolls)

        // 场景 2：0ms 缓存命中 —— 抽屉在 PENDING_ENTER 期即预对齐至 index=4，滑出即见目标回复。
        val fastOffset = FakeRuntime.FloatStateImpl(0f)
        val fastDrawer = FakeDismissState923(null, fastOffset, FakeRuntime.IntStateImpl(1400), FakeRuntime.ObjectStateImpl(null))
        val fastList = FakeAnchorLazyListState(requireWithoutReadObservation = true)
        val fastMap = WeakHashMap<Any, Long>()
        assertTrue(
            CommentComposeSubPageAnimBridge.prepareEnterAnimation(
                abi, fastDrawer, FakeComposer(), sessionsMap, null, activeList,
                { true }, { 1400f }, driver, { true }, { true }, geometry, { true }
            )
        )
        val cachedCoro = FakeCommentListPaneCoroutine923(400L, FakeBooleanMutableState(false, true), fastList, store, FakeDetailPageState(loadedCards), null)
        assertTrue(CommentComposeSubPageAnimBridge.preAlignDetailAnchorIfNeeded(anchorAbi, cachedCoro, null, fastMap) { true })
        assertEquals(listOf(4 to 0), fastList.requestedScrolls)
        driver.pendingMeasures.last().triggerReadyWithMeasured()
        driver.animations.last().finish()
        assertEquals(0f, fastOffset.getFloatValue(), 0.001f)
    }

    @Test
    fun `B4 anchor pre-align deduplicates short-list pullback and yields to create continuation, located, or user scroll`() {
        FakeSnapshotWithReadGuard.reset()
        val dummyView = allocateStub(FakePressView::class.java)
        val anchorAbi = requireNotNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = javaClass.classLoader!!,
                names = fakeAnchorAbiNames(),
                candidateOwners = listOf(FakeContainer923::class.java.name),
                viewReader = { dummyView },
                candidateAnchorCoroutines = listOf(FakeCommentListPaneCoroutine923::class.java.name)
            )?.anchorPreAlignAbi
        )
        val store = FakePageStore(FakePageInfo(FakePageType.DETAIL))
        val cards = listOf(
            FakeDecoratedCard(FakeCardModelImpl(FakeCardType.ROOT, 100L)),
            FakeDecoratedCard(FakeCardModelImpl(FakeCardType.HEADER, -100L)),
            FakeDecoratedCard(FakeCardModelImpl(FakeCardType.SUB_REPLY, 555L)),
            FakeDecoratedCard(FakeCardModelImpl(FakeCardType.SUB_REPLY, 777L))
        )

        // 1. 短列表底对齐回拉 firstVisibleItemIndex=0 后再次重组：WeakHashMap 去重绝不二次调用；切到新 anchor 则允许一次。
        val shortList = FakeAnchorLazyListState(requireWithoutReadObservation = true, shortListPullBackToZero = true)
        val preAlignedMap = WeakHashMap<Any, Long>()
        val hasLocated = FakeBooleanMutableState(false, requireWithoutReadObservation = true)
        val coro555 = FakeCommentListPaneCoroutine923(555L, hasLocated, shortList, store, FakeDetailPageState(cards), null)
        assertTrue(CommentComposeSubPageAnimBridge.preAlignDetailAnchorIfNeeded(anchorAbi, coro555, null, preAlignedMap) { true })
        assertEquals("模拟短列表被 Compose 拉回 0", 0, shortList.firstIndex)
        assertFalse(CommentComposeSubPageAnimBridge.preAlignDetailAnchorIfNeeded(anchorAbi, coro555, null, preAlignedMap) { true })
        assertEquals(listOf(2 to 0), shortList.requestedScrolls)

        val coro777 = FakeCommentListPaneCoroutine923(777L, hasLocated, shortList, store, FakeDetailPageState(cards), null)
        assertTrue(CommentComposeSubPageAnimBridge.preAlignDetailAnchorIfNeeded(anchorAbi, coro777, null, preAlignedMap) { true })
        assertEquals(listOf(2 to 0, 3 to 0), shortList.requestedScrolls)

        // 2. create() 构造传非空 continuation -> O(1) 前置短路不进 withoutReadObservation。
        val callsBeforeCreate = FakeSnapshotWithReadGuard.withoutReadCount
        val freshList = FakeAnchorLazyListState(requireWithoutReadObservation = true)
        val createCoro = FakeCommentListPaneCoroutine923(555L, hasLocated, freshList, store, FakeDetailPageState(cards), FakeContinuationImpl())
        assertFalse(CommentComposeSubPageAnimBridge.preAlignDetailAnchorIfNeeded(anchorAbi, createCoro, FakeContinuationImpl(), WeakHashMap()) { true })
        assertEquals(callsBeforeCreate, FakeSnapshotWithReadGuard.withoutReadCount)

        // 3. 已定位（hasLocatedAnchor=true）-> 跳过。
        val locatedCoro = FakeCommentListPaneCoroutine923(555L, FakeBooleanMutableState(true, true), freshList, store, FakeDetailPageState(cards), null)
        assertFalse(CommentComposeSubPageAnimBridge.preAlignDetailAnchorIfNeeded(anchorAbi, locatedCoro, null, WeakHashMap()) { true })

        // 4. 用户已手动滚动（index != 0 / offset != 0 / isScrollInProgress）-> 全部让权不抢滚。
        val scrolledIndex = FakeAnchorLazyListState(firstIndex = 1, requireWithoutReadObservation = true)
        assertFalse(
            CommentComposeSubPageAnimBridge.preAlignDetailAnchorIfNeeded(
                anchorAbi,
                FakeCommentListPaneCoroutine923(555L, hasLocated, scrolledIndex, store, FakeDetailPageState(cards), null),
                null,
                WeakHashMap()
            ) { true }
        )
        val scrolledOffset = FakeAnchorLazyListState(firstOffset = 24, requireWithoutReadObservation = true)
        assertFalse(
            CommentComposeSubPageAnimBridge.preAlignDetailAnchorIfNeeded(
                anchorAbi,
                FakeCommentListPaneCoroutine923(555L, hasLocated, scrolledOffset, store, FakeDetailPageState(cards), null),
                null,
                WeakHashMap()
            ) { true }
        )
        val inProgress = FakeAnchorLazyListState(scrolling = true, requireWithoutReadObservation = true)
        assertFalse(
            CommentComposeSubPageAnimBridge.preAlignDetailAnchorIfNeeded(
                anchorAbi,
                FakeCommentListPaneCoroutine923(555L, hasLocated, inProgress, store, FakeDetailPageState(cards), null),
                null,
                WeakHashMap()
            ) { true }
        )
    }

    @Test
    fun `B5 anchor pre-align strictly isolates LIST deep-links, DIALOG conversations, and null-anchor reply opens`() {
        FakeSnapshotWithReadGuard.reset()
        val dummyView = allocateStub(FakePressView::class.java)
        val anchorAbi = requireNotNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = javaClass.classLoader!!,
                names = fakeAnchorAbiNames(),
                candidateOwners = listOf(FakeContainer923::class.java.name),
                viewReader = { dummyView },
                candidateAnchorCoroutines = listOf(FakeCommentListPaneCoroutine923::class.java.name)
            )?.anchorPreAlignAbi
        )
        val cards = listOf(
            FakeDecoratedCard(FakeCardModelImpl(FakeCardType.ROOT, 100L)),
            FakeDecoratedCard(FakeCardModelImpl(FakeCardType.SUB_REPLY, 555L))
        )
        val hasLocated = FakeBooleanMutableState(false, requireWithoutReadObservation = true)
        val listState = FakeAnchorLazyListState(requireWithoutReadObservation = true)

        // 1. PageType.LIST（主评论页深链/通知）-> 前置短路不进 withoutReadObservation。
        val listCoro = FakeCommentListPaneCoroutine923(555L, hasLocated, listState, FakePageStore(FakePageInfo(FakePageType.LIST)), FakeDetailPageState(cards), null)
        assertFalse(CommentComposeSubPageAnimBridge.preAlignDetailAnchorIfNeeded(anchorAbi, listCoro, null, WeakHashMap()) { true })

        // 2. PageType.DIALOG（查看对话）-> 前置短路。
        val dialogCoro = FakeCommentListPaneCoroutine923(555L, hasLocated, listState, FakePageStore(FakePageInfo(FakePageType.DIALOG)), FakeDetailPageState(cards), null)
        assertFalse(CommentComposeSubPageAnimBridge.preAlignDetailAnchorIfNeeded(anchorAbi, dialogCoro, null, WeakHashMap()) { true })

        // 3. 普通「查看共 N 条回复」（anchor == null）-> 前置短路。
        val nullAnchorCoro = FakeCommentListPaneCoroutine923(null, hasLocated, listState, FakePageStore(FakePageInfo(FakePageType.DETAIL)), FakeDetailPageState(cards), null)
        assertFalse(CommentComposeSubPageAnimBridge.preAlignDetailAnchorIfNeeded(anchorAbi, nullAnchorCoro, null, WeakHashMap()) { true })

        assertEquals("非目标场景须全部 O(1) 前置短路，零 withoutReadObservation 调用", 0, FakeSnapshotWithReadGuard.withoutReadCount)
        assertTrue(listState.requestedScrolls.isEmpty())
    }

    @Test
    fun `B6 anchor pre-align resolves across 923 924 and future drifted coroutine names, fails closed on ambiguity, and degrades gracefully`() {
        val dummyView = allocateStub(FakePressView::class.java)
        val loader = javaClass.classLoader!!

        // 1. 9.11-9.23 ($5$1)、9.24 ($6$1)、未来版 ($11$1) 均按结构唯一解析成功。
        for (coroClass in listOf(
            FakeCommentListPaneCoroutine923::class.java,
            FakeCommentListPaneCoroutine924::class.java,
            FakeCommentListPaneCoroutineFuture::class.java
        )) {
            val resolved = CommentComposeSubPageAnimBridge.resolveAbi(
                loader = loader,
                names = fakeAnchorAbiNames(),
                candidateOwners = listOf(FakeContainer923::class.java.name),
                viewReader = { dummyView },
                candidateAnchorCoroutines = listOf("non.existent.Candidate", coroClass.name)
            )
            assertNotNull(resolved)
            assertTrue("应唯一解析 ${coroClass.simpleName}", resolved!!.hasAnchorPreAlignAbi())
        }

        // 2. 双候选歧义 -> fail-closed 降级，不影响主抽屉动画 ABI。
        val ambiguous = CommentComposeSubPageAnimBridge.resolveAbi(
            loader = loader,
            names = fakeAnchorAbiNames(),
            candidateOwners = listOf(FakeContainer923::class.java.name),
            viewReader = { dummyView },
            candidateAnchorCoroutines = listOf(
                FakeCommentListPaneCoroutine923::class.java.name,
                FakeCommentListPaneCoroutine924::class.java.name
            )
        )
        assertNotNull("锚点歧义不得破坏主抽屉 ABI", ambiguous)
        assertFalse("多候选歧义必须 fail-closed", ambiguous!!.hasAnchorPreAlignAbi())

        // 3. 缺少 requestScrollToItem -> 优雅降级。
        val missingScroll = CommentComposeSubPageAnimBridge.resolveAbi(
            loader = loader,
            names = fakeAnchorAbiNames(lazyListStateClass = FakeLazyListStateMissingRequestScroll::class.java),
            candidateOwners = listOf(FakeContainer923::class.java.name),
            viewReader = { dummyView },
            candidateAnchorCoroutines = listOf(FakeCommentListPaneCoroutineMissingRequest::class.java.name)
        )
        assertNotNull(missingScroll)
        assertFalse(missingScroll!!.hasAnchorPreAlignAbi())

        // 4. 缺少 Snapshot.withoutReadObservation -> 优雅降级。
        val missingSnapshot = CommentComposeSubPageAnimBridge.resolveAbi(
            loader = loader,
            names = fakeAnchorAbiNames(
                snapshotClass = FakeSnapshotMissingWithoutRead::class.java,
                snapshotCompanion = FakeSnapshotMissingWithoutRead.Companion::class.java
            ),
            candidateOwners = listOf(FakeContainer923::class.java.name),
            viewReader = { dummyView },
            candidateAnchorCoroutines = listOf(FakeCommentListPaneCoroutine923::class.java.name)
        )
        assertNotNull(missingSnapshot)
        assertFalse(missingSnapshot!!.hasAnchorPreAlignAbi())
    }

    @Test
    fun `B7 anchor pre-align still eliminates index-zero flash when ANIMATOR_DURATION_SCALE is zero and supports nested withoutReadObservation`() {
        FakeSnapshotWithReadGuard.reset()
        val anchorView = allocateStub(FakePressView::class.java)
        val abi = requireNotNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = javaClass.classLoader!!,
                names = fakeAnchorAbiNames(),
                candidateOwners = listOf(FakeContainer923::class.java.name),
                viewReader = { anchorView },
                candidateAnchorCoroutines = listOf(FakeCommentListPaneCoroutine923::class.java.name)
            )
        )
        val anchorAbi = requireNotNull(abi.anchorPreAlignAbi)
        val sessionsMap = WeakHashMap<Any, CommentComposeSubPageAnimBridge.DrawerSession>()
        val activeList = mutableListOf<WeakReference<CommentComposeSubPageAnimBridge.DrawerSession>>()
        val driver = FakeMotionDriver()
        val offsetState = FakeRuntime.FloatStateImpl(0f)
        val drawer = FakeDismissState923(null, offsetState, FakeRuntime.IntStateImpl(1400), FakeRuntime.ObjectStateImpl(null))

        // 1. 系统动画关闭（scale = 0）：抽屉直接 0f 让权，同时 B2-Pre 仍消除 index=0 闪现。
        assertFalse(
            CommentComposeSubPageAnimBridge.prepareEnterAnimation(
                abi, drawer, FakeComposer(), sessionsMap, null, activeList,
                { false }, { 1400f }, driver, { true }, { true }
            )
        )
        assertEquals(0f, offsetState.getFloatValue(), 0.001f)

        val cards = listOf(
            FakeDecoratedCard(FakeCardModelImpl(FakeCardType.ROOT, 100L)),
            FakeDecoratedCard(FakeCardModelImpl(FakeCardType.HEADER, -100L)),
            FakeDecoratedCard(FakeCardModelImpl(FakeCardType.SUB_REPLY, 555L))
        )
        val listState = FakeAnchorLazyListState(requireWithoutReadObservation = true)
        val coro = FakeCommentListPaneCoroutine923(
            555L,
            FakeBooleanMutableState(false, true),
            listState,
            FakePageStore(FakePageInfo(FakePageType.DETAIL)),
            FakeDetailPageState(cards),
            null
        )

        // 2. 嵌套 withoutReadObservation 重入保护：外层套内层调用，退出后外层仍保持活跃且最终深度归零。
        var innerSucceeded = false
        FakeSnapshotWithReadGuard.withoutReadObservation(object : FakeFunction0 {
            override fun invoke(): Any {
                innerSucceeded = CommentComposeSubPageAnimBridge.preAlignDetailAnchorIfNeeded(
                    abi = anchorAbi,
                    coroutineInstance = coro,
                    continuationArg = null,
                    preAlignedMap = WeakHashMap(),
                    mainThreadCheck = { true }
                )
                assertTrue("内层退出后外层 withoutReadObservation 必须保持生效", FakeSnapshotWithReadGuard.inWithoutRead)
                return FakeKotlinUnit.INSTANCE
            }
        })
        assertTrue(innerSucceeded)
        assertEquals(listOf(2 to 0), listState.requestedScrolls)
        assertEquals(2, FakeSnapshotWithReadGuard.maxDepth)
        assertFalse(FakeSnapshotWithReadGuard.inWithoutRead)
        assertEquals(0, FakeSnapshotWithReadGuard.currentDepth)
    }

    // ---- #28 审查项专项回归测试（#28-1 / #28-2 / #28-4 / #28-5） --------------

    class FakeMutableTargetDismissState(
        @JvmField val c: FakeSwipeReporter?,
        @JvmField val d: FakeRuntime.FakeMutableFloatState,
        @JvmField val e: FakeRuntime.FakeMutableIntState,
        @JvmField var f: FakeRuntime.FakeMutableState?
    )

    class FakeAnchorCoroutineMutableTarget(
        @JvmField val dismissState: FakeMutableTargetDismissState,
        @JvmField val target: FakeReleaseTarget923
    )

    object FakeContainerMutableTarget {
        @JvmStatic
        @Suppress("UNUSED_PARAMETER")
        fun a(
            onDismiss: FakeFunction0,
            bgColor: Long,
            dismissState: FakeMutableTargetDismissState,
            modifier: FakeModifier,
            content: FakeFunction3,
            composer: FakeComposer,
            changed: Int
        ) = Unit
    }

    private class ThrowingFrameScheduler(
        private val failOnPostCall: Int
    ) : CommentComposeSubPageAnimBridge.FrameScheduler {
        var now: Long = 100_000_000L
        var postCalls: Int = 0
        private var pending: ((Long) -> Unit)? = null

        override fun postFrame(callback: (Long) -> Unit): () -> Unit {
            postCalls++
            if (postCalls == failOnPostCall) {
                error("simulated choreographer failure at call #$postCalls")
            }
            pending = callback
            return {
                if (pending === callback) pending = null
            }
        }

        override fun nowNanos(): Long = now

        fun step(deltaNanos: Long) {
            now += deltaNanos
            val cb = pending ?: return
            pending = null
            cb(now)
        }
    }

    @Test
    fun `regression 28_1 runSpringMotionLoop fails open to logical target when postFrame throws on V0 or mid-flight`() {
        // 1. V_0 首次排帧直接抛异常 -> 立刻落位 0f 并调用 onEnd(true)，绝不冻结在屏外。
        val v0Offsets = mutableListOf<Float>()
        var v0Ended: Boolean? = null
        CommentComposeSubPageAnimBridge.runSpringMotionLoop(
            fromOffset = 1400f,
            toOffset = 0f,
            isEnter = true,
            initialVelocityPxPerSec = 0f,
            durationScale = 1.0f,
            refreshRateHz = 60f,
            frameScheduler = ThrowingFrameScheduler(failOnPostCall = 1),
            onUpdate = { offset, _ ->
                v0Offsets += offset
                true
            },
            onEnd = { v0Ended = it }
        )
        assertEquals(listOf(0f), v0Offsets)
        assertEquals(true, v0Ended)

        // 2. V_1 中途排下一帧抛异常 -> 立刻降级落位 0f 并调用 onEnd(true)，绝不卡死半空。
        val midScheduler = ThrowingFrameScheduler(failOnPostCall = 2)
        val midOffsets = mutableListOf<Float>()
        var midEnded: Boolean? = null
        CommentComposeSubPageAnimBridge.runSpringMotionLoop(
            fromOffset = 1400f,
            toOffset = 0f,
            isEnter = true,
            initialVelocityPxPerSec = 0f,
            durationScale = 1.0f,
            refreshRateHz = 60f,
            frameScheduler = midScheduler,
            onUpdate = { offset, _ ->
                midOffsets += offset
                true
            },
            onEnd = { midEnded = it }
        )
        assertTrue("V_0 应正常步进中段位移", midOffsets.single() > 0f)
        assertNull(midEnded)
        midScheduler.step(16_666_667L)
        assertEquals("V_1 postFrame 失败后必须立即落位 0f", 0f, midOffsets.last(), 0.001f)
        assertEquals(true, midEnded)
    }

    @Test
    fun `regression 28_2 startEnterMotion resets offset to zero when targetState becomes null at entry or during onUpdate`() {
        val anchorView = allocateStub(FakePressView::class.java)
        val geometry = TestViewportGeometry(displayHeightPx = 2400).apply {
            laidOutByView[anchorView] = true
            screenTopByView[anchorView] = 960
        }
        val abi = requireNotNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = javaClass.classLoader!!,
                names = fakeAbiNames(FakeAnchorCoroutineMutableTarget::class.java),
                candidateOwners = listOf(FakeContainerMutableTarget::class.java.name),
                viewReader = { anchorView }
            )
        )
        val sessionsMap = WeakHashMap<Any, CommentComposeSubPageAnimBridge.DrawerSession>()
        val activeList = mutableListOf<WeakReference<CommentComposeSubPageAnimBridge.DrawerSession>>()
        val driver = FakeMotionDriver()

        // 1. startEnterMotion 首入口遇到 targetState == null -> 走 abortPendingEnter 写回 0f。
        val entryOffset = FakeRuntime.FloatStateImpl(0f)
        val entryDrawer = FakeMutableTargetDismissState(
            null, entryOffset, FakeRuntime.IntStateImpl(1400), FakeRuntime.ObjectStateImpl(null)
        )
        assertTrue(
            CommentComposeSubPageAnimBridge.prepareEnterAnimation(
                abi, entryDrawer, FakeComposer(), sessionsMap, null, activeList,
                { true }, { 1400f }, driver, { true }, { true }, geometry, { true }
            )
        )
        assertEquals(2400f, entryOffset.getFloatValue(), 0.001f)
        entryDrawer.f = null
        driver.pendingMeasures.last().triggerReadyWithMeasured()
        assertEquals("入口 targetState == null 必须归零防隐身", 0f, entryOffset.getFloatValue(), 0.001f)
        assertTrue(
            "入口 targetState == null 不得滞留 PENDING_ENTER/ENTERING",
            sessionsMap[entryDrawer]?.phase == CommentComposeSubPageAnimBridge.SessionPhase.DISMISSED ||
                sessionsMap[entryDrawer]?.phase == CommentComposeSubPageAnimBridge.SessionPhase.OPEN
        )
        assertTrue(driver.animations.isEmpty())

        // 2. ENTERING onUpdate 中途遇到 liveTargetState == null -> 写回 0f、释放 sync、转 OPEN 并中止。
        val midOffset = FakeRuntime.FloatStateImpl(0f)
        val midDrawer = FakeMutableTargetDismissState(
            null, midOffset, FakeRuntime.IntStateImpl(1400), FakeRuntime.ObjectStateImpl(null)
        )
        assertTrue(
            CommentComposeSubPageAnimBridge.prepareEnterAnimation(
                abi, midDrawer, FakeComposer(), sessionsMap, null, activeList,
                { true }, { 1400f }, driver, { true }, { true }, geometry, { true }
            )
        )
        driver.pendingMeasures.last().triggerReadyWithMeasured()
        val anim = driver.animations.last()
        val sync = driver.enterSyncs.last()
        assertTrue(anim.step(900f, -1500f))
        assertEquals(900f, midOffset.getFloatValue(), 0.001f)
        midDrawer.f = null
        assertFalse(anim.step(800f, -1400f))
        assertEquals("onUpdate targetState == null 必须写回 0f", 0f, midOffset.getFloatValue(), 0.001f)
        assertTrue(sync.disposed)
        assertEquals(CommentComposeSubPageAnimBridge.SessionPhase.OPEN, sessionsMap[midDrawer]?.phase)
    }

    @Test
    fun `regression 28_4 resolveOverlayHostTopPx does not fall back to stale ComposeView when startIndex wrapper is unlaid out`() {
        val anchorView = allocateStub(FakePressView::class.java)
        val composeView = allocateStub(FakePressView::class.java)
        val normalParent = allocateStub(FakePressView::class.java)
        val viewPager = allocateStub(FakePressView::class.java)
        val overlayLcaContainer = allocateStub(FakePressView::class.java)
        val tss2Wrapper = allocateStub(FakePressView::class.java)
        val contentRoot = allocateStub(FakePressView::class.java)
        val decorView = allocateStub(FakePressView::class.java)

        val abi = requireNotNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = javaClass.classLoader!!,
                names = fakeFullViewportAbiNames(FakeAnchorCoroutine923::class.java),
                candidateOwners = listOf(FakeContainer923::class.java.name),
                viewReader = { anchorView }
            )
        )
        val geometry = TestViewportGeometry(displayHeightPx = 2400).apply {
            windowRoots += setOf(contentRoot, decorView)
            ancestorsByView[anchorView] = listOf(composeView, normalParent, viewPager, overlayLcaContainer, contentRoot, decorView)
            listOf(anchorView, composeView, normalParent, viewPager, overlayLcaContainer, contentRoot, decorView).forEach {
                laidOutByView[it] = true
            }
            screenTopByView[anchorView] = 942
            screenTopByView[composeView] = 942
            screenTopByView[normalParent] = 942
            screenTopByView[viewPager] = 942
            screenTopByView[overlayLcaContainer] = 810
            screenTopByView[contentRoot] = 0
            screenTopByView[decorView] = 0
        }
        val tracker = CommentComposeSubPageAnimBridge.ViewportCompensationTracker(FakeRuntime.IntStateImpl(0))
        CommentComposeSubPageAnimBridge.onViewportLayoutChanged(abi, tracker, anchorView, geometry)
        val baselineSize = tracker.normalAncestors.size
        CommentComposeSubPageAnimBridge.onViewportDetached(tracker, anchorView, geometry)

        // 重挂载瞬间：composeView[0] 仍保留旧宽高（laidOut=true），anchorView 也暂报告 0，
        // 但分叉点 tss2Wrapper[startIndex=1] 与 overlayLcaContainer 尚未 layout（laidOut=false）。
        // 严禁误把 composeView[0] 当作已 layout 而读取 anchorView 假坐标 0 产生 840px 过补！
        geometry.ancestorsByView[anchorView] = listOf(composeView, tss2Wrapper, overlayLcaContainer, contentRoot, decorView)
        geometry.laidOutByView[anchorView] = true
        geometry.laidOutByView[composeView] = true
        geometry.laidOutByView[tss2Wrapper] = false
        geometry.laidOutByView[overlayLcaContainer] = false
        geometry.screenTopByView[anchorView] = 0

        CommentComposeSubPageAnimBridge.onViewportAttached(abi, tracker, anchorView, geometry)
        assertEquals("startIndex 未 layout 时不得回退读假坐标 0 导致过补", 0, tracker.lastWrittenCompPx)
        assertFalse(tracker.reparented)
        assertEquals("未 layout 分叉期不得污染 normalAncestors", baselineSize, tracker.normalAncestors.size)

        // 真实 layout 完成后由 onViewportLayoutChanged 精准补齐 132px。
        geometry.laidOutByView[tss2Wrapper] = true
        geometry.laidOutByView[overlayLcaContainer] = true
        geometry.screenTopByView[anchorView] = 810
        CommentComposeSubPageAnimBridge.onViewportLayoutChanged(abi, tracker, anchorView, geometry)
        assertTrue(tracker.reparented)
        assertEquals(132, tracker.lastWrittenCompPx)
    }

    @Test
    fun `regression 28_5 anchor pre-align rejects non-positive synthetic ids and detached enter onEnd marks DISMISSED`() {
        FakeSnapshotWithReadGuard.reset()
        val anchorView = allocateStub(FakePressView::class.java)
        val geometry = TestViewportGeometry(displayHeightPx = 2400).apply {
            laidOutByView[anchorView] = true
            screenTopByView[anchorView] = 960
        }
        val abi = requireNotNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = javaClass.classLoader!!,
                names = fakeAnchorAbiNames(),
                candidateOwners = listOf(FakeContainer923::class.java.name),
                viewReader = { anchorView },
                candidateAnchorCoroutines = listOf(FakeCommentListPaneCoroutine923::class.java.name)
            )
        )
        val anchorAbi = requireNotNull(abi.anchorPreAlignAbi)
        val store = FakePageStore(FakePageInfo(FakePageType.DETAIL))
        val cards = listOf(
            FakeDecoratedCard(FakeCardModelImpl(FakeCardType.ROOT, 100L)),
            // 合成排序头 ID 为负值 -100L，以及极端 0L 占位卡。
            FakeDecoratedCard(FakeCardModelImpl(FakeCardType.HEADER, -100L)),
            FakeDecoratedCard(FakeCardModelImpl(FakeCardType.SUB_REPLY, 0L))
        )
        val listState = FakeAnchorLazyListState(requireWithoutReadObservation = true)
        val hasLocated = FakeBooleanMutableState(false, requireWithoutReadObservation = true)

        assertFalse(
            "anchorId == 0L 必须前置拦截",
            CommentComposeSubPageAnimBridge.preAlignDetailAnchorIfNeeded(
                anchorAbi,
                FakeCommentListPaneCoroutine923(0L, hasLocated, listState, store, FakeDetailPageState(cards), null),
                null,
                WeakHashMap()
            ) { true }
        )
        assertFalse(
            "负值合成头 ID (-100L) 必须前置拦截",
            CommentComposeSubPageAnimBridge.preAlignDetailAnchorIfNeeded(
                anchorAbi,
                FakeCommentListPaneCoroutine923(-100L, hasLocated, listState, store, FakeDetailPageState(cards), null),
                null,
                WeakHashMap()
            ) { true }
        )
        assertEquals(0, FakeSnapshotWithReadGuard.withoutReadCount)
        assertTrue(listState.requestedScrolls.isEmpty())

        // onEnd 撞上已离窗（!interactive && !attached）：必须归入 DISMISSED 并从 activeList 摘除。
        val sessionsMap = WeakHashMap<Any, CommentComposeSubPageAnimBridge.DrawerSession>()
        val activeList = mutableListOf<WeakReference<CommentComposeSubPageAnimBridge.DrawerSession>>()
        val driver = FakeMotionDriver()
        val drawer = FakeDismissState923(
            null,
            FakeRuntime.FloatStateImpl(0f),
            FakeRuntime.IntStateImpl(1400),
            FakeRuntime.ObjectStateImpl(null)
        )
        var attached = true
        var interactive = true
        CommentComposeSubPageAnimBridge.prepareEnterAnimation(
            abi, drawer, FakeComposer(), sessionsMap, null, activeList,
            { true }, { 1400f }, driver, { interactive }, { true }, geometry, { attached }
        )
        driver.pendingMeasures.last().triggerReadyWithMeasured()
        val anim = driver.animations.last()
        attached = false
        interactive = false
        anim.onEnd(true)
        assertEquals(CommentComposeSubPageAnimBridge.SessionPhase.DISMISSED, sessionsMap[drawer]?.phase)
        assertTrue("离窗收尾后不得在 activeList 留存僵尸会话", activeList.none { it.get() === sessionsMap[drawer] })
    }
}
