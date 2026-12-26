// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.AnimatedVectorDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import android.widget.TextView
import androidx.annotation.RequiresApi
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostChronosIdleGuard
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostMarqueeRenderGuard
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostOffscreenAnimatedDrawableGuard
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostOffscreenComposeGuard
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostOffscreenRtAnimationGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isFinal
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.makeAccessible
import io.github.jichuo1.meguviz.android.extensions.AndroidVersion
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * 消除宿主静止态高帧率空转循环（零视觉与功能损失）：
 * 1. 挂起完全离屏的 Fresco `AnimatedDrawable2` 帧调度，回到可见区自动无缝续播；
 * 2. 拦截宿主 `kntr.base.basicstate.monitors.FpsMonitor.start()`，终止无条件 90Hz
 *    `Choreographer.postFrameCallback` 空转采样（返回宿主自身 `FlowKt.emptyFlow()`）；
 * 3. 当窗口内全部 `AbstractComposeView` 均已离屏时暂停该窗口 `Recomposer` 帧时钟，
 *    回到可见区首帧自动恢复，消除 ViewPager 邻页 Compose 动画在离屏时空转；
 * 4. 暂停完全离屏的 RenderThread 原生动画（`AnimatedImageDrawable` / `AnimatedVectorDrawable`），
 *    消除主线程休眠后仍由 `CanvasContext::prepareTree` 触发的 60Hz GPU 重绘，回显即刻续播；
 * 5. 治理视频详情页 `CustomMarqueeTextView` 的全帧率自旋重绘与重复平台 `TextView$Marquee` 回调，
 *    离屏（如切换评论页/滑出屏幕/零尺寸）完全停绘 `0 FPS`，可见时以 `30 FPS` 时间补偿平滑滚动；
 * 6. 治理宿主 Chronos（弹幕/字幕引擎）在视频暂停/播完时的 60Hz 空转与关弹幕无非弹幕覆盖层时的三线程空转，
 *    暂停/播完下保留画面静止弹幕与字幕并将 VSync 降至 0Hz（交互/播放即刻唤醒），
 *    点播关弹幕且确认无字幕/章节/卡片/互动等覆盖层时暂停 `ViewCoordinator`（开弹幕/开字幕即刻恢复并同步）。
 */
internal class HostIdleRenderOptimizationFeatureInstaller(
    private val enabled: Boolean
) : FeatureInstaller {

    override val id: String = ID

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!enabled) {
            environment.reportStatus(CHANNEL_STATUS, "disabled")
            return FeatureInstallResult.Skipped("disabled")
        }
        if (environment.processName != TARGET_PACKAGE) {
            return FeatureInstallResult.Skipped("non-main-process")
        }
        val loader = environment.classLoader ?: return FeatureInstallResult.Skipped("missing-class-loader")

        var installed = 0
        if (installOffscreenAnimatedDrawableGuard(environment, loader)) installed++
        if (installFpsMonitorIdleCut(environment, loader)) installed++
        if (installOffscreenComposeGuard(environment, loader)) installed++
        if (installOffscreenRtAnimationGuard(environment, loader)) installed++
        if (installCustomMarqueeGuard(environment, loader)) installed++
        if (installChronosIdleGuard(environment, loader)) installed++

        if (installed == 0) {
            environment.reportStatus(CHANNEL_STATUS, "not-applicable-host")
            return FeatureInstallResult.Skipped("not-applicable-host")
        }
        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ADAPTED)
        environment.reportStatus(CHANNEL_STATUS, "installed:$installed")
        environment.logInfo("host_idle_render_opt_ok", "[BIL] 宿主静止空转优化已安装: hooks=$installed")
        return FeatureInstallResult.Installed(installed, complete = installed == 6)
    }

    private fun installOffscreenAnimatedDrawableGuard(
        environment: HookEnvironment,
        loader: ClassLoader
    ): Boolean {
        val animatedDrawableClass = KavaMemberLookup.classOrNull(loader, ANIMATED_DRAWABLE_CLASS) ?: return false
        val runnableClass = resolveInvalidateRunnableClass(loader, animatedDrawableClass) ?: return false
        val outerField = resolveOuterDrawableField(runnableClass, animatedDrawableClass) ?: return false
        val runMethod = KavaMemberLookup.declaredMethods(runnableClass, makeAccessible = true) {
            !it.isStatic && it.name == "run" && it.parameterCount == 0
        }.singleOrNull() ?: return false

        val guard = HostOffscreenAnimatedDrawableGuard()
        val firstObserved = AtomicBoolean(false)
        val firstApplied = AtomicBoolean(false)
        return runCatching {
            environment.registrar.exact(
                "$ID.animated_drawable_offscreen",
                runMethod.declaringClass,
                runMethod.name
            ) {
                before {
                    val runnable = instance as? Runnable ?: return@before
                    val drawable = outerField.get(runnable) as? Drawable ?: return@before
                    if (firstObserved.compareAndSet(false, true)) {
                        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
                    }
                    if (!guard.shouldSuppressTick(drawable, runnable)) return@before
                    result = null
                    if (firstApplied.compareAndSet(false, true)) {
                        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                        environment.logInfo("host_idle_anim_guard_hit", "[BIL] 已拦截离屏 AnimatedDrawable2 持续重绘")
                    }
                }
            }
        }.onFailure { throwable ->
            environment.logError("host_idle_anim_guard_register", "[BIL] 离屏 AnimatedDrawable2 优化注册失败: $throwable")
        }.isSuccess
    }

    private fun installFpsMonitorIdleCut(
        environment: HookEnvironment,
        loader: ClassLoader
    ): Boolean {
        val monitorClass = KavaMemberLookup.classOrNull(loader, FPS_MONITOR_CLASS) ?: return false
        val startMethod = KavaMemberLookup.declaredMethods(monitorClass, makeAccessible = true) {
            !it.isStatic && it.name == "start" && it.parameterCount == 0
        }.singleOrNull() ?: return false
        val emptyFlowMethod = resolveHostEmptyFlowMethod(loader) ?: return false

        val firstApplied = AtomicBoolean(false)
        return runCatching {
            environment.registrar.exact(
                "$ID.fps_monitor_start",
                startMethod.declaringClass,
                startMethod.name
            ) {
                before {
                    val emptyFlow = runCatching { emptyFlowMethod.invoke(null) }.getOrNull() ?: return@before
                    result = emptyFlow
                    if (firstApplied.compareAndSet(false, true)) {
                        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                        environment.logInfo("host_idle_fps_monitor_cut", "[BIL] 已拦截 FpsMonitor 90Hz 常驻 VSync 采样")
                    }
                }
            }
        }.onFailure { throwable ->
            environment.logError("host_idle_fps_monitor_register", "[BIL] FpsMonitor 优化注册失败: $throwable")
        }.isSuccess
    }

    private fun installOffscreenComposeGuard(
        environment: HookEnvironment,
        loader: ClassLoader
    ): Boolean {
        val windowRecomposerClass = KavaMemberLookup.classOrNull(loader, WINDOW_RECOMPOSER_CLASS) ?: return false
        val recomposerClass = KavaMemberLookup.classOrNull(loader, RECOMPOSER_CLASS) ?: return false
        val abstractComposeViewClass = KavaMemberLookup.classOrNull(loader, ABSTRACT_COMPOSE_VIEW_CLASS) ?: return false

        val createMethod = KavaMemberLookup.declaredMethods(windowRecomposerClass, makeAccessible = true) {
            it.isStatic &&
                it.name == "createLifecycleAwareWindowRecomposer" &&
                it.parameterCount == 3 &&
                View::class.java.isAssignableFrom(it.parameterTypes[0]) &&
                recomposerClass.isAssignableFrom(it.returnType)
        }.singleOrNull() ?: return false

        val pauseMethod = KavaMemberLookup.methodOrNull(recomposerClass, "pauseCompositionFrameClock")
            ?.takeIf { !it.isStatic && it.parameterCount == 0 && it.makeAccessible() } ?: return false
        val resumeMethod = KavaMemberLookup.methodOrNull(recomposerClass, "resumeCompositionFrameClock")
            ?.takeIf { !it.isStatic && it.parameterCount == 0 && it.makeAccessible() } ?: return false
        val attachMethod = KavaMemberLookup.methodOrNull(abstractComposeViewClass, "onAttachedToWindow")
            ?.takeIf { !it.isStatic && it.parameterCount == 0 && it.makeAccessible() } ?: return false

        val guard = HostOffscreenComposeGuard(
            pauseFrameClock = { recomposer -> pauseMethod.invoke(recomposer) },
            resumeFrameClock = { recomposer -> resumeMethod.invoke(recomposer) },
            onFirstPaused = {
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                environment.logInfo("host_idle_compose_guard_hit", "[BIL] 已暂停离屏 Compose Recomposer 帧时钟")
            }
        )

        return runCatching {
            environment.registrar.exact(
                "$ID.compose_recomposer_create",
                createMethod.declaringClass,
                createMethod.name,
                *createMethod.parameterTypes
            ) {
                after {
                    if (hasThrowable) return@after
                    val anchor = argOrNull(0) as? View ?: return@after
                    val recomposer = result ?: return@after
                    guard.onRecomposerCreated(anchor, recomposer)
                }
            }
            environment.registrar.exact(
                "$ID.compose_view_attach",
                attachMethod.declaringClass,
                attachMethod.name
            ) {
                after {
                    if (hasThrowable) return@after
                    val composeView = instance as? View ?: return@after
                    guard.onComposeViewAttached(composeView)
                }
            }
            environment.registrar.exact(
                "$ID.compose_recomposer_pause",
                pauseMethod.declaringClass,
                pauseMethod.name
            ) {
                after {
                    if (hasThrowable) return@after
                    val recomposer = instance ?: return@after
                    guard.onExternalPause(recomposer)
                }
            }
            environment.registrar.exact(
                "$ID.compose_recomposer_resume",
                resumeMethod.declaringClass,
                resumeMethod.name
            ) {
                after {
                    if (hasThrowable) return@after
                    val recomposer = instance ?: return@after
                    guard.onExternalResume(recomposer)
                }
            }
        }.onFailure { throwable ->
            environment.logError("host_idle_compose_guard_register", "[BIL] 离屏 Compose 优化注册失败: $throwable")
        }.isSuccess
    }

    private fun installOffscreenRtAnimationGuard(
        environment: HookEnvironment,
        loader: ClassLoader
    ): Boolean {
        val guard = HostOffscreenRtAnimationGuard(
            onFirstPaused = { drawable, owner ->
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                environment.logInfo(
                    "host_idle_rt_anim_guard_hit",
                    "[BIL] 已暂停离屏 RenderThread 动画: type=${drawable.javaClass.simpleName}, owner=${owner.javaClass.simpleName}"
                )
            }
        )

        var hookedAny = false
        KavaMemberLookup.classOrNull(loader, ANDROID_COMPOSE_VIEW_CLASS)?.let { composeViewClass ->
            val dispatchDraw = KavaMemberLookup.methodOrNull(composeViewClass, "dispatchDraw", Canvas::class.java)
                ?.takeIf { !it.isStatic && it.makeAccessible() }
            if (dispatchDraw != null) {
                runCatching {
                    environment.registrar.exact(
                        "$ID.compose_dispatch_draw",
                        dispatchDraw.declaringClass,
                        dispatchDraw.name,
                        Canvas::class.java
                    ) {
                        before {
                            val view = instance as? View ?: return@before
                            guard.pushDrawingOwner(view)
                        }
                        after {
                            if (instance is View) guard.popDrawingOwner()
                        }
                    }
                }.onFailure { throwable ->
                    environment.logError("host_idle_rt_compose_draw_register", "[BIL] AndroidComposeView.dispatchDraw 注册失败: $throwable")
                }
            }
        }

        if (AndroidVersion.isAtLeast(AndroidVersion.P)) {
            if (installAnimatedImageDrawableHooks(environment, loader, guard)) {
                hookedAny = true
            }
        }
        if (installAnimatedVectorDrawableHooks(environment, guard)) {
            hookedAny = true
        }
        return hookedAny
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun installAnimatedImageDrawableHooks(
        environment: HookEnvironment,
        loader: ClassLoader,
        guard: HostOffscreenRtAnimationGuard
    ): Boolean {
        val success = runCatching {
            environment.registrar.exact(
                "$ID.animated_image_draw",
                AnimatedImageDrawable::class.java,
                "draw",
                Canvas::class.java
            ) {
                after {
                    if (hasThrowable) return@after
                    val drawable = instance as? Drawable ?: return@after
                    val canvas = argOrNull(0) as? Canvas ?: return@after
                    if (!canvas.isHardwareAccelerated) return@after
                    val owner = guard.currentDrawingOwner()
                        ?: HostOffscreenAnimatedDrawableGuard.resolveHostView(drawable)
                        ?: return@after
                    guard.onDrawableDrawn(drawable, owner)
                }
            }
            environment.registrar.exact(
                "$ID.animated_image_start",
                AnimatedImageDrawable::class.java,
                "start"
            ) {
                after {
                    if (hasThrowable) return@after
                    val drawable = instance as? Drawable ?: return@after
                    guard.onExternalStart(drawable)
                }
            }
            environment.registrar.exact(
                "$ID.animated_image_stop",
                AnimatedImageDrawable::class.java,
                "stop"
            ) {
                after {
                    if (hasThrowable) return@after
                    val drawable = instance as? Drawable ?: return@after
                    guard.onExternalStop(drawable)
                }
            }
        }.onFailure { throwable ->
            environment.logError("host_idle_aid_register", "[BIL] AnimatedImageDrawable 优化注册失败: $throwable")
        }.isSuccess

        // 屏蔽合成暂停/恢复触发的 kntr 图像动画回调，避免业务监听误判自然播完或重复回调 onStart。
        if (success) {
            KavaMemberLookup.classOrNull(loader, KNTR_ANIM_CALLBACK_CLASS)?.let { callbackClass ->
                val onEnd = KavaMemberLookup.methodOrNull(callbackClass, "onAnimationEnd", Drawable::class.java)
                    ?.takeIf { !it.isStatic && it.makeAccessible() }
                if (onEnd != null) {
                    runCatching {
                        environment.registrar.exact(
                            "$ID.kntr_anim_cb_end",
                            onEnd.declaringClass,
                            onEnd.name,
                            Drawable::class.java
                        ) {
                            before {
                                val drawable = argOrNull(0) as? Drawable ?: return@before
                                if (guard.shouldSuppressEndCallback(drawable)) result = null
                            }
                        }
                    }.onFailure { throwable ->
                        environment.logError("host_idle_kntr_cb_end", "[BIL] kntr 动画结束回调过滤注册失败: $throwable")
                    }
                }
                val onStart = KavaMemberLookup.methodOrNull(callbackClass, "onAnimationStart", Drawable::class.java)
                    ?.takeIf { !it.isStatic && it.makeAccessible() }
                if (onStart != null) {
                    runCatching {
                        environment.registrar.exact(
                            "$ID.kntr_anim_cb_start",
                            onStart.declaringClass,
                            onStart.name,
                            Drawable::class.java
                        ) {
                            before {
                                val drawable = argOrNull(0) as? Drawable ?: return@before
                                if (guard.shouldSuppressStartCallback(drawable)) result = null
                            }
                        }
                    }.onFailure { throwable ->
                        environment.logError("host_idle_kntr_cb_start", "[BIL] kntr 动画启动回调过滤注册失败: $throwable")
                    }
                }
            }
        }
        return success
    }

    private fun installAnimatedVectorDrawableHooks(
        environment: HookEnvironment,
        guard: HostOffscreenRtAnimationGuard
    ): Boolean = runCatching {
        environment.registrar.exact(
            "$ID.animated_vector_draw",
            AnimatedVectorDrawable::class.java,
            "draw",
            Canvas::class.java
        ) {
            after {
                if (hasThrowable) return@after
                val drawable = instance as? Drawable ?: return@after
                val canvas = argOrNull(0) as? Canvas ?: return@after
                if (!canvas.isHardwareAccelerated) return@after
                val owner = guard.currentDrawingOwner()
                    ?: HostOffscreenAnimatedDrawableGuard.resolveHostView(drawable)
                    ?: return@after
                guard.onDrawableDrawn(drawable, owner)
            }
        }
        environment.registrar.exact(
            "$ID.animated_vector_start",
            AnimatedVectorDrawable::class.java,
            "start"
        ) {
            after {
                if (hasThrowable) return@after
                val drawable = instance as? Drawable ?: return@after
                guard.onExternalStart(drawable)
            }
        }
        environment.registrar.exact(
            "$ID.animated_vector_stop",
            AnimatedVectorDrawable::class.java,
            "stop"
        ) {
            after {
                if (hasThrowable) return@after
                val drawable = instance as? Drawable ?: return@after
                guard.onExternalStop(drawable)
            }
        }
    }.onFailure { throwable ->
        environment.logError("host_idle_avd_register", "[BIL] AnimatedVectorDrawable 优化注册失败: $throwable")
    }.isSuccess

    private fun resolveInvalidateRunnableClass(loader: ClassLoader, animatedDrawableClass: Class<*>): Class<*>? {
        KavaMemberLookup.classOrNull(loader, ANIMATED_DRAWABLE_RUNNABLE_CLASS)?.let { candidate ->
            if (Runnable::class.java.isAssignableFrom(candidate)) return candidate
        }
        return runCatching {
            animatedDrawableClass.declaredClasses.firstOrNull { inner ->
                Runnable::class.java.isAssignableFrom(inner) &&
                    resolveOuterDrawableField(inner, animatedDrawableClass) != null
            }
        }.getOrNull()
    }

    private fun resolveOuterDrawableField(runnableClass: Class<*>, animatedDrawableClass: Class<*>): Field? {
        KavaMemberLookup.fieldOrNull(runnableClass, "this\$0")?.let { field ->
            if (animatedDrawableClass.isAssignableFrom(field.type) && field.makeAccessible()) return field
        }
        return KavaMemberLookup.declaredFields(runnableClass, makeAccessible = true) {
            !it.isStatic && animatedDrawableClass.isAssignableFrom(it.type)
        }.firstOrNull()
    }

    private fun resolveHostEmptyFlowMethod(loader: ClassLoader): Method? {
        val flowKt = KavaMemberLookup.classOrNull(loader, FLOW_KT_CLASS) ?: return null
        return KavaMemberLookup.declaredMethods(flowKt, makeAccessible = true) {
            it.isStatic && it.name == "emptyFlow" && it.parameterCount == 0
        }.firstOrNull()
    }

    private fun installCustomMarqueeGuard(
        environment: HookEnvironment,
        loader: ClassLoader
    ): Boolean {
        val marqueeClass = KavaMemberLookup.classOrNull(loader, CUSTOM_MARQUEE_TEXT_VIEW_CLASS) ?: return false
        if (!TextView::class.java.isAssignableFrom(marqueeClass)) return false

        val onDrawMethod = KavaMemberLookup.declaredMethods(marqueeClass, makeAccessible = true) {
            !it.isStatic && it.name == "onDraw" &&
                it.parameterCount == 1 && it.parameterTypes[0] == Canvas::class.java
        }.singleOrNull() ?: return false

        val accessor = ReflectionCustomMarqueeAccessor.create(marqueeClass) ?: return false
        val guard = HostMarqueeRenderGuard(
            accessor = accessor,
            onFirstOffscreenPaused = {
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                environment.logInfo("host_idle_marquee_offscreen_hit", "[BIL] 已挂起离屏 CustomMarqueeTextView 自旋重绘")
            },
            onFirstPaced = {
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                environment.logInfo("host_idle_marquee_paced_hit", "[BIL] 已启用 CustomMarqueeTextView 30FPS 节流重绘")
            }
        )

        val booleanType = classOf<Boolean>()
        val setEnableMethod = KavaMemberLookup.declaredMethods(marqueeClass, makeAccessible = true) {
            !it.isStatic && it.name == "setCustomMarqueeEnable" &&
                it.parameterCount == 1 && it.parameterTypes[0] == booleanType
        }.singleOrNull()

        val setTextMethod = KavaMemberLookup.declaredMethods(marqueeClass, makeAccessible = true) {
            !it.isStatic && it.name == "setText" &&
                it.parameterCount == 2 &&
                it.parameterTypes[0] == CharSequence::class.java &&
                it.parameterTypes[1] == TextView.BufferType::class.java
        }.singleOrNull()

        val constructors = KavaMemberLookup.declaredConstructors(marqueeClass, makeAccessible = true)

        return runCatching {
            environment.registrar.exact(
                "$ID.custom_marquee_on_draw",
                onDrawMethod.declaringClass,
                onDrawMethod.name,
                Canvas::class.java
            ) {
                before {
                    val view = instance as? TextView ?: return@before
                    if (guard.onBeforeDraw(view) == HostMarqueeRenderGuard.DrawAction.SKIP_OFFSCREEN) {
                        result = null
                    }
                }
                after {
                    val view = instance as? TextView ?: return@after
                    guard.onAfterDraw(view, threw = hasThrowable)
                }
            }

            if (setEnableMethod != null) {
                environment.registrar.exact(
                    "$ID.custom_marquee_set_enable",
                    setEnableMethod.declaringClass,
                    setEnableMethod.name,
                    booleanType
                ) {
                    before {
                        val view = instance as? TextView ?: return@before
                        val enable = argOrNull(0) as? Boolean ?: return@before
                        guard.onBeforeSetCustomMarqueeEnable(view, enable)
                    }
                    after {
                        if (hasThrowable) return@after
                        val view = instance as? TextView ?: return@after
                        val enable = argOrNull(0) as? Boolean ?: return@after
                        guard.onAfterSetCustomMarqueeEnable(view, enable)
                    }
                }
            }

            if (setTextMethod != null) {
                environment.registrar.exact(
                    "$ID.custom_marquee_set_text",
                    setTextMethod.declaringClass,
                    setTextMethod.name,
                    CharSequence::class.java,
                    TextView.BufferType::class.java
                ) {
                    after {
                        if (hasThrowable) return@after
                        val view = instance as? TextView ?: return@after
                        val text = argOrNull(0) as? CharSequence
                        guard.onAfterSetText(view, text)
                    }
                }
            }

            constructors.forEachIndexed { index, ctor ->
                environment.registrar.constructor("$ID.custom_marquee_ctor_$index", ctor) {
                    after {
                        if (hasThrowable) return@after
                        val view = instance as? TextView ?: return@after
                        guard.onInitialized(view)
                    }
                }
            }
        }.onFailure { throwable ->
            environment.logError("host_idle_marquee_register", "[BIL] CustomMarqueeTextView 优化注册失败: $throwable")
        }.isSuccess
    }

    private fun installChronosIdleGuard(
        environment: HookEnvironment,
        loader: ClassLoader
    ): Boolean {
        val chronosViewClass = KavaMemberLookup.classOrNull(loader, CHRONOS_VIEW_CLASS) ?: return false
        val coordinatorClass = KavaMemberLookup.classOrNull(loader, VIEW_COORDINATOR_CLASS) ?: return false
        val vsyncWaiterClass = KavaMemberLookup.classOrNull(loader, VSYNC_WAITER_CLASS) ?: return false
        val remoteHandlerClass = KavaMemberLookup.classOrNull(loader, CHRONOS_REMOTE_HANDLER_CLASS) ?: return false
        val enhancedRunnerClass = KavaMemberLookup.classOrNull(loader, ENHANCED_CHRONOS_RUNNER_CLASS) ?: return false
        val cronRunnerInterface = KavaMemberLookup.classOrNull(loader, CHRONOS_PACKAGE_RUNNER_CLASS) ?: return false

        val coordinatorField = KavaMemberLookup.fieldOrNull(chronosViewClass, "viewCoordinator")
            ?.takeIf { !it.isStatic && coordinatorClass.isAssignableFrom(it.type) && it.makeAccessible() }
            ?: return false
        val runnerUnderlyingField = KavaMemberLookup.fields(enhancedRunnerClass, includeSuperclasses = true, makeAccessible = true) {
            !it.isStatic && cronRunnerInterface.isAssignableFrom(it.type)
        }.singleOrNull() ?: return false

        val floatType = classOf<Float>()
        val longType = classOf<Long>()
        val booleanType = classOf<Boolean>()

        val setMaxFpsMethod = KavaMemberLookup.declaredMethods(chronosViewClass, makeAccessible = true) {
            !it.isStatic && it.name == "setMaximumFrameRate" &&
                it.parameterCount == 1 && it.parameterTypes[0] == floatType
        }.singleOrNull() ?: return false
        val setVisibilityMethod = KavaMemberLookup.declaredMethods(coordinatorClass, makeAccessible = true) {
            !it.isStatic && it.name == "setVisibility" &&
                it.parameterCount == 1 && it.parameterTypes[0] == booleanType
        }.singleOrNull() ?: return false
        val asyncWaitForVsyncMethod = KavaMemberLookup.declaredMethods(vsyncWaiterClass, makeAccessible = true) {
            it.isStatic && it.name == "asyncWaitForVsync" &&
                it.parameterCount == 1 && it.parameterTypes[0] == longType
        }.singleOrNull() ?: return false

        val onAttachedMethod = KavaMemberLookup.declaredMethods(chronosViewClass, makeAccessible = true) {
            !it.isStatic && it.name == "onAttachedToWindow" && it.parameterCount == 0
        }.singleOrNull() ?: return false
        val onDetachedMethod = KavaMemberLookup.declaredMethods(chronosViewClass, makeAccessible = true) {
            !it.isStatic && it.name == "onDetachedFromWindow" && it.parameterCount == 0
        }.singleOrNull() ?: return false
        val releaseViewMethod = KavaMemberLookup.declaredMethods(chronosViewClass, makeAccessible = true) {
            !it.isStatic && it.name == "release" && it.parameterCount == 0
        }.singleOrNull() ?: return false
        val onTouchViewMethod = KavaMemberLookup.declaredMethods(chronosViewClass, makeAccessible = true) {
            !it.isStatic && it.name == "onTouchEvent" && it.parameterCount == 1
        }.singleOrNull() ?: return false

        val surfaceChangedMethod = KavaMemberLookup.declaredMethods(coordinatorClass, makeAccessible = true) {
            !it.isStatic && it.name == "surfaceChanged" && it.parameterCount == 0
        }.singleOrNull()
        val surfaceCreatedMethod = KavaMemberLookup.declaredMethods(coordinatorClass, makeAccessible = true) {
            !it.isStatic && it.name == "surfaceCreated" && it.parameterCount == 1
        }.singleOrNull()
        val surfaceDestroyedMethod = KavaMemberLookup.declaredMethods(coordinatorClass, makeAccessible = true) {
            !it.isStatic && it.name == "surfaceDestroyed" && it.parameterCount == 0
        }.singleOrNull()
        val releaseCoordMethod = KavaMemberLookup.declaredMethods(coordinatorClass, makeAccessible = true) {
            !it.isStatic && it.name == "release" && it.parameterCount == 0
        }.singleOrNull()
        val dispatchPointerMethod = KavaMemberLookup.declaredMethods(coordinatorClass, makeAccessible = true) {
            !it.isStatic && it.name == "dispatchPointerEvent"
        }.singleOrNull()
        val dispatchKeyMethod = KavaMemberLookup.declaredMethods(coordinatorClass, makeAccessible = true) {
            !it.isStatic && it.name == "dispatchKeyEvent"
        }.singleOrNull()

        val initChronosViewMethod = KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
            !it.isStatic && it.name == "initChronosView" &&
                it.parameterCount == 1 && enhancedRunnerClass.isAssignableFrom(it.parameterTypes[0])
        }.singleOrNull() ?: return false
        val onPlayerClockChangedMethod = KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
            !it.isStatic && it.name == "onPlayerClockChanged" &&
                it.parameterCount == 3 && it.parameterTypes[0] == floatType && it.parameterTypes[1] == longType
        }.singleOrNull() ?: return false

        val guard = HostChronosIdleGuard(
            applyMaxFps = { view, fps ->
                try {
                    setMaxFpsMethod.invoke(view, fps)
                } catch (_: Throwable) {
                }
            },
            applyCoordinatorVisibility = { coord, visible ->
                try {
                    setVisibilityMethod.invoke(coord, visible)
                } catch (_: Throwable) {
                }
            },
            deliverVsyncCookie = { cookie ->
                try {
                    asyncWaitForVsyncMethod.invoke(null, cookie)
                } catch (_: Throwable) {
                }
            },
            onFirstPausedThrottle = {
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                environment.logInfo("host_idle_chronos_pause_throttle", "[BIL] 已启用 Chronos 暂停/播完态低频休眠")
            },
            onFirstDeepSleep = {
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                environment.logInfo("host_idle_chronos_deep_sleep", "[BIL] 已启用 Chronos 关弹幕无覆盖层态引擎休眠")
            }
        )

        val safeSceneValues = resolveSafeEnumIntValues(loader, CHRONOS_SCENE_ENUM_CLASS, HostChronosIdleGuard.SAFE_DEEP_SLEEP_SCENES)
        val safeBizValues = resolveSafeEnumIntValues(loader, CHRONOS_BIZ_ENUM_CLASS, HostChronosIdleGuard.SAFE_DEEP_SLEEP_BIZES)
        val viewProgressInspector = ChronosViewProgressInspector.create(loader)

        return runCatching {
            // 1. ChronosView 生命周期、触控与宿主帧率同步
            environment.registrar.exact("$ID.chronos_view_attached", onAttachedMethod.declaringClass, onAttachedMethod.name) {
                after {
                    val view = instance ?: return@after
                    val coord = runCatching { coordinatorField.get(view) }.getOrNull()
                    guard.onChronosViewAttached(view, coord)
                }
            }
            environment.registrar.exact("$ID.chronos_view_detached", onDetachedMethod.declaringClass, onDetachedMethod.name) {
                before {
                    val view = instance ?: return@before
                    guard.onChronosViewDetached(view)
                }
            }
            environment.registrar.exact("$ID.chronos_view_release", releaseViewMethod.declaringClass, releaseViewMethod.name) {
                before {
                    val view = instance ?: return@before
                    guard.onChronosViewReleased(view)
                }
            }
            environment.registrar.exact(
                "$ID.chronos_view_touch",
                onTouchViewMethod.declaringClass,
                onTouchViewMethod.name,
                *onTouchViewMethod.parameterTypes
            ) {
                before {
                    val view = instance ?: return@before
                    guard.onChronosUserInput(view)
                }
            }
            environment.registrar.exact(
                "$ID.chronos_view_set_max_fps",
                setMaxFpsMethod.declaringClass,
                setMaxFpsMethod.name,
                floatType
            ) {
                before {
                    val view = instance ?: return@before
                    val fps = argOrNull(0) as? Float ?: return@before
                    guard.onHostSetMaximumFrameRate(view, fps)
                }
            }

            // 2. ViewCoordinator 可见性、Surface 生命周期与输入事件
            environment.registrar.exact(
                "$ID.chronos_coord_set_visibility",
                setVisibilityMethod.declaringClass,
                setVisibilityMethod.name,
                booleanType
            ) {
                before {
                    val coord = instance ?: return@before
                    val visible = argOrNull(0) as? Boolean ?: return@before
                    guard.onHostCoordinatorSetVisibility(coord, visible)
                }
            }
            surfaceCreatedMethod?.let { m ->
                environment.registrar.exact("$ID.chronos_coord_surface_created", m.declaringClass, m.name, *m.parameterTypes) {
                    after {
                        val coord = instance ?: return@after
                        guard.onCoordinatorSurfaceChanged(coord)
                    }
                }
            }
            surfaceChangedMethod?.let { m ->
                environment.registrar.exact("$ID.chronos_coord_surface_changed", m.declaringClass, m.name) {
                    after {
                        val coord = instance ?: return@after
                        guard.onCoordinatorSurfaceChanged(coord)
                    }
                }
            }
            surfaceDestroyedMethod?.let { m ->
                environment.registrar.exact("$ID.chronos_coord_surface_destroyed", m.declaringClass, m.name) {
                    before {
                        val coord = instance ?: return@before
                        guard.onCoordinatorSurfaceDestroyedOrReleased(coord)
                    }
                }
            }
            releaseCoordMethod?.let { m ->
                environment.registrar.exact("$ID.chronos_coord_release", m.declaringClass, m.name) {
                    before {
                        val coord = instance ?: return@before
                        guard.onCoordinatorSurfaceDestroyedOrReleased(coord)
                    }
                }
            }
            dispatchPointerMethod?.let { m ->
                environment.registrar.exact("$ID.chronos_coord_pointer", m.declaringClass, m.name, *m.parameterTypes) {
                    before {
                        val coord = instance ?: return@before
                        guard.onCoordinatorUserInput(coord)
                    }
                }
            }
            dispatchKeyMethod?.let { m ->
                environment.registrar.exact("$ID.chronos_coord_key", m.declaringClass, m.name, *m.parameterTypes) {
                    before {
                        val coord = instance ?: return@before
                        guard.onCoordinatorUserInput(coord)
                    }
                }
            }

            // 3. VsyncWaiter 0Hz 挂起闸门
            environment.registrar.exact(
                "$ID.chronos_vsync_wait",
                asyncWaitForVsyncMethod.declaringClass,
                asyncWaitForVsyncMethod.name,
                longType
            ) {
                before {
                    val cookie = argOrNull(0) as? Long ?: return@before
                    if (guard.shouldParkVsync(cookie)) {
                        result = null
                    }
                }
            }

            // 4. RemoteServiceHandler 播放时钟、弹幕开关与覆盖层信号
            environment.registrar.exact(
                "$ID.chronos_remote_init",
                initChronosViewMethod.declaringClass,
                initChronosViewMethod.name,
                *initChronosViewMethod.parameterTypes
            ) {
                after {
                    val handler = instance ?: return@after
                    val runner = argOrNull(0) ?: return@after
                    val underlying = runCatching { runnerUnderlyingField.get(runner) }.getOrNull() ?: return@after
                    if (!chronosViewClass.isInstance(underlying)) return@after
                    val coord = runCatching { coordinatorField.get(underlying) }.getOrNull()
                    val isLandscape = (underlying as? View)?.resources?.configuration?.orientation ==
                        Configuration.ORIENTATION_LANDSCAPE
                    guard.onRemoteHandlerBindChronosView(handler, underlying, coord, initialFullScreen = isLandscape)
                }
            }
            environment.registrar.exact(
                "$ID.chronos_remote_clock",
                onPlayerClockChangedMethod.declaringClass,
                onPlayerClockChangedMethod.name,
                *onPlayerClockChangedMethod.parameterTypes
            ) {
                before {
                    val handler = instance ?: return@before
                    val rate = argOrNull(0) as? Float ?: return@before
                    guard.onPlayerClockChanged(handler, rate)
                }
            }

            registerRemoteHandlerOptionalHooks(
                environment = environment,
                loader = loader,
                remoteHandlerClass = remoteHandlerClass,
                enhancedRunnerClass = enhancedRunnerClass,
                chronosViewClass = chronosViewClass,
                runnerUnderlyingField = runnerUnderlyingField,
                safeSceneValues = safeSceneValues,
                safeBizValues = safeBizValues,
                viewProgressInspector = viewProgressInspector,
                guard = guard
            )

            registerInteractLayerSubtitleHooks(
                environment = environment,
                loader = loader,
                viewProgressInspector = viewProgressInspector,
                guard = guard
            )
            true
        }.onFailure { throwable ->
            environment.logError("host_idle_chronos_guard_register", "[BIL] Chronos 静止空转优化注册失败: $throwable")
        }.getOrDefault(false)
    }

    private fun registerRemoteHandlerOptionalHooks(
        environment: HookEnvironment,
        loader: ClassLoader,
        remoteHandlerClass: Class<*>,
        enhancedRunnerClass: Class<*>,
        chronosViewClass: Class<*>,
        runnerUnderlyingField: Field,
        safeSceneValues: Set<Int>,
        safeBizValues: Set<Int>,
        viewProgressInspector: ChronosViewProgressInspector,
        guard: HostChronosIdleGuard
    ) {
        val booleanType = classOf<Boolean>()

        // 弹幕开关状态变更
        val danmakuStateClass = KavaMemberLookup.classOrNull(loader, DANMAKU_STATE_CLASS)
        val danmakuIsVisibleMethod = danmakuStateClass?.let { cls ->
            KavaMemberLookup.declaredMethods(cls, makeAccessible = true) {
                !it.isStatic && it.name == "isVisible" && it.parameterCount == 0 && it.returnType == booleanType
            }.singleOrNull()
        }
        KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
            !it.isStatic && it.name == "onDanmakuStateChanged" && it.parameterCount == 1
        }.singleOrNull()?.let { m ->
            environment.registrar.exact("$ID.chronos_remote_dm_state", m.declaringClass, m.name, *m.parameterTypes) {
                before {
                    val handler = instance ?: return@before
                    val state = argOrNull(0) ?: return@before
                    val visible = if (danmakuIsVisibleMethod != null) {
                        runCatching { danmakuIsVisibleMethod.invoke(state) as? Boolean }.getOrNull()
                    } else {
                        (state as? Enum<*>)?.name != "OFF"
                    } ?: return@before
                    guard.onDanmakuVisibilityChanged(handler, visible)
                }
            }
        }

        // 场景/业务类型变更
        KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
            !it.isStatic && it.name == "onSceneAndBizChanged" && it.parameterCount == 1
        }.singleOrNull()?.let { m ->
            val reqClass = m.parameterTypes[0]
            val getScene = KavaMemberLookup.methodOrNull(reqClass, "getScene")?.takeIf { it.makeAccessible() }
            val getBiz = KavaMemberLookup.methodOrNull(reqClass, "getBiz")?.takeIf { it.makeAccessible() }
            if (getScene != null && getBiz != null && safeSceneValues.isNotEmpty() && safeBizValues.isNotEmpty()) {
                environment.registrar.exact("$ID.chronos_remote_scene_biz", m.declaringClass, m.name, *m.parameterTypes) {
                    before {
                        val handler = instance ?: return@before
                        val req = argOrNull(0) ?: return@before
                        val scene = runCatching { getScene.invoke(req) as? Int }.getOrNull()
                        val biz = runCatching { getBiz.invoke(req) as? Int }.getOrNull()
                        val allowed = scene != null && biz != null &&
                            scene in safeSceneValues && biz in safeBizValues
                        guard.onSceneAndBizChanged(handler, allowed)
                    }
                }
            }
        }

        // 非弹幕覆盖层防误伤信号：护眼模式、强制章节引导、在线人数浮层、PUGV 课程水印、进度看点/关注卡
        KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
            !it.isStatic && it.name == "onEyesProtectionModeChanged" &&
                it.parameterCount == 1 && it.parameterTypes[0] == booleanType
        }.singleOrNull()?.let { m ->
            environment.registrar.exact("$ID.chronos_remote_eyes", m.declaringClass, m.name, booleanType) {
                before {
                    val handler = instance ?: return@before
                    val enabled = argOrNull(0) as? Boolean ?: return@before
                    guard.onEyesProtectionChanged(handler, enabled)
                }
            }
        }
        KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
            !it.isStatic && it.name == "onForcedChapterGuide" &&
                it.parameterCount == 1 && it.parameterTypes[0] == booleanType
        }.singleOrNull()?.let { m ->
            environment.registrar.exact("$ID.chronos_remote_chapter_guide", m.declaringClass, m.name, booleanType) {
                before {
                    val handler = instance ?: return@before
                    val enabled = argOrNull(0) as? Boolean ?: return@before
                    guard.onForcedChapterGuideChanged(handler, enabled)
                }
            }
        }
        KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
            !it.isStatic && it.name == "onOnlineInfoChanged" && it.parameterCount == 1
        }.singleOrNull()?.let { m ->
            val getEnabled = KavaMemberLookup.methodOrNull(m.parameterTypes[0], "getEnabled")
                ?.takeIf { it.makeAccessible() }
            environment.registrar.exact("$ID.chronos_remote_online", m.declaringClass, m.name, *m.parameterTypes) {
                before {
                    val handler = instance ?: return@before
                    val req = argOrNull(0)
                    val enabled = if (req != null && getEnabled != null) {
                        runCatching { getEnabled.invoke(req) as? Boolean }.getOrNull() == true
                    } else {
                        req != null
                    }
                    guard.onOnlineInfoChanged(handler, enabled)
                }
            }
        }
        KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
            !it.isStatic && it.name == "onPUGVInfoChanged" && it.parameterCount == 1
        }.singleOrNull()?.let { m ->
            val getWaterMark = KavaMemberLookup.methodOrNull(m.parameterTypes[0], "getWaterMark")
                ?.takeIf { it.makeAccessible() }
            val getShowWatermark = getWaterMark?.returnType?.let { wmCls ->
                KavaMemberLookup.methodOrNull(wmCls, "getShowWatermark")?.takeIf { it.makeAccessible() }
            }
            environment.registrar.exact("$ID.chronos_remote_pugv", m.declaringClass, m.name, *m.parameterTypes) {
                before {
                    val handler = instance ?: return@before
                    val req = argOrNull(0)
                    val active = if (req != null && getWaterMark != null && getShowWatermark != null) {
                        val wm = runCatching { getWaterMark.invoke(req) }.getOrNull()
                        wm != null && runCatching { getShowWatermark.invoke(wm) as? Boolean }.getOrNull() == true
                    } else {
                        req != null
                    }
                    guard.onPugvInfoChanged(handler, active)
                }
            }
        }
        KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
            !it.isStatic && it.name == "configChronos" && it.parameterCount == 3
        }.singleOrNull()?.let { m ->
            environment.registrar.exact("$ID.chronos_remote_view_progress", m.declaringClass, m.name, *m.parameterTypes) {
                before {
                    val handler = instance ?: return@before
                    val detail = argOrNull(0)
                    guard.onViewProgressChanged(handler, viewProgressInspector.hasNonDanmakuOverlay(detail))
                }
            }
        }

        // 切视频、停止与交互瞬态唤醒
        for (methodName in listOf("notifyWorkInfoChanged", "updateCurrentWorkChanged")) {
            KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
                !it.isStatic && it.name == methodName
            }.forEachIndexed { idx, m ->
                environment.registrar.exact("$ID.chronos_remote_work_${methodName}_$idx", m.declaringClass, m.name, *m.parameterTypes) {
                    before {
                        val handler = instance ?: return@before
                        guard.onWorkChanged(handler)
                    }
                }
            }
        }
        for (methodName in listOf("onStop", "toBackground")) {
            KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
                !it.isStatic && it.name == methodName && it.parameterCount == 0
            }.singleOrNull()?.let { m ->
                environment.registrar.exact("$ID.chronos_remote_stop_$methodName", m.declaringClass, m.name) {
                    before {
                        val handler = instance ?: return@before
                        guard.onRemoteHandlerStopped(handler)
                    }
                }
            }
        }
        for (methodName in listOf(
            "onVideoSeeking",
            "onVideoSizeChanged",
            "onViewPortUpdate",
            "onPreferenceChanged",
            "filtersChanged",
            "addDanmaku",
            "likeDanmaku",
            "deleteDanmaku",
            "reCallDanmaku"
        )) {
            KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
                !it.isStatic && it.name == methodName
            }.forEachIndexed { idx, m ->
                environment.registrar.exact("$ID.chronos_remote_wake_${methodName}_$idx", m.declaringClass, m.name, *m.parameterTypes) {
                    before {
                        val handler = instance ?: return@before
                        guard.onTransientActivity(handler)
                    }
                }
            }
        }

        // 监听 EnhancedChronosPackageRunner.sendMessageAsync(Object, Map[, ...]) 两个重载：
        // 统一捕获全屏切换、字幕语言配置变更、弹幕开关、特征开关、听视频模式与互动覆盖层消息
        val screenStateReqClass = KavaMemberLookup.classOrNull(loader, SCREEN_STATE_CHANGE_REQUEST_CLASS)
        val screenStateFullGetter = screenStateReqClass?.let { cls ->
            KavaMemberLookup.methodOrNull(cls, "getFullScreen")?.takeIf { it.makeAccessible() }
        }
        val dmConfigReqClass = KavaMemberLookup.classOrNull(loader, DANMAKU_CONFIG_CHANGE_REQUEST_CLASS)
        val dmConfigSubGetter = dmConfigReqClass?.let { cls ->
            KavaMemberLookup.methodOrNull(cls, "getSubtitleConfig")?.takeIf { it.makeAccessible() }
        }
        val subCfgLangGetter = dmConfigSubGetter?.returnType?.let { cls ->
            KavaMemberLookup.methodOrNull(cls, "getLanguage")?.takeIf { it.makeAccessible() }
        }
        val subCfgSecLangGetter = dmConfigSubGetter?.returnType?.let { cls ->
            KavaMemberLookup.methodOrNull(cls, "getSecondaryLanguage")?.takeIf { it.makeAccessible() }
        }
        val dmVisibleReqClass = KavaMemberLookup.classOrNull(loader, DANMAKU_VISIBLE_CHANGE_REQUEST_CLASS)
        val dmVisibleEnabledGetter = dmVisibleReqClass?.let { cls ->
            KavaMemberLookup.methodOrNull(cls, "getEnabled")?.takeIf { it.makeAccessible() }
        }
        val featureListReqClass = KavaMemberLookup.classOrNull(loader, FEATURE_LIST_CHANGE_REQUEST_CLASS)
        val featureEyesGetter = featureListReqClass?.let { cls ->
            KavaMemberLookup.methodOrNull(cls, "getEyesProtectionMode")?.takeIf { it.makeAccessible() }
        }
        val featureForcedChapterGetter = featureListReqClass?.let { cls ->
            KavaMemberLookup.methodOrNull(cls, "getForcedChapterGuide")?.takeIf { it.makeAccessible() }
        }
        val audioOnlyReqClass = KavaMemberLookup.classOrNull(loader, AUDIO_ONLY_CHANGE_REQUEST_CLASS)
        val audioOnlyGetter = audioOnlyReqClass?.let { cls ->
            KavaMemberLookup.methodOrNull(cls, "getAudioOnly")?.takeIf { it.makeAccessible() }
        }

        fun handleRunnerMessage(runner: Any, msg: Any) {
            val underlying = runCatching { runnerUnderlyingField.get(runner) }.getOrNull() ?: return
            if (!chronosViewClass.isInstance(underlying)) return
            if (screenStateReqClass != null && screenStateReqClass.isInstance(msg)) {
                val full = screenStateFullGetter?.let { runCatching { it.invoke(msg) as? Boolean }.getOrNull() }
                if (full != null) {
                    guard.onFullScreenChangedForView(underlying, full)
                }
                return
            }
            if (dmConfigReqClass != null && dmConfigReqClass.isInstance(msg)) {
                val subCfg = dmConfigSubGetter?.let { runCatching { it.invoke(msg) }.getOrNull() } ?: return
                val lang = subCfgLangGetter?.let { runCatching { it.invoke(subCfg) as? String }.getOrNull() }
                val secLang = subCfgSecLangGetter?.let { runCatching { it.invoke(subCfg) as? String }.getOrNull() }
                if (lang != null || secLang != null) {
                    val active = HostChronosIdleGuard.isActiveSubtitleLanguage(lang) ||
                        HostChronosIdleGuard.isActiveSubtitleLanguage(secLang)
                    guard.onSubtitleStateChangedForView(underlying, active)
                }
                return
            }
            if (dmVisibleReqClass != null && dmVisibleReqClass.isInstance(msg)) {
                val enabled = dmVisibleEnabledGetter?.let { runCatching { it.invoke(msg) as? Boolean }.getOrNull() }
                if (enabled != null) {
                    guard.onDanmakuVisibilityChangedForView(underlying, enabled)
                }
                return
            }
            if (featureListReqClass != null && featureListReqClass.isInstance(msg)) {
                featureEyesGetter?.let { getter ->
                    val eyes = runCatching { getter.invoke(msg) as? Boolean }.getOrNull()
                    if (eyes != null) guard.onEyesProtectionChangedForView(underlying, eyes)
                }
                featureForcedChapterGetter?.let { getter ->
                    val forced = runCatching { getter.invoke(msg) as? Boolean }.getOrNull()
                    if (forced != null) guard.onForcedChapterGuideChangedForView(underlying, forced)
                }
                return
            }
            if (audioOnlyReqClass != null && audioOnlyReqClass.isInstance(msg)) {
                val audioOnly = if (audioOnlyGetter != null) {
                    runCatching { audioOnlyGetter.invoke(msg) as? Boolean }.getOrNull() == true
                } else {
                    true
                }
                guard.onAudioOnlyModeChangedForView(underlying, audioOnly)
                return
            }
            if (HostChronosIdleGuard.isInteractiveOverlayMessageClassName(msg.javaClass.name)) {
                guard.onInteractiveOverlayDetectedForView(underlying)
            }
        }

        KavaMemberLookup.declaredMethods(enhancedRunnerClass, makeAccessible = true) {
            !it.isStatic && it.name == "sendMessageAsync" &&
                (it.parameterCount == 2 || it.parameterCount == 5) &&
                it.parameterTypes[0] == Any::class.java
        }.forEachIndexed { idx, m ->
            environment.registrar.exact("$ID.chronos_runner_send_msg_$idx", m.declaringClass, m.name, *m.parameterTypes) {
                before {
                    val runner = instance ?: return@before
                    val msg = argOrNull(0) ?: return@before
                    handleRunnerMessage(runner, msg)
                }
            }
        }
    }

    private fun registerInteractLayerSubtitleHooks(
        environment: HookEnvironment,
        loader: ClassLoader,
        viewProgressInspector: ChronosViewProgressInspector,
        guard: HostChronosIdleGuard
    ) {
        val interactClass = KavaMemberLookup.classOrNull(loader, INTERACT_LAYER_SERVICE_CLASS) ?: return
        val getRemoteHandler = KavaMemberLookup.declaredMethods(interactClass, makeAccessible = true) {
            !it.isStatic && it.name == "getRemoteHandler" && it.parameterCount == 0
        }.singleOrNull() ?: return
        val getDanmakuParams = KavaMemberLookup.declaredMethods(interactClass, makeAccessible = true) {
            !it.isStatic && it.name == "getDanmakuParams" && it.parameterCount == 0
        }.singleOrNull()
        val isDanmakuClosed = getDanmakuParams?.returnType?.let { paramsClass ->
            KavaMemberLookup.declaredMethods(paramsClass, makeAccessible = true) {
                !it.isStatic && it.name == "isDanmakuClosed" && it.parameterCount == 0 && it.returnType == classOf<Boolean>()
            }.singleOrNull()
        }
        val getMainSubtitle = KavaMemberLookup.declaredMethods(interactClass, makeAccessible = true) {
            !it.isStatic && it.name == "getMainSubtitle" && it.parameterCount == 0
        }.singleOrNull()
        val getViceSubtitle = KavaMemberLookup.declaredMethods(interactClass, makeAccessible = true) {
            !it.isStatic && it.name == "getViceSubtitle" && it.parameterCount == 0
        }.singleOrNull()
        val hasAssSubtitle = KavaMemberLookup.declaredMethods(interactClass, makeAccessible = true) {
            !it.isStatic && it.name == "hasAssSubtitle" && it.parameterCount == 0 && it.returnType == classOf<Boolean>()
        }.singleOrNull()
        val getViewProgressDetail = KavaMemberLookup.declaredMethods(interactClass, makeAccessible = true) {
            !it.isStatic && it.name == "getViewProgressDetail" && it.parameterCount == 0
        }.singleOrNull()

        fun resolveHandler(service: Any): Any? = runCatching { getRemoteHandler.invoke(service) }.getOrNull()

        fun readSubtitleActive(service: Any): Boolean {
            val main = getMainSubtitle?.let { runCatching { it.invoke(service) }.getOrNull() }
            val vice = getViceSubtitle?.let { runCatching { it.invoke(service) }.getOrNull() }
            val ass = hasAssSubtitle?.let { runCatching { it.invoke(service) as? Boolean }.getOrNull() } == true
            return main != null || vice != null || ass
        }

        // 字幕加载/关闭：开启字幕时在事件前立即唤醒 Chronos，绝不漏显
        KavaMemberLookup.declaredMethods(interactClass, makeAccessible = true) {
            !it.isStatic && it.name == "loadSubtitle" && it.parameterCount == 2
        }.singleOrNull()?.let { m ->
            environment.registrar.exact("$ID.chronos_interact_load_subtitle", m.declaringClass, m.name, *m.parameterTypes) {
                before {
                    val service = instance ?: return@before
                    val handler = resolveHandler(service) ?: return@before
                    val ass = hasAssSubtitle?.let { runCatching { it.invoke(service) as? Boolean }.getOrNull() } == true
                    val active = argOrNull(0) != null || argOrNull(1) != null || ass
                    guard.onSubtitleStateChanged(handler, active)
                }
            }
        }
        KavaMemberLookup.declaredMethods(interactClass, makeAccessible = true) {
            !it.isStatic && it.name == "setSubtitleReply" && it.parameterCount == 1
        }.singleOrNull()?.let { m ->
            environment.registrar.exact("$ID.chronos_interact_subtitle_reply", m.declaringClass, m.name, *m.parameterTypes) {
                after {
                    val service = instance ?: return@after
                    val handler = resolveHandler(service) ?: return@after
                    guard.onSubtitleStateChanged(handler, readSubtitleActive(service))
                }
            }
        }
        KavaMemberLookup.declaredMethods(interactClass, makeAccessible = true) {
            !it.isStatic && it.name == "setSceneAndBizParams" && it.parameterCount == 2
        }.singleOrNull()?.let { m ->
            environment.registrar.exact("$ID.chronos_interact_scene_biz", m.declaringClass, m.name, *m.parameterTypes) {
                before {
                    val service = instance ?: return@before
                    val handler = resolveHandler(service) ?: return@before
                    val sceneName = (argOrNull(0) as? Enum<*>)?.name
                    val bizName = (argOrNull(1) as? Enum<*>)?.name
                    guard.onSceneAndBizChanged(handler, HostChronosIdleGuard.isSafeSceneAndBizName(sceneName, bizName))
                }
            }
        }
        KavaMemberLookup.declaredMethods(interactClass, makeAccessible = true) {
            !it.isStatic && it.name == "onStart" && it.parameterCount == 1
        }.singleOrNull()?.let { m ->
            environment.registrar.exact("$ID.chronos_interact_start", m.declaringClass, m.name, *m.parameterTypes) {
                after {
                    val service = instance ?: return@after
                    val handler = resolveHandler(service) ?: return@after
                    if (getDanmakuParams != null && isDanmakuClosed != null) {
                        val params = runCatching { getDanmakuParams.invoke(service) }.getOrNull()
                        val closed = params?.let { runCatching { isDanmakuClosed.invoke(it) as? Boolean }.getOrNull() }
                        if (closed != null) {
                            guard.onDanmakuVisibilityChanged(handler, !closed)
                        }
                    }
                    guard.onSubtitleStateChanged(handler, readSubtitleActive(service))
                    getViewProgressDetail?.let { vpGetter ->
                        val detail = runCatching { vpGetter.invoke(service) }.getOrNull()
                        if (detail != null) {
                            guard.onViewProgressChanged(handler, viewProgressInspector.hasNonDanmakuOverlay(detail))
                        }
                    }
                }
            }
        }
        KavaMemberLookup.declaredMethods(interactClass, makeAccessible = true) {
            !it.isStatic && it.name == "onStop" && it.parameterCount == 0
        }.singleOrNull()?.let { m ->
            environment.registrar.exact("$ID.chronos_interact_stop", m.declaringClass, m.name) {
                before {
                    val service = instance ?: return@before
                    val handler = resolveHandler(service) ?: return@before
                    guard.onRemoteHandlerStopped(handler)
                }
            }
        }
    }

    private fun resolveSafeEnumIntValues(
        loader: ClassLoader,
        enumClassName: String,
        allowedNames: Set<String>
    ): Set<Int> {
        val enumClass = KavaMemberLookup.classOrNull(loader, enumClassName) ?: return emptySet()
        val constants = enumClass.enumConstants ?: return emptySet()
        val getValue = KavaMemberLookup.declaredMethods(enumClass, makeAccessible = true) {
            !it.isStatic && it.name == "getValue" && it.parameterCount == 0 && it.returnType == classOf<Int>()
        }.singleOrNull() ?: return emptySet()
        val result = HashSet<Int>(allowedNames.size)
        for (constant in constants) {
            val enumConst = constant as? Enum<*> ?: continue
            if (enumConst.name in allowedNames) {
                val value = runCatching { getValue.invoke(enumConst) as? Int }.getOrNull()
                if (value != null) result.add(value)
            }
        }
        return result
    }

    private class ChronosViewProgressInspector(
        private val getVideoGuide: Method?,
        private val getVideoPoint: Method?,
        private val getVideoPointList: Method?,
        private val getDmResource: Method?,
        private val getAttentionCard: Method?,
        private val getShowTimeList: Method?
    ) {
        fun hasNonDanmakuOverlay(detail: Any?): Boolean {
            if (detail == null) return false
            val hasPoints = runCatching {
                val guide = getVideoGuide?.invoke(detail) ?: return@runCatching false
                val point = getVideoPoint?.invoke(guide) ?: return@runCatching false
                val list = getVideoPointList?.invoke(point) as? Collection<*>
                list?.isNotEmpty() == true
            }.getOrDefault(false)
            if (hasPoints) return true

            val hasAttention = runCatching {
                val dmRes = getDmResource?.invoke(detail) ?: return@runCatching false
                val card = getAttentionCard?.invoke(dmRes) ?: return@runCatching false
                val list = getShowTimeList?.invoke(card) as? Collection<*>
                list?.isNotEmpty() == true
            }.getOrDefault(false)
            return hasAttention
        }

        companion object {
            fun create(loader: ClassLoader): ChronosViewProgressInspector {
                val detailClass = KavaMemberLookup.classOrNull(loader, VIEW_PROGRESS_DETAIL_CLASS)
                val getVideoGuide = detailClass?.let { KavaMemberLookup.methodOrNull(it, "getVideoGuide")?.takeIf { m -> m.makeAccessible() } }
                val getVideoPoint = getVideoGuide?.returnType?.let { KavaMemberLookup.methodOrNull(it, "getVideoPoint")?.takeIf { m -> m.makeAccessible() } }
                val getVideoPointList = getVideoPoint?.returnType?.let { KavaMemberLookup.methodOrNull(it, "getVideoPointList")?.takeIf { m -> m.makeAccessible() } }
                val getDmResource = detailClass?.let { KavaMemberLookup.methodOrNull(it, "getDmResource")?.takeIf { m -> m.makeAccessible() } }
                val getAttentionCard = getDmResource?.returnType?.let { KavaMemberLookup.methodOrNull(it, "getAttentionCard")?.takeIf { m -> m.makeAccessible() } }
                val getShowTimeList = getAttentionCard?.returnType?.let { KavaMemberLookup.methodOrNull(it, "getShowTimeList")?.takeIf { m -> m.makeAccessible() } }
                return ChronosViewProgressInspector(
                    getVideoGuide = getVideoGuide,
                    getVideoPoint = getVideoPoint,
                    getVideoPointList = getVideoPointList,
                    getDmResource = getDmResource,
                    getAttentionCard = getAttentionCard,
                    getShowTimeList = getShowTimeList
                )
            }
        }
    }

    /**
     * `CustomMarqueeTextView` 字段访问器：优先校验精确类型与修饰符签名；
     * 若未来版本 R8 重命名成员，则通过 `<init>` / `setCustomMarqueeEnable` / `setText` 的运行时不变量结构化绑定。
     */
    private class ReflectionCustomMarqueeAccessor private constructor(
        private val nonFinalFloats: List<Field>,
        private val finalFloats: List<Field>,
        private val nonFinalBooleans: List<Field>,
        initialResolved: ResolvedFields?
    ) : HostMarqueeRenderGuard.FieldAccessor {

        private class ResolvedFields(
            val textWidth: Field,
            val x1: Field,
            val scrolling: Field,
            val speed: Field,
            val x2: Field,
            val gap: Field,
            val enabled: Field
        )

        @Volatile
        private var resolved: ResolvedFields? = initialResolved
        private var pendingEnabledField: Field? = null
        private var pendingScrollingField: Field? = null

        override val isBound: Boolean get() = resolved != null

        override fun onInitialized(view: TextView) {
            if (resolved != null || pendingEnabledField != null) return
            if (nonFinalBooleans.size != 2) return
            if (!view.text.isNullOrEmpty()) return
            val first = nonFinalBooleans[0].getBoolean(view)
            val second = nonFinalBooleans[1].getBoolean(view)
            if (first && !second) {
                pendingEnabledField = nonFinalBooleans[0]
                pendingScrollingField = nonFinalBooleans[1]
            } else if (!first && second) {
                pendingEnabledField = nonFinalBooleans[1]
                pendingScrollingField = nonFinalBooleans[0]
            }
        }

        override fun onSetCustomMarqueeEnable(view: TextView, enable: Boolean) {
            if (resolved != null || pendingEnabledField != null) return
            if (nonFinalBooleans.size != 2) return
            val first = nonFinalBooleans[0].getBoolean(view)
            val second = nonFinalBooleans[1].getBoolean(view)
            if (first == enable && second != enable) {
                pendingEnabledField = nonFinalBooleans[0]
                pendingScrollingField = nonFinalBooleans[1]
            } else if (second == enable && first != enable) {
                pendingEnabledField = nonFinalBooleans[1]
                pendingScrollingField = nonFinalBooleans[0]
            }
        }

        override fun onAfterSetText(view: TextView, text: CharSequence?) {
            if (resolved != null) return
            val enabledField = pendingEnabledField ?: return
            val scrollingField = pendingScrollingField ?: return
            val str = text?.toString()
            if (str.isNullOrEmpty()) return
            if (nonFinalFloats.size != 3 || finalFloats.size != 2) return

            val measured = view.paint?.measureText(str) ?: return
            if (!measured.isFinite() || measured <= 0f) return

            val values = FloatArray(3) { nonFinalFloats[it].getFloat(view) }
            val x1Index = (0 until 3).firstOrNull { values[it] == 0f } ?: return
            val textWidthIndex = (0 until 3)
                .filter { it != x1Index }
                .minByOrNull { abs(values[it] - measured) }
                ?.takeIf { HostMarqueeRenderGuard.matchesFloatApprox(values[it], measured) }
                ?: return
            val x2Index = (0 until 3).firstOrNull { it != x1Index && it != textWidthIndex } ?: return
            val expectedGap = values[x2Index] - values[textWidthIndex]
            if (!expectedGap.isFinite() || expectedGap < 0f) return

            val finalValues = FloatArray(2) { finalFloats[it].getFloat(view) }
            val gapIndex = (0 until 2)
                .minByOrNull { abs(finalValues[it] - expectedGap) }
                ?.takeIf { HostMarqueeRenderGuard.matchesFloatApprox(finalValues[it], expectedGap) }
                ?: return
            val speedIndex = 1 - gapIndex
            if (!finalValues[speedIndex].isFinite() || finalValues[speedIndex] <= 0f) return

            resolved = ResolvedFields(
                textWidth = nonFinalFloats[textWidthIndex],
                x1 = nonFinalFloats[x1Index],
                scrolling = scrollingField,
                speed = finalFloats[speedIndex],
                x2 = nonFinalFloats[x2Index],
                gap = finalFloats[gapIndex],
                enabled = enabledField
            )
        }

        override fun isEnabled(view: TextView): Boolean = resolved?.enabled?.getBoolean(view) ?: false
        override fun isScrolling(view: TextView): Boolean = resolved?.scrolling?.getBoolean(view) ?: false
        override fun setScrolling(view: TextView, value: Boolean) {
            resolved?.scrolling?.setBoolean(view, value)
        }

        override fun getTextWidth(view: TextView): Float = resolved?.textWidth?.getFloat(view) ?: 0f
        override fun getX1(view: TextView): Float = resolved?.x1?.getFloat(view) ?: 0f
        override fun setX1(view: TextView, value: Float) {
            resolved?.x1?.setFloat(view, value)
        }

        override fun getX2(view: TextView): Float = resolved?.x2?.getFloat(view) ?: 0f
        override fun setX2(view: TextView, value: Float) {
            resolved?.x2?.setFloat(view, value)
        }

        override fun getSpeed(view: TextView): Float = resolved?.speed?.getFloat(view) ?: 0f
        override fun getGap(view: TextView): Float = resolved?.gap?.getFloat(view) ?: 0f

        companion object {
            fun create(marqueeClass: Class<*>): ReflectionCustomMarqueeAccessor? {
                val instanceFields = KavaMemberLookup.declaredFields(marqueeClass, makeAccessible = true) {
                    !it.isStatic
                }
                val floatType = classOf<Float>()
                val booleanType = classOf<Boolean>()
                val intType = classOf<Int>()

                val nonFinalFloats = instanceFields.filter { it.type == floatType && !it.isFinal }
                val finalFloats = instanceFields.filter { it.type == floatType && it.isFinal }
                val nonFinalBooleans = instanceFields.filter { it.type == booleanType && !it.isFinal }
                val stringFields = instanceFields.filter { it.type == String::class.java }
                val intFields = instanceFields.filter { it.type == intType }

                if (nonFinalFloats.size != 3 ||
                    finalFloats.size != 2 ||
                    nonFinalBooleans.size != 2 ||
                    stringFields.size != 1 ||
                    intFields.size != 1
                ) {
                    return null
                }

                val byName = instanceFields.associateBy { it.name }
                val b = byName["b"]?.takeIf { it.type == floatType && !it.isFinal }
                val c = byName["c"]?.takeIf { it.type == floatType && !it.isFinal }
                val d = byName["d"]?.takeIf { it.type == booleanType && !it.isFinal }
                val f = byName["f"]?.takeIf { it.type == floatType && it.isFinal }
                val h = byName["h"]?.takeIf { it.type == floatType && !it.isFinal }
                val i = byName["i"]?.takeIf { it.type == floatType && it.isFinal }
                val j = byName["j"]?.takeIf { it.type == booleanType && !it.isFinal }

                val exact = if (b != null && c != null && d != null && f != null && h != null && i != null && j != null) {
                    ResolvedFields(
                        textWidth = b,
                        x1 = c,
                        scrolling = d,
                        speed = f,
                        x2 = h,
                        gap = i,
                        enabled = j
                    )
                } else {
                    null
                }
                return ReflectionCustomMarqueeAccessor(nonFinalFloats, finalFloats, nonFinalBooleans, exact)
            }
        }
    }

    companion object {
        const val ID = "host_idle_render_opt"
        private const val TARGET_PACKAGE = "tv.danmaku.bili"
        private const val CHANNEL_STATUS = "host_idle_render_opt_status"
        private const val ANIMATED_DRAWABLE_CLASS = "com.facebook.fresco.animation.drawable.AnimatedDrawable2"
        private const val ANIMATED_DRAWABLE_RUNNABLE_CLASS = "com.facebook.fresco.animation.drawable.AnimatedDrawable2\$1"
        private const val FPS_MONITOR_CLASS = "kntr.base.basicstate.monitors.FpsMonitor"
        private const val FLOW_KT_CLASS = "kotlinx.coroutines.flow.FlowKt"
        private const val WINDOW_RECOMPOSER_CLASS = "androidx.compose.ui.platform.WindowRecomposer_androidKt"
        private const val RECOMPOSER_CLASS = "androidx.compose.runtime.Recomposer"
        private const val ABSTRACT_COMPOSE_VIEW_CLASS = "androidx.compose.ui.platform.AbstractComposeView"
        private const val ANDROID_COMPOSE_VIEW_CLASS = "androidx.compose.ui.platform.AndroidComposeView"
        private const val KNTR_ANIM_CALLBACK_CLASS = "kntr.base.imageloader.d"
        private const val CUSTOM_MARQUEE_TEXT_VIEW_CLASS = "com.bilibili.playerbizcommonv2.view.CustomMarqueeTextView"
        private const val CHRONOS_VIEW_CLASS = "com.bilibili.cron.ChronosView"
        private const val VIEW_COORDINATOR_CLASS = "com.bilibili.cron.ViewCoordinator"
        private const val VSYNC_WAITER_CLASS = "com.bilibili.cron.VsyncWaiter"
        private const val CHRONOS_PACKAGE_RUNNER_CLASS = "com.bilibili.cron.ChronosPackageRunner"
        private const val ENHANCED_CHRONOS_RUNNER_CLASS = "com.bilibili.common.chronoscommon.EnhancedChronosPackageRunner"
        private const val CHRONOS_REMOTE_HANDLER_CLASS =
            "tv.danmaku.biliplayerv2.service.interact.biz.chronos.chronosrpc.remote.RemoteServiceHandler"
        private const val INTERACT_LAYER_SERVICE_CLASS =
            "tv.danmaku.biliplayerv2.service.interact.biz.InteractLayerService"
        private const val DANMAKU_STATE_CLASS = "tv.danmaku.biliplayerv2.service.interact.core.DanmakuState"
        private const val CHRONOS_SCENE_ENUM_CLASS = "tv.danmaku.biliplayerv2.service.interact.biz.chronos.ChronosScene"
        private const val CHRONOS_BIZ_ENUM_CLASS = "tv.danmaku.biliplayerv2.service.interact.biz.chronos.ChronosBiz"
        private const val VIEW_PROGRESS_DETAIL_CLASS =
            "tv.danmaku.biliplayerv2.service.interact.biz.model.viewprogress.uniteviewprogress.ViewProgressDetail"
        private const val SCREEN_STATE_CHANGE_REQUEST_CLASS =
            "tv.danmaku.biliplayerv2.service.interact.biz.chronos.chronosrpc.methods.send.ScreenStateChange\$Request"
        private const val DANMAKU_CONFIG_CHANGE_REQUEST_CLASS =
            "tv.danmaku.biliplayerv2.service.interact.biz.chronos.chronosrpc.methods.send.DanmakuConfigChange\$Request"
        private const val DANMAKU_VISIBLE_CHANGE_REQUEST_CLASS =
            "tv.danmaku.biliplayerv2.service.interact.biz.chronos.chronosrpc.methods.send.DanmakuVisibleChange\$Request"
        private const val FEATURE_LIST_CHANGE_REQUEST_CLASS =
            "tv.danmaku.biliplayerv2.service.interact.biz.chronos.chronosrpc.methods.send.FeatureListChange\$Request"
        private const val AUDIO_ONLY_CHANGE_REQUEST_CLASS =
            "tv.danmaku.biliplayerv2.service.interact.biz.chronos.chronosrpc.methods.send.AudioOnlyModeChange\$Request"
    }
}
