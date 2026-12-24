// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.freecopy

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Choreographer
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.PathInterpolator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.CommentComposeViewAccess
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstallResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import com.lumen.coacervation.engine.widget.LumenSpring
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
 * - **背景视口稳态补偿（消除 44dp 上下跳变）**：在 Theseus 宿主通过叠加层重挂载（reparent）将评论
 *   `ComposeView` 上移覆盖 TabBar 期间，于 `CommentPageKt`（仅主评论页：`defaultBits & 0x08 != 0`，
 *   不触碰 `SubPageRoute` 抽屉自身）及多 Tab 场景 `CommentSectionPager` 注入按 `(anchorView, origInsets)`
 *   缓存的 `WindowInsets` 代理，并监听 `anchorView` 祖先链变化与布局回调；重挂载至更高叠层瞬间同步以
 *   宿主 `MutableIntState` + `Snapshot.sendApplyNotifications()` 叠加顶部几何差值，归位时同步归零，
 *   使背后主评论列表与底栏全程像素级静止，TabBar 自然显露并由抽屉平滑覆盖/揭开；不重挂载的宿主
 *   （如 Theseus2 纯 Compose）差值恒为 0，零开销透明直通。
 * - **物理弹簧进退场与连续打断**：基于 `LumenSpring`（`Choreographer` VSync 帧时钟驱动、遵循系统
 *   `ANIMATOR_DURATION_SCALE`）替代僵硬 Bezier 曲线；首帧测量完成即步进初始弹簧帧消除启动死帧；
 *   进场中途反向关闭时无缝承接实时速度（C1 连续）并平滑滑出底边；离窗监听采用主线程 1-hop 复核，
 *   彻底避免宿主同步 `removeView + addView` 重挂载误杀进场或提前提交关闭。
 * - **连贯收回**：在 `SubPageTopBar`（复用每会话缓存的宿主 ClassLoader `Function0` 代理，不触发额外重组）
 *   与 `SectionStore` 分发入口（仅对 `CloseDetailPage` / `CloseDialogPage` 生效，按类缓存 O(1) 判定）
 *   拦截非手势关闭，收回至容器底边后再以 `ThreadLocal` 放行守卫提交原关闭动作；任何异常、真实离窗或
 *   宿主手势已收起时 fail-open 立即放行，绝不卡死。
 */
internal object CommentComposeSubPageAnimBridge {
    private const val TARGET_PACKAGE = "tv.danmaku.bili"
    private const val PAGE_UI_PACKAGE = "kntr.common.comment.page.ui"
    private const val SECTION_UI_PACKAGE = "kntr.common.comment.section.ui"
    private const val SECTION_STORE_CLASS = "kntr.common.comment.section.store.SectionStore"
    private const val SECTION_DISPATCH_COROUTINE = "$SECTION_STORE_CLASS\$dispatch\$1"
    private const val SNAPSHOT_COMPANION_CLASS = "androidx.compose.runtime.snapshots.Snapshot\$Companion"
    private const val SNAPSHOT_CLASS = "androidx.compose.runtime.snapshots.Snapshot"
    private const val COMMENT_PAGE_KT_CLASS = "$PAGE_UI_PACKAGE.CommentPageKt"
    private const val COMMENT_SECTION_PAGER_ANCHOR =
        "$SECTION_UI_PACKAGE.CommentSectionPagerKt\$CommentSectionPager\$4\$1"
    private const val WINDOW_INSETS_CLASS = "androidx.compose.foundation.layout.WindowInsets"
    private const val SNAPSHOT_INT_STATE_KT_CLASS = "androidx.compose.runtime.SnapshotIntStateKt"
    private const val COMMENT_LIST_PANE_COROUTINE_PREFIX =
        "$PAGE_UI_PACKAGE.CommentListPaneKt\$CommentListPane\$"
    private const val COMMENT_LIST_PANE_COROUTINE_MAX_INDEX = 16
    private const val DECORATED_CARD_CLASS = "kntr.common.comment.card.model.DecoratedCard"
    private const val CARD_TYPE_CLASS = "kntr.common.comment.card.model.CardType"
    private const val PAGE_TYPE_CLASS = "kntr.common.comment.common.model.PageType"
    private const val PAGE_TYPE_DETAIL = "DETAIL"
    private const val LAZY_LIST_STATE_CLASS = "androidx.compose.foundation.lazy.LazyListState"
    private const val CONTINUATION_CLASS = "kotlin.coroutines.Continuation"
    private const val FALLBACK_HEIGHT_FRACTION = 0.65f
    private const val GESTURE_TAKEOVER_SLOP_PX = 2f
    private const val OFF_SCREEN_TOLERANCE_PX = 2f
    private const val MAX_PRE_DRAW_MEASURE_WAIT_FRAMES = 3
    private const val MAX_ACTION_CLASS_CACHE_SIZE = 256
    private const val MAX_ANCESTOR_DEPTH = 32
    private const val MAX_VIEWPORT_COMP_HEIGHT_FRACTION = 0.35f
    private const val MAX_VIEWPORT_COMP_FALLBACK_PX = 600
    private const val MAX_RETARGET_DELTA_HEIGHT_FRACTION = 0.45f
    private const val MIN_REFRESH_RATE_HZ = 30f
    private const val MAX_REFRESH_RATE_HZ = 240f
    private const val DEFAULT_REFRESH_RATE_HZ = 60f
    private const val MIN_ANIMATOR_SCALE = 0.05f
    private const val MAX_ANIMATOR_SCALE = 10f

    internal const val COMMENT_PAGE_INSETS_DEFAULT_BIT = 0x04
    internal const val COMMENT_PAGE_TOPBAR_DEFAULT_BIT = 0x08
    internal const val COMPOSE_ARG2_CHANGED_MASK = 0x180

    internal const val ENTER_DURATION_MS = 280L
    internal const val EXIT_DURATION_MS = 220L
    internal const val MIN_EXIT_DURATION_MS = 110L

    internal const val ENTER_SPRING_STIFFNESS = 420f
    internal const val EXIT_SPRING_STIFFNESS = 480f
    internal const val SHEET_SPRING_DAMPING_RATIO = 0.95f
    internal const val EXIT_TARGET_OVERSHOOT_FACTOR = 1.06f
    internal const val MIN_EXIT_OVERSHOOT_PX = 36f
    internal const val ENTER_INITIAL_STEP_SECONDS = 0.012f
    internal const val EXIT_INITIAL_STEP_SECONDS = 0.010f
    internal const val MIN_FRAME_STEP_SEC = 0.001f
    internal const val MAX_FRAME_STEP_SEC = 0.034f
    internal const val MIN_WALL_SAFETY_CAP_MS = 1500L
    internal const val WALL_SAFETY_CAP_MULTIPLIER = 2.5f
    internal const val SETTLE_POSITION_EPSILON_PX = 0.5f
    internal const val SETTLE_VELOCITY_EPSILON_PX_PER_SEC = 40f
    internal const val MAX_ENTER_DURATION_MS = 520L
    internal const val MAX_EXIT_DURATION_MS = 380L
    internal const val REVERSAL_VELOCITY_CARRYOVER = 0.35f
    internal const val MAX_REVERSAL_VELOCITY_PX_PER_SEC = 2400f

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
    internal const val COMMENT_PAGE_VIEWPORT_HOOK_ID = "comment.compose.subpage.viewport_comp"
    internal const val COMMENT_PAGER_VIEWPORT_HOOK_ID = "comment.compose.subpage.pager_viewport_comp"
    internal const val ANCHOR_PRE_ALIGN_HOOK_ID = "comment.compose.subpage.anchor_pre_align"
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
        val function2: String = "kotlin.jvm.functions.Function2",
        val function3: String = "kotlin.jvm.functions.Function3",
        val composableLambda: String = "androidx.compose.runtime.internal.ComposableLambda",
        val composeRuntimePrefix: String = "androidx.compose.runtime.",
        val sectionStore: String = SECTION_STORE_CLASS,
        val sectionDispatchCoroutine: String = SECTION_DISPATCH_COROUTINE,
        val kotlinUnit: String = "kotlin.Unit",
        val snapshotClass: String = SNAPSHOT_CLASS,
        val snapshotCompanion: String = SNAPSHOT_COMPANION_CLASS,
        val commentPageKt: String = COMMENT_PAGE_KT_CLASS,
        val commentSectionPagerAnchor: String = COMMENT_SECTION_PAGER_ANCHOR,
        val windowInsets: String = WINDOW_INSETS_CLASS,
        val snapshotIntStateKt: String = SNAPSHOT_INT_STATE_KT_CLASS,
        val commentListPaneCoroutinePrefix: String = COMMENT_LIST_PANE_COROUTINE_PREFIX,
        val decoratedCardClass: String = DECORATED_CARD_CLASS,
        val cardTypeClass: String = CARD_TYPE_CLASS,
        val pageTypeClass: String = PAGE_TYPE_CLASS,
        val lazyListStateClass: String = LAZY_LIST_STATE_CLASS,
        val continuationClass: String = CONTINUATION_CLASS
    )

    internal class AnchorPreAlignAbi(
        val coroutineConstructor: Constructor<*>,
        val continuationArgIndex: Int,
        val anchorCardIdField: Field,
        val hasLocatedAnchorDelegateField: Field,
        val listStateField: Field,
        val storeField: Field,
        val pageStateField: Field,
        val pageInfoField: Field,
        val pageTypeField: Field,
        val detailPageTypeEnum: Any,
        val pageStateCardsMethod: Method,
        val decoratedCardClass: Class<*>,
        val cardModelField: Field,
        val cardModelIdMethod: Method,
        val requestScrollToItemMethod: Method,
        val getFirstVisibleItemIndexMethod: Method,
        val getFirstVisibleItemScrollOffsetMethod: Method,
        val isScrollInProgressMethod: Method,
        val getStateValueMethod: Method,
        val snapshotCompanion: Any,
        val withoutReadObservationMethod: Method,
        val withoutReadProxy: Any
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
        val sendApplyNotifications: Method? = null,
        val commentPageMethod: Method? = null,
        val commentPageInsetsIndex: Int = 2,
        val commentPageComposerIndex: Int = 12,
        val commentPageChangedIndex: Int = 13,
        val commentPageDefaultBitsIndex: Int = 15,
        val commentSectionPagerMethod: Method? = null,
        val commentPagerInsetsIndex: Int = 2,
        val commentPagerComposerIndex: Int = 12,
        val commentPagerChangedIndex: Int = 13,
        val windowInsetsClass: Class<*>? = null,
        val windowInsetsGetLeft: Method? = null,
        val windowInsetsGetTop: Method? = null,
        val windowInsetsGetRight: Method? = null,
        val windowInsetsGetBottom: Method? = null,
        val mutableIntStateOfMethod: Method? = null,
        val setIntValue: Method? = null,
        val anchorPreAlignAbi: AnchorPreAlignAbi? = null
    ) {
        fun hasViewportCompensationAbi(): Boolean =
            windowInsetsClass != null &&
                windowInsetsGetLeft != null &&
                windowInsetsGetTop != null &&
                windowInsetsGetRight != null &&
                windowInsetsGetBottom != null &&
                mutableIntStateOfMethod != null &&
                getIntValue != null &&
                setIntValue != null

        fun hasAnchorPreAlignAbi(): Boolean = anchorPreAlignAbi != null
    }

    internal enum class SessionPhase {
        PENDING_ENTER,
        ENTERING,
        OPEN,
        CLOSING,
        DISMISSED
    }

    internal data class SpringSample(
        val offsetPx: Float,
        val velocityPxPerSec: Float,
        val settled: Boolean
    )

    internal class SheetSpringMotion(
        val fromOffset: Float,
        val logicalTargetOffset: Float,
        val springTargetOffset: Float,
        val isEnter: Boolean,
        val initialVelocityPxPerSec: Float,
        val maxDurationSec: Float
    ) {
        private val stiffness: Float = if (isEnter) ENTER_SPRING_STIFFNESS else EXIT_SPRING_STIFFNESS
        private var spring = LumenSpring(
            start = fromOffset,
            target = springTargetOffset,
            velocity = initialVelocityPxPerSec,
            stiffness = stiffness,
            dampingRatio = SHEET_SPRING_DAMPING_RATIO
        )
        private var segmentElapsedSec: Float = 0f
        private var totalSpringElapsedSec: Float = 0f
        private var settledImmediately: Boolean = false

        internal val totalElapsedSeconds: Float
            get() = totalSpringElapsedSec

        internal val segmentElapsedSeconds: Float
            get() = segmentElapsedSec

        fun sample(elapsedSec: Float): SpringSample {
            if (settledImmediately) {
                return SpringSample(
                    offsetPx = logicalTargetOffset,
                    velocityPxPerSec = 0f,
                    settled = true
                )
            }
            val t = if (elapsedSec.isFinite()) elapsedSec.coerceAtLeast(0f) else maxDurationSec
            return evaluateAt(segmentSec = t, totalSec = t)
        }

        fun advance(dtSpringSec: Float): SpringSample {
            if (settledImmediately) {
                return SpringSample(
                    offsetPx = logicalTargetOffset,
                    velocityPxPerSec = 0f,
                    settled = true
                )
            }
            val safeDt = if (dtSpringSec.isFinite() && dtSpringSec > 0f) dtSpringSec else 0f
            segmentElapsedSec += safeDt
            totalSpringElapsedSec += safeDt
            val sample = evaluateAt(segmentSec = segmentElapsedSec, totalSec = totalSpringElapsedSec)
            if (sample.settled) {
                settledImmediately = true
            }
            return sample
        }

        /**
         * 屏幕空间 C0 位置 + C1 速度连续解析重定向：仅重置局部段时长 [segmentElapsedSec]，
         * 保留单调累计总时长 [totalSpringElapsedSec] 受全局截止上限约束；
         * 当容器下移把位移钳至 0 且继续上冲时立即落定，避免负半轴钳平空转。
         */
        fun retarget(newOffsetPx: Float, newVelocityPxPerSec: Float): SpringSample {
            if (settledImmediately || totalSpringElapsedSec >= maxDurationSec) {
                settledImmediately = true
                return SpringSample(
                    offsetPx = logicalTargetOffset,
                    velocityPxPerSec = 0f,
                    settled = true
                )
            }
            val safeOffset = if (newOffsetPx.isFinite()) newOffsetPx.coerceAtLeast(0f) else logicalTargetOffset
            val safeVel = if (newVelocityPxPerSec.isFinite()) newVelocityPxPerSec else 0f
            if (isEnter && safeOffset <= SETTLE_POSITION_EPSILON_PX && safeVel <= 0f) {
                settledImmediately = true
                return SpringSample(
                    offsetPx = logicalTargetOffset,
                    velocityPxPerSec = 0f,
                    settled = true
                )
            }
            spring = LumenSpring(
                start = safeOffset,
                target = springTargetOffset,
                velocity = safeVel,
                stiffness = stiffness,
                dampingRatio = SHEET_SPRING_DAMPING_RATIO
            )
            segmentElapsedSec = 0f
            return SpringSample(
                offsetPx = safeOffset,
                velocityPxPerSec = safeVel,
                settled = false
            )
        }

        private fun evaluateAt(segmentSec: Float, totalSec: Float): SpringSample {
            val rawPos = spring.value(segmentSec)
            val rawVel = spring.velocity(segmentSec)
            if (!rawPos.isFinite() || !rawVel.isFinite() || totalSec >= maxDurationSec) {
                return SpringSample(
                    offsetPx = logicalTargetOffset,
                    velocityPxPerSec = 0f,
                    settled = true
                )
            }
            return if (isEnter) {
                val crossedTop = rawPos <= 0f && rawVel <= 0f
                val settled = crossedTop ||
                    (abs(rawPos - logicalTargetOffset) <= SETTLE_POSITION_EPSILON_PX &&
                        abs(rawVel) <= SETTLE_VELOCITY_EPSILON_PX_PER_SEC)
                val pos = if (settled) logicalTargetOffset else rawPos.coerceAtLeast(0f)
                SpringSample(pos, if (settled) 0f else rawVel, settled)
            } else {
                val crossedBottom = rawPos >= logicalTargetOffset - OFF_SCREEN_TOLERANCE_PX && rawVel >= 0f
                val settled = crossedBottom ||
                    (abs(rawPos - springTargetOffset) <= SETTLE_POSITION_EPSILON_PX &&
                        abs(rawVel) <= SETTLE_VELOCITY_EPSILON_PX_PER_SEC)
                val pos = if (settled) logicalTargetOffset else rawPos.coerceIn(0f, logicalTargetOffset)
                SpringSample(pos, if (settled) rawVel.coerceAtLeast(0f) else rawVel, settled)
            }
        }
    }

    internal interface MotionHandle {
        fun cancel()
        fun retarget(newOffsetPx: Float, newVelocityPxPerSec: Float): SpringSample? = null
    }

    internal interface EnterSyncHandle {
        fun requestDetachVerify()
        fun dispose()
    }

    internal interface FrameScheduler {
        fun postFrame(callback: (frameTimeNanos: Long) -> Unit): () -> Unit
        fun nowNanos(): Long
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
            initialVelocityPxPerSec: Float = 0f,
            onUpdate: (offsetPx: Float, velocityPxPerSec: Float) -> Boolean,
            onEnd: (completedNormally: Boolean) -> Unit
        ): MotionHandle

        fun observeDetach(anchorView: View, onDetach: () -> Unit): () -> Unit

        fun observeEnterFrameSync(
            anchorView: View,
            onPreDraw: () -> Unit,
            onConfirmedDetach: () -> Unit
        ): EnterSyncHandle? = null
    }

    internal interface ViewportGeometryReader {
        fun collectAncestors(view: View): List<View>
        fun readScreenTopY(view: View): Int?
        fun isLaidOutAttached(view: View): Boolean
        fun readPaddingTop(view: View): Int
        fun readDisplayHeightPx(view: View): Int
        fun isWindowRoot(view: View): Boolean = false
    }

    internal class AncestorSnapshot(
        val viewRef: WeakReference<View>,
        val offsetInAncestorPx: Int
    )

    internal class ViewportCompensationTracker(
        val topCompIntState: Any
    ) {
        @Volatile
        var listenersAttached: Boolean = false

        @Volatile
        var lastWrittenCompPx: Int = 0

        @Volatile
        var lastNormalAnchorTopPx: Int = Int.MIN_VALUE

        @Volatile
        var reparented: Boolean = false

        @Volatile
        var reparentedFromParentRef: WeakReference<View>? = null

        @Volatile
        var reparentedOffsetInParentPx: Int = 0

        @Volatile
        var normalAncestors: List<AncestorSnapshot> = emptyList()

        @Volatile
        var cachedOrigInsetsRef: WeakReference<Any>? = null

        @Volatile
        var cachedProxyRef: WeakReference<Any>? = null

        @Volatile
        var cachedNullOrigProxyRef: WeakReference<Any>? = null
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
        var lastVelocityPxPerSec: Float = 0f

        @Volatile
        var lastAnchorScreenTopY: Int = Int.MIN_VALUE

        @Volatile
        var lateReparentAbsorbed: Boolean = false

        @Volatile
        var activeMotion: MotionHandle? = null

        @Volatile
        var enterSyncHandle: EnterSyncHandle? = null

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

        fun clearEnterSyncHandle() {
            val handle = enterSyncHandle
            enterSyncHandle = null
            runSafely { handle?.dispose() }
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
    private val viewportTrackers: MutableMap<View, ViewportCompensationTracker> =
        Collections.synchronizedMap(WeakHashMap())
    private val preAlignedAnchors: MutableMap<Any, Long> =
        Collections.synchronizedMap(WeakHashMap())
    private val closeActionCache = ConcurrentHashMap<Class<*>, Int>()
    private val dismissLambdaKindCache = ConcurrentHashMap<Class<*>, Int>()
    private val bypassCloseIntercept = ThreadLocal<Boolean>()
    private val withoutReadObservationBlock = ThreadLocal<(() -> Unit)?>()

    private val defaultMotionDriver: DrawerMotionDriver = AndroidDrawerMotionDriver
    private val defaultGeometryReader: ViewportGeometryReader = AndroidViewportGeometryReader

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
        installed.set(false)
        synchronized(sessions) {
            sessions.values.forEach { session ->
                session.cancelActiveMotion()
                session.clearEnterSyncHandle()
                session.clearDetachCleanup()
            }
            sessions.clear()
        }
        synchronized(activeSessions) { activeSessions.clear() }
        synchronized(viewportTrackers) { viewportTrackers.clear() }
        synchronized(preAlignedAnchors) { preAlignedAnchors.clear() }
        closeActionCache.clear()
        dismissLambdaKindCache.clear()
        bypassCloseIntercept.remove()
        withoutReadObservationBlock.remove()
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
        val result = install(environment = environment, abi = abi)
        if (result !is FeatureInstallResult.Installed) {
            installed.set(false)
        }
        return result
    }

    internal fun install(
        environment: HookEnvironment,
        abi: ResolvedAbi
    ): FeatureInstallResult {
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

        val commentPageMethod = abi.commentPageMethod
        if (commentPageMethod != null && abi.hasViewportCompensationAbi()) {
            expectedCount++
            val pageViewportInstalled = runCatching {
                environment.registrar.exact(
                    COMMENT_PAGE_VIEWPORT_HOOK_ID,
                    commentPageMethod.declaringClass,
                    commentPageMethod.name,
                    *commentPageMethod.parameterTypes
                ) {
                    before {
                        runCatching {
                            val defaultBits = (argOrNull(abi.commentPageDefaultBitsIndex) as? Int) ?: 0
                            // 仅补偿未传 topBar 的主评论页（defaultBits & 0x08 != 0）；
                            // SubPageRoute 抽屉必传 SubPageTopBar，多 Tab 内部页必传空 lambda，均不受影响。
                            if (!shouldCompensateCommentPage(defaultBits)) return@runCatching
                            val composer = argOrNull(abi.commentPageComposerIndex) ?: return@runCatching
                            val anchorView = abi.viewReader(composer) ?: return@runCatching
                            val originalInsets = argOrNull(abi.commentPageInsetsIndex)
                            val wrapped = wrapViewportWindowInsetsIfNeeded(
                                abi = abi,
                                anchorView = anchorView,
                                originalInsets = originalInsets,
                                trackersMap = viewportTrackers
                            ) ?: return@runCatching
                            if (wrapped !== originalInsets) {
                                setArg(abi.commentPageInsetsIndex, wrapped)
                                val clearedDefaults = clearInsetsDefaultBit(defaultBits)
                                if (clearedDefaults != defaultBits) {
                                    setArg(abi.commentPageDefaultBitsIndex, clearedDefaults)
                                }
                                val changed = (argOrNull(abi.commentPageChangedIndex) as? Int) ?: 0
                                val clearedChanged = clearInsetsChangedBits(changed)
                                if (clearedChanged != changed) {
                                    setArg(abi.commentPageChangedIndex, clearedChanged)
                                }
                            }
                        }.onFailure {
                            environment.logError(
                                "comment_compose_subpage_viewport_runtime",
                                "[BIL] 评论主列表视口补偿挂接失败，已安全回退宿主默认布局"
                            )
                        }
                    }
                }
                true
            }.onFailure {
                environment.logError(
                    "comment_compose_subpage_viewport_register",
                    "[BIL] 评论主列表视口补偿桥注册失败"
                )
            }.getOrDefault(false)
            if (pageViewportInstalled) installedCount++
        }

        val commentPagerMethod = abi.commentSectionPagerMethod
        if (commentPagerMethod != null && abi.hasViewportCompensationAbi()) {
            expectedCount++
            val pagerViewportInstalled = runCatching {
                environment.registrar.exact(
                    COMMENT_PAGER_VIEWPORT_HOOK_ID,
                    commentPagerMethod.declaringClass,
                    commentPagerMethod.name,
                    *commentPagerMethod.parameterTypes
                ) {
                    before {
                        runCatching {
                            val composer = argOrNull(abi.commentPagerComposerIndex) ?: return@runCatching
                            val anchorView = abi.viewReader(composer) ?: return@runCatching
                            val originalInsets = argOrNull(abi.commentPagerInsetsIndex) ?: return@runCatching
                            val wrapped = wrapViewportWindowInsetsIfNeeded(
                                abi = abi,
                                anchorView = anchorView,
                                originalInsets = originalInsets,
                                trackersMap = viewportTrackers
                            ) ?: return@runCatching
                            if (wrapped !== originalInsets) {
                                setArg(abi.commentPagerInsetsIndex, wrapped)
                                val changed = (argOrNull(abi.commentPagerChangedIndex) as? Int) ?: 0
                                val clearedChanged = clearInsetsChangedBits(changed)
                                if (clearedChanged != changed) {
                                    setArg(abi.commentPagerChangedIndex, clearedChanged)
                                }
                            }
                        }.onFailure {
                            environment.logError(
                                "comment_compose_subpage_pager_viewport_runtime",
                                "[BIL] 多标签评论区视口补偿挂接失败，已安全回退宿主默认布局"
                            )
                        }
                    }
                }
                true
            }.onFailure {
                environment.logError(
                    "comment_compose_subpage_pager_viewport_register",
                    "[BIL] 多标签评论区视口补偿桥注册失败"
                )
            }.getOrDefault(false)
            if (pagerViewportInstalled) installedCount++
        }

        val anchorPreAlignAbi = abi.anchorPreAlignAbi
        if (anchorPreAlignAbi != null) {
            expectedCount++
            val anchorPreAlignInstalled = runCatching {
                environment.registrar.constructor(
                    ANCHOR_PRE_ALIGN_HOOK_ID,
                    anchorPreAlignAbi.coroutineConstructor
                ) {
                    after {
                        runCatching {
                            val instance = thisObject ?: return@runCatching
                            val continuationArg = argOrNull(anchorPreAlignAbi.continuationArgIndex)
                            if (continuationArg != null) return@runCatching
                            HostThreadGuard.run("comment.compose.subpage.anchor_pre_align") {
                                preAlignDetailAnchorIfNeeded(
                                    abi = anchorPreAlignAbi,
                                    coroutineInstance = instance,
                                    continuationArg = null,
                                    preAlignedMap = preAlignedAnchors
                                )
                            }
                        }.onFailure {
                            environment.logError(
                                "comment_compose_subpage_anchor_pre_align_runtime",
                                "[BIL] 二级回复锚点首帧预对齐失败，已安全回退宿主默认定位"
                            )
                        }
                    }
                }
                true
            }.onFailure {
                environment.logError(
                    "comment_compose_subpage_anchor_pre_align_register",
                    "[BIL] 二级回复锚点首帧预对齐桥注册失败"
                )
            }.getOrDefault(false)
            if (anchorPreAlignInstalled) installedCount++
        }

        return FeatureInstallResult.Installed(installedCount, complete = installedCount == expectedCount)
    }

    internal fun resolveAbi(
        loader: ClassLoader,
        names: AbiNames = AbiNames(),
        candidateOwners: List<String>? = null,
        candidatePagerOwners: List<String>? = null,
        viewReader: (Any) -> View?,
        candidateAnchorCoroutines: List<String>? = null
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
        val mutableIntStateClass = heightField?.type
            ?: KavaMemberLookup.classOrNull(loader, names.mutableIntState)
        val getIntValue = mutableIntStateClass?.let { cls ->
            resolveHierarchyMethod(cls, "getIntValue")
                ?.takeIf { it.returnType == Int::class.javaPrimitiveType }
        }
        val setIntValue = mutableIntStateClass?.let { cls ->
            resolveHierarchyMethod(cls, "setIntValue", Int::class.javaPrimitiveType!!)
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
        val topBarFunction0Class = topBarMethod?.parameterTypes?.getOrNull(1)
            ?.takeIf { it.isInterface }
        val hostFunction0Class = topBarFunction0Class
            ?: KavaMemberLookup.classOrNull(loader, names.function0)?.takeIf { it.isInterface }
        val hostFunction0Invoke = topBarFunction0Class?.let { iface ->
            resolveHierarchyMethod(iface, "invoke")
        }
        val hostUnit = resolveHostUnit(loader, names.kotlinUnit)
        val sectionDispatchMethod = resolveSectionDispatchMethod(loader, names)
        val snapshotCompanionAbi = resolveSnapshotCompanionAbi(loader, names)
        val commentPageMethod = resolveCommentPageMethod(loader, names)
        val commentSectionPagerMethod = resolveCommentSectionPagerMethod(
            loader = loader,
            names = names,
            explicitOwners = candidatePagerOwners
        )
        val windowInsetsAbi = resolveWindowInsetsAbi(loader, names)
        val mutableIntStateOfMethod = mutableIntStateClass?.let { cls ->
            resolveMutableIntStateOf(loader, names, cls)
        }
        val anchorPreAlignAbi = resolveAnchorPreAlignAbi(
            loader = loader,
            names = names,
            snapshotCompanionAbi = snapshotCompanionAbi,
            hostFunction0Class = hostFunction0Class,
            hostUnit = hostUnit,
            getStateValue = getStateValue,
            explicitCandidates = candidateAnchorCoroutines
        )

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
            hostFunction0Class = topBarFunction0Class,
            hostFunction0Invoke = hostFunction0Invoke,
            hostUnit = hostUnit,
            sectionDispatchMethod = sectionDispatchMethod,
            snapshotCompanion = snapshotCompanionAbi?.companionInstance,
            sendApplyNotifications = snapshotCompanionAbi?.sendApplyNotifications,
            commentPageMethod = commentPageMethod,
            commentSectionPagerMethod = commentSectionPagerMethod,
            windowInsetsClass = windowInsetsAbi?.insetsClass,
            windowInsetsGetLeft = windowInsetsAbi?.getLeft,
            windowInsetsGetTop = windowInsetsAbi?.getTop,
            windowInsetsGetRight = windowInsetsAbi?.getRight,
            windowInsetsGetBottom = windowInsetsAbi?.getBottom,
            mutableIntStateOfMethod = mutableIntStateOfMethod,
            setIntValue = setIntValue,
            anchorPreAlignAbi = anchorPreAlignAbi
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
        mainThreadCheck: () -> Boolean = ::isOnMainThread,
        geometry: ViewportGeometryReader = defaultGeometryReader,
        viewAttachedCheck: (View) -> Boolean = ::isViewAttached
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
            mainThreadCheck = mainThreadCheck,
            geometry = geometry,
            viewAttachedCheck = viewAttachedCheck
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
        mainThreadCheck: () -> Boolean = ::isOnMainThread,
        geometry: ViewportGeometryReader = defaultGeometryReader,
        viewAttachedCheck: (View) -> Boolean = ::isViewAttached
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
        val displayHeightPx = geometry.readDisplayHeightPx(anchorView)
        val readyFallbackOffset = when {
            measuredNow > 0 -> measuredNow.toFloat()
            fallbackOffset != null && fallbackOffset.isFinite() && fallbackOffset > 0f -> fallbackOffset
            else -> {
                sessionsMap.putIfAbsent(dismissState, dismissedSentinel(dismissState))
                return false
            }
        }
        val provisionalOffset = resolveProvisionalOffscreenOffsetPx(
            measuredHeightPx = measuredNow,
            fallbackStartOffsetPx = readyFallbackOffset,
            displayHeightPx = displayHeightPx
        ) ?: run {
            sessionsMap.putIfAbsent(dismissState, dismissedSentinel(dismissState))
            return false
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
        evictStaleSameSlotSessions(abi, activeList, anchorView, dismissLambdaClass)
        addActiveSession(activeList, session)

        // 首帧组合阶段立刻将位移置到严格屏底外（>= displayHeight），避免重挂载前旧高偏小导致底边露头。
        writeOffset(abi, offsetState, provisionalOffset, flush = false)

        if (!mainThreadCheck()) {
            // 非主线程异常场景：直接恢复 0f 防抽屉滞留屏外。
            writeOffset(abi, offsetState, 0f, flush = true)
            session.lastWrittenOffset = 0f
            session.phase = SessionPhase.OPEN
            return true
        }

        // 统一交由同帧 OnPreDraw 在 layout（含 tss2.onLayout）完成后起跑，避免在组合期重入 flushSnapshot
        // 或读到重挂载前的旧容器高度；因首帧严格藏于屏底外且遮罩全透明，放行绘制不会露头也不阻塞视频。
        val handle = runCatching {
            motionDriver.awaitMeasureAndStartEnter(
                anchorView = anchorView,
                readMeasuredHeight = {
                    val state = session.dismissStateRef.get() ?: return@awaitMeasureAndStartEnter 0
                    readMeasuredHeightPx(abi, state)
                },
                fallbackStartOffset = readyFallbackOffset,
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
                        viewInteractiveCheck = viewInteractiveCheck,
                        geometry = geometry,
                        viewAttachedCheck = viewAttachedCheck
                    )
                },
                onAbort = {
                    abortPendingEnter(abi, session, activeList)
                }
            )
        }.onFailure {
            abortPendingEnter(abi, session, activeList)
        }.getOrNull()
        if (handle == null) {
            return true
        }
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
        viewInteractiveCheck: (View) -> Boolean,
        geometry: ViewportGeometryReader = defaultGeometryReader,
        viewAttachedCheck: (View) -> Boolean = ::isViewAttached,
        initialAnchorScreenTopY: Int = Int.MIN_VALUE
    ) {
        if (session.phase != SessionPhase.PENDING_ENTER) return
        val dismissState = session.dismissStateRef.get() ?: run {
            session.clearEnterSyncHandle()
            session.phase = SessionPhase.DISMISSED
            removeActiveSession(activeList, session)
            return
        }
        val offsetState = runCatching { abi.offsetField.get(dismissState) }.getOrNull()
        val targetState = runCatching { abi.targetField.get(dismissState) }.getOrNull()
        if (offsetState == null || targetState == null) {
            abortPendingEnter(abi, session, activeList)
            return
        }
        val currentTarget = runCatching { abi.getStateValue.invoke(targetState) }.getOrNull()
        val currentOffset = runCatching { abi.getFloatValue.invoke(offsetState) as? Float }.getOrNull()
        if (currentTarget != null ||
            currentOffset == null ||
            abs(currentOffset - session.lastWrittenOffset) > GESTURE_TAKEOVER_SLOP_PX
        ) {
            session.clearEnterSyncHandle()
            session.phase = SessionPhase.OPEN
            session.activeMotion = null
            return
        }
        if (!startOffsetPx.isFinite() || startOffsetPx <= 0f) {
            session.clearEnterSyncHandle()
            writeOffset(abi, offsetState, 0f, flush = true)
            session.lastWrittenOffset = 0f
            session.lastVelocityPxPerSec = 0f
            session.phase = SessionPhase.OPEN
            session.activeMotion = null
            return
        }

        session.phase = SessionPhase.ENTERING
        session.lastWrittenOffset = startOffsetPx
        session.lastVelocityPxPerSec = 0f
        session.lastAnchorScreenTopY = when {
            initialAnchorScreenTopY != Int.MIN_VALUE -> initialAnchorScreenTopY
            geometry.isLaidOutAttached(anchorView) -> geometry.readScreenTopY(anchorView) ?: Int.MIN_VALUE
            else -> Int.MIN_VALUE
        }
        // 不在此处提前 flushSnapshot：避免与首帧 animateOffset 形成双次全局快照刷新及 Choreographer FIFO 倒挂。
        writeOffset(abi, offsetState, startOffsetPx, flush = false)

        val enterSync = runCatching {
            motionDriver.observeEnterFrameSync(
                anchorView = anchorView,
                onPreDraw = {
                    syncEnterScreenTopOnPreDraw(
                        abi = abi,
                        session = session,
                        geometry = geometry,
                        activeList = activeList
                    )
                },
                onConfirmedDetach = {
                    handleConfirmedEnterDetach(abi, session, activeList)
                }
            )
        }.getOrNull()
        session.clearEnterSyncHandle()
        session.enterSyncHandle = enterSync

        val handle = runCatching {
            motionDriver.animateOffset(
                anchorView = anchorView,
                fromOffset = startOffsetPx,
                toOffset = 0f,
                durationMs = ENTER_DURATION_MS,
                isEnter = true,
                initialVelocityPxPerSec = 0f,
                onUpdate = { animatedOffset, velocityPxPerSec ->
                    if (session.phase != SessionPhase.ENTERING) return@animateOffset false
                    val liveState = session.dismissStateRef.get()
                    val liveView = session.anchorViewRef.get()
                    if (liveState == null || liveView == null) {
                        session.clearEnterSyncHandle()
                        session.activeMotion = null
                        session.lastVelocityPxPerSec = 0f
                        session.phase = SessionPhase.DISMISSED
                        removeActiveSession(activeList, session)
                        return@animateOffset false
                    }
                    if (!viewInteractiveCheck(liveView)) {
                        val stillAttached = viewAttachedCheck(liveView)
                        val liveSync = session.enterSyncHandle
                        if (!stillAttached && liveSync != null) {
                            // 可能是 Theseus1 同步 removeView + addView 重挂载叠层：走 1-hop 复核防误杀。
                            liveSync.requestDetachVerify()
                            return@animateOffset true
                        }
                        // 退后台（仍附着但不可见）或无同步器保护时立刻落位 0f，避免恢复前台后抽屉停在半空中。
                        val settleOffsetState = runCatching { abi.offsetField.get(liveState) }.getOrNull()
                        if (settleOffsetState != null) {
                            runSafely {
                                session.lastWrittenOffset = 0f
                                session.lastVelocityPxPerSec = 0f
                                writeOffset(abi, settleOffsetState, 0f, flush = true)
                            }
                        }
                        session.clearEnterSyncHandle()
                        session.activeMotion = null
                        if (stillAttached) {
                            session.phase = SessionPhase.OPEN
                        } else {
                            session.phase = SessionPhase.DISMISSED
                            removeActiveSession(activeList, session)
                        }
                        return@animateOffset false
                    }
                    val liveOffsetState = runCatching { abi.offsetField.get(liveState) }.getOrNull() ?: run {
                        session.clearEnterSyncHandle()
                        session.phase = SessionPhase.OPEN
                        session.lastVelocityPxPerSec = 0f
                        session.activeMotion = null
                        return@animateOffset false
                    }
                    val liveTargetState = runCatching { abi.targetField.get(liveState) }.getOrNull() ?: run {
                        runSafely {
                            session.lastWrittenOffset = 0f
                            session.lastVelocityPxPerSec = 0f
                            writeOffset(abi, liveOffsetState, 0f, flush = true)
                        }
                        session.clearEnterSyncHandle()
                        session.phase = SessionPhase.OPEN
                        session.activeMotion = null
                        return@animateOffset false
                    }
                    val hostTarget = runCatching { abi.getStateValue.invoke(liveTargetState) }.getOrNull()
                    val actualOffset = runCatching { abi.getFloatValue.invoke(liveOffsetState) as? Float }.getOrNull()
                    if (hostTarget != null ||
                        actualOffset == null ||
                        abs(actualOffset - session.lastWrittenOffset) > GESTURE_TAKEOVER_SLOP_PX
                    ) {
                        // 用户手势拖动或宿主自身已接管位移，立即让位。
                        session.clearEnterSyncHandle()
                        session.phase = SessionPhase.OPEN
                        session.lastVelocityPxPerSec = 0f
                        session.activeMotion = null
                        return@animateOffset false
                    }
                    val clamped = animatedOffset.coerceAtLeast(0f)
                    session.lastWrittenOffset = clamped
                    session.lastVelocityPxPerSec = if (velocityPxPerSec.isFinite()) velocityPxPerSec else 0f
                    writeOffset(abi, liveOffsetState, clamped, flush = true)
                    true
                },
                onEnd = { completedNormally ->
                    if (session.phase != SessionPhase.ENTERING) return@animateOffset
                    session.clearEnterSyncHandle()
                    session.activeMotion = null
                    session.lastVelocityPxPerSec = 0f
                    val liveState = session.dismissStateRef.get()
                    val liveView = session.anchorViewRef.get()
                    if (completedNormally) {
                        val liveOffsetState = liveState?.let { runCatching { abi.offsetField.get(it) }.getOrNull() }
                        if (liveOffsetState != null) {
                            session.lastWrittenOffset = 0f
                            writeOffset(abi, liveOffsetState, 0f, flush = true)
                        }
                    }
                    if (liveState == null || liveView == null || (!viewInteractiveCheck(liveView) && !viewAttachedCheck(liveView))) {
                        session.phase = SessionPhase.DISMISSED
                        removeActiveSession(activeList, session)
                    } else {
                        session.phase = SessionPhase.OPEN
                    }
                }
            )
        }.onFailure {
            session.clearEnterSyncHandle()
            session.activeMotion = null
            session.lastWrittenOffset = 0f
            session.lastVelocityPxPerSec = 0f
            runSafely { writeOffset(abi, offsetState, 0f, flush = true) }
            session.phase = SessionPhase.OPEN
        }.getOrNull()
        if (handle == null) return
        if (session.phase == SessionPhase.ENTERING) {
            session.activeMotion = handle
        } else {
            session.clearEnterSyncHandle()
            handle.cancel()
        }
    }

    /**
     * 进场途中同帧 OnPreDraw 屏幕坐标守恒：在全部 layout（含 `tss2.c()` 二次 layout）完成之后、
     * 本帧 `performDraw()` 之前单次检测 `anchorView` 顶边位移 `Δtop = oldTop - liveTop`，
     * 对 `LumenSpring` 做 C0 位置 + C1 速度解析重定向并更新 Draw 阶段 `graphicsLayer.translationY`。
     */
    internal fun syncEnterScreenTopOnPreDraw(
        abi: ResolvedAbi,
        session: DrawerSession,
        geometry: ViewportGeometryReader = defaultGeometryReader,
        activeList: MutableList<WeakReference<DrawerSession>> = activeSessions
    ): Boolean {
        if (session.phase != SessionPhase.ENTERING) return false
        val liveView = session.anchorViewRef.get() ?: return false
        val liveState = session.dismissStateRef.get() ?: run {
            markDismissedAndCleanup(session, activeList)
            return false
        }
        if (!geometry.isLaidOutAttached(liveView)) return false
        val liveTop = geometry.readScreenTopY(liveView) ?: return false
        val prevTop = session.lastAnchorScreenTopY
        if (prevTop == Int.MIN_VALUE) {
            session.lastAnchorScreenTopY = liveTop
            return false
        }
        val deltaTop = prevTop - liveTop
        if (deltaTop == 0) return false

        val displayHeight = geometry.readDisplayHeightPx(liveView)
        val maxDelta = if (displayHeight > 0) {
            (displayHeight * MAX_RETARGET_DELTA_HEIGHT_FRACTION).toInt().coerceAtLeast(1)
        } else {
            MAX_VIEWPORT_COMP_FALLBACK_PX
        }
        if (abs(deltaTop) > maxDelta) {
            session.lastAnchorScreenTopY = liveTop
            return false
        }

        val offsetState = runCatching { abi.offsetField.get(liveState) }.getOrNull() ?: return false
        val targetState = runCatching { abi.targetField.get(liveState) }.getOrNull() ?: return false
        val hostTarget = runCatching { abi.getStateValue.invoke(targetState) }.getOrNull()
        val actualOffset = runCatching { abi.getFloatValue.invoke(offsetState) as? Float }.getOrNull()
        if (hostTarget != null ||
            actualOffset == null ||
            abs(actualOffset - session.lastWrittenOffset) > GESTURE_TAKEOVER_SLOP_PX
        ) {
            session.lastAnchorScreenTopY = liveTop
            return false
        }

        val remappedOffset = (session.lastWrittenOffset + deltaTop).coerceAtLeast(0f)
        val carryVel = session.lastVelocityPxPerSec
        session.lastAnchorScreenTopY = liveTop

        val retargeted = session.activeMotion?.retarget(remappedOffset, carryVel) ?: return false
        val nextOffset = retargeted.offsetPx.coerceAtLeast(0f)
        session.lastWrittenOffset = nextOffset
        session.lastVelocityPxPerSec = if (retargeted.settled) 0f else retargeted.velocityPxPerSec
        writeOffset(abi, offsetState, nextOffset, flush = true)
        if (retargeted.settled) {
            session.clearEnterSyncHandle()
            session.cancelActiveMotion()
            session.phase = SessionPhase.OPEN
        }
        return true
    }

    private fun handleConfirmedEnterDetach(
        abi: ResolvedAbi,
        session: DrawerSession,
        activeList: MutableList<WeakReference<DrawerSession>>
    ) {
        if (session.phase != SessionPhase.ENTERING) return
        session.clearEnterSyncHandle()
        session.cancelActiveMotion()
        val liveState = session.dismissStateRef.get()
        val liveOffsetState = liveState?.let { runCatching { abi.offsetField.get(it) }.getOrNull() }
        if (liveOffsetState != null) {
            runSafely {
                session.lastWrittenOffset = 0f
                session.lastVelocityPxPerSec = 0f
                writeOffset(abi, liveOffsetState, 0f, flush = true)
            }
        }
        session.phase = SessionPhase.DISMISSED
        removeActiveSession(activeList, session)
    }

    /**
     * `OPEN` 态延迟 reparent 一次性吸收：若宿主叠层重挂载晚于进场落定（`!wasReparented -> isReparented`），
     * 复接 `ViewportCompensationTracker` 回调，在无手势（`target == null && offset ≈ 0`）时复用 `startEnterMotion`
     * 平滑吸收顶边上移 `deltaPx`，绝不劫持用户拖拽或响应后续播放器缩放。
     */
    internal fun notifyLateOverlayReparent(
        abi: ResolvedAbi,
        anchorView: View,
        deltaPx: Int,
        expectedOverlayTopPx: Int = Int.MIN_VALUE,
        activeList: MutableList<WeakReference<DrawerSession>> = activeSessions,
        animationEnabledProvider: (View) -> Boolean = ::isSystemAnimationEnabled,
        motionDriver: DrawerMotionDriver = defaultMotionDriver,
        viewInteractiveCheck: (View) -> Boolean = ::isViewInteractive,
        mainThreadCheck: () -> Boolean = ::isOnMainThread,
        geometry: ViewportGeometryReader = defaultGeometryReader,
        viewAttachedCheck: (View) -> Boolean = ::isViewAttached
    ): Boolean {
        if (deltaPx <= 0 || !mainThreadCheck() || !animationEnabledProvider(anchorView)) return false
        val candidates = synchronized(activeList) {
            pruneActiveSessionsLocked(activeList)
            activeList.mapNotNull { ref ->
                val session = ref.get() ?: return@mapNotNull null
                if (session.anchorViewRef.get() === anchorView &&
                    session.phase == SessionPhase.OPEN &&
                    !session.lateReparentAbsorbed
                ) {
                    session
                } else {
                    null
                }
            }
        }
        var absorbedAny = false
        for (session in candidates) {
            val state = session.dismissStateRef.get() ?: continue
            val offsetState = runCatching { abi.offsetField.get(state) }.getOrNull() ?: continue
            val targetState = runCatching { abi.targetField.get(state) }.getOrNull() ?: continue
            val hostTarget = runCatching { abi.getStateValue.invoke(targetState) }.getOrNull()
            val actualOffset = runCatching { abi.getFloatValue.invoke(offsetState) as? Float }.getOrNull()
            if (hostTarget != null || actualOffset == null || abs(actualOffset) > GESTURE_TAKEOVER_SLOP_PX) {
                continue
            }
            session.lateReparentAbsorbed = true
            session.lastWrittenOffset = actualOffset
            session.phase = SessionPhase.PENDING_ENTER
            startEnterMotion(
                abi = abi,
                session = session,
                anchorView = anchorView,
                startOffsetPx = deltaPx.toFloat(),
                activeList = activeList,
                motionDriver = motionDriver,
                viewInteractiveCheck = viewInteractiveCheck,
                geometry = geometry,
                viewAttachedCheck = viewAttachedCheck,
                initialAnchorScreenTopY = expectedOverlayTopPx
            )
            absorbedAny = true
        }
        return absorbedAny
    }

    private fun abortPendingEnter(
        abi: ResolvedAbi,
        session: DrawerSession,
        activeList: MutableList<WeakReference<DrawerSession>>
    ) {
        if (session.phase != SessionPhase.PENDING_ENTER) return
        session.clearEnterSyncHandle()
        session.activeMotion = null
        val liveState = session.dismissStateRef.get()
        val liveOffsetState = liveState?.let { runCatching { abi.offsetField.get(it) }.getOrNull() }
        if (liveOffsetState != null) {
            runSafely {
                session.lastWrittenOffset = 0f
                session.lastVelocityPxPerSec = 0f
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
                        runCatching { hostFnInvoke.invoke(originalOnDismiss) }
                            .onFailure { HostThreadGuard.report("comment_subpage_anim.topbar_commit", it) }
                        Unit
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
                runCatching { dispatchMethod.invoke(sectionStore, action) }
                    .onFailure { HostThreadGuard.report("comment_subpage_anim.section_commit", it) }
                Unit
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
                session.clearEnterSyncHandle()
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

        // 中途打断进场动画时无缝衔接当前位移与速度（C1 连续），不跳帧、不生硬折返。
        val previousPhase = session.phase
        val reversalVelocity = computeReversalInitialVelocity(previousPhase, session.lastVelocityPxPerSec)
        session.clearEnterSyncHandle()
        session.cancelActiveMotion()
        session.clearDetachCleanup()
        session.phase = SessionPhase.CLOSING
        session.closingKind = closeKind

        val durationMs = computeCloseDurationMs(currentOffset, exitTargetOffset)
        val committed = AtomicBoolean(false)
        val commitOnce: () -> Unit = {
            if (committed.compareAndSet(false, true)) {
                session.activeMotion = null
                session.lastVelocityPxPerSec = 0f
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
                initialVelocityPxPerSec = reversalVelocity,
                onUpdate = { animatedOffset, velocityPxPerSec ->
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
                    val liveBottom = maxOf(exitTargetOffset, readMeasuredHeightPx(abi, liveState).toFloat())
                    val clamped = animatedOffset.coerceIn(0f, liveBottom)
                    session.lastWrittenOffset = clamped
                    session.lastVelocityPxPerSec = if (velocityPxPerSec.isFinite()) velocityPxPerSec else 0f
                    writeOffset(abi, liveOffsetState, clamped, flush = true)
                    true
                },
                onEnd = { _ ->
                    if (session.phase == SessionPhase.CLOSING) {
                        val liveState = session.dismissStateRef.get()
                        val liveOffsetState = liveState?.let { runCatching { abi.offsetField.get(it) }.getOrNull() }
                        if (liveOffsetState != null) {
                            val liveBottom = maxOf(exitTargetOffset, readMeasuredHeightPx(abi, liveState).toFloat())
                            runSafely {
                                session.lastWrittenOffset = liveBottom
                                writeOffset(abi, liveOffsetState, liveBottom, flush = true)
                            }
                        }
                    }
                    commitOnce()
                }
            )
        }.onFailure { error ->
            HostThreadGuard.report("comment_subpage_anim.close_animate", error)
        }.getOrNull()

        if (closeHandle == null) {
            if (committed.compareAndSet(false, true)) {
                markDismissedAndCleanup(session, activeList)
                return false
            }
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

    internal fun computeReversalInitialVelocity(
        previousPhase: SessionPhase,
        lastVelocityPxPerSec: Float
    ): Float {
        if (previousPhase != SessionPhase.ENTERING || !lastVelocityPxPerSec.isFinite()) return 0f
        return (lastVelocityPxPerSec * REVERSAL_VELOCITY_CARRYOVER)
            .coerceIn(-MAX_REVERSAL_VELOCITY_PX_PER_SEC, MAX_REVERSAL_VELOCITY_PX_PER_SEC)
    }

    internal fun createSheetSpringMotion(
        fromOffset: Float,
        toOffset: Float,
        isEnter: Boolean,
        initialVelocityPxPerSec: Float = 0f
    ): SheetSpringMotion {
        val safeFrom = if (fromOffset.isFinite()) fromOffset.coerceAtLeast(0f) else 0f
        val safeTo = if (toOffset.isFinite()) toOffset.coerceAtLeast(0f) else 0f
        val safeVel = if (initialVelocityPxPerSec.isFinite()) initialVelocityPxPerSec else 0f
        val springTarget = if (isEnter) {
            safeTo
        } else {
            val overshoot = maxOf(
                safeTo * (EXIT_TARGET_OVERSHOOT_FACTOR - 1f),
                MIN_EXIT_OVERSHOOT_PX
            )
            safeTo + overshoot
        }
        val maxDurationSec = (if (isEnter) MAX_ENTER_DURATION_MS else MAX_EXIT_DURATION_MS) / 1000f
        return SheetSpringMotion(
            fromOffset = safeFrom,
            logicalTargetOffset = safeTo,
            springTargetOffset = springTarget,
            isEnter = isEnter,
            initialVelocityPxPerSec = safeVel,
            maxDurationSec = maxDurationSec
        )
    }

    internal fun shouldCompensateCommentPage(defaultBits: Int): Boolean =
        (defaultBits and COMMENT_PAGE_TOPBAR_DEFAULT_BIT) != 0

    internal fun clearInsetsDefaultBit(defaultBits: Int): Int =
        defaultBits and COMMENT_PAGE_INSETS_DEFAULT_BIT.inv()

    internal fun clearInsetsChangedBits(changed: Int): Int =
        changed and COMPOSE_ARG2_CHANGED_MASK.inv()

    internal fun computeOverlayTopCompensationPx(
        normalTopPx: Int,
        overlayTopPx: Int,
        displayHeightPx: Int
    ): Int {
        val rawDelta = normalTopPx - overlayTopPx
        if (rawDelta <= 0) return 0
        val maxComp = if (displayHeightPx > 0) {
            (displayHeightPx * MAX_VIEWPORT_COMP_HEIGHT_FRACTION).toInt().coerceAtLeast(1)
        } else {
            MAX_VIEWPORT_COMP_FALLBACK_PX
        }
        return rawDelta.coerceAtMost(maxComp)
    }

    internal fun wrapViewportWindowInsetsIfNeeded(
        abi: ResolvedAbi,
        anchorView: View,
        originalInsets: Any?,
        trackersMap: MutableMap<View, ViewportCompensationTracker> = viewportTrackers,
        geometry: ViewportGeometryReader = defaultGeometryReader,
        attachListeners: Boolean = true
    ): Any? {
        if (!abi.hasViewportCompensationAbi()) return null
        val insetsClass = abi.windowInsetsClass ?: return null
        val getLeft = abi.windowInsetsGetLeft ?: return null
        val getTop = abi.windowInsetsGetTop ?: return null
        val getRight = abi.windowInsetsGetRight ?: return null
        val getBottom = abi.windowInsetsGetBottom ?: return null
        val getIntValue = abi.getIntValue ?: return null
        val mutableIntStateOf = abi.mutableIntStateOfMethod ?: return null

        val tracker = synchronized(trackersMap) { trackersMap[anchorView] } ?: run {
            val intState = runCatching { mutableIntStateOf.invoke(null, 0) }.getOrNull()
                ?: return null
            val created = ViewportCompensationTracker(intState)
            synchronized(trackersMap) {
                trackersMap[anchorView] ?: created.also { trackersMap[anchorView] = it }
            }
        }

        if (!tracker.reparented && tracker.normalAncestors.isEmpty()) {
            captureViewportNormalBaseline(tracker, anchorView, geometry)
        }
        if (attachListeners && !tracker.listenersAttached) {
            attachViewportListeners(abi, anchorView, tracker, geometry)
        }

        if (originalInsets == null) {
            tracker.cachedNullOrigProxyRef?.get()?.let { return it }
        } else {
            val cachedOrig = tracker.cachedOrigInsetsRef?.get()
            val cachedProxy = tracker.cachedProxyRef?.get()
            if (cachedOrig === originalInsets && cachedProxy != null) {
                return cachedProxy
            }
        }

        val topCompState = tracker.topCompIntState
        // 注意：Proxy 仅捕获宿主原始 WindowInsets、纯数值 MutableIntState 与预解析 Method，
        // 绝不捕获 anchorView 或 tracker，避免与 WeakHashMap<View, ViewportCompensationTracker> 形成强引用环。
        val proxy = Proxy.newProxyInstance(
            insetsClass.classLoader,
            arrayOf(insetsClass)
        ) { proxyInstance, method, args ->
            when (method.name) {
                "getTop" -> {
                    val baseTop = if (originalInsets != null && args != null && args.isNotEmpty()) {
                        (runCatching { getTop.invoke(originalInsets, args[0]) as? Int }.getOrNull()) ?: 0
                    } else {
                        0
                    }
                    val compTop = (runCatching { getIntValue.invoke(topCompState) as? Int }.getOrNull()) ?: 0
                    if (compTop > 0) baseTop + compTop else baseTop
                }
                "getLeft" -> if (originalInsets != null && args != null && args.size >= 2) {
                    (runCatching { getLeft.invoke(originalInsets, args[0], args[1]) as? Int }.getOrNull()) ?: 0
                } else {
                    0
                }
                "getRight" -> if (originalInsets != null && args != null && args.size >= 2) {
                    (runCatching { getRight.invoke(originalInsets, args[0], args[1]) as? Int }.getOrNull()) ?: 0
                } else {
                    0
                }
                "getBottom" -> if (originalInsets != null && args != null && args.isNotEmpty()) {
                    (runCatching { getBottom.invoke(originalInsets, args[0]) as? Int }.getOrNull()) ?: 0
                } else {
                    0
                }
                "equals" -> proxyInstance === args?.getOrNull(0)
                "hashCode" -> System.identityHashCode(proxyInstance)
                "toString" -> "BilCommentViewportCompensatingWindowInsets"
                else -> 0
            }
        }

        if (originalInsets == null) {
            tracker.cachedNullOrigProxyRef = WeakReference(proxy)
        } else {
            tracker.cachedOrigInsetsRef = WeakReference(originalInsets)
            tracker.cachedProxyRef = WeakReference(proxy)
        }
        return proxy
    }

    private fun attachViewportListeners(
        abi: ResolvedAbi,
        anchorView: View,
        tracker: ViewportCompensationTracker,
        geometry: ViewportGeometryReader
    ) {
        synchronized(tracker) {
            if (tracker.listenersAttached) return
            tracker.listenersAttached = true
        }
        val trackerRef = WeakReference(tracker)
        val attachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                val liveTracker = trackerRef.get() ?: return
                HostThreadGuard.run("comment.compose.subpage.viewport_attach") {
                    onViewportAttached(abi, liveTracker, v, geometry)
                }
            }

            override fun onViewDetachedFromWindow(v: View) {
                val liveTracker = trackerRef.get() ?: return
                HostThreadGuard.run("comment.compose.subpage.viewport_detach") {
                    onViewportDetached(liveTracker, v, geometry)
                }
            }
        }
        val layoutListener = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val liveTracker = trackerRef.get() ?: return@OnLayoutChangeListener
            HostThreadGuard.run("comment.compose.subpage.viewport_layout") {
                onViewportLayoutChanged(abi, liveTracker, v, geometry)
            }
        }
        runSafely { anchorView.addOnAttachStateChangeListener(attachListener) }
        runSafely { anchorView.addOnLayoutChangeListener(layoutListener) }
    }

    internal fun captureViewportNormalBaseline(
        tracker: ViewportCompensationTracker,
        anchorView: View,
        geometry: ViewportGeometryReader = defaultGeometryReader
    ) {
        if (!geometry.isLaidOutAttached(anchorView)) return
        val anchorTop = geometry.readScreenTopY(anchorView) ?: return
        val ancestors = geometry.collectAncestors(anchorView)
        if (ancestors.isEmpty()) return
        val snapshots = ArrayList<AncestorSnapshot>(ancestors.size)
        for (ancestor in ancestors) {
            val ancTop = geometry.readScreenTopY(ancestor)
            val offset = if (ancTop != null) anchorTop - ancTop else 0
            snapshots.add(AncestorSnapshot(WeakReference(ancestor), offset))
        }
        tracker.normalAncestors = snapshots
        tracker.lastNormalAnchorTopPx = anchorTop
    }

    internal fun onViewportDetached(
        tracker: ViewportCompensationTracker,
        anchorView: View,
        geometry: ViewportGeometryReader = defaultGeometryReader
    ) {
        if (tracker.reparented || tracker.lastWrittenCompPx != 0) return
        if (geometry.isLaidOutAttached(anchorView)) {
            geometry.readScreenTopY(anchorView)?.let { liveTop ->
                tracker.lastNormalAnchorTopPx = liveTop
                return
            }
        }
        for (entry in tracker.normalAncestors) {
            val anc = entry.viewRef.get() ?: continue
            if (geometry.isLaidOutAttached(anc)) {
                val ancTop = geometry.readScreenTopY(anc) ?: continue
                tracker.lastNormalAnchorTopPx = ancTop + entry.offsetInAncestorPx
                return
            }
        }
    }

    internal fun onViewportAttached(
        abi: ResolvedAbi,
        tracker: ViewportCompensationTracker,
        anchorView: View,
        geometry: ViewportGeometryReader = defaultGeometryReader,
        onOverlayReparented: ((deltaPx: Int, expectedOverlayTopPx: Int) -> Unit)? = { deltaPx, expectedOverlayTopPx ->
            notifyLateOverlayReparent(
                abi = abi,
                anchorView = anchorView,
                deltaPx = deltaPx,
                expectedOverlayTopPx = expectedOverlayTopPx,
                activeList = activeSessions,
                geometry = geometry
            )
        }
    ) {
        val currentAncestors = geometry.collectAncestors(anchorView)
        if (currentAncestors.isEmpty()) return

        if (tracker.reparented) {
            val origParent = tracker.reparentedFromParentRef?.get()
            if (origParent != null && currentAncestors.any { it === origParent }) {
                tracker.reparented = false
                tracker.reparentedFromParentRef = null
                tracker.reparentedOffsetInParentPx = 0
                applyViewportTopCompensation(abi, tracker, 0)
                return
            }
        }

        val normalAncestors = tracker.normalAncestors
        if (normalAncestors.isEmpty()) {
            captureViewportNormalBaseline(tracker, anchorView, geometry)
            applyViewportTopCompensation(abi, tracker, 0)
            return
        }

        val divergeIndex = findAncestorDivergeIndex(currentAncestors, normalAncestors)
        if (divergeIndex < 0) {
            tracker.reparented = false
            tracker.reparentedFromParentRef = null
            tracker.reparentedOffsetInParentPx = 0
            applyViewportTopCompensation(abi, tracker, 0)
            return
        }

        val normalParentEntry = normalAncestors[divergeIndex]
        val normalParent = normalParentEntry.viewRef.get()
        val expectedNormalTop = resolveExpectedNormalTopPx(
            normalParent = normalParent,
            offsetInParentPx = normalParentEntry.offsetInAncestorPx,
            fallbackNormalTopPx = tracker.lastNormalAnchorTopPx,
            geometry = geometry
        )
        if (expectedNormalTop == Int.MIN_VALUE) {
            applyViewportTopCompensation(abi, tracker, 0)
            return
        }

        val lcaIndex = findLcaIndex(currentAncestors, normalAncestors, divergeIndex)
        val overlayHostTop = resolveOverlayHostTopPx(
            currentAncestors = currentAncestors,
            startIndex = divergeIndex,
            endIndexInclusive = lcaIndex,
            anchorView = anchorView,
            geometry = geometry
        ) ?: run {
            // 祖先已分叉但叠层容器尚未 layout：保留原正常基线，待 onViewportLayoutChanged 补算，绝不污染 normalAncestors。
            tracker.reparentedFromParentRef = normalParent?.let(::WeakReference)
            tracker.reparentedOffsetInParentPx = normalParentEntry.offsetInAncestorPx
            return
        }

        val deltaPx = computeOverlayTopCompensationPx(
            normalTopPx = expectedNormalTop,
            overlayTopPx = overlayHostTop,
            displayHeightPx = geometry.readDisplayHeightPx(anchorView)
        )
        val wasReparented = tracker.reparented
        if (deltaPx > 0) {
            tracker.reparented = true
            tracker.reparentedFromParentRef = normalParent?.let(::WeakReference)
            tracker.reparentedOffsetInParentPx = normalParentEntry.offsetInAncestorPx
            applyViewportTopCompensation(abi, tracker, deltaPx)
            if (!wasReparented) {
                onOverlayReparented?.invoke(deltaPx, expectedNormalTop - deltaPx)
            }
        } else {
            // 祖先已分叉但暂未出现正向顶边上移：归零补偿但严禁覆写 normalAncestors 基线。
            tracker.reparented = false
            tracker.reparentedFromParentRef = normalParent?.let(::WeakReference)
            tracker.reparentedOffsetInParentPx = normalParentEntry.offsetInAncestorPx
            applyViewportTopCompensation(abi, tracker, 0)
        }
    }

    internal fun onViewportLayoutChanged(
        abi: ResolvedAbi,
        tracker: ViewportCompensationTracker,
        anchorView: View,
        geometry: ViewportGeometryReader = defaultGeometryReader,
        onOverlayReparented: ((deltaPx: Int, expectedOverlayTopPx: Int) -> Unit)? = { deltaPx, expectedOverlayTopPx ->
            notifyLateOverlayReparent(
                abi = abi,
                anchorView = anchorView,
                deltaPx = deltaPx,
                expectedOverlayTopPx = expectedOverlayTopPx,
                activeList = activeSessions,
                geometry = geometry
            )
        }
    ) {
        if (!geometry.isLaidOutAttached(anchorView)) return
        val currentAncestors = geometry.collectAncestors(anchorView)
        if (tracker.reparented) {
            val origParent = tracker.reparentedFromParentRef?.get()
            if (origParent != null && currentAncestors.any { it === origParent }) {
                tracker.reparented = false
                tracker.reparentedFromParentRef = null
                tracker.reparentedOffsetInParentPx = 0
                applyViewportTopCompensation(abi, tracker, 0)
                captureViewportNormalBaseline(tracker, anchorView, geometry)
                return
            }
            val actualAnchorTop = geometry.readScreenTopY(anchorView) ?: return
            val expectedNormalTop = resolveExpectedNormalTopPx(
                normalParent = origParent,
                offsetInParentPx = tracker.reparentedOffsetInParentPx,
                fallbackNormalTopPx = tracker.lastNormalAnchorTopPx,
                geometry = geometry
            )
            if (expectedNormalTop != Int.MIN_VALUE) {
                val exactDelta = computeOverlayTopCompensationPx(
                    normalTopPx = expectedNormalTop,
                    overlayTopPx = actualAnchorTop,
                    displayHeightPx = geometry.readDisplayHeightPx(anchorView)
                )
                applyViewportTopCompensation(abi, tracker, exactDelta)
            }
            return
        }

        val normalAncestors = tracker.normalAncestors
        if (normalAncestors.isNotEmpty() && currentAncestors.isNotEmpty()) {
            val divergeIndex = findAncestorDivergeIndex(currentAncestors, normalAncestors)
            if (divergeIndex >= 0) {
                // 祖先仍处于分叉状态（例如 onViewportAttached 时叠层未 layout）：按实测坐标补算且绝不覆写 normalAncestors。
                val normalParentEntry = normalAncestors[divergeIndex]
                val normalParent = normalParentEntry.viewRef.get()
                val actualAnchorTop = geometry.readScreenTopY(anchorView) ?: return
                val expectedNormalTop = resolveExpectedNormalTopPx(
                    normalParent = normalParent,
                    offsetInParentPx = normalParentEntry.offsetInAncestorPx,
                    fallbackNormalTopPx = tracker.lastNormalAnchorTopPx,
                    geometry = geometry
                )
                if (expectedNormalTop != Int.MIN_VALUE) {
                    val exactDelta = computeOverlayTopCompensationPx(
                        normalTopPx = expectedNormalTop,
                        overlayTopPx = actualAnchorTop,
                        displayHeightPx = geometry.readDisplayHeightPx(anchorView)
                    )
                    if (exactDelta > 0) {
                        tracker.reparented = true
                        tracker.reparentedFromParentRef = normalParent?.let(::WeakReference)
                        tracker.reparentedOffsetInParentPx = normalParentEntry.offsetInAncestorPx
                        applyViewportTopCompensation(abi, tracker, exactDelta)
                        onOverlayReparented?.invoke(exactDelta, actualAnchorTop)
                    } else {
                        applyViewportTopCompensation(abi, tracker, 0)
                    }
                }
                return
            }
        }

        if (tracker.lastWrittenCompPx != 0) {
            applyViewportTopCompensation(abi, tracker, 0)
        }
        captureViewportNormalBaseline(tracker, anchorView, geometry)
    }

    private fun findAncestorDivergeIndex(
        currentAncestors: List<View>,
        normalAncestors: List<AncestorSnapshot>
    ): Int {
        val minLen = minOf(currentAncestors.size, normalAncestors.size)
        for (i in 0 until minLen) {
            if (currentAncestors[i] !== normalAncestors[i].viewRef.get()) {
                return i
            }
        }
        return -1
    }

    private fun findLcaIndex(
        currentAncestors: List<View>,
        normalAncestors: List<AncestorSnapshot>,
        divergeIndex: Int
    ): Int {
        for (i in divergeIndex until currentAncestors.size) {
            val candidate = currentAncestors[i]
            for (j in normalAncestors.indices) {
                if (normalAncestors[j].viewRef.get() === candidate) {
                    return i
                }
            }
        }
        return currentAncestors.lastIndex
    }

    private fun resolveExpectedNormalTopPx(
        normalParent: View?,
        offsetInParentPx: Int,
        fallbackNormalTopPx: Int,
        geometry: ViewportGeometryReader
    ): Int {
        if (normalParent != null && geometry.isLaidOutAttached(normalParent)) {
            val parentTop = geometry.readScreenTopY(normalParent)
            if (parentTop != null) return parentTop + offsetInParentPx
        }
        return fallbackNormalTopPx
    }

    /**
     * 在闭区间 `[startIndex, endIndexInclusive]`（含最低公共祖先 LCA，排除根窗/`android.R.id.content`）
     * 内寻找首个已 layout 的叠层宿主顶边，兼容竖屏兄弟叠层与平板/横屏/播单 LCA 复用容器，绝不穿透至 `top=0` 根窗。
     */
    private fun resolveOverlayHostTopPx(
        currentAncestors: List<View>,
        startIndex: Int,
        endIndexInclusive: Int,
        anchorView: View,
        geometry: ViewportGeometryReader
    ): Int? {
        val clampedEnd = endIndexInclusive.coerceAtMost(currentAncestors.lastIndex)
        for (i in startIndex..clampedEnd) {
            val host = currentAncestors[i]
            if (geometry.isWindowRoot(host)) continue
            if (geometry.isLaidOutAttached(host)) {
                val top = geometry.readScreenTopY(host) ?: continue
                return top + geometry.readPaddingTop(host)
            }
        }
        val divergedParentLaidOut = currentAncestors.isEmpty() ||
            (startIndex in currentAncestors.indices && geometry.isLaidOutAttached(currentAncestors[startIndex]))
        if (divergedParentLaidOut && geometry.isLaidOutAttached(anchorView)) {
            return geometry.readScreenTopY(anchorView)
        }
        return null
    }

    private fun applyViewportTopCompensation(
        abi: ResolvedAbi,
        tracker: ViewportCompensationTracker,
        compPx: Int
    ): Boolean {
        val clamped = compPx.coerceAtLeast(0)
        if (clamped == tracker.lastWrittenCompPx) return false
        val setter = abi.setIntValue ?: return false
        runSafely {
            setter.invoke(tracker.topCompIntState, clamped)
            tracker.lastWrittenCompPx = clamped
            flushSnapshot(abi)
        }
        return true
    }

    /**
     * 瑕疵 B（B2-Pre）核心：在 `CommentListPane` 锚点定位协程的 Composition 构造期（`continuation == null`，
     * 早于 `LazyColumn` 首帧 measure/draw），于 `Snapshot.withoutReadObservation` 内将 `LazyListState`
     * 直接预对齐到目标预览子回复（`forceRemeasure = false`），彻底消灭先渲染 1 帧主评论再 0ms 硬切的闪现，
     * 且不污染 `CommentListPane` 的 `RecomposeScope` 滚动订阅、不影响主评论深链（`LIST`）与 `DialogPage`。
     */
    internal fun preAlignDetailAnchorIfNeeded(
        abi: AnchorPreAlignAbi,
        coroutineInstance: Any,
        continuationArg: Any?,
        preAlignedMap: MutableMap<Any, Long> = preAlignedAnchors,
        mainThreadCheck: () -> Boolean = ::isOnMainThread
    ): Boolean {
        if (continuationArg != null) return false
        if (!mainThreadCheck()) return false

        val anchorId = (runCatching { abi.anchorCardIdField.get(coroutineInstance) }.getOrNull() as? Long)
            ?: return false
        if (anchorId <= 0L) return false
        val listState = runCatching { abi.listStateField.get(coroutineInstance) }.getOrNull()
            ?: return false
        if (synchronized(preAlignedMap) { preAlignedMap[listState] } == anchorId) {
            return false
        }

        val store = runCatching { abi.storeField.get(coroutineInstance) }.getOrNull()
            ?: return false
        val pageInfo = runCatching { abi.pageInfoField.get(store) }.getOrNull()
            ?: return false
        val pageType = runCatching { abi.pageTypeField.get(pageInfo) }.getOrNull()
        if (pageType !== abi.detailPageTypeEnum) return false

        val pageState = runCatching { abi.pageStateField.get(coroutineInstance) }.getOrNull()
            ?: return false
        val cards = (runCatching { abi.pageStateCardsMethod.invoke(pageState) }.getOrNull() as? List<*>)
            ?: return false
        if (cards.isEmpty()) return false

        val hasLocatedDelegate = runCatching {
            abi.hasLocatedAnchorDelegateField.get(coroutineInstance)
        }.getOrNull() ?: return false

        var aligned = false
        runWithoutReadObservation(abi) {
            val hasLocated = (runCatching {
                abi.getStateValueMethod.invoke(hasLocatedDelegate)
            }.getOrNull() as? Boolean) == true
            if (hasLocated) return@runWithoutReadObservation

            val scrolling = (runCatching {
                abi.isScrollInProgressMethod.invoke(listState)
            }.getOrNull() as? Boolean) == true
            if (scrolling) return@runWithoutReadObservation

            val firstIndex = (runCatching {
                abi.getFirstVisibleItemIndexMethod.invoke(listState)
            }.getOrNull() as? Int) ?: return@runWithoutReadObservation
            val firstOffset = (runCatching {
                abi.getFirstVisibleItemScrollOffsetMethod.invoke(listState)
            }.getOrNull() as? Int) ?: return@runWithoutReadObservation
            if (firstIndex != 0 || firstOffset != 0) return@runWithoutReadObservation

            var targetIndex = -1
            for (i in 0 until cards.size) {
                val card = cards[i] ?: continue
                if (!abi.decoratedCardClass.isInstance(card)) continue
                val model = runCatching { abi.cardModelField.get(card) }.getOrNull() ?: continue
                val id = runCatching { abi.cardModelIdMethod.invoke(model) }.getOrNull() as? Long
                    ?: continue
                if (id == anchorId) {
                    targetIndex = i
                    break
                }
            }
            if (targetIndex <= 0) return@runWithoutReadObservation

            // 先写去重表再请求滚动，防止短列表 Compose 自动底对齐把 firstVisibleItemIndex 拉回 0 引发二次调用。
            synchronized(preAlignedMap) {
                preAlignedMap[listState] = anchorId
            }
            abi.requestScrollToItemMethod.invoke(listState, targetIndex, 0)
            aligned = true
        }
        return aligned
    }

    private fun runWithoutReadObservation(abi: AnchorPreAlignAbi, block: () -> Unit) {
        val prev = withoutReadObservationBlock.get()
        withoutReadObservationBlock.set(block)
        try {
            abi.withoutReadObservationMethod.invoke(abi.snapshotCompanion, abi.withoutReadProxy)
        } finally {
            if (prev == null) {
                withoutReadObservationBlock.remove()
            } else {
                withoutReadObservationBlock.set(prev)
            }
        }
    }

    internal fun resolveProvisionalOffscreenOffsetPx(
        measuredHeightPx: Int,
        fallbackStartOffsetPx: Float?,
        displayHeightPx: Int
    ): Float? {
        val measured = if (measuredHeightPx > 0) measuredHeightPx.toFloat() else 0f
        val fallback = if (fallbackStartOffsetPx != null &&
            fallbackStartOffsetPx.isFinite() &&
            fallbackStartOffsetPx > 0f
        ) {
            fallbackStartOffsetPx
        } else {
            0f
        }
        val display = if (displayHeightPx > 0) displayHeightPx.toFloat() else 0f
        val maxOffset = maxOf(measured, fallback, display)
        return maxOffset.takeIf { it.isFinite() && it > 0f }
    }

    internal fun computeVsyncPeriodSeconds(refreshRateHz: Float): Float {
        val rate = if (refreshRateHz.isFinite() && refreshRateHz > 0f) {
            refreshRateHz.coerceIn(MIN_REFRESH_RATE_HZ, MAX_REFRESH_RATE_HZ)
        } else {
            DEFAULT_REFRESH_RATE_HZ
        }
        return 1f / rate
    }

    internal fun computeNextSpringStepSeconds(wallDtSec: Float, durationScale: Float): Float {
        val safeScale = if (durationScale.isFinite() && durationScale > 0f) {
            durationScale.coerceIn(MIN_ANIMATOR_SCALE, MAX_ANIMATOR_SCALE)
        } else {
            1.0f
        }
        val clampedWall = if (wallDtSec.isFinite()) {
            wallDtSec.coerceIn(MIN_FRAME_STEP_SEC, MAX_FRAME_STEP_SEC)
        } else {
            MAX_FRAME_STEP_SEC
        }
        return clampedWall / safeScale
    }

    internal fun computeWallSafetyCapMs(maxDurationMs: Long, durationScale: Float): Long {
        val safeBase = maxDurationMs.coerceAtLeast(1L)
        val safeScale = if (durationScale.isFinite() && durationScale > 0f) {
            durationScale.coerceIn(MIN_ANIMATOR_SCALE, MAX_ANIMATOR_SCALE)
        } else {
            1.0f
        }
        val scaled = (safeBase * safeScale * WALL_SAFETY_CAP_MULTIPLIER).roundToLong()
        return maxOf(scaled, MIN_WALL_SAFETY_CAP_MS)
    }

    /**
     * 物理弹簧帧驱动核心循环（`AndroidDrawerMotionDriver` 与确定性 JVM 测试共用）：
     * - `V_0..V_N` 每帧严格先 `postFrame` 再调用 `onUpdate`（刷新 Snapshot），杜绝 `Choreographer` FIFO 倒挂；
     * - 统一按 `display.refreshRate` 步进 Frame 0/1，Frame ≥ 2 先将墙钟 `dt` 夹紧至 `MAX_FRAME_STEP_SEC` 再除以 `scale`；
     * - 同时受 `SheetSpringMotion` 单调总春时与墙钟硬上限双兜底，支持运行中 C0+C1 解析重定向。
     */
    internal fun runSpringMotionLoop(
        fromOffset: Float,
        toOffset: Float,
        isEnter: Boolean,
        initialVelocityPxPerSec: Float,
        durationScale: Float,
        refreshRateHz: Float,
        frameScheduler: FrameScheduler,
        onUpdate: (offsetPx: Float, velocityPxPerSec: Float) -> Boolean,
        onEnd: (completedNormally: Boolean) -> Unit
    ): MotionHandle {
        if (!durationScale.isFinite() || durationScale <= 0f) {
            val keep = onUpdate(toOffset, 0f)
            onEnd(keep)
            return object : MotionHandle {
                override fun cancel() = Unit
            }
        }
        val safeScale = durationScale.coerceIn(MIN_ANIMATOR_SCALE, MAX_ANIMATOR_SCALE)
        val springMotion = createSheetSpringMotion(
            fromOffset = fromOffset,
            toOffset = toOffset,
            isEnter = isEnter,
            initialVelocityPxPerSec = initialVelocityPxPerSec
        )
        val vsyncPeriodSec = computeVsyncPeriodSeconds(refreshRateHz)
        val maxDurationMs = if (isEnter) MAX_ENTER_DURATION_MS else MAX_EXIT_DURATION_MS
        val wallSafetyCapNanos = computeWallSafetyCapMs(maxDurationMs, safeScale) * 1_000_000L
        val startWallNanos = frameScheduler.nowNanos()
        var lastFrameTimeNanos = 0L
        var pendingCancelFrame: (() -> Unit)? = null
        val cancelled = AtomicBoolean(false)
        val ended = AtomicBoolean(false)

        fun cancelPendingFrame() {
            val cancelFn = pendingCancelFrame
            pendingCancelFrame = null
            runSafely { cancelFn?.invoke() }
        }

        fun finishOnce(completedNormally: Boolean) {
            if (!ended.compareAndSet(false, true)) return
            cancelPendingFrame()
            onEnd(completedNormally)
        }

        lateinit var frameStep: (Long) -> Unit
        frameStep = { frameTimeNanos ->
            pendingCancelFrame = null
            if (!cancelled.get() && !ended.get()) {
                val wallDtSec = if (lastFrameTimeNanos == 0L) {
                    vsyncPeriodSec
                } else {
                    ((frameTimeNanos - lastFrameTimeNanos) / 1_000_000_000f)
                        .coerceIn(MIN_FRAME_STEP_SEC, MAX_FRAME_STEP_SEC)
                }
                lastFrameTimeNanos = frameTimeNanos
                val wallExceeded = (frameScheduler.nowNanos() - startWallNanos) >= wallSafetyCapNanos
                val sample = if (wallExceeded) {
                    SpringSample(springMotion.logicalTargetOffset, 0f, settled = true)
                } else {
                    springMotion.advance(wallDtSec / safeScale)
                }

                // 关键顺序：先排下一帧回调，再通知 onUpdate 刷新 Compose Snapshot，保证始终早于 AndroidUiFrameClock；
                // 若下一帧调度失败，本帧立即 fail-open 落位目标，防止抽屉冻结在屏外或半空。
                var effectiveSample = sample
                if (!effectiveSample.settled && !cancelled.get() && !ended.get()) {
                    val cancelNext = runCatching { frameScheduler.postFrame(frameStep) }.getOrNull()
                    if (cancelNext != null) {
                        pendingCancelFrame = cancelNext
                    } else {
                        effectiveSample = SpringSample(springMotion.logicalTargetOffset, 0f, settled = true)
                    }
                }
                val keepGoing = try {
                    onUpdate(effectiveSample.offsetPx, effectiveSample.velocityPxPerSec)
                } catch (t: Throwable) {
                    cancelPendingFrame()
                    cancelled.set(true)
                    finishOnce(completedNormally = false)
                    throw t
                }
                if (!keepGoing) {
                    cancelPendingFrame()
                    cancelled.set(true)
                    finishOnce(completedNormally = false)
                } else if (effectiveSample.settled) {
                    cancelPendingFrame()
                    finishOnce(completedNormally = true)
                }
            }
        }

        var effectiveInitialSample = springMotion.advance(vsyncPeriodSec / safeScale)
        if (!effectiveInitialSample.settled) {
            val cancelNext = runCatching { frameScheduler.postFrame(frameStep) }.getOrNull()
            if (cancelNext != null) {
                pendingCancelFrame = cancelNext
            } else {
                effectiveInitialSample = SpringSample(springMotion.logicalTargetOffset, 0f, settled = true)
            }
        }
        val keepInitial = try {
            onUpdate(effectiveInitialSample.offsetPx, effectiveInitialSample.velocityPxPerSec)
        } catch (t: Throwable) {
            cancelPendingFrame()
            cancelled.set(true)
            finishOnce(completedNormally = false)
            throw t
        }
        if (!keepInitial) {
            cancelPendingFrame()
            cancelled.set(true)
            finishOnce(completedNormally = false)
            return object : MotionHandle {
                override fun cancel() = Unit
            }
        }
        if (effectiveInitialSample.settled) {
            cancelPendingFrame()
            finishOnce(completedNormally = true)
            return object : MotionHandle {
                override fun cancel() = Unit
            }
        }

        return object : MotionHandle {
            override fun cancel() {
                if (cancelled.compareAndSet(false, true)) {
                    cancelPendingFrame()
                }
            }

            override fun retarget(newOffsetPx: Float, newVelocityPxPerSec: Float): SpringSample? {
                if (cancelled.get() || ended.get()) return null
                val sample = springMotion.retarget(newOffsetPx, newVelocityPxPerSec)
                if (sample.settled) {
                    cancelPendingFrame()
                    ended.set(true)
                }
                return sample
            }
        }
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

    private fun currentAnimatorScaleForMotion(): Float {
        val cached = cachedAnimatorScale
        if (!cached.isFinite()) return 1.0f
        if (cached <= 0f) return 0f
        return cached.coerceIn(MIN_ANIMATOR_SCALE, MAX_ANIMATOR_SCALE)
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
        session.clearEnterSyncHandle()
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
        abi: ResolvedAbi,
        activeList: MutableList<WeakReference<DrawerSession>>,
        anchorView: View,
        dismissLambdaClass: Class<*>?
    ) {
        if (dismissLambdaClass == null) return
        val evictedPendingOrEntering = ArrayList<DrawerSession>(2)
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
                    val prevPhase = item.phase
                    item.clearEnterSyncHandle()
                    item.cancelActiveMotion()
                    item.clearDetachCleanup()
                    item.phase = SessionPhase.DISMISSED
                    iterator.remove()
                    if (prevPhase == SessionPhase.PENDING_ENTER || prevPhase == SessionPhase.ENTERING) {
                        evictedPendingOrEntering.add(item)
                    }
                }
            }
        }
        for (evicted in evictedPendingOrEntering) {
            val liveState = evicted.dismissStateRef.get() ?: continue
            val liveTarget = runCatching {
                val targetState = abi.targetField.get(liveState) ?: return@runCatching null
                abi.getStateValue.invoke(targetState)
            }.getOrNull()
            if (liveTarget != null) continue
            val liveOffsetState = runCatching { abi.offsetField.get(liveState) }.getOrNull() ?: continue
            runSafely {
                evicted.lastWrittenOffset = 0f
                evicted.lastVelocityPxPerSec = 0f
                writeOffset(abi, liveOffsetState, 0f, flush = true)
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
            flushSnapshot(abi)
        }
    }

    private fun flushSnapshot(abi: ResolvedAbi) {
        val companion = abi.snapshotCompanion
        val applyMethod = abi.sendApplyNotifications
        if (companion != null && applyMethod != null) {
            runSafely { applyMethod.invoke(companion) }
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

    private fun isViewAttached(view: View): Boolean =
        runCatching { view.isAttachedToWindow }.getOrDefault(false)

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

    private class SnapshotCompanionAbi(
        val companionInstance: Any,
        val companionClass: Class<*>,
        val sendApplyNotifications: Method
    )

    private fun resolveSnapshotCompanionAbi(
        loader: ClassLoader,
        names: AbiNames
    ): SnapshotCompanionAbi? = runCatching {
        val snapshotClass = KavaMemberLookup.classOrNull(loader, names.snapshotClass) ?: return@runCatching null
        val companionClass = KavaMemberLookup.classOrNull(loader, names.snapshotCompanion)
            ?: return@runCatching null
        val companionInstance = KavaMemberLookup.declaredFields(snapshotClass, makeAccessible = true)
            .singleOrNull { it.isStatic && it.type == companionClass }
            ?.get(null)
            ?: return@runCatching null
        val method = KavaMemberLookup.methodOrNull(companionClass, "sendApplyNotifications")
            ?: return@runCatching null
        SnapshotCompanionAbi(companionInstance, companionClass, method)
    }.getOrNull()

    private fun resolveHierarchyHasNoArgMethodReturning(
        root: Class<*>,
        returnType: Class<*>
    ): Boolean {
        val queue = ArrayDeque<Class<*>>()
        val visited = HashSet<Class<*>>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (!visited.add(current) || current == Any::class.java) continue
            val matched = KavaMemberLookup.declaredMethods(current).any { method ->
                !method.isStatic &&
                    !method.isBridge &&
                    !method.isSynthetic &&
                    method.parameterCount == 0 &&
                    method.returnType == returnType
            }
            if (matched) return true
            current.superclass?.let(queue::addLast)
            current.interfaces.forEach(queue::addLast)
        }
        return false
    }

    private fun resolveHierarchyUniqueNoArgMethodReturning(
        root: Class<*>,
        returnType: Class<*>
    ): Method? {
        val queue = ArrayDeque<Class<*>>()
        val visited = HashSet<Class<*>>()
        val byName = LinkedHashMap<String, Method>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (!visited.add(current) || current == Any::class.java) continue
            for (method in KavaMemberLookup.declaredMethods(current)) {
                if (!method.isStatic &&
                    !method.isBridge &&
                    !method.isSynthetic &&
                    method.parameterCount == 0 &&
                    method.returnType == returnType
                ) {
                    byName.putIfAbsent(method.name, method)
                }
            }
            current.superclass?.let(queue::addLast)
            current.interfaces.forEach(queue::addLast)
        }
        val unique = byName.values.singleOrNull() ?: return null
        runSafely { unique.isAccessible = true }
        return unique
    }

    /**
     * 安装期纯结构化解析 `B2-Pre` 锚点首帧预对齐 ABI（无 DexKit、无 `$5$1`/`$6$1` 或混淆字段名硬编码）。
     * 任一关键成员缺失或候选不唯一时 fail-closed 返回 `null`，优雅降级且绝不影响主抽屉进退场动画。
     */
    private fun resolveAnchorPreAlignAbi(
        loader: ClassLoader,
        names: AbiNames,
        snapshotCompanionAbi: SnapshotCompanionAbi?,
        hostFunction0Class: Class<*>?,
        hostUnit: Any?,
        getStateValue: Method,
        explicitCandidates: List<String>? = null
    ): AnchorPreAlignAbi? = runCatching {
        val resolvedFunction0Class = KavaMemberLookup.classOrNull(loader, names.function0)
            ?.takeIf { it.isInterface }
            ?: hostFunction0Class
        if (snapshotCompanionAbi == null || resolvedFunction0Class == null || hostUnit == null) {
            return@runCatching null
        }
        val withoutReadObservationMethod = resolveHierarchyMethod(
            snapshotCompanionAbi.companionClass,
            "withoutReadObservation",
            resolvedFunction0Class
        ) ?: return@runCatching null

        val lazyListStateClass = KavaMemberLookup.classOrNull(loader, names.lazyListStateClass)
            ?: return@runCatching null
        val requestScrollToItemMethod = resolveHierarchyMethod(
            lazyListStateClass,
            "requestScrollToItem",
            Int::class.javaPrimitiveType!!,
            Int::class.javaPrimitiveType!!
        ) ?: return@runCatching null
        val getFirstVisibleItemIndexMethod = resolveHierarchyMethod(
            lazyListStateClass,
            "getFirstVisibleItemIndex"
        )?.takeIf { it.returnType == Int::class.javaPrimitiveType } ?: return@runCatching null
        val getFirstVisibleItemScrollOffsetMethod = resolveHierarchyMethod(
            lazyListStateClass,
            "getFirstVisibleItemScrollOffset"
        )?.takeIf { it.returnType == Int::class.javaPrimitiveType } ?: return@runCatching null
        val isScrollInProgressMethod = resolveHierarchyMethod(
            lazyListStateClass,
            "isScrollInProgress"
        )?.takeIf { it.returnType == Boolean::class.javaPrimitiveType } ?: return@runCatching null

        val pageTypeClass = KavaMemberLookup.classOrNull(loader, names.pageTypeClass)
            ?: return@runCatching null
        val detailPageTypeEnum = pageTypeClass.enumConstants
            ?.singleOrNull { (it as? Enum<*>)?.name == PAGE_TYPE_DETAIL }
            ?: return@runCatching null

        val decoratedCardClass = KavaMemberLookup.classOrNull(loader, names.decoratedCardClass)
            ?: return@runCatching null
        val cardTypeClass = KavaMemberLookup.classOrNull(loader, names.cardTypeClass)
            ?: return@runCatching null
        // 严禁读取 DecoratedCard.e: J（非 cardId 干扰字段）；按全跨度唯一 CardModel 接口解析 ()J。
        val cardModelField = KavaMemberLookup.declaredFields(decoratedCardClass, makeAccessible = true)
            .filter { field ->
                !field.isStatic &&
                    field.type.isInterface &&
                    resolveHierarchyHasNoArgMethodReturning(field.type, cardTypeClass)
            }
            .singleOrNull()
            ?: return@runCatching null
        val cardModelIdMethod = resolveHierarchyUniqueNoArgMethodReturning(
            cardModelField.type,
            Long::class.javaPrimitiveType!!
        ) ?: return@runCatching null

        val candidateNames = explicitCandidates ?: (1..COMMENT_LIST_PANE_COROUTINE_MAX_INDEX).map { idx ->
            "${names.commentListPaneCoroutinePrefix}${idx}\$1"
        }

        val matches = candidateNames.mapNotNull { className ->
            val candidateClass = KavaMemberLookup.classOrNull(loader, className) ?: return@mapNotNull null
            val fields = KavaMemberLookup.declaredFields(candidateClass, makeAccessible = true)
                .filterNot { it.isStatic }
            val anchorCardIdField = fields.singleOrNull { field ->
                field.name == "\$anchorCardIdValue" &&
                    (field.type == Long::class.javaObjectType || field.type == Long::class.javaPrimitiveType)
            } ?: return@mapNotNull null
            val hasLocatedAnchorDelegateField = fields.singleOrNull { field ->
                field.name == "\$hasLocatedAnchor\$delegate" && field.type.name == names.mutableState
            } ?: return@mapNotNull null
            val listStateField = fields.singleOrNull { field ->
                field.name == "\$listState" && lazyListStateClass.isAssignableFrom(field.type)
            } ?: return@mapNotNull null
            val storeField = fields.singleOrNull { field ->
                field.name == "\$store" && !field.type.isPrimitive
            } ?: return@mapNotNull null
            val pageStateField = fields.singleOrNull { field ->
                field.name == "\$pageState" && !field.type.isPrimitive
            } ?: return@mapNotNull null

            val pageInfoMatches = KavaMemberLookup.declaredFields(storeField.type, makeAccessible = false)
                .filter { infoField ->
                    val type = infoField.type
                    val typeName = type.name
                    !infoField.isStatic &&
                        !type.isPrimitive &&
                        !type.isEnum &&
                        !type.isArray &&
                        !typeName.startsWith("java.") &&
                        !typeName.startsWith("javax.") &&
                        !typeName.startsWith("kotlin.") &&
                        !typeName.startsWith("kotlinx.") &&
                        !typeName.startsWith("android.") &&
                        !typeName.startsWith("androidx.")
                }
                .mapNotNull { infoField ->
                    val infoDeclaredFields = runCatching {
                        KavaMemberLookup.declaredFields(infoField.type, makeAccessible = false)
                    }.getOrNull() ?: return@mapNotNull null
                    val typeField = infoDeclaredFields
                        .singleOrNull { !it.isStatic && it.type == pageTypeClass }
                        ?: return@mapNotNull null
                    runSafely { infoField.isAccessible = true }
                    runSafely { typeField.isAccessible = true }
                    infoField to typeField
                }
            val (pageInfoField, pageTypeField) = pageInfoMatches.singleOrNull() ?: return@mapNotNull null

            val pageStateCardsMethod = resolveHierarchyUniqueNoArgMethodReturning(
                pageStateField.type,
                List::class.java
            ) ?: return@mapNotNull null

            val coroutineConstructor = candidateClass.declaredConstructors
                .filter { ctor ->
                    !ctor.isSynthetic &&
                        ctor.parameterCount >= 1 &&
                        ctor.parameterTypes.last().name == names.continuationClass
                }
                .singleOrNull()
                ?.also { runSafely { it.isAccessible = true } }
                ?: return@mapNotNull null

            val withoutReadProxy = Proxy.newProxyInstance(
                resolvedFunction0Class.classLoader,
                arrayOf(resolvedFunction0Class)
            ) { proxyInstance, method, args ->
                when (method.name) {
                    "invoke" -> {
                        withoutReadObservationBlock.get()?.invoke()
                        hostUnit
                    }
                    "equals" -> proxyInstance === args?.getOrNull(0)
                    "hashCode" -> System.identityHashCode(proxyInstance)
                    "toString" -> "BilCommentWithoutReadObservationProxy"
                    else -> null
                }
            }

            AnchorPreAlignAbi(
                coroutineConstructor = coroutineConstructor,
                continuationArgIndex = coroutineConstructor.parameterCount - 1,
                anchorCardIdField = anchorCardIdField,
                hasLocatedAnchorDelegateField = hasLocatedAnchorDelegateField,
                listStateField = listStateField,
                storeField = storeField,
                pageStateField = pageStateField,
                pageInfoField = pageInfoField,
                pageTypeField = pageTypeField,
                detailPageTypeEnum = detailPageTypeEnum,
                pageStateCardsMethod = pageStateCardsMethod,
                decoratedCardClass = decoratedCardClass,
                cardModelField = cardModelField,
                cardModelIdMethod = cardModelIdMethod,
                requestScrollToItemMethod = requestScrollToItemMethod,
                getFirstVisibleItemIndexMethod = getFirstVisibleItemIndexMethod,
                getFirstVisibleItemScrollOffsetMethod = getFirstVisibleItemScrollOffsetMethod,
                isScrollInProgressMethod = isScrollInProgressMethod,
                getStateValueMethod = getStateValue,
                snapshotCompanion = snapshotCompanionAbi.companionInstance,
                withoutReadObservationMethod = withoutReadObservationMethod,
                withoutReadProxy = withoutReadProxy
            )
        }
        matches.singleOrNull()
    }.getOrNull()

    private class WindowInsetsAbi(
        val insetsClass: Class<*>,
        val getLeft: Method,
        val getTop: Method,
        val getRight: Method,
        val getBottom: Method
    )

    private fun resolveWindowInsetsAbi(
        loader: ClassLoader,
        names: AbiNames
    ): WindowInsetsAbi? = runCatching {
        val cls = KavaMemberLookup.classOrNull(loader, names.windowInsets)
            ?.takeIf { it.isInterface }
            ?: return@runCatching null
        val methods = KavaMemberLookup.declaredMethods(cls)
        val getLeft = methods.singleOrNull {
            it.name == "getLeft" && it.parameterCount == 2 && it.returnType == Int::class.javaPrimitiveType
        } ?: return@runCatching null
        val getTop = methods.singleOrNull {
            it.name == "getTop" && it.parameterCount == 1 && it.returnType == Int::class.javaPrimitiveType
        } ?: return@runCatching null
        val getRight = methods.singleOrNull {
            it.name == "getRight" && it.parameterCount == 2 && it.returnType == Int::class.javaPrimitiveType
        } ?: return@runCatching null
        val getBottom = methods.singleOrNull {
            it.name == "getBottom" && it.parameterCount == 1 && it.returnType == Int::class.javaPrimitiveType
        } ?: return@runCatching null
        WindowInsetsAbi(cls, getLeft, getTop, getRight, getBottom)
    }.getOrNull()

    private fun resolveMutableIntStateOf(
        loader: ClassLoader,
        names: AbiNames,
        mutableIntStateClass: Class<*>
    ): Method? = runCatching {
        val ktClass = KavaMemberLookup.classOrNull(loader, names.snapshotIntStateKt)
            ?: return@runCatching null
        KavaMemberLookup.declaredMethods(ktClass).singleOrNull { method ->
            method.isStatic &&
                !method.isBridge &&
                !method.isSynthetic &&
                method.name == "mutableIntStateOf" &&
                method.parameterCount == 1 &&
                method.parameterTypes[0] == Int::class.javaPrimitiveType &&
                mutableIntStateClass.isAssignableFrom(method.returnType)
        }
    }.getOrNull()

    private fun resolveCommentPageMethod(loader: ClassLoader, names: AbiNames): Method? = runCatching {
        val owner = KavaMemberLookup.classOrNull(loader, names.commentPageKt)
            ?: return@runCatching null
        KavaMemberLookup.declaredMethods(owner)
            .filter { method -> matchesCommentPageMethod(method, names) }
            .singleOrNull()
    }.getOrNull()

    private fun matchesCommentPageMethod(method: Method, names: AbiNames): Boolean {
        if (!method.isStatic || method.isBridge || method.isSynthetic) return false
        if (method.returnType != Void.TYPE) return false
        val params = method.parameterTypes
        if (params.size != 16) return false
        return params[1].name == names.modifier &&
            params[2].name == names.windowInsets &&
            params[3].name == names.function2 &&
            params[4] == Boolean::class.javaPrimitiveType &&
            params[5] == Boolean::class.javaPrimitiveType &&
            params[12].name == names.composer &&
            params[13] == Int::class.javaPrimitiveType &&
            params[14] == Int::class.javaPrimitiveType &&
            params[15] == Int::class.javaPrimitiveType
    }

    private fun resolveCommentSectionPagerMethod(
        loader: ClassLoader,
        names: AbiNames,
        explicitOwners: List<String>?
    ): Method? = runCatching {
        if (explicitOwners != null) {
            return@runCatching findUniqueCommentPagerMethod(loader, explicitOwners, names)
        }
        val anchorClass = KavaMemberLookup.classOrNull(loader, names.commentSectionPagerAnchor)
        val directOwners = buildList {
            anchorClass?.enclosingClass?.name?.let(::add)
            add("$SECTION_UI_PACKAGE.CommentSectionPagerKt")
        }.distinct()
        findUniqueCommentPagerMethod(loader, directOwners, names)?.let { return@runCatching it }

        val singleLetters = buildList {
            for (c in 'a'..'z') add("$SECTION_UI_PACKAGE.$c")
            for (c in 'A'..'Z') add("$SECTION_UI_PACKAGE.$c")
        }
        findUniqueCommentPagerMethod(loader, singleLetters, names)?.let { return@runCatching it }

        val commonTwoChar = buildList {
            for (digit in '0'..'2') {
                for (c in 'a'..'z') add("$SECTION_UI_PACKAGE.$c$digit")
                for (c in 'A'..'Z') add("$SECTION_UI_PACKAGE.$c$digit")
            }
        }
        findUniqueCommentPagerMethod(loader, commonTwoChar, names)
    }.getOrNull()

    private fun findUniqueCommentPagerMethod(
        loader: ClassLoader,
        ownerClassNames: List<String>,
        names: AbiNames
    ): Method? {
        val matches = ownerClassNames.flatMap { className ->
            val owner = KavaMemberLookup.classOrNull(loader, className) ?: return@flatMap emptyList()
            KavaMemberLookup.declaredMethods(owner).filter { method ->
                matchesCommentSectionPagerMethod(method, names)
            }
        }
        return matches.singleOrNull()
    }

    private fun matchesCommentSectionPagerMethod(method: Method, names: AbiNames): Boolean {
        if (!method.isStatic || method.isBridge || method.isSynthetic) return false
        if (method.returnType != Void.TYPE) return false
        val params = method.parameterTypes
        if (params.size !in 15..16) return false
        return params[0] == List::class.java &&
            params[2].name == names.windowInsets &&
            params[6].name == names.modifier &&
            params[7].name == names.function2 &&
            params[8] == Boolean::class.javaPrimitiveType &&
            params[9] == Boolean::class.javaPrimitiveType &&
            params[12].name == names.composer &&
            params[13] == Int::class.javaPrimitiveType &&
            params[14] == Int::class.javaPrimitiveType &&
            (params.size == 15 || params[15] == Int::class.javaPrimitiveType)
    }

    private object AndroidViewportGeometryReader : ViewportGeometryReader {
        private val screenLocationScratch = ThreadLocal.withInitial { IntArray(2) }

        override fun collectAncestors(view: View): List<View> {
            val result = ArrayList<View>(8)
            var current = runCatching { view.parent }.getOrNull()
            var depth = 0
            while (current is View && depth < MAX_ANCESTOR_DEPTH) {
                result.add(current)
                current = runCatching { current.parent }.getOrNull()
                depth++
            }
            return result
        }

        override fun readScreenTopY(view: View): Int? = runCatching {
            val loc = screenLocationScratch.get() ?: IntArray(2)
            view.getLocationOnScreen(loc)
            loc[1]
        }.getOrNull()

        override fun isLaidOutAttached(view: View): Boolean = runCatching {
            view.isAttachedToWindow && view.visibility != View.GONE && (view.height > 0 || view.width > 0)
        }.getOrDefault(false)

        override fun readPaddingTop(view: View): Int =
            runCatching { view.paddingTop.coerceAtLeast(0) }.getOrDefault(0)

        override fun readDisplayHeightPx(view: View): Int =
            runCatching { view.resources?.displayMetrics?.heightPixels ?: 0 }.getOrDefault(0)

        override fun isWindowRoot(view: View): Boolean = runCatching {
            view.parent !is View || view.id == android.R.id.content
        }.getOrDefault(true)
    }

    private inline fun runSafely(block: () -> Unit) {
        try {
            block()
        } catch (_: Throwable) {
            // 宿主 UI / 反射安全边界：吞掉非预期异常并由调用方走 fail-open 回退。
        }
    }

    private object AndroidDrawerMotionDriver : DrawerMotionDriver {
        private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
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
            var registeredVtoRef: WeakReference<ViewTreeObserver>? = null
            var attachListener: View.OnAttachStateChangeListener? = null
            var fallbackRunnable: Runnable? = null
            var pendingDetachCheck: Runnable? = null
            var remainingWaitFrames = MAX_PRE_DRAW_MEASURE_WAIT_FRAMES

            fun cancelPendingDetachCheck() {
                pendingDetachCheck?.let { check ->
                    runSafely { mainHandler.removeCallbacks(check) }
                }
                pendingDetachCheck = null
            }

            fun detachAll() {
                cancelPendingDetachCheck()
                val view = viewRef.get()
                preDrawListener?.let { listener ->
                    val registeredVto = registeredVtoRef?.get()
                    if (registeredVto != null && registeredVto.isAlive) {
                        runSafely { registeredVto.removeOnPreDrawListener(listener) }
                    }
                    val vto = view?.viewTreeObserver
                    if (vto != null && vto !== registeredVto && vto.isAlive) {
                        runSafely { vto.removeOnPreDrawListener(listener) }
                    }
                }
                preDrawListener = null
                registeredVtoRef = null
                attachListener?.let { listener ->
                    if (view != null) {
                        runSafely { view.removeOnAttachStateChangeListener(listener) }
                    }
                }
                attachListener = null
                fallbackRunnable?.let { runnable ->
                    runSafely { mainHandler.removeCallbacks(runnable) }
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

            val attach = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    // 宿主同步 removeView + addView 重挂载叠层容器时，取消待定离窗判定，避免误杀进场动画。
                    cancelPendingDetachCheck()
                    if (done.get()) return
                    val currentVto = runCatching { v.viewTreeObserver }.getOrNull()
                    val previousVto = registeredVtoRef?.get()
                    if (currentVto != null && currentVto.isAlive && currentVto !== previousVto) {
                        if (previousVto != null && previousVto.isAlive) {
                            runSafely { previousVto.removeOnPreDrawListener(preDraw) }
                        }
                        // Android dispatchAttachedToWindow 会先 merge 浮空 VTO 再回调此方法，先移除去重防重复注册泄漏。
                        runSafely { currentVto.removeOnPreDrawListener(preDraw) }
                        registeredVtoRef = WeakReference(currentVto)
                        runSafely { currentVto.addOnPreDrawListener(preDraw) }
                    }
                }

                override fun onViewDetachedFromWindow(v: View) {
                    if (done.get()) return
                    cancelPendingDetachCheck()
                    val check = Runnable {
                        pendingDetachCheck = null
                        if (done.get()) return@Runnable
                        val liveView = viewRef.get()
                        val stillAttached = liveView != null &&
                            runCatching { liveView.isAttachedToWindow }.getOrDefault(false)
                        if (!stillAttached) {
                            triggerAbort()
                        }
                    }
                    pendingDetachCheck = check
                    if (runCatching { mainHandler.post(check) }.getOrDefault(false) == false) {
                        triggerAbort()
                    }
                }
            }
            attachListener = attach
            runSafely { anchorView.addOnAttachStateChangeListener(attach) }

            val vto = runCatching { anchorView.viewTreeObserver }.getOrNull()
            if (vto != null && vto.isAlive) {
                registeredVtoRef = WeakReference(vto)
                runSafely { vto.addOnPreDrawListener(preDraw) }
            }

            // 兜底：若某些宿主容器未触发 PreDraw（或同步重挂载吞掉 View 队列），仍在 48ms 内启动进场，防止滞留屏外。
            val fallback = Runnable {
                if (done.get()) return@Runnable
                val measured = runCatching { readMeasuredHeight() }.getOrDefault(0)
                triggerReady(if (measured > 0) measured.toFloat() else fallbackStartOffset)
            }
            fallbackRunnable = fallback
            if (runCatching { mainHandler.postDelayed(fallback, 48L) }.getOrDefault(false) == false) {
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

        override fun observeEnterFrameSync(
            anchorView: View,
            onPreDraw: () -> Unit,
            onConfirmedDetach: () -> Unit
        ): EnterSyncHandle {
            val disposed = AtomicBoolean(false)
            val pendingDetachVerify = AtomicBoolean(false)
            val viewRef = WeakReference(anchorView)
            var registeredVtoRef: WeakReference<ViewTreeObserver>? = null
            var pendingDetachCheck: Runnable? = null

            fun cancelPendingDetachCheck() {
                pendingDetachCheck?.let { check ->
                    runSafely { mainHandler.removeCallbacks(check) }
                }
                pendingDetachCheck = null
                pendingDetachVerify.set(false)
            }

            val preDraw = ViewTreeObserver.OnPreDrawListener {
                if (disposed.get()) return@OnPreDrawListener true
                HostThreadGuard.run("comment.compose.subpage.enter_predraw") {
                    onPreDraw()
                }
                true
            }

            lateinit var attachListener: View.OnAttachStateChangeListener

            fun disposeAll() {
                if (!disposed.compareAndSet(false, true)) return
                cancelPendingDetachCheck()
                val view = viewRef.get()
                val registeredVto = registeredVtoRef?.get()
                if (registeredVto != null && registeredVto.isAlive) {
                    runSafely { registeredVto.removeOnPreDrawListener(preDraw) }
                }
                val liveVto = view?.viewTreeObserver
                if (liveVto != null && liveVto !== registeredVto && liveVto.isAlive) {
                    runSafely { liveVto.removeOnPreDrawListener(preDraw) }
                }
                registeredVtoRef = null
                if (view != null) {
                    runSafely { view.removeOnAttachStateChangeListener(attachListener) }
                }
            }

            fun scheduleDetachVerify() {
                if (disposed.get()) return
                if (!pendingDetachVerify.compareAndSet(false, true)) return
                val check = Runnable {
                    pendingDetachCheck = null
                    pendingDetachVerify.set(false)
                    if (disposed.get()) return@Runnable
                    val liveView = viewRef.get()
                    val stillAttached = liveView != null &&
                        runCatching { liveView.isAttachedToWindow }.getOrDefault(false)
                    if (!stillAttached) {
                        disposeAll()
                        HostThreadGuard.run("comment.compose.subpage.enter_detach_confirmed") {
                            onConfirmedDetach()
                        }
                    }
                }
                pendingDetachCheck = check
                if (runCatching { mainHandler.post(check) }.getOrDefault(false) == false) {
                    pendingDetachCheck = null
                    pendingDetachVerify.set(false)
                    disposeAll()
                    HostThreadGuard.run("comment.compose.subpage.enter_detach_confirmed") {
                        onConfirmedDetach()
                    }
                }
            }

            attachListener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    cancelPendingDetachCheck()
                    if (disposed.get()) return
                    val currentVto = runCatching { v.viewTreeObserver }.getOrNull()
                    val previousVto = registeredVtoRef?.get()
                    if (currentVto != null && currentVto.isAlive && currentVto !== previousVto) {
                        if (previousVto != null && previousVto.isAlive) {
                            runSafely { previousVto.removeOnPreDrawListener(preDraw) }
                        }
                        // Android dispatchAttachedToWindow 会先 merge 浮空 VTO 再回调此方法，先移除去重防重复注册泄漏。
                        runSafely { currentVto.removeOnPreDrawListener(preDraw) }
                        registeredVtoRef = WeakReference(currentVto)
                        runSafely { currentVto.addOnPreDrawListener(preDraw) }
                    }
                }

                override fun onViewDetachedFromWindow(v: View) {
                    scheduleDetachVerify()
                }
            }

            runSafely { anchorView.addOnAttachStateChangeListener(attachListener) }
            val initialVto = runCatching { anchorView.viewTreeObserver }.getOrNull()
            if (initialVto != null && initialVto.isAlive) {
                registeredVtoRef = WeakReference(initialVto)
                runSafely { initialVto.addOnPreDrawListener(preDraw) }
            }

            return object : EnterSyncHandle {
                override fun requestDetachVerify() {
                    scheduleDetachVerify()
                }

                override fun dispose() {
                    disposeAll()
                }
            }
        }

        private fun readViewRefreshRateHz(view: View): Float = runCatching {
            @Suppress("DEPRECATION")
            val rate = view.display?.refreshRate ?: DEFAULT_REFRESH_RATE_HZ
            if (rate.isFinite() && rate > 0f) {
                rate.coerceIn(MIN_REFRESH_RATE_HZ, MAX_REFRESH_RATE_HZ)
            } else {
                DEFAULT_REFRESH_RATE_HZ
            }
        }.getOrDefault(DEFAULT_REFRESH_RATE_HZ)

        override fun animateOffset(
            anchorView: View,
            fromOffset: Float,
            toOffset: Float,
            durationMs: Long,
            isEnter: Boolean,
            initialVelocityPxPerSec: Float,
            onUpdate: (offsetPx: Float, velocityPxPerSec: Float) -> Boolean,
            onEnd: (completedNormally: Boolean) -> Unit
        ): MotionHandle {
            val scale = currentAnimatorScaleForMotion()
            if (scale <= 0f) {
                HostThreadGuard.run("comment.compose.subpage.anim_instant") {
                    val keep = onUpdate(toOffset, 0f)
                    onEnd(keep)
                }
                return object : MotionHandle {
                    override fun cancel() = Unit
                }
            }

            val choreographer = runCatching { Choreographer.getInstance() }.getOrNull()
                ?: return animateOffsetWithValueAnimatorFallback(
                    fromOffset = fromOffset,
                    toOffset = toOffset,
                    durationMs = durationMs,
                    isEnter = isEnter,
                    onUpdate = onUpdate,
                    onEnd = onEnd
                )

            val scheduler = object : FrameScheduler {
                override fun postFrame(callback: (Long) -> Unit): () -> Unit {
                    val frameCallback = Choreographer.FrameCallback { frameTimeNanos ->
                        HostThreadGuard.run("comment.compose.subpage.anim_tick") {
                            callback(frameTimeNanos)
                        }
                    }
                    choreographer.postFrameCallback(frameCallback)
                    return {
                        runSafely { choreographer.removeFrameCallback(frameCallback) }
                    }
                }

                override fun nowNanos(): Long = System.nanoTime()
            }

            return runSpringMotionLoop(
                fromOffset = fromOffset,
                toOffset = toOffset,
                isEnter = isEnter,
                initialVelocityPxPerSec = initialVelocityPxPerSec,
                durationScale = scale,
                refreshRateHz = readViewRefreshRateHz(anchorView),
                frameScheduler = scheduler,
                onUpdate = { offsetPx, velocityPxPerSec ->
                    var keep = false
                    HostThreadGuard.run("comment.compose.subpage.anim_tick") {
                        keep = onUpdate(offsetPx, velocityPxPerSec)
                    }
                    keep
                },
                onEnd = { completedNormally ->
                    HostThreadGuard.run("comment.compose.subpage.anim_end") {
                        onEnd(completedNormally)
                    }
                }
            )
        }

        private fun animateOffsetWithValueAnimatorFallback(
            fromOffset: Float,
            toOffset: Float,
            durationMs: Long,
            isEnter: Boolean,
            onUpdate: (offsetPx: Float, velocityPxPerSec: Float) -> Boolean,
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
                    val keepGoing = onUpdate(value, 0f)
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
            var pendingDetachCheck: Runnable? = null

            fun cancelPendingCheck() {
                pendingDetachCheck?.let { check ->
                    runSafely { mainHandler.removeCallbacks(check) }
                }
                pendingDetachCheck = null
            }

            val listener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    cancelPendingCheck()
                }

                override fun onViewDetachedFromWindow(v: View) {
                    if (fired.get()) return
                    cancelPendingCheck()
                    val selfListener = this
                    val check = Runnable {
                        pendingDetachCheck = null
                        if (fired.get()) return@Runnable
                        val liveView = viewRef.get()
                        val stillAttached = liveView != null &&
                            runCatching { liveView.isAttachedToWindow }.getOrDefault(false)
                        if (!stillAttached && fired.compareAndSet(false, true)) {
                            if (liveView != null) {
                                runSafely { liveView.removeOnAttachStateChangeListener(selfListener) }
                            }
                            HostThreadGuard.run("comment.compose.subpage.detach_commit") {
                                onDetach()
                            }
                        }
                    }
                    pendingDetachCheck = check
                    if (runCatching { mainHandler.post(check) }.getOrDefault(false) == false) {
                        if (fired.compareAndSet(false, true)) {
                            runSafely { v.removeOnAttachStateChangeListener(selfListener) }
                            HostThreadGuard.run("comment.compose.subpage.detach_commit") {
                                onDetach()
                            }
                        }
                    }
                }
            }
            runSafely { anchorView.addOnAttachStateChangeListener(listener) }
            return {
                fired.set(true)
                cancelPendingCheck()
                val view = viewRef.get()
                if (view != null) {
                    runSafely { view.removeOnAttachStateChangeListener(listener) }
                }
            }
        }
    }
}
