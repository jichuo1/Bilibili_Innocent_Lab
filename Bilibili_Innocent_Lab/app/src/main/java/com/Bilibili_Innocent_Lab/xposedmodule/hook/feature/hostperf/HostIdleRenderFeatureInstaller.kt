// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf

import android.graphics.Canvas
import android.graphics.drawable.Animatable2
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.AnimatedVectorDrawable
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.TextView
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstallResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstaller
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureRuntimeStage
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isFinal
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.makeAccessible
import io.github.jichuo1.meguviz.android.extensions.AndroidVersion
import io.github.jichuo1.meguviz.hook.api.ParameterAccess
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * 宿主静止态离屏渲染优化安装器（独立开关 [FeaturePreferences.HOST_PERF_IDLE_RENDER]，默认关闭）。
 *
 * 保留并加固三类低风险优化：
 * 1. 完全离屏 Fresco `AnimatedDrawable2` 帧调度抑制（通过 `declaredClasses` 唯一语义锚点定位）；
 * 2. 完全离屏且无限循环的 RenderThread 原生动画暂停（`AnimatedImageDrawable` / `AnimatedVectorDrawable`，
 *    双侧均补全回调代理并在 `unregister`/`clearAnimationCallbacks` 清理映射）；
 * 3. `CustomMarqueeTextView` 离屏停绘与可见态节流平滑滚动（移除无关 `String`/`Int` 字段硬计数）。
 *
 * 已彻底移除：`HostOffscreenComposeGuard`（整窗 `Recomposer` 误冻结）、`FpsMonitor.start()`（`emptyFlow` 劫持）；
 * `Chronos` 相关治理已独立迁至 `chronos/HostChronosPerfFeatureInstaller.kt`。
 */
internal class HostIdleRenderFeatureInstaller(
    private val enabled: Boolean
) : FeatureInstaller {

    override val id: String = ID
    private val adaptedReported = AtomicBoolean(false)

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!enabled) {
            environment.reportStatus(CHANNEL_STATUS, "disabled")
            return FeatureInstallResult.Skipped("disabled")
        }
        if (!HostPerfHookSupport.isMainProcess(environment)) {
            return FeatureInstallResult.Skipped("non-main-process")
        }
        if (environment.classLoader == null) return FeatureInstallResult.Skipped("missing-class-loader")
        val coverage = HostPerfHookSupport.UnitCoverage()
        installOffscreenAnimatedDrawableGuard(environment, coverage)
        installOffscreenRtAnimationGuard(environment, coverage)
        installCustomMarqueeGuard(environment, coverage)

        val result = coverage.toInstallResult()
        if (result is FeatureInstallResult.Installed) {
            HostPerfHookSupport.reportOnce(
                flag = adaptedReported,
                env = environment,
                featureId = ID,
                stage = FeatureRuntimeStage.ADAPTED,
                logKey = "host_idle_render_opt_ok",
                logMessage = "[BIL] 宿主离屏渲染优化已安装: hooks=${result.hookCount}/${coverage.expectedUnits}"
            )
            environment.reportStatus(CHANNEL_STATUS, "installed:${result.hookCount}/${coverage.expectedUnits}")
        } else {
            environment.reportStatus(CHANNEL_STATUS, "skipped")
        }
        return result
    }

    private fun installOffscreenAnimatedDrawableGuard(
        environment: HookEnvironment,
        coverage: HostPerfHookSupport.UnitCoverage
    ) {
        coverage.addExpected(1)
        val animatedDrawableClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$ID.animated_drawable_owner",
            ANIMATED_DRAWABLE_CLASS
        ) ?: run {
            coverage.recordFailure(1)
            return
        }
        val runnableClass = resolveInvalidateRunnableClass(animatedDrawableClass) ?: run {
            environment.hookPoints.markFailed(
                "$ID.animated_drawable_runnable",
                null,
                IllegalStateException("runnable_not_unique")
            )
            HostPerfHookSupport.logSanitizedError(
                env = environment,
                featureId = ID,
                key = "$ID.animated_drawable_runnable_missing",
                summary = "AnimatedDrawable2 invalidate runnable anchor not unique",
                reportRuntimeError = false
            )
            coverage.recordFailure(1)
            return
        }
        val outerField = resolveOuterDrawableField(runnableClass, animatedDrawableClass) ?: run {
            environment.hookPoints.markFailed(
                "$ID.animated_drawable_field",
                null,
                NoSuchFieldException("outer_field_not_unique")
            )
            HostPerfHookSupport.logSanitizedError(
                env = environment,
                featureId = ID,
                key = "$ID.animated_drawable_field_missing",
                summary = "AnimatedDrawable2 outer field anchor not unique",
                reportRuntimeError = false
            )
            coverage.recordFailure(1)
            return
        }
        val runMethod = KavaMemberLookup.declaredMethods(runnableClass, makeAccessible = true) {
            !it.isStatic && it.name == "run" && it.parameterCount == 0
        }.singleOrNull() ?: run {
            environment.hookPoints.markFailed(
                "$ID.animated_drawable_run",
                null,
                NoSuchMethodException("run_not_unique")
            )
            HostPerfHookSupport.logSanitizedError(
                env = environment,
                featureId = ID,
                key = "$ID.animated_drawable_run_missing",
                summary = "AnimatedDrawable2 run method anchor not unique",
                reportRuntimeError = false
            )
            coverage.recordFailure(1)
            return
        }

        val guard = HostOffscreenAnimatedDrawableGuard()
        val breaker = HostPerfHookSupport.CircuitBreaker()
        val firstObserved = AtomicBoolean(false)
        val firstApplied = AtomicBoolean(false)

        coverage.record(
            HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = ID,
                hookKey = "$ID.animated_drawable_offscreen",
                method = runMethod,
                access = ParameterAccess.NO_ARGS,
                breaker = breaker,
                before = {
                    val runnable = instance as? Runnable ?: return@registerExactGuarded
                    val drawable = outerField.get(runnable) as? Drawable ?: return@registerExactGuarded
                    HostPerfHookSupport.reportOnce(firstObserved, environment, ID, FeatureRuntimeStage.OBSERVED)
                    if (!guard.shouldSuppressTick(drawable, runnable)) return@registerExactGuarded
                    result = null
                    HostPerfHookSupport.reportOnce(
                        firstApplied,
                        environment,
                        ID,
                        FeatureRuntimeStage.APPLIED,
                        logKey = "host_idle_anim_guard_hit",
                        logMessage = "[BIL] 已抑制离屏 AnimatedDrawable2 持续重绘"
                    )
                }
            )
        )
    }

    private fun installOffscreenRtAnimationGuard(
        environment: HookEnvironment,
        coverage: HostPerfHookSupport.UnitCoverage
    ) {
        val registries = ArrayList<AnimationCallbackRegistry>(2)
        val firstApplied = AtomicBoolean(false)
        val guard = HostOffscreenRtAnimationGuard(
            onFirstPaused = { drawable, owner ->
                HostPerfHookSupport.reportOnce(
                    firstApplied,
                    environment,
                    ID,
                    FeatureRuntimeStage.APPLIED,
                    logKey = "host_idle_rt_anim_guard_hit",
                    logMessage = "[BIL] 已暂停离屏无限循环 RenderThread 动画: type=${drawable.javaClass.simpleName}, owner=${owner.javaClass.simpleName}"
                )
            },
            onStateRemoved = { drawable ->
                for (index in 0 until registries.size) {
                    registries[index].pruneFor(drawable)
                }
            }
        )
        val breaker = HostPerfHookSupport.CircuitBreaker()

        val composeViewClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$ID.compose_view_owner",
            ANDROID_COMPOSE_VIEW_CLASS
        )
        if (composeViewClass != null) {
            val dispatchDraw = KavaMemberLookup.methodOrNull(composeViewClass, "dispatchDraw", Canvas::class.java)
                ?.takeIf { !it.isStatic && it.makeAccessible() }
            if (dispatchDraw != null) {
                HostPerfHookSupport.registerExactGuarded(
                    env = environment,
                    featureId = ID,
                    hookKey = "$ID.compose_dispatch_draw",
                    method = dispatchDraw,
                    access = ParameterAccess.READ_ARGS_VIEW,
                    breaker = breaker,
                    before = {
                        val view = instance as? View ?: return@registerExactGuarded
                        guard.pushDrawingOwner(view)
                    },
                    after = {
                        val view = instance as? View ?: return@registerExactGuarded
                        guard.popDrawingOwner(view)
                    }
                )
            }
        }

        if (AndroidVersion.isAtLeast(AndroidVersion.P)) {
            val imageRegistry = AnimationCallbackRegistry().also {
                it.attachGuard(guard)
                registries.add(it)
            }
            coverage.addExpected(1)
            coverage.record(
                installAnimatable2Hooks(
                    environment = environment,
                    targetClass = AnimatedImageDrawable::class.java,
                    keyPrefix = "$ID.animated_image",
                    guard = guard,
                    callbackRegistry = imageRegistry,
                    breaker = breaker
                )
            )
        }
        val vectorRegistry = AnimationCallbackRegistry().also {
            it.attachGuard(guard)
            registries.add(it)
        }
        coverage.addExpected(1)
        coverage.record(
            installAnimatable2Hooks(
                environment = environment,
                targetClass = AnimatedVectorDrawable::class.java,
                keyPrefix = "$ID.animated_vector",
                guard = guard,
                callbackRegistry = vectorRegistry,
                breaker = breaker
            )
        )
    }

    /**
     * 对 `AnimatedImageDrawable` / `AnimatedVectorDrawable` 对等安装回调代理与生命周期钩子。
     * 必须先成功挂上 `register`/`unregister`/`clearAnimationCallbacks` 才挂载 `draw`/`start`/`stop`，
     * 防止回调代理失败时向业务监听泄漏合成 `onAnimationEnd`。
     */
    private fun installAnimatable2Hooks(
        environment: HookEnvironment,
        targetClass: Class<out Drawable>,
        keyPrefix: String,
        guard: HostOffscreenRtAnimationGuard,
        callbackRegistry: AnimationCallbackRegistry,
        breaker: HostPerfHookSupport.CircuitBreaker
    ): Boolean {
        val regCb = KavaMemberLookup.methodOrNull(
            targetClass,
            "registerAnimationCallback",
            Animatable2.AnimationCallback::class.java
        )?.takeIf { !it.isStatic && it.makeAccessible() } ?: return false
        val unregCb = KavaMemberLookup.methodOrNull(
            targetClass,
            "unregisterAnimationCallback",
            Animatable2.AnimationCallback::class.java
        )?.takeIf { !it.isStatic && it.makeAccessible() } ?: return false
        val clearCb = KavaMemberLookup.methodOrNull(targetClass, "clearAnimationCallbacks")
            ?.takeIf { !it.isStatic && it.makeAccessible() } ?: return false
        val drawMethod = KavaMemberLookup.methodOrNull(targetClass, "draw", Canvas::class.java)
            ?.takeIf { !it.isStatic && it.makeAccessible() } ?: return false
        val startMethod = KavaMemberLookup.methodOrNull(targetClass, "start")
            ?.takeIf { !it.isStatic && it.makeAccessible() } ?: return false
        val stopMethod = KavaMemberLookup.methodOrNull(targetClass, "stop")
            ?.takeIf { !it.isStatic && it.makeAccessible() } ?: return false

        val regOk = HostPerfHookSupport.registerExactGuarded(
            env = environment,
            featureId = ID,
            hookKey = "${keyPrefix}_reg_cb",
            method = regCb,
            access = ParameterAccess.MUTABLE_ARGS,
            breaker = breaker,
            before = {
                if (!callbackRegistry.isActive) return@registerExactGuarded
                val drawable = instance as? Drawable ?: return@registerExactGuarded
                val original = argOrNull(0) as? Animatable2.AnimationCallback ?: return@registerExactGuarded
                if (original is GuardedAnimationCallback) return@registerExactGuarded
                args[0] = callbackRegistry.getOrCreate(drawable, original)
            }
        )
        val unregOk = HostPerfHookSupport.registerExactGuarded(
            env = environment,
            featureId = ID,
            hookKey = "${keyPrefix}_unreg_cb",
            method = unregCb,
            access = ParameterAccess.MUTABLE_ARGS,
            breaker = breaker,
            before = {
                val drawable = instance as? Drawable ?: return@registerExactGuarded
                val original = argOrNull(0) as? Animatable2.AnimationCallback ?: return@registerExactGuarded
                if (original is GuardedAnimationCallback) return@registerExactGuarded
                val wrapper = callbackRegistry.remove(drawable, original) ?: return@registerExactGuarded
                args[0] = wrapper
            }
        )
        val clearOk = HostPerfHookSupport.registerExactGuarded(
            env = environment,
            featureId = ID,
            hookKey = "${keyPrefix}_clear_cb",
            method = clearCb,
            access = ParameterAccess.NO_ARGS,
            breaker = breaker,
            after = {
                if (hasThrowable) return@registerExactGuarded
                val drawable = instance as? Drawable ?: return@registerExactGuarded
                callbackRegistry.clear(drawable)
            }
        )
        if (!regOk || !unregOk || !clearOk) return false

        val drawOk = HostPerfHookSupport.registerExactGuarded(
            env = environment,
            featureId = ID,
            hookKey = "${keyPrefix}_draw",
            method = drawMethod,
            access = ParameterAccess.READ_ARGS_VIEW,
            breaker = breaker,
            after = {
                if (!callbackRegistry.isActive || hasThrowable) return@registerExactGuarded
                val drawable = instance as? Drawable ?: return@registerExactGuarded
                val canvas = argOrNull(0) as? Canvas ?: return@registerExactGuarded
                if (!canvas.isHardwareAccelerated) return@registerExactGuarded
                // 优先取真实宿主 View，避免 ComposeView 内嵌 AndroidView 子控件被错归给整块 ComposeView。
                val resolvedHost = HostOffscreenAnimatedDrawableGuard.resolveHostView(drawable)
                val owner = resolvedHost ?: guard.currentDrawingOwner() ?: return@registerExactGuarded
                guard.onDrawableDrawn(drawable, owner, fromDrawingOwner = resolvedHost == null)
            }
        )
        val startOk = HostPerfHookSupport.registerExactGuarded(
            env = environment,
            featureId = ID,
            hookKey = "${keyPrefix}_start",
            method = startMethod,
            access = ParameterAccess.NO_ARGS,
            breaker = breaker,
            after = {
                if (!callbackRegistry.isActive || hasThrowable) return@registerExactGuarded
                val drawable = instance as? Drawable ?: return@registerExactGuarded
                guard.onExternalStart(drawable)
            }
        )
        val stopOk = HostPerfHookSupport.registerExactGuarded(
            env = environment,
            featureId = ID,
            hookKey = "${keyPrefix}_stop",
            method = stopMethod,
            access = ParameterAccess.NO_ARGS,
            breaker = breaker,
            after = {
                if (!callbackRegistry.isActive || hasThrowable) return@registerExactGuarded
                val drawable = instance as? Drawable ?: return@registerExactGuarded
                guard.onExternalStop(drawable)
            }
        )
        val complete = drawOk && startOk && stopOk
        if (complete) callbackRegistry.activate()
        return complete
    }

    /**
     * 按 `(Drawable, originalCallback)` 弱键管理代理映射，确保 `unregisterAnimationCallback` 与
     * `clearAnimationCallbacks` 立即移除映射，且 value 不反向强引 Drawable key。
     */
    private class AnimationCallbackRegistry {
        private val lock = Any()
        private val wrappersByDrawable = WeakHashMap<Drawable, WeakHashMap<Animatable2.AnimationCallback, WeakReference<GuardedAnimationCallback>>>()
        @Volatile
        private var guard: HostOffscreenRtAnimationGuard? = null
        @Volatile
        var isActive: Boolean = false
            private set

        fun attachGuard(target: HostOffscreenRtAnimationGuard) {
            guard = target
        }

        fun activate() {
            isActive = true
        }

        fun getOrCreate(drawable: Drawable, original: Animatable2.AnimationCallback): Animatable2.AnimationCallback {
            val activeGuard = guard ?: return original
            return synchronized(lock) {
                val perDrawable = wrappersByDrawable.getOrPut(drawable) { WeakHashMap() }
                perDrawable[original]?.get() ?: GuardedAnimationCallback(original, activeGuard).also {
                    perDrawable[original] = WeakReference(it)
                }
            }
        }

        fun remove(drawable: Drawable, original: Animatable2.AnimationCallback): Animatable2.AnimationCallback? =
            synchronized(lock) {
                val perDrawable = wrappersByDrawable[drawable] ?: return@synchronized null
                val wrapper = perDrawable.remove(original)?.get()
                if (perDrawable.isEmpty()) {
                    wrappersByDrawable.remove(drawable)
                }
                wrapper
            }

        fun clear(drawable: Drawable) {
            synchronized(lock) {
                wrappersByDrawable.remove(drawable)
            }
        }

        fun pruneFor(drawable: Drawable) {
            synchronized(lock) {
                val perDrawable = wrappersByDrawable[drawable] ?: return@synchronized
                val iter = perDrawable.entries.iterator()
                while (iter.hasNext()) {
                    if (iter.next().value.get() == null) iter.remove()
                }
                if (perDrawable.isEmpty()) {
                    wrappersByDrawable.remove(drawable)
                }
            }
        }
    }

    private class GuardedAnimationCallback(
        private val delegate: Animatable2.AnimationCallback,
        private val guard: HostOffscreenRtAnimationGuard
    ) : Animatable2.AnimationCallback() {
        override fun onAnimationStart(drawable: Drawable?) {
            if (drawable != null && guard.shouldSuppressStartCallback(drawable)) return
            delegate.onAnimationStart(drawable)
        }

        override fun onAnimationEnd(drawable: Drawable?) {
            if (drawable != null && guard.shouldSuppressEndCallback(drawable)) return
            delegate.onAnimationEnd(drawable)
        }
    }

    private fun resolveInvalidateRunnableClass(animatedDrawableClass: Class<*>): Class<*>? =
        runCatching {
            animatedDrawableClass.declaredClasses.filter { inner ->
                Runnable::class.java.isAssignableFrom(inner) &&
                    resolveOuterDrawableField(inner, animatedDrawableClass) != null
            }.singleOrNull()
        }.getOrNull()

    private fun resolveOuterDrawableField(runnableClass: Class<*>, animatedDrawableClass: Class<*>): Field? =
        KavaMemberLookup.declaredFields(runnableClass, makeAccessible = true) {
            !it.isStatic && animatedDrawableClass.isAssignableFrom(it.type)
        }.singleOrNull()

    private fun installCustomMarqueeGuard(
        environment: HookEnvironment,
        coverage: HostPerfHookSupport.UnitCoverage
    ) {
        coverage.addExpected(1)
        val marqueeClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$ID.custom_marquee_view",
            CUSTOM_MARQUEE_TEXT_VIEW_CLASS
        ) ?: run {
            coverage.recordFailure(1)
            return
        }
        if (!TextView::class.java.isAssignableFrom(marqueeClass)) {
            environment.hookPoints.markFailed(
                "$ID.custom_marquee_view",
                null,
                IllegalStateException("not_text_view")
            )
            coverage.recordFailure(1)
            return
        }

        val onDrawMethod = KavaMemberLookup.declaredMethods(marqueeClass, makeAccessible = true) {
            !it.isStatic && it.name == "onDraw" &&
                it.parameterCount == 1 && it.parameterTypes[0] == Canvas::class.java
        }.singleOrNull() ?: run {
            environment.hookPoints.markFailed(
                "$ID.custom_marquee_on_draw",
                null,
                NoSuchMethodException("on_draw_not_unique")
            )
            HostPerfHookSupport.logSanitizedError(
                env = environment,
                featureId = ID,
                key = "$ID.custom_marquee_on_draw_missing",
                summary = "CustomMarqueeTextView.onDraw anchor not unique",
                reportRuntimeError = false
            )
            coverage.recordFailure(1)
            return
        }

        val accessor = ReflectionCustomMarqueeAccessor.create(marqueeClass) ?: run {
            environment.hookPoints.markFailed(
                "$ID.custom_marquee_fields",
                null,
                NoSuchFieldException("marquee_fields_mismatch")
            )
            coverage.recordFailure(1)
            return
        }
        val firstOffscreenApplied = AtomicBoolean(false)
        val firstPacedApplied = AtomicBoolean(false)
        val guard = HostMarqueeRenderGuard(
            accessor = accessor,
            onFirstOffscreenPaused = {
                HostPerfHookSupport.reportOnce(
                    firstOffscreenApplied,
                    environment,
                    ID,
                    FeatureRuntimeStage.APPLIED,
                    logKey = "host_idle_marquee_offscreen_hit",
                    logMessage = "[BIL] 已挂起离屏 CustomMarqueeTextView 自旋重绘"
                )
            },
            onFirstPaced = {
                HostPerfHookSupport.reportOnce(
                    firstPacedApplied,
                    environment,
                    ID,
                    FeatureRuntimeStage.APPLIED,
                    logKey = "host_idle_marquee_paced_hit",
                    logMessage = "[BIL] 已启用 CustomMarqueeTextView 节流重绘"
                )
            }
        )
        val breaker = HostPerfHookSupport.CircuitBreaker()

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

        val drawOk = HostPerfHookSupport.registerExactGuarded(
            env = environment,
            featureId = ID,
            hookKey = "$ID.custom_marquee_on_draw",
            method = onDrawMethod,
            access = ParameterAccess.READ_ARGS_VIEW,
            breaker = breaker,
            before = {
                val view = instance as? TextView ?: return@registerExactGuarded
                if (guard.onBeforeDraw(view) == HostMarqueeRenderGuard.DrawAction.SKIP_OFFSCREEN) {
                    result = null
                }
            },
            after = {
                val view = instance as? TextView ?: return@registerExactGuarded
                guard.onAfterDraw(view, threw = hasThrowable)
            }
        )
        if (!drawOk) {
            coverage.recordFailure(1)
            return
        }

        if (setEnableMethod != null) {
            HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = ID,
                hookKey = "$ID.custom_marquee_set_enable",
                method = setEnableMethod,
                access = ParameterAccess.READ_ARGS_VIEW,
                breaker = breaker,
                before = {
                    val view = instance as? TextView ?: return@registerExactGuarded
                    val enable = argOrNull(0) as? Boolean ?: return@registerExactGuarded
                    guard.onBeforeSetCustomMarqueeEnable(view, enable)
                },
                after = {
                    if (hasThrowable) return@registerExactGuarded
                    val view = instance as? TextView ?: return@registerExactGuarded
                    val enable = argOrNull(0) as? Boolean ?: return@registerExactGuarded
                    guard.onAfterSetCustomMarqueeEnable(view, enable)
                }
            )
        }

        if (setTextMethod != null) {
            HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = ID,
                hookKey = "$ID.custom_marquee_set_text",
                method = setTextMethod,
                access = ParameterAccess.READ_ARGS_VIEW,
                breaker = breaker,
                after = {
                    if (hasThrowable) return@registerExactGuarded
                    val view = instance as? TextView ?: return@registerExactGuarded
                    val text = argOrNull(0) as? CharSequence
                    guard.onAfterSetText(view, text)
                }
            )
        }

        constructors.forEachIndexed { index, ctor ->
            HostPerfHookSupport.registerConstructorGuarded(
                env = environment,
                featureId = ID,
                hookKey = "$ID.custom_marquee_ctor_$index",
                constructor = ctor,
                access = ParameterAccess.NO_ARGS,
                breaker = breaker,
                after = {
                    if (hasThrowable) return@registerConstructorGuarded
                    val view = instance as? TextView ?: return@registerConstructorGuarded
                    guard.onInitialized(view)
                }
            )
        }
        coverage.recordSuccess(1)
    }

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

                val nonFinalFloats = instanceFields.filter { it.type == floatType && !it.isFinal }
                val finalFloats = instanceFields.filter { it.type == floatType && it.isFinal }
                val nonFinalBooleans = instanceFields.filter { it.type == booleanType && !it.isFinal }

                // 仅校验实际读写的 7 个字段结构，不再硬编码无关 String/Int 字段数量。
                if (nonFinalFloats.size != 3 ||
                    finalFloats.size != 2 ||
                    nonFinalBooleans.size != 2
                ) {
                    return null
                }

                return ReflectionCustomMarqueeAccessor(nonFinalFloats, finalFloats, nonFinalBooleans, initialResolved = null)
            }
        }
    }

    companion object {
        const val ID = FeaturePreferences.HOST_PERF_IDLE_RENDER
        private const val CHANNEL_STATUS = "host_perf.idle_render"
        private const val ANIMATED_DRAWABLE_CLASS = "com.facebook.fresco.animation.drawable.AnimatedDrawable2"
        private const val ANDROID_COMPOSE_VIEW_CLASS = "androidx.compose.ui.platform.AndroidComposeView"
        private const val CUSTOM_MARQUEE_TEXT_VIEW_CLASS = "com.bilibili.playerbizcommonv2.view.CustomMarqueeTextView"
    }
}
