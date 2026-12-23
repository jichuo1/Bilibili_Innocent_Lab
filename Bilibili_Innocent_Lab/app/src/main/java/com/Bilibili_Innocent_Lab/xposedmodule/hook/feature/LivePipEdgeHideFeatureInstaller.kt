// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.content.res.Configuration
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.livepip.LivePipEdgeController
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.WeakHashMap

/**
 * 直播悬浮小窗贴边隐藏（独立开关，默认关闭）。
 *
 * 跨代架构依据（8.84–9.24 静态核验）：
 * - 宿主直播小窗为 `WindowManager` 悬浮窗（`WindowRootConstraintLayout` + `LivePlayerWindowView`），
 *   不同于普通视频的 `MiniPlayerFloatViewManager`（已有 `MiniPlayerEdgeSide`），其松手回调
 *   `k()`/`m1()` 会无条件通过 `AnimatorSet` 将 `lp.x` 弹回屏幕安全边界内。
 * - 高版本 R8 会把 `OnTouchHandler` 强转内联进 `LivePlayerWindowView.onTouchEvent`，因此严禁使用
 *   `Proxy` 包装 `setOnTouchHandler`；这里直接挂接未混淆的 `WindowRootConstraintLayout.onAttachedToWindow`
 *   及 `LivePlayerWindowView` 的 Android 生命周期/触摸方法，零混淆类名依赖、零强转风险。
 */
internal class LivePipEdgeHideFeatureInstaller(
    private val enabled: Boolean
) : FeatureInstaller {
    override val id: String = ID
    override val capabilityIds: List<String> = if (enabled) listOf(ID) else emptyList()

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!enabled) {
            environment.reportStatus(CHANNEL_STATUS, "disabled")
            return FeatureInstallResult.Skipped("disabled")
        }
        if (environment.processName != TARGET_PACKAGE) {
            return FeatureInstallResult.Skipped("non-main-process")
        }
        val loader = environment.classLoader ?: return missing(environment, "missing-class-loader")

        val playerWindowClass = KavaMemberLookup.classOrNull(loader, LIVE_PLAYER_WINDOW_CLASS)
            ?.takeIf(ViewGroup::class.java::isAssignableFrom)
            ?: return missing(environment, "missing-live-player-window-view")
        val rootLayoutClass = KavaMemberLookup.classOrNull(loader, WINDOW_ROOT_LAYOUT_CLASS)
            ?.takeIf(ViewGroup::class.java::isAssignableFrom)

        val touchHandlerField = findTouchHandlerField(playerWindowClass)
        val pendingSavedHandlers = WeakHashMap<View, Any?>()

        val onApplied: () -> Unit = {
            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
        }
        val onError: (Throwable) -> Unit = { err ->
            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ERROR)
            environment.logError(
                "live_pip_edge_hide_runtime",
                "[BIL] 直播小窗贴边运行异常: ${err.javaClass.simpleName}"
            )
        }
        val observedOnce = java.util.concurrent.atomic.AtomicBoolean(false)
        fun markObserved() {
            if (observedOnce.compareAndSet(false, true)) {
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
            }
        }

        var installed = 0
        val expected = EXPECTED_HOOKS

        if (rootLayoutClass != null) {
            val attachOk = registerRootAttach(environment, rootLayoutClass, onApplied, onError)
            if (attachOk) installed++
        }

        val touchOk = registerOnTouch(
            environment = environment,
            playerWindowClass = playerWindowClass,
            onApplied = onApplied,
            onError = onError,
            onObserved = ::markObserved
        )
        if (touchOk) installed++

        val configOk = registerOnConfigChanged(
            environment = environment,
            playerWindowClass = playerWindowClass,
            touchHandlerField = touchHandlerField,
            pendingSavedHandlers = pendingSavedHandlers
        )
        if (configOk) installed++

        val detachOk = registerOnDetach(environment, playerWindowClass)
        if (detachOk) installed++

        environment.reportCapabilityCoverage(ID, true, installed, expected)
        if (!touchOk) {
            environment.reportStatus(CHANNEL_STATUS, "missing-touch-hook")
            return FeatureInstallResult.Skipped("missing-live-pip-touch-hook")
        }
        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ADAPTED)
        val complete = installed == expected
        val status = if (complete) "success" else "partial:$installed/$expected"
        environment.reportStatus(CHANNEL_STATUS, status)
        return FeatureInstallResult.Installed(installed, complete = complete)
    }

    private fun registerRootAttach(
        environment: HookEnvironment,
        rootLayoutClass: Class<*>,
        onApplied: () -> Unit,
        onError: (Throwable) -> Unit
    ): Boolean {
        val method = KavaMemberLookup.inheritedMethodOrNull(rootLayoutClass, "onAttachedToWindow")
            ?.takeIf {
                !it.isStatic && it.parameterCount == 0 && it.returnType == Void.TYPE &&
                    !isFrameworkViewOwner(it.declaringClass)
            } ?: return false
        return runCatching {
            environment.registrar.exact(
                "$ID.root_attach",
                method.declaringClass,
                method.name
            ) {
                after {
                    if (hasThrowable) return@after
                    val root = instance as? ViewGroup ?: return@after
                    HostThreadGuard.run("live_pip.root_attach") {
                        LivePipEdgeController.getOrCreate(root, onApplied, onError)
                            .ensureVisibleOnAttach()
                    }
                }
            }
            true
        }.onFailure { err ->
            environment.logError(
                "live_pip_edge_hide_attach_reg",
                "[BIL] 直播小窗贴边 onAttachedToWindow 注册失败: ${err.javaClass.simpleName}"
            )
        }.getOrDefault(false)
    }

    private fun registerOnTouch(
        environment: HookEnvironment,
        playerWindowClass: Class<*>,
        onApplied: () -> Unit,
        onError: (Throwable) -> Unit,
        onObserved: () -> Unit
    ): Boolean {
        val method = KavaMemberLookup.declaredMethods(playerWindowClass, makeAccessible = true) {
            !it.isStatic && it.name == "onTouchEvent" &&
                it.parameterCount == 1 &&
                it.parameterTypes[0] == MotionEvent::class.java &&
                it.returnType == Boolean::class.javaPrimitiveType
        }.singleOrNull() ?: return false
        return runCatching {
            environment.registrar.exact(
                "$ID.touch",
                method.declaringClass,
                method.name,
                MotionEvent::class.java
            ) {
                before {
                    val liveView = instance as? View ?: return@before
                    val event = argOrNull(0) as? MotionEvent ?: return@before
                    val root = LivePipEdgeController.findRootWindowLayout(liveView) ?: return@before
                    val controller = LivePipEdgeController.getOrCreate(root, onApplied, onError)
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) onObserved()
                    if (controller.onHostTouchEvent(liveView, event)) {
                        result = true
                    }
                }
            }
            true
        }.onFailure { err ->
            environment.logError(
                "live_pip_edge_hide_touch_reg",
                "[BIL] 直播小窗贴边 onTouchEvent 注册失败: ${err.javaClass.simpleName}"
            )
        }.getOrDefault(false)
    }

    private fun registerOnConfigChanged(
        environment: HookEnvironment,
        playerWindowClass: Class<*>,
        touchHandlerField: Field?,
        pendingSavedHandlers: WeakHashMap<View, Any?>
    ): Boolean {
        val method = KavaMemberLookup.declaredMethods(playerWindowClass, makeAccessible = true) {
            !it.isStatic && it.name == "onConfigurationChanged" &&
                it.parameterCount == 1 &&
                it.parameterTypes[0] == Configuration::class.java &&
                it.returnType == Void.TYPE
        }.singleOrNull() ?: return false
        return runCatching {
            environment.registrar.exact(
                "$ID.config",
                method.declaringClass,
                method.name,
                Configuration::class.java
            ) {
                before {
                    val liveView = instance as? View ?: return@before
                    val root = LivePipEdgeController.findRootWindowLayout(liveView) ?: return@before
                    val controller = LivePipEdgeController.find(root) ?: return@before
                    if (controller.isHoldingEdge && touchHandlerField != null) {
                        try {
                            val current = touchHandlerField.get(liveView)
                            if (current != null) {
                                pendingSavedHandlers[liveView] = current
                                touchHandlerField.set(liveView, null)
                            }
                        } catch (_: Throwable) {
                            // 字段被宿主改写/限制访问时仅退化为旋转后重锚。
                        }
                    }
                }
                after {
                    val liveView = instance as? View ?: return@after
                    val saved = pendingSavedHandlers.remove(liveView)
                    if (saved != null && touchHandlerField != null) {
                        try {
                            touchHandlerField.set(liveView, saved)
                        } catch (_: Throwable) {
                            // 字段不可写时忽略。
                        }
                    }
                    val root = LivePipEdgeController.findRootWindowLayout(liveView) ?: return@after
                    val controller = LivePipEdgeController.find(root) ?: return@after
                    HostThreadGuard.run("live_pip.config") {
                        controller.onConfigurationChanged()
                    }
                }
            }
            true
        }.onFailure { err ->
            environment.logError(
                "live_pip_edge_hide_config_reg",
                "[BIL] 直播小窗贴边 onConfigurationChanged 注册失败: ${err.javaClass.simpleName}"
            )
        }.getOrDefault(false)
    }

    private fun registerOnDetach(
        environment: HookEnvironment,
        playerWindowClass: Class<*>
    ): Boolean {
        val method = KavaMemberLookup.inheritedMethodOrNull(playerWindowClass, "onDetachedFromWindow")
            ?.takeIf {
                !it.isStatic && it.parameterCount == 0 && it.returnType == Void.TYPE &&
                    !isFrameworkViewOwner(it.declaringClass)
            } ?: return false
        return runCatching {
            environment.registrar.exact(
                "$ID.detach",
                method.declaringClass,
                method.name
            ) {
                after {
                    val liveView = instance as? View ?: return@after
                    HostThreadGuard.run("live_pip.view_detach") {
                        LivePipEdgeController.detachForView(liveView)
                    }
                }
            }
            true
        }.onFailure { err ->
            environment.logError(
                "live_pip_edge_hide_detach_reg",
                "[BIL] 直播小窗贴边 onDetachedFromWindow 注册失败: ${err.javaClass.simpleName}"
            )
        }.getOrDefault(false)
    }

    private fun missing(
        environment: HookEnvironment,
        reason: String
    ): FeatureInstallResult.Skipped {
        environment.reportCapabilityCoverage(ID, true, 0, 1)
        environment.reportStatus(CHANNEL_STATUS, reason)
        environment.logError(
            "live_pip_edge_hide_missing",
            "[BIL] 直播小窗贴边适配不完整: $reason"
        )
        return FeatureInstallResult.Skipped(reason)
    }

    companion object {
        const val ID = "live_pip_edge_hide"
        private const val TARGET_PACKAGE = "tv.danmaku.bili"
        private const val CHANNEL_STATUS = "live_pip_edge_hide_status"
        internal const val LIVE_PLAYER_WINDOW_CLASS =
            "com.bilibili.bililive.room.roomplayer.window.LivePlayerWindowView"
        internal const val WINDOW_ROOT_LAYOUT_CLASS =
            "com.bilibili.bililive.room.roomplayer.window.view.WindowRootConstraintLayout"
        private const val SET_TOUCH_HANDLER_METHOD = "setOnTouchHandler"
        private const val EXPECTED_HOOKS = 4

        private fun isFrameworkViewOwner(owner: Class<*>): Boolean =
            owner.name.startsWith("android.") || owner.name.startsWith("androidx.")

        /**
         * 通过未混淆的 `setOnTouchHandler` 参数类型反查宿主字段，完全避免写死混淆类型名。
         * 不唯一或缺失时返回 null，退化为旋转后重锚。
         */
        internal fun findTouchHandlerField(playerWindowClass: Class<*>): Field? {
            val setter = KavaMemberLookup.declaredMethods(playerWindowClass, makeAccessible = true) {
                !it.isStatic && it.name == SET_TOUCH_HANDLER_METHOD &&
                    it.parameterCount == 1 && !it.parameterTypes[0].isPrimitive
            }.singleOrNull() ?: return null
            val handlerType = setter.parameterTypes[0]
            return KavaMemberLookup.declaredFields(playerWindowClass, makeAccessible = true) {
                !Modifier.isStatic(it.modifiers) && it.type == handlerType
            }.singleOrNull()
        }
    }
}
