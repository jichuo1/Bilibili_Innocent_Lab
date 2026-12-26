// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.graphics.Canvas
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.AnimatedVectorDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import android.widget.TextView
import androidx.annotation.RequiresApi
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
 *    离屏（如切换评论页/滑出屏幕/零尺寸）完全停绘 `0 FPS`，可见时以 `30 FPS` 时间补偿平滑滚动。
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

        if (installed == 0) {
            environment.reportStatus(CHANNEL_STATUS, "not-applicable-host")
            return FeatureInstallResult.Skipped("not-applicable-host")
        }
        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ADAPTED)
        environment.reportStatus(CHANNEL_STATUS, "installed:$installed")
        environment.logInfo("host_idle_render_opt_ok", "[BIL] 宿主静止空转优化已安装: hooks=$installed")
        return FeatureInstallResult.Installed(installed, complete = installed == 5)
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
    }
}
