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

        interface FakeMutableIntState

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

        class IntStateImpl : FakeMutableIntState
    }

    class FakeSwipeReporter
    class FakeExtraObject
    class FakeModifier
    class FakeComposer
    class FakeFunction0
    class FakeFunction3
    class FakeComposableLambda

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
    }

    private fun fakeAbiNames(anchorClass: Class<*>) = CommentComposeSubPageAnimBridge.AbiNames(
        anchorCoroutine = anchorClass.name,
        mutableFloatState = FakeRuntime.FakeMutableFloatState::class.java.name,
        mutableState = FakeRuntime.FakeMutableState::class.java.name,
        modifier = FakeModifier::class.java.name,
        composer = FakeComposer::class.java.name,
        function0 = FakeFunction0::class.java.name,
        function3 = FakeFunction3::class.java.name,
        composableLambda = FakeComposableLambda::class.java.name,
        composeRuntimePrefix = "${FakeRuntime::class.java.name}\$"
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

    // ---- 问题 2 测试：Compose 二级回复抽屉进场动画恢复 -----------------------

    @Test
    fun `subPageAnimBridge resolves 922_923 Function3 ABI with superinterface getters and swipeReporter`() {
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
        // 验证通过 BFS 从父接口解析到 FloatState.getFloatValue 与 State.getValue。
        assertEquals(FakeRuntime.FakeFloatState::class.java, abi.getFloatValue.declaringClass)
        assertEquals(FakeRuntime.FakeMutableFloatState::class.java, abi.setFloatValue.declaringClass)
        assertEquals(FakeRuntime.FakeState::class.java, abi.getStateValue.declaringClass)
        assertEquals(FakeRuntime.FakeMutableState::class.java, abi.setStateValue.declaringClass)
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
    fun `prepareEnterAnimation seeds start offset and non-dismissing zero target once per state`() {
        val dummyView = allocateStub(FakePressView::class.java)
        val abi = requireNotNull(
            CommentComposeSubPageAnimBridge.resolveAbi(
                loader = javaClass.classLoader!!,
                names = fakeAbiNames(FakeAnchorCoroutine923::class.java),
                candidateOwners = listOf(FakeContainer923::class.java.name),
                viewReader = { dummyView }
            )
        )
        val seen = WeakHashMap<Any, Boolean>()
        val composer = FakeComposer()

        val offsetState = FakeRuntime.FloatStateImpl(0f)
        val targetState = FakeRuntime.ObjectStateImpl(null)
        val firstDrawer = FakeDismissState923(null, offsetState, FakeRuntime.IntStateImpl(), targetState)

        // 首次进入：写入起点位移 1400f 与目标 ReleaseTarget(0f, shouldDismiss=false)。
        val started = CommentComposeSubPageAnimBridge.prepareEnterAnimation(
            abi = abi,
            dismissState = firstDrawer,
            composer = composer,
            seen = seen,
            animationEnabledProvider = { true },
            startOffsetProvider = { 1400f }
        )
        assertTrue(started)
        assertEquals(1400f, offsetState.getFloatValue(), 0.001f)
        val seededTarget = targetState.getValue() as? FakeReleaseTarget923
        assertNotNull(seededTarget)
        assertEquals(0f, seededTarget!!.targetOffset, 0.001f)
        assertFalse("进场动画不得触发 onDismiss 关闭回调", seededTarget.shouldDismiss)

        // 模拟重组（动画已进行到 420f）：同一 dismissState 必须一次性跳过，绝不重置位移。
        offsetState.setFloatValue(420f)
        val repeated = CommentComposeSubPageAnimBridge.prepareEnterAnimation(
            abi = abi,
            dismissState = firstDrawer,
            composer = composer,
            seen = seen,
            animationEnabledProvider = { true },
            startOffsetProvider = { 1400f }
        )
        assertFalse(repeated)
        assertEquals(420f, offsetState.getFloatValue(), 0.001f)

        // 用户关闭后再重新点开二级回复：新的 dismissState 实例应重新执行进场动画。
        val secondOffset = FakeRuntime.FloatStateImpl(0f)
        val secondTarget = FakeRuntime.ObjectStateImpl(null)
        val secondDrawer = FakeDismissState923(null, secondOffset, FakeRuntime.IntStateImpl(), secondTarget)
        val reopened = CommentComposeSubPageAnimBridge.prepareEnterAnimation(
            abi = abi,
            dismissState = secondDrawer,
            composer = composer,
            seen = seen,
            animationEnabledProvider = { true },
            startOffsetProvider = { 1280f }
        )
        assertTrue(reopened)
        assertEquals(1280f, secondOffset.getFloatValue(), 0.001f)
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
        val seen = WeakHashMap<Any, Boolean>()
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
                abi, reportedState, composer, seen, { true }, { 1200f }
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
                abi, preOffsetState, composer, seen, { true }, { 1200f }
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
                abi, preTargetState, composer, seen, { true }, { 1200f }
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
                abi, disabledAnimState, composer, seen, { false }, { 1200f }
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
                    abi, badState, composer, seen, { true }, { invalid }
                )
            )
            assertEquals(0f, badOffset.getFloatValue(), 0.001f)
            assertNull(badTarget.getValue())
        }
    }

    @Test
    fun `resolveStartOffsetPx and install guards handle heights, subprocesses, and non-compose hosts`() {
        assertEquals(1200f, CommentComposeSubPageAnimBridge.resolveStartOffsetPx(1200, 2400)!!, 0.001f)
        assertEquals(2400f, CommentComposeSubPageAnimBridge.resolveStartOffsetPx(3000, 2400)!!, 0.001f)
        assertEquals(1300f, CommentComposeSubPageAnimBridge.resolveStartOffsetPx(0, 2000)!!, 0.001f)
        assertNull(CommentComposeSubPageAnimBridge.resolveStartOffsetPx(0, 0))
        assertNull(CommentComposeSubPageAnimBridge.resolveStartOffsetPx(-10, -20))

        val subProcessResult = CommentComposeSubPageAnimBridge.install(
            testEnv(processName = "tv.danmaku.bili:web")
        )
        assertEquals(FeatureInstallResult.Skipped("non-main-process"), subProcessResult)

        val missingAnchorResult = CommentComposeSubPageAnimBridge.install(
            testEnv(processName = "tv.danmaku.bili")
        )
        assertEquals(FeatureInstallResult.Skipped("not-applicable-host"), missingAnchorResult)
    }
}
