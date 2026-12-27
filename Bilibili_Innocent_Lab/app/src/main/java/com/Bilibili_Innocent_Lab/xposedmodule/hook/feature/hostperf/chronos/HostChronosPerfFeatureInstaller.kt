// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf.chronos

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Path
import android.graphics.Rect
import android.text.Layout
import android.text.TextPaint
import android.view.MotionEvent
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstallResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstaller
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureRuntimeStage
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf.HostPerfHookSupport
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.reportRuntimeEvidence
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.makeAccessible
import io.github.jichuo1.meguviz.hook.api.ParameterAccess
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 宿主 Chronos 弹幕/字幕引擎统一性能优化安装器（独立开关 `host_perf_chronos`，默认关闭，彻底脱离 `HostUiPowerPolicy`）：
 *
 * 将原本割裂在两处巨型安装器中的 Chronos 子系统合并收束为单一真源（2 个独立单元按分母记账）：
 * 1. **Chronos 暂停降频与保守深休眠**（[HostChronosIdleGuard] + [HostChronosSignalBinder]）：
 *    已彻底移除进程全局静态帧挂起，仅按单实例 `ChronosView.setMaximumFrameRate` 治理暂停空转，
 *    深休眠仅在全部 5 项保护性覆盖层检查完备（fail-closed）时启用，并在 `ChronosView.release()` 时联动清空 Canvas 缓存；
 * 2. **Chronos `com.bilibili.cron.Canvas` 文本测量与绘制快路径**（[HostChronosCanvasOptimizer]）：
 *    原子双注册（`measureText` 强校验 `Rect` 返回类型 + `drawText` 强校验 `Void` 返回类型，均使用 `READ_ARGS_VIEW`），
 *    带独立熔断阀与隔离 `TextPaint` 副本。
 */
internal class HostChronosPerfFeatureInstaller(
    private val enabled: Boolean
) : FeatureInstaller {

    override val id: String = ID

    private val observedReported = AtomicBoolean(false)
    private val idleAppliedReported = AtomicBoolean(false)
    private val canvasAppliedReported = AtomicBoolean(false)
    private val idleBreaker = HostPerfHookSupport.CircuitBreaker()
    private val canvasBreaker = HostPerfHookSupport.CircuitBreaker()

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!enabled) {
            environment.reportStatus(CHANNEL_STATUS, "disabled")
            return FeatureInstallResult.Skipped("disabled")
        }
        if (!HostPerfHookSupport.isMainProcess(environment)) {
            return FeatureInstallResult.Skipped("non-main-process")
        }
        if (environment.classLoader == null) {
            return FeatureInstallResult.Skipped("missing-class-loader")
        }

        val canvasOptimizer = HostChronosCanvasOptimizer(
            onFirstObserved = {
                HostPerfHookSupport.reportOnce(observedReported, environment, ID, FeatureRuntimeStage.OBSERVED)
            },
            onFirstFastMeasure = {
                HostPerfHookSupport.reportOnce(
                    canvasAppliedReported,
                    environment,
                    ID,
                    FeatureRuntimeStage.APPLIED,
                    "host_perf_chronos_canvas_measure",
                    "[BIL] 已启用 Chronos Canvas 文本测量缓存与安全单行快路径"
                )
            },
            onFirstFastDraw = {
                HostPerfHookSupport.reportOnce(
                    canvasAppliedReported,
                    environment,
                    ID,
                    FeatureRuntimeStage.APPLIED,
                    "host_perf_chronos_canvas_draw",
                    "[BIL] 已启用 Chronos Canvas 文本直绘快路径"
                )
            }
        )

        val coverage = HostPerfHookSupport.UnitCoverage(totalUnits = 2)
        coverage.record(installChronosIdleGuard(environment, canvasOptimizer))
        coverage.record(installChronosCanvasTextOptimization(environment, canvasOptimizer))

        val result = coverage.toInstallResult(emptyReason = "not-applicable-host")
        if (result is FeatureInstallResult.Installed) {
            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ADAPTED)
            environment.reportStatus(CHANNEL_STATUS, "installed:${coverage.installedUnits}/${coverage.totalUnits}")
            environment.logInfo(
                "host_perf_chronos_ok",
                "[BIL] Chronos 性能优化已安装: units=${coverage.installedUnits}/${coverage.totalUnits}"
            )
        } else {
            environment.reportStatus(CHANNEL_STATUS, "not-applicable-host")
        }
        return result
    }

    private fun installChronosIdleGuard(
        environment: HookEnvironment,
        canvasOptimizer: HostChronosCanvasOptimizer
    ): Boolean {
        val chronosViewClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$ID.chronos_view",
            CHRONOS_VIEW_CLASS
        ) ?: return false
        val coordinatorClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$ID.view_coordinator",
            VIEW_COORDINATOR_CLASS
        ) ?: return false

        val coordinatorField = HostPerfHookSupport.resolveFieldTracked(
            environment,
            "$ID.view_coordinator_field",
            chronosViewClass,
            "viewCoordinator"
        )?.takeIf { !it.isStatic && coordinatorClass.isAssignableFrom(it.type) } ?: return false

        val floatType = classOf<Float>()
        val booleanType = classOf<Boolean>()

        val setMaxFpsMethod = environment.hookPoints.resolveExact(
            "$ID.chronos_view_set_max_fps",
            chronosViewClass,
            "setMaximumFrameRate",
            floatType
        )?.takeIf { !it.isStatic && it.declaringClass == chronosViewClass && it.makeAccessible() } ?: return false

        val setVisibilityMethod = environment.hookPoints.resolveExact(
            "$ID.chronos_coord_set_visibility",
            coordinatorClass,
            "setVisibility",
            booleanType
        )?.takeIf { !it.isStatic && it.declaringClass == coordinatorClass && it.makeAccessible() } ?: return false

        val onAttachedMethod = environment.hookPoints.resolveExact(
            "$ID.chronos_view_attached",
            chronosViewClass,
            "onAttachedToWindow"
        )?.takeIf { !it.isStatic && it.declaringClass == chronosViewClass && it.makeAccessible() } ?: return false

        val onDetachedMethod = environment.hookPoints.resolveExact(
            "$ID.chronos_view_detached",
            chronosViewClass,
            "onDetachedFromWindow"
        )?.takeIf { !it.isStatic && it.declaringClass == chronosViewClass && it.makeAccessible() } ?: return false

        val releaseViewMethod = environment.hookPoints.resolveExact(
            "$ID.chronos_view_release",
            chronosViewClass,
            "release"
        )?.takeIf { !it.isStatic && it.declaringClass == chronosViewClass && it.makeAccessible() } ?: return false

        val onTouchViewMethod = environment.hookPoints.resolveExact(
            "$ID.chronos_view_touch",
            chronosViewClass,
            "onTouchEvent",
            MotionEvent::class.java
        )?.takeIf { !it.isStatic && it.declaringClass == chronosViewClass && it.makeAccessible() } ?: return false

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

        val guard = HostChronosIdleGuard(
            deepSleepAllowed = false,
            applyMaxFps = { view, fps ->
                HostPerfHookSupport.runGuarded(environment, ID, "$ID.apply_max_fps", idleBreaker) {
                    setMaxFpsMethod.invoke(view, fps)
                }
            },
            applyCoordinatorVisibility = { coord, visible ->
                HostPerfHookSupport.runGuarded(environment, ID, "$ID.apply_coord_vis", idleBreaker) {
                    setVisibilityMethod.invoke(coord, visible)
                }
            },
            onFirstObserved = {
                HostPerfHookSupport.reportOnce(observedReported, environment, ID, FeatureRuntimeStage.OBSERVED)
            },
            onFirstPausedThrottle = {
                HostPerfHookSupport.reportOnce(
                    idleAppliedReported,
                    environment,
                    ID,
                    FeatureRuntimeStage.APPLIED,
                    "host_perf_chronos_pause_throttle",
                    "[BIL] 已启用 Chronos 暂停/播完单实例低频休眠"
                )
            },
            onFirstDeepSleep = {
                HostPerfHookSupport.reportOnce(
                    idleAppliedReported,
                    environment,
                    ID,
                    FeatureRuntimeStage.APPLIED,
                    "host_perf_chronos_deep_sleep",
                    "[BIL] 已启用 Chronos 关弹幕无覆盖层引擎休眠"
                )
            },
            onViewReleased = {
                canvasOptimizer.invalidateCaches()
            }
        )

        var coreOk = true
        coreOk = coreOk && HostPerfHookSupport.registerExactGuarded(
            env = environment,
            featureId = ID,
            hookKey = "$ID.chronos_view_attached",
            method = onAttachedMethod,
            access = ParameterAccess.NO_ARGS,
            breaker = idleBreaker,
            after = after@{
                val view = instance ?: return@after
                val coord = runCatching { coordinatorField.get(view) }.getOrNull()
                guard.onChronosViewAttached(view, coord)
            }
        )
        coreOk = coreOk && HostPerfHookSupport.registerExactGuarded(
            env = environment,
            featureId = ID,
            hookKey = "$ID.chronos_view_detached",
            method = onDetachedMethod,
            access = ParameterAccess.NO_ARGS,
            breaker = idleBreaker,
            before = before@{
                val view = instance ?: return@before
                guard.onChronosViewDetached(view)
            }
        )
        coreOk = coreOk && HostPerfHookSupport.registerExactGuarded(
            env = environment,
            featureId = ID,
            hookKey = "$ID.chronos_view_release",
            method = releaseViewMethod,
            access = ParameterAccess.NO_ARGS,
            breaker = idleBreaker,
            before = before@{
                val view = instance ?: return@before
                guard.onChronosViewReleased(view)
            }
        )
        coreOk = coreOk && HostPerfHookSupport.registerExactGuarded(
            env = environment,
            featureId = ID,
            hookKey = "$ID.chronos_view_touch",
            method = onTouchViewMethod,
            access = ParameterAccess.NO_ARGS,
            breaker = idleBreaker,
            before = before@{
                val view = instance ?: return@before
                guard.onChronosUserInput(view)
            }
        )
        coreOk = coreOk && HostPerfHookSupport.registerExactGuarded(
            env = environment,
            featureId = ID,
            hookKey = "$ID.chronos_view_set_max_fps",
            method = setMaxFpsMethod,
            access = ParameterAccess.READ_ARGS_VIEW,
            breaker = idleBreaker,
            before = before@{
                val view = instance ?: return@before
                val fps = argOrNull(0) as? Float ?: return@before
                guard.onHostSetMaximumFrameRate(view, fps)
            }
        )
        coreOk = coreOk && HostPerfHookSupport.registerExactGuarded(
            env = environment,
            featureId = ID,
            hookKey = "$ID.chronos_coord_set_visibility",
            method = setVisibilityMethod,
            access = ParameterAccess.READ_ARGS_VIEW,
            breaker = idleBreaker,
            before = before@{
                val coord = instance ?: return@before
                val visible = argOrNull(0) as? Boolean ?: return@before
                guard.onHostCoordinatorSetVisibility(coord, visible)
            }
        )
        if (!coreOk) return false

        surfaceCreatedMethod?.let { m ->
            HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = ID,
                hookKey = "$ID.chronos_coord_surface_created",
                method = m,
                access = ParameterAccess.NO_ARGS,
                breaker = idleBreaker,
                after = after@{
                    val coord = instance ?: return@after
                    guard.onCoordinatorSurfaceChanged(coord)
                }
            )
        }
        surfaceChangedMethod?.let { m ->
            HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = ID,
                hookKey = "$ID.chronos_coord_surface_changed",
                method = m,
                access = ParameterAccess.NO_ARGS,
                breaker = idleBreaker,
                after = after@{
                    val coord = instance ?: return@after
                    guard.onCoordinatorSurfaceChanged(coord)
                }
            )
        }
        surfaceDestroyedMethod?.let { m ->
            HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = ID,
                hookKey = "$ID.chronos_coord_surface_destroyed",
                method = m,
                access = ParameterAccess.NO_ARGS,
                breaker = idleBreaker,
                before = before@{
                    val coord = instance ?: return@before
                    guard.onCoordinatorSurfaceDestroyedOrReleased(coord)
                }
            )
        }
        releaseCoordMethod?.let { m ->
            HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = ID,
                hookKey = "$ID.chronos_coord_release",
                method = m,
                access = ParameterAccess.NO_ARGS,
                breaker = idleBreaker,
                before = before@{
                    val coord = instance ?: return@before
                    guard.onCoordinatorSurfaceDestroyedOrReleased(coord)
                }
            )
        }
        dispatchPointerMethod?.let { m ->
            HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = ID,
                hookKey = "$ID.chronos_coord_pointer",
                method = m,
                access = ParameterAccess.NO_ARGS,
                breaker = idleBreaker,
                before = before@{
                    val coord = instance ?: return@before
                    guard.onCoordinatorUserInput(coord)
                }
            )
        }
        dispatchKeyMethod?.let { m ->
            HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = ID,
                hookKey = "$ID.chronos_coord_key",
                method = m,
                access = ParameterAccess.NO_ARGS,
                breaker = idleBreaker,
                before = before@{
                    val coord = instance ?: return@before
                    guard.onCoordinatorUserInput(coord)
                }
            )
        }

        val bindResult = HostChronosSignalBinder.bind(
            environment = environment,
            featureId = ID,
            chronosViewClass = chronosViewClass,
            coordinatorField = coordinatorField,
            guard = guard,
            breaker = idleBreaker
        )
        if (!bindResult.coreBound) return false
        guard.setDeepSleepAllowed(bindResult.deepSleepProtectionComplete)
        return true
    }

    private fun installChronosCanvasTextOptimization(
        environment: HookEnvironment,
        optimizer: HostChronosCanvasOptimizer
    ): Boolean {
        val cronCanvasClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$ID.chronos_canvas",
            CHRONOS_CANVAS_CLASS
        ) ?: return false
        val bitmapField = HostPerfHookSupport.resolveFieldTracked(
            environment,
            "$ID.chronos_canvas_bitmap",
            cronCanvasClass,
            "bitmap"
        )?.takeIf { !it.isStatic } ?: return false
        val canvasField = HostPerfHookSupport.resolveFieldTracked(
            environment,
            "$ID.chronos_canvas_android_canvas",
            cronCanvasClass,
            "canvas"
        )?.takeIf { !it.isStatic && Canvas::class.java.isAssignableFrom(it.type) } ?: return false
        val paintField = HostPerfHookSupport.resolveFieldTracked(
            environment,
            "$ID.chronos_canvas_paint",
            cronCanvasClass,
            "paint"
        )?.takeIf { !it.isStatic && TextPaint::class.java.isAssignableFrom(it.type) } ?: return false
        val matrixField = HostPerfHookSupport.resolveFieldTracked(
            environment,
            "$ID.chronos_canvas_matrix",
            cronCanvasClass,
            "matrix"
        )?.takeIf { !it.isStatic && Matrix::class.java.isAssignableFrom(it.type) } ?: return false
        val clipPathField = HostPerfHookSupport.resolveFieldTracked(
            environment,
            "$ID.chronos_canvas_clip_path",
            cronCanvasClass,
            "clipPath"
        )?.takeIf { !it.isStatic && Path::class.java.isAssignableFrom(it.type) } ?: return false
        val maxWidthField = HostPerfHookSupport.resolveFieldTracked(
            environment,
            "$ID.chronos_canvas_max_width",
            cronCanvasClass,
            "maxWidth"
        )?.takeIf { !it.isStatic && it.type == classOf<Float>() } ?: return false
        val alignmentField = HostPerfHookSupport.resolveFieldTracked(
            environment,
            "$ID.chronos_canvas_alignment",
            cronCanvasClass,
            "alignment"
        )?.takeIf { !it.isStatic && Layout.Alignment::class.java.isAssignableFrom(it.type) } ?: return false
        val fillColorField = HostPerfHookSupport.resolveFieldTracked(
            environment,
            "$ID.chronos_canvas_fill_color",
            cronCanvasClass,
            "fillColor"
        )?.takeIf { !it.isStatic && it.type == classOf<Int>() } ?: return false
        val strokeColorField = HostPerfHookSupport.resolveFieldTracked(
            environment,
            "$ID.chronos_canvas_stroke_color",
            cronCanvasClass,
            "strokeColor"
        )?.takeIf { !it.isStatic && it.type == classOf<Int>() } ?: return false

        val measureTextMethod = environment.hookPoints.resolveExact(
            "$ID.chronos_canvas_measure_text",
            cronCanvasClass,
            "measureText",
            String::class.java
        )?.takeIf {
            !it.isStatic && it.declaringClass == cronCanvasClass &&
                it.returnType == Rect::class.java && it.makeAccessible()
        } ?: return false

        val floatType = classOf<Float>()
        val booleanType = classOf<Boolean>()
        val drawTextMethod = environment.hookPoints.resolveExact(
            "$ID.chronos_canvas_draw_text",
            cronCanvasClass,
            "drawText",
            String::class.java,
            floatType,
            floatType,
            booleanType
        )?.takeIf {
            !it.isStatic && it.declaringClass == cronCanvasClass &&
                it.returnType == Void.TYPE && it.makeAccessible()
        } ?: return false

        fun readFields(target: Any): HostChronosCanvasOptimizer.CanvasFields? {
            val androidCanvas = canvasField.get(target) as? Canvas ?: return null
            val paint = paintField.get(target) as? TextPaint ?: return null
            val matrix = matrixField.get(target) as? Matrix ?: return null
            val alignment = alignmentField.get(target) as? Layout.Alignment ?: return null
            return HostChronosCanvasOptimizer.CanvasFields(
                bitmap = bitmapField.get(target),
                canvas = androidCanvas,
                paint = paint,
                matrix = matrix,
                clipPath = clipPathField.get(target) as? Path,
                maxWidth = maxWidthField.getFloat(target),
                alignment = alignment,
                fillColor = fillColorField.getInt(target),
                strokeColor = strokeColorField.getInt(target)
            )
        }

        // 原子双注册门闸：只有 measureText 与 drawText 全部注册成功才激活，防止半挂失配
        val canvasHooksReady = AtomicBoolean(false)
        val measureOk = HostPerfHookSupport.registerExactGuarded(
            env = environment,
            featureId = ID,
            hookKey = "$ID.chronos_canvas_measure_text",
            method = measureTextMethod,
            access = ParameterAccess.READ_ARGS_VIEW,
            breaker = canvasBreaker,
            before = before@{
                if (!canvasHooksReady.get()) return@before
                val target = instance ?: return@before
                val text = argOrNull(0) as? String ?: return@before
                val fields = readFields(target) ?: return@before
                val rect = optimizer.measureText(text, fields) ?: return@before
                result = rect
            }
        )
        if (!measureOk) return false

        val drawOk = HostPerfHookSupport.registerExactGuarded(
            env = environment,
            featureId = ID,
            hookKey = "$ID.chronos_canvas_draw_text",
            method = drawTextMethod,
            access = ParameterAccess.READ_ARGS_VIEW,
            breaker = canvasBreaker,
            before = before@{
                if (!canvasHooksReady.get()) return@before
                val target = instance ?: return@before
                val text = argOrNull(0) as? String ?: return@before
                val x = argOrNull(1) as? Float ?: return@before
                val y = argOrNull(2) as? Float ?: return@before
                val isStroke = argOrNull(3) as? Boolean ?: return@before
                val fields = readFields(target) ?: return@before
                if (optimizer.drawText(text, x, y, isStroke, fields)) {
                    result = null
                }
            }
        )
        if (!drawOk) return false
        canvasHooksReady.set(true)
        return true
    }

    companion object {
        const val ID = FeaturePreferences.HOST_PERF_CHRONOS
        private const val CHANNEL_STATUS = "host_perf_chronos_status"
        private const val CHRONOS_VIEW_CLASS = "com.bilibili.cron.ChronosView"
        private const val VIEW_COORDINATOR_CLASS = "com.bilibili.cron.ViewCoordinator"
        private const val CHRONOS_CANVAS_CLASS = "com.bilibili.cron.Canvas"
    }
}
