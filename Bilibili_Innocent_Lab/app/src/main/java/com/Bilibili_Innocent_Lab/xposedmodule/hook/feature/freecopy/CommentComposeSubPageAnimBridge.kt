package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.freecopy

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.database.ContentObserver
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.PathInterpolator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.CommentComposeViewAccess
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstallResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import java.lang.ref.WeakReference
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * 9.11+ KMP/Compose 评论二级回复 / 对话抽屉双向过渡动画恢复桥。
 *
 * 背景与根因（跨 8.90.2 原生参考与 9.11–9.24 KMP 矩阵查证）：
 * 1. 8.90.2 原生 `comment3`（`CommentDetailLayer` / `g0` / `CommentResViewAnimator`）将二级回复层挂载在
 *    评论面板局部容器内，进退场均按评论容器自身高度成对播放平滑位移；
 * 2. 9.11–9.24 KMP/Compose 评论区（`SubPageRoute` -> `CommentSectionSubPage` -> `SubPageSwipeDismissContainer`）
 *    存在两处断层：
 *    - 进场：直接以 `offset = 0f` 挂载，旧版仅预置 `LocalView.height`（常为整屏高度）+ 宿主 `tween(250ms)`，
 *      前半段在屏幕外空跑且 S 曲线起步迟滞，视觉生硬；
 *    - 退场：仅手势下拉/侧滑经 `SubPageDismissState.target` 播放收回动画；点击顶栏 `×`（`SubPageTopBar`）、
 *      点击遮罩或系统返回键（`CommentKntrSectionHandleImpl.onBackPressed`）均直接调用
 *      `SectionStore.l(CloseDetailPage/CloseDialogPage)` 0ms 卸载抽屉，无收回过渡。
 *
 * 优化方案：
 * - **流畅进场**：首次组合隐藏首帧防闪烁，待 `OnPreDraw` 读取宿主 `onSizeChanged` 写入的真实容器高度
 *   （`MutableIntState`）后，直接以 `ValueAnimator`（280ms，加速起步柔和减速曲线）驱动 `offsetField`
 *   并在每帧触发宿主 `Snapshot.sendApplyNotifications()` 零延迟刷新 `graphicsLayer.translationY`；
 *   若用户中途拖动或宿主接管，立即让位。
 * - **连贯收回**：在 `SubPageTopBar`（复用每会话缓存的宿主 ClassLoader `Function0` 代理，不触发额外重组）
 *   与 `SectionStore` 分发入口（仅对 `CloseDetailPage` / `CloseDialogPage` 生效，按类缓存 O(1) 判定）
 *   拦截非手势关闭，从当前实时位移（支持进场中途无缝打断反转）平滑收回至容器底部后，再以
 *   `ThreadLocal` 放行守卫提交原关闭动作；任何异常、离窗或宿主手势已收起时 fail-open 立即放行，绝不卡死。
 */
internal object CommentComposeSubPageAnimBridge {
    private const val TARGET_PACKAGE = "tv.danmaku.bili"
    private const val PAGE_UI_PACKAGE = "kntr.common.comment.page.ui"
    private const val SECTION_STORE_CLASS = "kntr.common.comment.section.store.SectionStore"
    private const val SECTION_DISPATCH_COROUTINE = "$SECTION_STORE_CLASS\$dispatch\$1"
    private const val SNAPSHOT_COMPANION_CLASS = "androidx.compose.runtime.snapshots.Snapshot\$Companion"
    private const val SNAPSHOT_CLASS = "androidx.compose.runtime.snapshots.Snapshot"
    private const val FALLBACK_HEIGHT_FRACTION = 0.65f
    private const val GESTURE_TAKEOVER_SLOP_PX = 2f
    private const val OFF_SCREEN_TOLERANCE_PX = 2f
    private const val MAX_PRE_DRAW_MEASURE_WAIT_FRAMES = 3
    private const val MAX_ACTION_CLASS_CACHE_SIZE = 256

    internal const val ENTER_DURATION_MS = 280L
    internal const val EXIT_DURATION_MS = 220L
    internal const val MIN_EXIT_DURATION_MS = 110L

    internal const val ENTER_CTRL_X1 = 0.20f
    internal const val ENTER_CTRL_Y1 = 0.90f
    internal const val ENTER_CTRL_X2 = 0.24f
    internal const val ENTER_CTRL_Y2 = 1.00f

    internal const val EXIT_CTRL_X1 = 0.30f
    internal const val EXIT_CTRL_Y1 = 0.14f
    internal const val EXIT_CTRL_X2 = 0.72f
    internal const val EXIT_CTRL_Y2 = 0.36f

    internal const val CLOSE_ACTION_DETAIL = "CloseDetailPage"
    internal const val CLOSE_ACTION_DIALOG = "CloseDialogPage"

    internal const val CLOSE_KIND_OTHER = 0
    internal const val CLOSE_KIND_DETAIL = 1
    internal const val CLOSE_KIND_DIALOG = 2
    internal const val CLOSE_KIND_TOPBAR = 3

    internal const val HOOK_ID = "comment.compose.subpage.enter_anim"
    internal const val TOP_BAR_HOOK_ID = "comment.compose.subpage.topbar_close_anim"
    internal const val SECTION_CLOSE_HOOK_ID = "comment.compose.subpage.section_close_anim"
    internal const val ANCHOR_COROUTINE =
        "$PAGE_UI_PACKAGE.SubPageSwipeDismissContainerKt\$SubPageSwipeDismissContainer\$3\$1\$1"

    internal data class AbiNames(
        val anchorCoroutine: String = ANCHOR_COROUTINE,
        val mutableFloatState: String = "androidx.compose.runtime.MutableFloatState",
        val mutableIntState: String = "androidx.compose.runtime.MutableIntState",
        val mutableState: String = "androidx.compose.runtime.MutableState",
        val modifier: String = "androidx.compose.ui.Modifier",
        val composer: String = "androidx.compose.runtime.Composer",
        val function0: String = "kotlin.jvm.functions.Function0",
        val function3: String = "kotlin.jvm.functions.Function3",
        val composableLambda: String = "androidx.compose.runtime.internal.ComposableLambda",
        val composeRuntimePrefix: String = "androidx.compose.runtime.",
        val sectionStore: String = SECTION_STORE_CLASS,
        val sectionDispatchCoroutine: String = SECTION_DISPATCH_COROUTINE,
        val kotlinUnit: String = "kotlin.Unit",
        val snapshotClass: String = SNAPSHOT_CLASS,
        val snapshotCompanion: String = SNAPSHOT_COMPANION_CLASS
    )

    internal class ResolvedAbi(
        val containerMethod: Method,
        val dismissStateIndex: Int,
        val composerIndex: Int,
        val offsetField: Field,
        val heightField: Field?,
        val targetField: Field,
        val swipeReporterField: Field?,
        val getFloatValue: Method,
        val setFloatValue: Method,
        val getIntValue: Method?,
        val getStateValue: Method,
        val setStateValue: Method,
        val releaseTargetCtor: Constructor<*>,
        val viewReader: (Any) -> View?,
        val topBarMethod: Method? = null,
        val topBarOnDismissIndex: Int = 1,
        val topBarDismissStateIndex: Int = 4,
        val hostFunction0Class: Class<*>? = null,
        val hostFunction0Invoke: Method? = null,
        val hostUnit: Any? = null,
        val sectionDispatchMethod: Method? = null,
        val snapshotCompanion: Any? = null,
        val sendApplyNotifications: Method? = null
    )

    internal enum class SessionPhase {
        PENDING_ENTER,
        ENTERING,
        OPEN,
        CLOSING,
        DISMISSED
    }

    internal interface MotionHandle {
        fun cancel()
    }

    internal interface DrawerMotionDriver {
        fun awaitMeasureAndStartEnter(
            anchorView: View,
            readMeasuredHeight: () -> Int,
            fallbackStartOffset: Float,
            onReady: (Float) -> Unit,
            onAbort: () -> Unit
        ): MotionHandle

        fun animateOffset(
            anchorView: View,
            fromOffset: Float,
            toOffset: Float,
            durationMs: Long,
            isEnter: Boolean,
            onUpdate: (Float) -> Boolean,
            onEnd: (completedNormally: Boolean) -> Unit
        ): MotionHandle

        fun observeDetach(anchorView: View, onDetach: () -> Unit): () -> Unit
    }

    internal class DrawerSession(
        val dismissStateRef: WeakReference<Any>,
        @Volatile var anchorViewRef: WeakReference<View>,
        val mountOrder: Long,
        @Volatile var phase: SessionPhase,
        @Volatile var lastWrittenOffset: Float,
        val dismissLambdaClass: Class<*>? = null
    ) {
        @Volatile
        var activeMotion: MotionHandle? = null

        @Volatile
        var detachCleanup: (() -> Unit)? = null

        @Volatile
        var closingKind: Int = CLOSE_KIND_OTHER

        @Volatile
        var cachedTopBarOriginalRef: WeakReference<Any>? = null

        @Volatile
        var cachedTopBarProxyRef: WeakReference<Any>? = null

        fun cancelActiveMotion() {
            val handle = activeMotion
            activeMotion = null
            runSafely { handle?.cancel() }
        }

        fun clearDetachCleanup() {
            val cleanup = detachCleanup
            detachCleanup = null
            runSafely { cleanup?.invoke() }
        }
    }

    private val installed = AtomicBoolean(false)
    private val animatorScaleObserverRegistered = AtomicBoolean(false)
    private val mountSequence = AtomicLong(0L)

    @Volatile
    private var cachedAnimatorScale: Float = Float.NaN

    private val sessions: MutableMap<Any, DrawerSession> =
        Collections.synchronizedMap(WeakHashMap())
    private val activeSessions: MutableList<WeakReference<DrawerSession>> =
        Collections.synchronizedList(ArrayList())
    private val closeActionCache = ConcurrentHashMap<Class<*>, Int>()
    private val dismissLambdaKindCache = ConcurrentHashMap<Class<*>, Int>()
    private val bypassCloseIntercept = ThreadLocal<Boolean>()

    private val defaultMotionDriver: DrawerMotionDriver = AndroidDrawerMotionDriver

    /**
     * 在后台线程预热系统动画缩放并注册 ContentObserver，避免在 Compose 组合热路径中执行同步 Binder IPC。
     */
    fun warmAnimatorScaleCache(context: Context?) {
        val appContext = context?.applicationContext ?: context ?: return
        if (!animatorScaleObserverRegistered.compareAndSet(false, true)) return
        Thread(
            HostThreadGuard.runnable("comment.compose.subpage.anim_scale_warm") {
                val resolver = runCatching { appContext.contentResolver }.getOrNull() ?: return@runnable
                cachedAnimatorScale = readAnimatorDurationScale(resolver)
                runSafely {
                    val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE) ?: return@runSafely
                    resolver.registerContentObserver(uri, false, object : ContentObserver(null) {
                        override fun onChange(selfChange: Boolean) {
                            HostThreadGuard.run("comment.compose.subpage.anim_scale_change") {
                                cachedAnimatorScale = readAnimatorDurationScale(resolver)
                            }
                        }
                    })
                }
            },
            "bil-subpage-anim-scale"
        ).apply { isDaemon = true }.start()
    }

    internal fun resetAnimatorScaleCacheForTest() {
        cachedAnimatorScale = Float.NaN
        animatorScaleObserverRegistered.set(false)
    }

    internal fun clearRuntimeStateForTest() {
        synchronized(sessions) {
            sessions.values.forEach { session ->
                session.cancelActiveMotion()
                session.clearDetachCleanup()
            }
            sessions.clear()
        }
        synchronized(activeSessions) { activeSessions.clear() }
        closeActionCache.clear()
        dismissLambdaKindCache.clear()
        bypassCloseIntercept.remove()
    }

    private fun readAnimatorDurationScale(resolver: android.content.ContentResolver): Float =
        runCatching {
            Settings.Global.getFloat(
                resolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1.0f
            )
        }.getOrDefault(1.0f)

    fun install(environment: HookEnvironment): FeatureInstallResult {
        if (environment.processName != TARGET_PACKAGE) {
            return FeatureInstallResult.Skipped("non-main-process")
        }
        val loader = environment.classLoader
            ?: return FeatureInstallResult.Skipped("missing-class-loader")
        if (KavaMemberLookup.classOrNull(loader, ANCHOR_COROUTINE) == null) {
            return FeatureInstallResult.Skipped("not-applicable-host")
        }
        if (!installed.compareAndSet(false, true)) {
            return FeatureInstallResult.Skipped("already-installed")
        }
        val viewAccess = CommentComposeViewAccess.resolve(loader) ?: run {
            installed.set(false)
            return FeatureInstallResult.Skipped("missing-local-view")
        }
        val abi = resolveAbi(loader, viewReader = viewAccess::read) ?: run {
            installed.set(false)
            return FeatureInstallResult.Skipped("missing-subpage-abi")
        }

        var installedCount = 0
        var expectedCount = 1

        val containerInstalled = runCatching {
            environment.registrar.exact(
                HOOK_ID,
                abi.containerMethod.declaringClass,
                abi.containerMethod.name,
                *abi.containerMethod.parameterTypes
            ) {
                before {
                    runCatching {
                        val onDismiss = argOrNull(0)
                        val dismissState = argOrNull(abi.dismissStateIndex) ?: return@runCatching
                        val composer = argOrNull(abi.composerIndex) ?: return@runCatching
                        onContainerCompose(
                            abi = abi,
                            dismissState = dismissState,
                            composer = composer,
                            onDismiss = onDismiss,
                            sessionsMap = sessions,
                            activeList = activeSessions
                        )
                    }.onFailure {
                        environment.logError(
                            "comment_compose_subpage_anim_runtime",
                            "[BIL] 二级回复抽屉进场动画预置失败，已安全回退宿主默认行为"
                        )
                    }
                }
            }
            true
        }.onFailure {
            installed.set(false)
            environment.logError(
                "comment_compose_subpage_anim_register",
                "[BIL] 二级回复抽屉进场动画桥注册失败"
            )
        }.getOrDefault(false)

        if (!containerInstalled) {
            return FeatureInstallResult.Skipped("registration-failed")
        }
        installedCount++

        val topBarMethod = abi.topBarMethod
        if (topBarMethod != null &&
            abi.hostFunction0Class != null &&
            abi.hostFunction0Invoke != null &&
            abi.hostUnit != null
        ) {
            expectedCount++
            val topBarInstalled = runCatching {
                environment.registrar.exact(
                    TOP_BAR_HOOK_ID,
                    topBarMethod.declaringClass,
                    topBarMethod.name,
                    *topBarMethod.parameterTypes
                ) {
                    before {
                        runCatching {
                            val dismissState = argOrNull(abi.topBarDismissStateIndex) ?: return@runCatching
                            val originalOnDismiss = argOrNull(abi.topBarOnDismissIndex) ?: return@runCatching
                            val wrapped = wrapTopBarDismissIfNeeded(
                                abi = abi,
                                dismissState = dismissState,
                                originalOnDismiss = originalOnDismiss,
                                sessionsMap = sessions,
                                activeList = activeSessions
                            )
                            if (wrapped != null && wrapped !== originalOnDismiss) {
                                setArg(abi.topBarOnDismissIndex, wrapped)
                            }
                        }.onFailure {
                            environment.logError(
                                "comment_compose_subpage_topbar_runtime",
                                "[BIL] 二级回复抽屉顶栏关闭动画挂接失败，已安全回退直接关闭"
                            )
                        }
                    }
                }
                true
            }.onFailure {
                environment.logError(
                    "comment_compose_subpage_topbar_register",
                    "[BIL] 二级回复抽屉顶栏关闭动画桥注册失败"
                )
            }.getOrDefault(false)
            if (topBarInstalled) installedCount++
        }

        val sectionDispatchMethod = abi.sectionDispatchMethod
        if (sectionDispatchMethod != null) {
            expectedCount++
            val sectionInstalled = runCatching {
                environment.registrar.exact(
                    SECTION_CLOSE_HOOK_ID,
                    sectionDispatchMethod.declaringClass,
                    sectionDispatchMethod.name,
                    *sectionDispatchMethod.parameterTypes
                ) {
                    before {
                        if (bypassCloseIntercept.get() == true) return@before
                        if (activeSessions.isEmpty()) return@before
                        val intercepted = runCatching {
                            val store = thisObject ?: return@runCatching false
                            val action = argOrNull(0) ?: return@runCatching false
                            val closeKind = classifyCloseAction(action)
                            if (closeKind == CLOSE_KIND_OTHER) return@runCatching false
                            interceptSectionClose(
                                abi = abi,
                                sectionStore = store,
                                action = action,
                                closeKind = closeKind,
                                activeList = activeSessions
                            )
                        }.onFailure {
                            environment.logError(
                                "comment_compose_subpage_close_runtime",
                                "[BIL] 二级回复抽屉收回动画拦截异常，已安全放行原关闭逻辑"
                            )
                        }.getOrDefault(false)
                        if (intercepted) {
                            result = null
                        }
                    }
                }
                true
            }.onFailure {
                environment.logError(
                    "comment_compose_subpage_close_register",
                    "[BIL] 二级回复抽屉收回动画桥注册失败"
                )
            }.getOrDefault(false)
            if (sectionInstalled) installedCount++
        }

        return FeatureInstallResult.Installed(installedCount, complete = installedCount == expectedCount)
    }

    internal fun resolveAbi(
        loader: ClassLoader,
        names: AbiNames = AbiNames(),
        candidateOwners: List<String>? = null,
        viewReader: (Any) -> View?
    ): ResolvedAbi? = runCatching {
        val anchorClass = KavaMemberLookup.classOrNull(loader, names.anchorCoroutine)
            ?: return@runCatching null
        val anchorFields = KavaMemberLookup.declaredFields(anchorClass).filterNot { it.isStatic }

        val dismissStateClass = resolveDismissStateClass(anchorFields, names)
            ?: return@runCatching null
        val releaseTargetClass = resolveReleaseTargetClass(anchorFields, dismissStateClass)
            ?: return@runCatching null
        val releaseTargetCtor = KavaMemberLookup.constructorOrNull(
            releaseTargetClass,
            Float::class.javaPrimitiveType!!,
            Boolean::class.javaPrimitiveType!!
        ) ?: return@runCatching null

        val stateFields = KavaMemberLookup.declaredFields(dismissStateClass, makeAccessible = true)
            .filterNot { it.isStatic }
        val offsetField = stateFields.singleOrNull { it.type.name == names.mutableFloatState }
            ?: return@runCatching null
        val heightField = stateFields.singleOrNull { it.type.name == names.mutableIntState }
        val targetField = stateFields.singleOrNull { it.type.name == names.mutableState }
            ?: return@runCatching null

        val extraObjectFields = stateFields.filter { field ->
            field != offsetField &&
                field != heightField &&
                field != targetField &&
                !field.type.isPrimitive &&
                !field.type.name.startsWith(names.composeRuntimePrefix)
        }
        if (extraObjectFields.size > 1) return@runCatching null
        val swipeReporterField = extraObjectFields.singleOrNull()

        val getFloatValue = resolveHierarchyMethod(offsetField.type, "getFloatValue")
            ?.takeIf { it.returnType == Float::class.javaPrimitiveType }
            ?: return@runCatching null
        val setFloatValue = resolveHierarchyMethod(
            offsetField.type,
            "setFloatValue",
            Float::class.javaPrimitiveType!!
        ) ?: return@runCatching null
        val getIntValue = heightField?.let { field ->
            resolveHierarchyMethod(field.type, "getIntValue")
                ?.takeIf { it.returnType == Int::class.javaPrimitiveType }
        }
        val getStateValue = resolveHierarchyMethod(targetField.type, "getValue")
            ?: return@runCatching null
        val setStateValue = resolveHierarchyMethod(
            targetField.type,
            "setValue",
            Any::class.java
        ) ?: return@runCatching null

        val containerMethod = findContainerMethod(
            loader = loader,
            anchorClass = anchorClass,
            dismissStateClass = dismissStateClass,
            names = names,
            explicitOwners = candidateOwners
        ) ?: return@runCatching null

        val topBarMethod = findTopBarMethod(
            owner = containerMethod.declaringClass,
            dismissStateClass = dismissStateClass,
            names = names
        )
        val hostFunction0Class = topBarMethod?.parameterTypes?.getOrNull(1)
            ?.takeIf { it.isInterface }
        val hostFunction0Invoke = hostFunction0Class?.let { iface ->
            resolveHierarchyMethod(iface, "invoke")
        }
        val hostUnit = resolveHostUnit(loader, names.kotlinUnit)
        val sectionDispatchMethod = resolveSectionDispatchMethod(loader, names)
        val snapshotApply = resolveSnapshotApplyNotifications(loader, names)

        ResolvedAbi(
            containerMethod = containerMethod,
            dismissStateIndex = 2,
            composerIndex = 5,
            offsetField = offsetField,
            heightField = heightField,
            targetField = targetField,
            swipeReporterField = swipeReporterField,
            getFloatValue = getFloatValue,
            setFloatValue = setFloatValue,
            getIntValue = getIntValue,
            getStateValue = getStateValue,
            setStateValue = setStateValue,
            releaseTargetCtor = releaseTargetCtor,
            viewReader = viewReader,
            topBarMethod = topBarMethod,
            topBarOnDismissIndex = 1,
            topBarDismissStateIndex = 4,
            hostFunction0Class = hostFunction0Class,
            hostFunction0Invoke = hostFunction0Invoke,
            hostUnit = hostUnit,
            sectionDispatchMethod = sectionDispatchMethod,
            snapshotCompanion = snapshotApply?.first,
            sendApplyNotifications = snapshotApply?.second
        )
    }.getOrNull()

    internal fun onContainerCompose(
        abi: ResolvedAbi,
        dismissState: Any,
        composer: Any,
        onDismiss: Any? = null,
        sessionsMap: MutableMap<Any, DrawerSession> = sessions,
        activeList: MutableList<WeakReference<DrawerSession>> = activeSessions,
        animationEnabledProvider: (View) -> Boolean = ::isSystemAnimationEnabled,
        startOffsetProvider: (View) -> Float? = ::resolveViewStartOffsetPx,
        motionDriver: DrawerMotionDriver = defaultMotionDriver,
        viewInteractiveCheck: (View) -> Boolean = ::isViewInteractive,
        mainThreadCheck: () -> Boolean = ::isOnMainThread
    ): Boolean {
        val existing = sessionsMap[dismissState]
        if (existing != null) {
            abi.viewReader(composer)?.let { view ->
                if (existing.anchorViewRef.get() !== view) {
                    existing.anchorViewRef = WeakReference(view)
                }
            }
            return false
        }
        return prepareEnterAnimation(
            abi = abi,
            dismissState = dismissState,
            composer = composer,
            onDismiss = onDismiss,
            sessionsMap = sessionsMap,
            activeList = activeList,
            animationEnabledProvider = animationEnabledProvider,
            startOffsetProvider = startOffsetProvider,
            motionDriver = motionDriver,
            viewInteractiveCheck = viewInteractiveCheck,
            mainThreadCheck = mainThreadCheck
        )
    }

    internal fun prepareEnterAnimation(
        abi: ResolvedAbi,
        dismissState: Any,
        composer: Any,
        sessionsMap: MutableMap<Any, DrawerSession>,
        onDismiss: Any? = null,
        activeList: MutableList<WeakReference<DrawerSession>> = activeSessions,
        animationEnabledProvider: (View) -> Boolean = ::isSystemAnimationEnabled,
        startOffsetProvider: (View) -> Float? = ::resolveViewStartOffsetPx,
        motionDriver: DrawerMotionDriver = defaultMotionDriver,
        viewInteractiveCheck: (View) -> Boolean = ::isViewInteractive,
        mainThreadCheck: () -> Boolean = ::isOnMainThread
    ): Boolean {
        if (sessionsMap.containsKey(dismissState)) return false
        if (abi.swipeReporterField != null && abi.swipeReporterField.get(dismissState) != null) {
            sessionsMap.putIfAbsent(dismissState, dismissedSentinel(dismissState))
            return false
        }
        val offsetState = abi.offsetField.get(dismissState) ?: return false
        val targetState = abi.targetField.get(dismissState) ?: return false
        val currentOffset = (abi.getFloatValue.invoke(offsetState) as? Float) ?: return false
        val currentTarget = abi.getStateValue.invoke(targetState)
        if (currentOffset != 0f || currentTarget != null) {
            sessionsMap.putIfAbsent(dismissState, dismissedSentinel(dismissState))
            return false
        }

        val anchorView = abi.viewReader(composer) ?: return false
        if (!animationEnabledProvider(anchorView)) {
            sessionsMap.putIfAbsent(dismissState, dismissedSentinel(dismissState))
            return false
        }

        val measuredNow = readMeasuredHeightPx(abi, dismissState)
        val fallbackOffset = startOffsetProvider(anchorView)
        val provisionalOffset = when {
            measuredNow > 0 -> measuredNow.toFloat()
            fallbackOffset != null && fallbackOffset.isFinite() && fallbackOffset > 0f -> fallbackOffset
            else -> {
                sessionsMap.putIfAbsent(dismissState, dismissedSentinel(dismissState))
                return false
            }
        }

        val dismissLambdaClass = onDismiss?.javaClass
        val session = DrawerSession(
            dismissStateRef = WeakReference(dismissState),
            anchorViewRef = WeakReference(anchorView),
            mountOrder = mountSequence.incrementAndGet(),
            phase = SessionPhase.PENDING_ENTER,
            lastWrittenOffset = provisionalOffset,
            dismissLambdaClass = dismissLambdaClass
        )
        if (sessionsMap.putIfAbsent(dismissState, session) != null) return false
        evictStaleSameSlotSessions(activeList, anchorView, dismissLambdaClass)
        addActiveSession(activeList, session)

        // 首帧组合阶段立刻将位移置到屏幕外，消除首次绘制的 1 帧 y=0 闪烁。
        writeOffset(abi, offsetState, provisionalOffset, flush = false)

        if (!mainThreadCheck()) {
            // 非主线程异常场景：直接恢复 0f 防抽屉滞留屏外。
            writeOffset(abi, offsetState, 0f, flush = false)
            session.lastWrittenOffset = 0f
            session.phase = SessionPhase.OPEN
            return true
        }

        if (measuredNow > 0) {
            startEnterMotion(
                abi = abi,
                session = session,
                anchorView = anchorView,
                startOffsetPx = measuredNow.toFloat(),
                activeList = activeList,
                motionDriver = motionDriver,
                viewInteractiveCheck = viewInteractiveCheck
            )
            return true
        }

        // 等待同帧或下一帧 layout 触发 onSizeChanged 写入真实评论抽屉容器高度，再从真实底边起跑。
        val handle = motionDriver.awaitMeasureAndStartEnter(
            anchorView = anchorView,
            readMeasuredHeight = {
                val state = session.dismissStateRef.get() ?: return@awaitMeasureAndStartEnter 0
                readMeasuredHeightPx(abi, state)
            },
            fallbackStartOffset = provisionalOffset,
            onReady = { resolvedStartPx ->
                if (session.phase != SessionPhase.PENDING_ENTER) return@awaitMeasureAndStartEnter
                val liveView = session.anchorViewRef.get()
                if (liveView == null) {
                    abortPendingEnter(abi, session, activeList)
                    return@awaitMeasureAndStartEnter
                }
                startEnterMotion(
                    abi = abi,
                    session = session,
                    anchorView = liveView,
                    startOffsetPx = resolvedStartPx,
                    activeList = activeList,
                    motionDriver = motionDriver,
                    viewInteractiveCheck = viewInteractiveCheck
                )
            },
            onAbort = {
                abortPendingEnter(abi, session, activeList)
            }
        )
        if (session.phase == SessionPhase.PENDING_ENTER) {
            session.activeMotion = handle
        } else {
            handle.cancel()
        }
        return true
    }

    private fun startEnterMotion(
        abi: ResolvedAbi,
        session: DrawerSession,
        anchorView: View,
        startOffsetPx: Float,
        activeList: MutableList<WeakReference<DrawerSession>>,
        motionDriver: DrawerMotionDriver,
        viewInteractiveCheck: (View) -> Boolean
    ) {
        if (session.phase != SessionPhase.PENDING_ENTER) return
        val dismissState = session.dismissStateRef.get() ?: run {
            session.phase = SessionPhase.DISMISSED
            removeActiveSession(activeList, session)
            return
        }
        val offsetState = runCatching { abi.offsetField.get(dismissState) }.getOrNull() ?: return
        val targetState = runCatching { abi.targetField.get(dismissState) }.getOrNull() ?: return
        val currentTarget = runCatching { abi.getStateValue.invoke(targetState) }.getOrNull()
        val currentOffset = runCatching { abi.getFloatValue.invoke(offsetState) as? Float }.getOrNull()
        if (currentTarget != null ||
            currentOffset == null ||
            abs(currentOffset - session.lastWrittenOffset) > GESTURE_TAKEOVER_SLOP_PX
        ) {
            session.phase = SessionPhase.OPEN
            session.activeMotion = null
            return
        }
        if (!startOffsetPx.isFinite() || startOffsetPx <= 0f) {
            writeOffset(abi, offsetState, 0f, flush = true)
            session.lastWrittenOffset = 0f
            session.phase = SessionPhase.OPEN
            session.activeMotion = null
            return
        }

        session.phase = SessionPhase.ENTERING
        session.lastWrittenOffset = startOffsetPx
        writeOffset(abi, offsetState, startOffsetPx, flush = true)

        val handle = motionDriver.animateOffset(
            anchorView = anchorView,
            fromOffset = startOffsetPx,
            toOffset = 0f,
            durationMs = ENTER_DURATION_MS,
            isEnter = true,
            onUpdate = { animatedOffset ->
                if (session.phase != SessionPhase.ENTERING) return@animateOffset false
                val liveState = session.dismissStateRef.get()
                val liveView = session.anchorViewRef.get()
                if (liveState == null || liveView == null || !viewInteractiveCheck(liveView)) {
                    // 退后台或宿主窗口不可见时立刻落位 0f，避免恢复前台后抽屉停在半空中。
                    val settleOffsetState = liveState?.let {
                        runCatching { abi.offsetField.get(it) }.getOrNull()
                    }
                    if (settleOffsetState != null) {
                        runSafely {
                            session.lastWrittenOffset = 0f
                            writeOffset(abi, settleOffsetState, 0f, flush = true)
                        }
                    }
                    session.activeMotion = null
                    val stillAttached = liveView != null &&
                        runCatching { liveView.isAttachedToWindow }.getOrDefault(false)
                    if (liveState != null && stillAttached) {
                        session.phase = SessionPhase.OPEN
                    } else {
                        session.phase = SessionPhase.DISMISSED
                        removeActiveSession(activeList, session)
                    }
                    return@animateOffset false
                }
                val liveOffsetState = runCatching { abi.offsetField.get(liveState) }.getOrNull()
                    ?: return@animateOffset false
                val liveTargetState = runCatching { abi.targetField.get(liveState) }.getOrNull()
                    ?: return@animateOffset false
                val hostTarget = runCatching { abi.getStateValue.invoke(liveTargetState) }.getOrNull()
                val actualOffset = runCatching { abi.getFloatValue.invoke(liveOffsetState) as? Float }.getOrNull()
                if (hostTarget != null ||
                    actualOffset == null ||
                    abs(actualOffset - session.lastWrittenOffset) > GESTURE_TAKEOVER_SLOP_PX
                ) {
                    // 用户手势拖动或宿主自身已接管位移，立即让位。
                    session.phase = SessionPhase.OPEN
                    session.activeMotion = null
                    return@animateOffset false
                }
                val clamped = animatedOffset.coerceAtLeast(0f)
                session.lastWrittenOffset = clamped
                writeOffset(abi, liveOffsetState, clamped, flush = true)
                true
            },
            onEnd = { completedNormally ->
                if (session.phase != SessionPhase.ENTERING) return@animateOffset
                session.activeMotion = null
                if (completedNormally) {
                    val liveState = session.dismissStateRef.get()
                    val liveOffsetState = liveState?.let { runCatching { abi.offsetField.get(it) }.getOrNull() }
                    if (liveOffsetState != null) {
                        session.lastWrittenOffset = 0f
                        writeOffset(abi, liveOffsetState, 0f, flush = true)
                    }
                }
                session.phase = SessionPhase.OPEN
            }
        )
        if (session.phase == SessionPhase.ENTERING) {
            session.activeMotion = handle
        } else {
            handle.cancel()
        }
    }

    private fun abortPendingEnter(
        abi: ResolvedAbi,
        session: DrawerSession,
        activeList: MutableList<WeakReference<DrawerSession>>
    ) {
        if (session.phase != SessionPhase.PENDING_ENTER) return
        session.activeMotion = null
        val liveState = session.dismissStateRef.get()
        val liveOffsetState = liveState?.let { runCatching { abi.offsetField.get(it) }.getOrNull() }
        if (liveOffsetState != null) {
            runSafely {
                session.lastWrittenOffset = 0f
                writeOffset(abi, liveOffsetState, 0f, flush = true)
            }
        }
        session.phase = SessionPhase.OPEN
        if (liveState == null) {
            session.phase = SessionPhase.DISMISSED
            removeActiveSession(activeList, session)
        }
    }

    internal fun wrapTopBarDismissIfNeeded(
        abi: ResolvedAbi,
        dismissState: Any,
        originalOnDismiss: Any,
        sessionsMap: MutableMap<Any, DrawerSession> = sessions,
        activeList: MutableList<WeakReference<DrawerSession>> = activeSessions,
        animationEnabledProvider: (View) -> Boolean = ::isSystemAnimationEnabled,
        startOffsetProvider: (View) -> Float? = ::resolveViewStartOffsetPx,
        motionDriver: DrawerMotionDriver = defaultMotionDriver,
        viewInteractiveCheck: (View) -> Boolean = ::isViewInteractive,
        mainThreadCheck: () -> Boolean = ::isOnMainThread
    ): Any? {
        val hostFnClass = abi.hostFunction0Class ?: return null
        val hostFnInvoke = abi.hostFunction0Invoke ?: return null
        val hostUnit = abi.hostUnit ?: return null
        val session = sessionsMap[dismissState] ?: return null
        if (session.phase == SessionPhase.DISMISSED) return null

        val cachedOrig = session.cachedTopBarOriginalRef?.get()
        val cachedProxy = session.cachedTopBarProxyRef?.get()
        if (cachedOrig === originalOnDismiss && cachedProxy != null) {
            return cachedProxy
        }

        val sessionRef = WeakReference(session)
        val proxy = Proxy.newProxyInstance(
            hostFnClass.classLoader,
            arrayOf(hostFnClass)
        ) { proxyInstance, method, args ->
            when (method.name) {
                "invoke" -> {
                    val liveSession = sessionRef.get()
                    val commitAction = {
                        runSafely { hostFnInvoke.invoke(originalOnDismiss) }
                    }
                    if (liveSession == null) {
                        runWithCloseBypass(commitAction)
                    } else {
                        val started = requestCoherentClose(
                            abi = abi,
                            session = liveSession,
                            closeKind = CLOSE_KIND_TOPBAR,
                            activeList = activeList,
                            animationEnabledProvider = animationEnabledProvider,
                            startOffsetProvider = startOffsetProvider,
                            motionDriver = motionDriver,
                            viewInteractiveCheck = viewInteractiveCheck,
                            mainThreadCheck = mainThreadCheck,
                            commitClose = commitAction
                        )
                        if (!started) {
                            runWithCloseBypass(commitAction)
                        }
                    }
                    hostUnit
                }
                "equals" -> proxyInstance === args?.getOrNull(0)
                "hashCode" -> System.identityHashCode(proxyInstance)
                "toString" -> "BilSubPageTopBarDismissProxy"
                else -> null
            }
        }
        session.cachedTopBarOriginalRef = WeakReference(originalOnDismiss)
        session.cachedTopBarProxyRef = WeakReference(proxy)
        return proxy
    }

    internal fun interceptSectionClose(
        abi: ResolvedAbi,
        sectionStore: Any,
        action: Any,
        closeKind: Int,
        activeList: MutableList<WeakReference<DrawerSession>> = activeSessions,
        animationEnabledProvider: (View) -> Boolean = ::isSystemAnimationEnabled,
        startOffsetProvider: (View) -> Float? = ::resolveViewStartOffsetPx,
        motionDriver: DrawerMotionDriver = defaultMotionDriver,
        viewInteractiveCheck: (View) -> Boolean = ::isViewInteractive,
        mainThreadCheck: () -> Boolean = ::isOnMainThread
    ): Boolean {
        val dispatchMethod = abi.sectionDispatchMethod ?: return false
        val liveSessions = collectLiveInteractiveSessions(activeList, viewInteractiveCheck)
        if (liveSessions.isEmpty()) return false

        val exactKindMatches = liveSessions.filter { candidate ->
            val lambdaCls = candidate.dismissLambdaClass
            lambdaCls != null && dismissLambdaKindCache[lambdaCls] == closeKind
        }
        val topSession = when {
            exactKindMatches.isNotEmpty() -> exactKindMatches.maxByOrNull { it.mountOrder }
            // 尚无路由类缓存且同时挂了两层抽屉时，仅对顶层 CloseDialogPage 或单层抽屉做动画，
            // 避免误动画顶层对话抽屉来响应底层的 CloseDetailPage。
            liveSessions.size > 1 && closeKind == CLOSE_KIND_DETAIL -> return false
            else -> liveSessions.maxByOrNull { it.mountOrder }
        } ?: return false

        // 若该顶层抽屉已处于收回动画中：同类重复点击/返回直接吸收，异类则放行避免阻塞外层关闭。
        if (topSession.phase == SessionPhase.CLOSING) {
            return topSession.closingKind == closeKind || topSession.closingKind == CLOSE_KIND_TOPBAR
        }

        val lambdaClass = topSession.dismissLambdaClass
        if (lambdaClass != null &&
            (closeKind == CLOSE_KIND_DETAIL || closeKind == CLOSE_KIND_DIALOG) &&
            dismissLambdaKindCache.size < MAX_ACTION_CLASS_CACHE_SIZE
        ) {
            dismissLambdaKindCache.putIfAbsent(lambdaClass, closeKind)
        }

        return requestCoherentClose(
            abi = abi,
            session = topSession,
            closeKind = closeKind,
            activeList = activeList,
            animationEnabledProvider = animationEnabledProvider,
            startOffsetProvider = startOffsetProvider,
            motionDriver = motionDriver,
            viewInteractiveCheck = viewInteractiveCheck,
            mainThreadCheck = mainThreadCheck,
            commitClose = {
                runSafely { dispatchMethod.invoke(sectionStore, action) }
            }
        )
    }

    /**
     * 启动连贯收回动画。
     * 返回 `true` 表示本次关闭已由动画桥接管（结束后保证提交 [commitClose] 或已吸收重复关闭）；
     * 返回 `false` 表示应立即放行原关闭逻辑（fail-open，绝不卡死）。
     */
    internal fun requestCoherentClose(
        abi: ResolvedAbi,
        session: DrawerSession,
        closeKind: Int,
        activeList: MutableList<WeakReference<DrawerSession>> = activeSessions,
        animationEnabledProvider: (View) -> Boolean = ::isSystemAnimationEnabled,
        startOffsetProvider: (View) -> Float? = ::resolveViewStartOffsetPx,
        motionDriver: DrawerMotionDriver = defaultMotionDriver,
        viewInteractiveCheck: (View) -> Boolean = ::isViewInteractive,
        mainThreadCheck: () -> Boolean = ::isOnMainThread,
        commitClose: () -> Unit
    ): Boolean {
        when (session.phase) {
            SessionPhase.CLOSING -> return true
            SessionPhase.DISMISSED -> return false
            SessionPhase.PENDING_ENTER -> {
                // 抽屉首帧尚未入屏，无需浪费收回时长，直接清理并放行立即关闭。
                session.cancelActiveMotion()
                session.clearDetachCleanup()
                session.phase = SessionPhase.DISMISSED
                removeActiveSession(activeList, session)
                return false
            }
            SessionPhase.ENTERING, SessionPhase.OPEN -> Unit
        }

        if (!mainThreadCheck()) {
            markDismissedAndCleanup(session, activeList)
            return false
        }

        val dismissState = session.dismissStateRef.get()
        val anchorView = session.anchorViewRef.get()
        if (dismissState == null || anchorView == null || !viewInteractiveCheck(anchorView)) {
            markDismissedAndCleanup(session, activeList)
            return false
        }
        if (!animationEnabledProvider(anchorView)) {
            markDismissedAndCleanup(session, activeList)
            return false
        }

        val offsetState = runCatching { abi.offsetField.get(dismissState) }.getOrNull() ?: run {
            markDismissedAndCleanup(session, activeList)
            return false
        }
        val targetState = runCatching { abi.targetField.get(dismissState) }.getOrNull() ?: run {
            markDismissedAndCleanup(session, activeList)
            return false
        }
        // 宿主手势松手后 `$3$1$1` 会持有非空 target 并在动画末尾调用 onDismiss；此时绝不二次动画。
        val hostTarget = runCatching { abi.getStateValue.invoke(targetState) }.getOrNull()
        if (hostTarget != null) {
            markDismissedAndCleanup(session, activeList)
            return false
        }

        val currentOffset = (runCatching { abi.getFloatValue.invoke(offsetState) as? Float }.getOrNull())
            ?.takeIf { it.isFinite() }
            ?: run {
                markDismissedAndCleanup(session, activeList)
                return false
            }
        val measuredHeight = readMeasuredHeightPx(abi, dismissState)
        val exitTargetOffset = when {
            measuredHeight > 0 -> measuredHeight.toFloat()
            else -> startOffsetProvider(anchorView)
        }?.takeIf { it.isFinite() && it > 0f } ?: run {
            markDismissedAndCleanup(session, activeList)
            return false
        }

        // 抽屉已经完全滑出底边（如手势拖到底部），直接提交关闭。
        if (currentOffset >= exitTargetOffset - OFF_SCREEN_TOLERANCE_PX) {
            markDismissedAndCleanup(session, activeList)
            return false
        }

        // 中途打断进场动画时无缝衔接当前位移，不跳帧、不回弹。
        session.cancelActiveMotion()
        session.clearDetachCleanup()
        session.phase = SessionPhase.CLOSING
        session.closingKind = closeKind

        val durationMs = computeCloseDurationMs(currentOffset, exitTargetOffset)
        val committed = AtomicBoolean(false)
        val commitOnce: () -> Unit = {
            if (committed.compareAndSet(false, true)) {
                session.activeMotion = null
                session.clearDetachCleanup()
                session.phase = SessionPhase.DISMISSED
                removeActiveSession(activeList, session)
                runWithCloseBypass(commitClose)
            }
        }

        session.detachCleanup = motionDriver.observeDetach(anchorView) {
            session.cancelActiveMotion()
            commitOnce()
        }

        val closeHandle = runCatching {
            motionDriver.animateOffset(
                anchorView = anchorView,
                fromOffset = currentOffset.coerceAtLeast(0f),
                toOffset = exitTargetOffset,
                durationMs = durationMs,
                isEnter = false,
                onUpdate = { animatedOffset ->
                    if (session.phase != SessionPhase.CLOSING) return@animateOffset false
                    val liveState = session.dismissStateRef.get()
                    val liveView = session.anchorViewRef.get()
                    if (liveState == null || liveView == null || !viewInteractiveCheck(liveView)) {
                        commitOnce()
                        return@animateOffset false
                    }
                    val liveOffsetState = runCatching { abi.offsetField.get(liveState) }.getOrNull()
                    if (liveOffsetState == null) {
                        commitOnce()
                        return@animateOffset false
                    }
                    val clamped = animatedOffset.coerceIn(0f, exitTargetOffset)
                    session.lastWrittenOffset = clamped
                    writeOffset(abi, liveOffsetState, clamped, flush = true)
                    true
                },
                onEnd = { _ ->
                    val liveState = session.dismissStateRef.get()
                    val liveOffsetState = liveState?.let { runCatching { abi.offsetField.get(it) }.getOrNull() }
                    if (liveOffsetState != null) {
                        runSafely {
                            session.lastWrittenOffset = exitTargetOffset
                            writeOffset(abi, liveOffsetState, exitTargetOffset, flush = true)
                        }
                    }
                    commitOnce()
                }
            )
        }.onFailure {
            commitOnce()
        }.getOrNull()

        if (closeHandle == null) {
            commitOnce()
            return true
        }
        if (session.phase == SessionPhase.CLOSING) {
            session.activeMotion = closeHandle
        } else {
            closeHandle.cancel()
        }
        return true
    }

    internal fun computeCloseDurationMs(currentOffsetPx: Float, targetHeightPx: Float): Long {
        if (!currentOffsetPx.isFinite() || !targetHeightPx.isFinite() || targetHeightPx <= 0f) {
            return EXIT_DURATION_MS
        }
        val remainingFraction = ((targetHeightPx - currentOffsetPx.coerceAtLeast(0f)) / targetHeightPx)
            .coerceIn(0f, 1f)
        return (EXIT_DURATION_MS * remainingFraction)
            .roundToLong()
            .coerceIn(MIN_EXIT_DURATION_MS, EXIT_DURATION_MS)
    }

    internal fun classifyCloseAction(action: Any): Int {
        val clazz = action.javaClass
        closeActionCache[clazz]?.let { return it }
        val kind = when (runCatching { action.toString() }.getOrNull()) {
            CLOSE_ACTION_DETAIL -> CLOSE_KIND_DETAIL
            CLOSE_ACTION_DIALOG -> CLOSE_KIND_DIALOG
            else -> CLOSE_KIND_OTHER
        }
        if (closeActionCache.size < MAX_ACTION_CLASS_CACHE_SIZE) {
            closeActionCache.putIfAbsent(clazz, kind)
        }
        return kind
    }

    internal fun resolveStartOffsetPx(viewHeightPx: Int, displayHeightPx: Int): Float? {
        val raw = when {
            viewHeightPx > 0 -> viewHeightPx.toFloat()
            displayHeightPx > 0 -> displayHeightPx * FALLBACK_HEIGHT_FRACTION
            else -> return null
        }
        val clamped = if (displayHeightPx > 0) raw.coerceAtMost(displayHeightPx.toFloat()) else raw
        return clamped.takeIf { it.isFinite() && it > 0f }
    }

    internal fun isSystemAnimationEnabled(view: View): Boolean {
        val cached = cachedAnimatorScale
        if (cached.isFinite()) return cached > 0f
        val resolver = runCatching { view.context?.contentResolver }.getOrNull() ?: return true
        val scale = readAnimatorDurationScale(resolver)
        cachedAnimatorScale = scale
        return scale.isFinite() && scale > 0f
    }

    private fun runWithCloseBypass(block: () -> Unit) {
        val prev = bypassCloseIntercept.get()
        bypassCloseIntercept.set(true)
        try {
            block()
        } finally {
            if (prev == null) {
                bypassCloseIntercept.remove()
            } else {
                bypassCloseIntercept.set(prev)
            }
        }
    }

    private fun markDismissedAndCleanup(
        session: DrawerSession,
        activeList: MutableList<WeakReference<DrawerSession>>
    ) {
        session.cancelActiveMotion()
        session.clearDetachCleanup()
        session.phase = SessionPhase.DISMISSED
        removeActiveSession(activeList, session)
    }

    private fun dismissedSentinel(dismissState: Any): DrawerSession =
        DrawerSession(
            dismissStateRef = WeakReference(dismissState),
            anchorViewRef = WeakReference(null),
            mountOrder = 0L,
            phase = SessionPhase.DISMISSED,
            lastWrittenOffset = 0f
        )

    private fun evictStaleSameSlotSessions(
        activeList: MutableList<WeakReference<DrawerSession>>,
        anchorView: View,
        dismissLambdaClass: Class<*>?
    ) {
        if (dismissLambdaClass == null) return
        synchronized(activeList) {
            val iterator = activeList.iterator()
            while (iterator.hasNext()) {
                val item = iterator.next().get()
                if (item == null || item.phase == SessionPhase.DISMISSED) {
                    iterator.remove()
                    continue
                }
                if (item.anchorViewRef.get() === anchorView &&
                    item.dismissLambdaClass == dismissLambdaClass
                ) {
                    item.cancelActiveMotion()
                    item.clearDetachCleanup()
                    item.phase = SessionPhase.DISMISSED
                    iterator.remove()
                }
            }
        }
    }

    private fun addActiveSession(
        activeList: MutableList<WeakReference<DrawerSession>>,
        session: DrawerSession
    ) {
        synchronized(activeList) {
            pruneActiveSessionsLocked(activeList)
            activeList.add(WeakReference(session))
        }
    }

    private fun removeActiveSession(
        activeList: MutableList<WeakReference<DrawerSession>>,
        target: DrawerSession
    ) {
        synchronized(activeList) {
            val iterator = activeList.iterator()
            while (iterator.hasNext()) {
                val item = iterator.next().get()
                if (item == null || item === target || item.phase == SessionPhase.DISMISSED) {
                    iterator.remove()
                }
            }
        }
    }

    private fun collectLiveInteractiveSessions(
        activeList: MutableList<WeakReference<DrawerSession>>,
        viewInteractiveCheck: (View) -> Boolean
    ): List<DrawerSession> = synchronized(activeList) {
        val result = ArrayList<DrawerSession>(activeList.size)
        val iterator = activeList.iterator()
        while (iterator.hasNext()) {
            val session = iterator.next().get()
            val state = session?.dismissStateRef?.get()
            val view = session?.anchorViewRef?.get()
            if (session == null || state == null || view == null || session.phase == SessionPhase.DISMISSED) {
                iterator.remove()
                continue
            }
            if (viewInteractiveCheck(view)) {
                result.add(session)
            }
        }
        result
    }

    private fun pruneActiveSessionsLocked(activeList: MutableList<WeakReference<DrawerSession>>) {
        val iterator = activeList.iterator()
        while (iterator.hasNext()) {
            val session = iterator.next().get()
            if (session == null ||
                session.dismissStateRef.get() == null ||
                session.anchorViewRef.get() == null ||
                session.phase == SessionPhase.DISMISSED
            ) {
                iterator.remove()
            }
        }
    }

    private fun readMeasuredHeightPx(abi: ResolvedAbi, dismissState: Any): Int {
        val field = abi.heightField ?: return 0
        val getter = abi.getIntValue ?: return 0
        val intState = runCatching { field.get(dismissState) }.getOrNull() ?: return 0
        return (runCatching { getter.invoke(intState) as? Int }.getOrNull() ?: 0).coerceAtLeast(0)
    }

    private fun writeOffset(abi: ResolvedAbi, offsetState: Any, value: Float, flush: Boolean) {
        abi.setFloatValue.invoke(offsetState, value)
        if (flush) {
            val companion = abi.snapshotCompanion
            val applyMethod = abi.sendApplyNotifications
            if (companion != null && applyMethod != null) {
                runSafely { applyMethod.invoke(companion) }
            }
        }
    }

    private fun resolveViewStartOffsetPx(view: View): Float? {
        val displayHeight = runCatching {
            view.resources?.displayMetrics?.heightPixels ?: 0
        }.getOrDefault(0)
        return resolveStartOffsetPx(view.height, displayHeight)
    }

    private fun isViewInteractive(view: View): Boolean =
        runCatching { view.isAttachedToWindow && view.windowVisibility == View.VISIBLE }
            .getOrDefault(false)

    private fun isOnMainThread(): Boolean =
        runCatching { Looper.myLooper() == Looper.getMainLooper() }.getOrDefault(false)

    private fun resolveHierarchyMethod(
        root: Class<*>,
        name: String,
        vararg params: Class<*>
    ): Method? {
        val queue = ArrayDeque<Class<*>>()
        val visited = HashSet<Class<*>>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (!visited.add(current)) continue
            KavaMemberLookup.methodOrNull(current, name, *params)?.let { return it }
            current.superclass?.let(queue::add)
            current.interfaces.forEach(queue::add)
        }
        return null
    }

    private fun resolveDismissStateClass(anchorFields: List<Field>, names: AbiNames): Class<*>? {
        val named = anchorFields.singleOrNull { it.name == "\$dismissState" }?.type
        if (named != null && hasDismissStateShape(named, names)) return named
        return anchorFields
            .map { it.type }
            .distinct()
            .singleOrNull { hasDismissStateShape(it, names) }
    }

    private fun hasDismissStateShape(type: Class<*>, names: AbiNames): Boolean {
        if (type.isPrimitive || type.isInterface || type.isArray) return false
        val fields = KavaMemberLookup.declaredFields(type).filterNot { it.isStatic }
        return fields.count { it.type.name == names.mutableFloatState } == 1 &&
            fields.count { it.type.name == names.mutableState } == 1
    }

    private fun resolveReleaseTargetClass(
        anchorFields: List<Field>,
        dismissStateClass: Class<*>
    ): Class<*>? {
        val named = anchorFields.singleOrNull { it.name == "\$target" }?.type
        if (named != null && hasReleaseTargetShape(named)) return named
        return anchorFields
            .map { it.type }
            .distinct()
            .filter { it != dismissStateClass }
            .singleOrNull { hasReleaseTargetShape(it) }
    }

    private fun hasReleaseTargetShape(type: Class<*>): Boolean {
        if (type.isPrimitive || type.isInterface || type.isArray) return false
        return KavaMemberLookup.constructorOrNull(
            type,
            Float::class.javaPrimitiveType!!,
            Boolean::class.javaPrimitiveType!!
        ) != null
    }

    private fun findContainerMethod(
        loader: ClassLoader,
        anchorClass: Class<*>,
        dismissStateClass: Class<*>,
        names: AbiNames,
        explicitOwners: List<String>?
    ): Method? {
        if (explicitOwners != null) {
            return findUniqueContainerMethod(loader, explicitOwners, dismissStateClass, names)
        }
        val directOwners = buildList {
            anchorClass.enclosingClass?.name?.let(::add)
            add("$PAGE_UI_PACKAGE.SubPageSwipeDismissContainerKt")
        }.distinct()
        findUniqueContainerMethod(loader, directOwners, dismissStateClass, names)?.let { return it }

        val singleLetters = buildList {
            for (c in 'a'..'z') add("$PAGE_UI_PACKAGE.$c")
            for (c in 'A'..'Z') add("$PAGE_UI_PACKAGE.$c")
        }
        findUniqueContainerMethod(loader, singleLetters, dismissStateClass, names)?.let { return it }

        // 覆盖 9.11(Z1) / 9.24(b0) 等短混淆双字符类名（字母 + 0..2），再兜底 3..9。
        val commonTwoChar = buildList {
            for (digit in '0'..'2') {
                for (c in 'a'..'z') add("$PAGE_UI_PACKAGE.$c$digit")
                for (c in 'A'..'Z') add("$PAGE_UI_PACKAGE.$c$digit")
            }
        }
        findUniqueContainerMethod(loader, commonTwoChar, dismissStateClass, names)?.let { return it }

        val extendedTwoChar = buildList {
            for (digit in '3'..'9') {
                for (c in 'a'..'z') add("$PAGE_UI_PACKAGE.$c$digit")
                for (c in 'A'..'Z') add("$PAGE_UI_PACKAGE.$c$digit")
            }
        }
        return findUniqueContainerMethod(loader, extendedTwoChar, dismissStateClass, names)
    }

    private fun findUniqueContainerMethod(
        loader: ClassLoader,
        ownerClassNames: List<String>,
        dismissStateClass: Class<*>,
        names: AbiNames
    ): Method? {
        val matches = ownerClassNames.flatMap { className ->
            val owner = KavaMemberLookup.classOrNull(loader, className) ?: return@flatMap emptyList()
            KavaMemberLookup.declaredMethods(owner).filter { method ->
                matchesContainerMethod(method, dismissStateClass, names)
            }
        }
        return matches.singleOrNull()
    }

    private fun matchesContainerMethod(
        method: Method,
        dismissStateClass: Class<*>,
        names: AbiNames
    ): Boolean {
        if (!method.isStatic || method.isBridge || method.isSynthetic) return false
        if (method.returnType != Void.TYPE) return false
        val params = method.parameterTypes
        if (params.size !in 7..8) return false
        return params[0].name == names.function0 &&
            params[1] == Long::class.javaPrimitiveType &&
            params[2] == dismissStateClass &&
            params[3].name == names.modifier &&
            (params[4].name == names.function3 || params[4].name == names.composableLambda) &&
            params[5].name == names.composer &&
            params[6] == Int::class.javaPrimitiveType &&
            (params.size == 7 || params[7] == Int::class.javaPrimitiveType)
    }

    private fun findTopBarMethod(
        owner: Class<*>,
        dismissStateClass: Class<*>,
        names: AbiNames
    ): Method? = KavaMemberLookup.declaredMethods(owner)
        .filter { method -> matchesTopBarMethod(method, dismissStateClass, names) }
        .singleOrNull()

    private fun matchesTopBarMethod(
        method: Method,
        dismissStateClass: Class<*>,
        names: AbiNames
    ): Boolean {
        if (!method.isStatic || method.isBridge || method.isSynthetic) return false
        if (method.returnType != Void.TYPE) return false
        val params = method.parameterTypes
        if (params.size !in 7..8) return false
        return params[0] == String::class.java &&
            params[1].name == names.function0 &&
            params[2].name == names.modifier &&
            params[3] == Boolean::class.javaPrimitiveType &&
            params[4] == dismissStateClass &&
            params[5].name == names.composer &&
            params[6] == Int::class.javaPrimitiveType &&
            (params.size == 7 || params[7] == Int::class.javaPrimitiveType)
    }

    private fun resolveSectionDispatchMethod(loader: ClassLoader, names: AbiNames): Method? {
        val storeClass = KavaMemberLookup.classOrNull(loader, names.sectionStore) ?: return null
        val dispatchCoroutine = KavaMemberLookup.classOrNull(loader, names.sectionDispatchCoroutine)
            ?: return null
        val actionTypes = KavaMemberLookup.declaredFields(dispatchCoroutine)
            .filterNot { it.isStatic }
            .map { it.type }
            .distinct()
            .filter { type ->
                !type.isPrimitive &&
                    type != storeClass &&
                    type != Any::class.java &&
                    !type.name.startsWith("kotlin.coroutines.") &&
                    !type.name.startsWith("kotlinx.coroutines.")
            }
        val actionType = actionTypes.singleOrNull() ?: return null
        return KavaMemberLookup.declaredMethods(storeClass)
            .filter { method ->
                !method.isStatic &&
                    !method.isBridge &&
                    !method.isSynthetic &&
                    !Modifier.isAbstract(method.modifiers) &&
                    method.returnType == Void.TYPE &&
                    method.parameterCount == 1 &&
                    method.parameterTypes[0] == actionType
            }
            .singleOrNull()
    }

    private fun resolveHostUnit(loader: ClassLoader, unitClassName: String): Any? = runCatching {
        val unitClass = KavaMemberLookup.classOrNull(loader, unitClassName) ?: return@runCatching null
        KavaMemberLookup.declaredFields(unitClass, makeAccessible = true)
            .singleOrNull { it.isStatic && it.name == "INSTANCE" && it.type == unitClass }
            ?.get(null)
    }.getOrNull()

    private fun resolveSnapshotApplyNotifications(
        loader: ClassLoader,
        names: AbiNames
    ): Pair<Any, Method>? = runCatching {
        val snapshotClass = KavaMemberLookup.classOrNull(loader, names.snapshotClass) ?: return@runCatching null
        val companionClass = KavaMemberLookup.classOrNull(loader, names.snapshotCompanion)
            ?: return@runCatching null
        val companionInstance = KavaMemberLookup.declaredFields(snapshotClass, makeAccessible = true)
            .singleOrNull { it.isStatic && it.type == companionClass }
            ?.get(null)
            ?: return@runCatching null
        val method = KavaMemberLookup.methodOrNull(companionClass, "sendApplyNotifications")
            ?: return@runCatching null
        companionInstance to method
    }.getOrNull()

    private inline fun runSafely(block: () -> Unit) {
        try {
            block()
        } catch (_: Throwable) {
            // 宿主 UI / 反射安全边界：吞掉非预期异常并由调用方走 fail-open 回退。
        }
    }

    private object AndroidDrawerMotionDriver : DrawerMotionDriver {
        private val enterInterpolator by lazy {
            PathInterpolator(ENTER_CTRL_X1, ENTER_CTRL_Y1, ENTER_CTRL_X2, ENTER_CTRL_Y2)
        }
        private val exitInterpolator by lazy {
            PathInterpolator(EXIT_CTRL_X1, EXIT_CTRL_Y1, EXIT_CTRL_X2, EXIT_CTRL_Y2)
        }

        override fun awaitMeasureAndStartEnter(
            anchorView: View,
            readMeasuredHeight: () -> Int,
            fallbackStartOffset: Float,
            onReady: (Float) -> Unit,
            onAbort: () -> Unit
        ): MotionHandle {
            val done = AtomicBoolean(false)
            val viewRef = WeakReference(anchorView)
            var preDrawListener: ViewTreeObserver.OnPreDrawListener? = null
            var attachListener: View.OnAttachStateChangeListener? = null
            var fallbackRunnable: Runnable? = null
            var remainingWaitFrames = MAX_PRE_DRAW_MEASURE_WAIT_FRAMES

            fun detachAll() {
                val view = viewRef.get()
                preDrawListener?.let { listener ->
                    val vto = view?.viewTreeObserver
                    if (vto != null && vto.isAlive) {
                        runSafely { vto.removeOnPreDrawListener(listener) }
                    }
                }
                preDrawListener = null
                attachListener?.let { listener ->
                    if (view != null) {
                        runSafely { view.removeOnAttachStateChangeListener(listener) }
                    }
                }
                attachListener = null
                fallbackRunnable?.let { runnable ->
                    if (view != null) {
                        runSafely { view.removeCallbacks(runnable) }
                    }
                }
                fallbackRunnable = null
            }

            fun triggerReady(startPx: Float) {
                if (!done.compareAndSet(false, true)) return
                detachAll()
                HostThreadGuard.run("comment.compose.subpage.enter_start") {
                    onReady(startPx)
                }
            }

            fun triggerAbort() {
                if (!done.compareAndSet(false, true)) return
                detachAll()
                HostThreadGuard.run("comment.compose.subpage.enter_abort") {
                    onAbort()
                }
            }

            val attach = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) {
                    triggerAbort()
                }
            }
            attachListener = attach
            runSafely { anchorView.addOnAttachStateChangeListener(attach) }

            val preDraw = ViewTreeObserver.OnPreDrawListener {
                if (done.get()) return@OnPreDrawListener true
                val measured = runCatching { readMeasuredHeight() }.getOrDefault(0)
                if (measured > 0) {
                    triggerReady(measured.toFloat())
                } else if (--remainingWaitFrames <= 0) {
                    triggerReady(fallbackStartOffset)
                }
                true
            }
            preDrawListener = preDraw
            val vto = runCatching { anchorView.viewTreeObserver }.getOrNull()
            if (vto != null && vto.isAlive) {
                runSafely { vto.addOnPreDrawListener(preDraw) }
            }

            // 兜底：若某些宿主容器未触发 PreDraw，仍在下一动画帧启动进场，防止滞留屏外。
            val fallback = Runnable {
                if (done.get()) return@Runnable
                val measured = runCatching { readMeasuredHeight() }.getOrDefault(0)
                triggerReady(if (measured > 0) measured.toFloat() else fallbackStartOffset)
            }
            fallbackRunnable = fallback
            if (runCatching { anchorView.postOnAnimationDelayed(fallback, 48L) }.isFailure) {
                triggerReady(fallbackStartOffset)
            }

            return object : MotionHandle {
                override fun cancel() {
                    if (done.compareAndSet(false, true)) {
                        detachAll()
                    }
                }
            }
        }

        override fun animateOffset(
            anchorView: View,
            fromOffset: Float,
            toOffset: Float,
            durationMs: Long,
            isEnter: Boolean,
            onUpdate: (Float) -> Boolean,
            onEnd: (completedNormally: Boolean) -> Unit
        ): MotionHandle {
            val animator = ValueAnimator.ofFloat(fromOffset, toOffset)
            val cancelled = AtomicBoolean(false)
            val ended = AtomicBoolean(false)
            animator.duration = durationMs
            animator.interpolator = if (isEnter) enterInterpolator else exitInterpolator

            animator.addUpdateListener { anim ->
                if (cancelled.get()) return@addUpdateListener
                HostThreadGuard.run("comment.compose.subpage.anim_tick") {
                    val value = anim.animatedValue as? Float ?: return@run
                    val keepGoing = onUpdate(value)
                    if (!keepGoing && cancelled.compareAndSet(false, true)) {
                        anim.cancel()
                    }
                }
            }
            animator.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    cancelled.set(true)
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (!ended.compareAndSet(false, true)) return
                    HostThreadGuard.run("comment.compose.subpage.anim_end") {
                        onEnd(!cancelled.get())
                    }
                }
            })
            animator.start()

            return object : MotionHandle {
                override fun cancel() {
                    if (cancelled.compareAndSet(false, true)) {
                        runSafely { animator.cancel() }
                    }
                }
            }
        }

        override fun observeDetach(anchorView: View, onDetach: () -> Unit): () -> Unit {
            val fired = AtomicBoolean(false)
            val viewRef = WeakReference(anchorView)
            val listener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) {
                    if (!fired.compareAndSet(false, true)) return
                    runSafely { v.removeOnAttachStateChangeListener(this) }
                    HostThreadGuard.run("comment.compose.subpage.detach_commit") {
                        onDetach()
                    }
                }
            }
            runSafely { anchorView.addOnAttachStateChangeListener(listener) }
            return {
                fired.set(true)
                val view = viewRef.get()
                if (view != null) {
                    runSafely { view.removeOnAttachStateChangeListener(listener) }
                }
            }
        }
    }
}
