// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import java.util.Collections
import java.util.WeakHashMap

/**
 * 视频横屏全屏播放器组件屏蔽安装器。
 *
 * 挂接宿主横屏控制器根视图的构造器，按实例弱引用去重并仅在该控制器子树内工作：
 * - 不维护 Activity 白名单，自动覆盖普通视频、番剧/OGV、播单、一起看、课程等全屏场景；
 * - 不遍历整颗 DecorView，不触碰竖屏简介区按钮，且在切回竖屏或离窗时自动撤销监听并还原视图；
 * - 当前覆盖原生 View 控制器（8.84.0–9.17.0+ 全量验证），不冒报未适配的 Compose/theseus2 路径。
 */
internal class PlayerLandscapeElementsFeatureInstaller(
    private val enabled: Boolean,
    private val selected: Set<PlayerLandscapeElement>,
    private val resources: Resources
) : FeatureInstaller {
    override val id: String = ID
    override val capabilityIds: List<String>
        get() = if (enabled) selected.map { it.capabilityId } else emptyList()

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!enabled || selected.isEmpty()) {
            environment.reportStatus(CHANNEL_STATUS, "disabled")
            return FeatureInstallResult.Skipped("disabled")
        }
        if (environment.processName != HOST) {
            return FeatureInstallResult.Skipped("non-main-process")
        }
        val loader = environment.classLoader ?: return FeatureInstallResult.Skipped("missing-class-loader")

        val controllers = PlayerLandscapeControlTargets.CONTROLLER_CLASSES.mapNotNull { className ->
            KavaMemberLookup.classOrNull(loader, className)
                ?.takeIf(ViewGroup::class.java::isAssignableFrom)
        }
        if (controllers.isEmpty()) {
            reportAll(environment, emptySet())
            environment.reportStatus(CHANNEL_STATUS, "missing-player-controller")
            return FeatureInstallResult.Skipped("missing-player-controller")
        }

        val availableTargets = PlayerLandscapeControlTargets.targets.filter { target ->
            target.element in selected && (
                target.className == null ||
                    KavaMemberLookup.classOrNull(loader, target.className)
                        ?.let(View::class.java::isAssignableFrom) == true
                )
        }

        fun record(element: PlayerLandscapeElement) {
            environment.reportRuntimeEvidence(element.capabilityId, FeatureRuntimeStage.OBSERVED)
            environment.reportRuntimeEvidence(element.capabilityId, FeatureRuntimeStage.APPLIED, 1)
            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED, 1)
        }

        @Suppress("DiscouragedApi")
        fun createFilter(res: Resources) = PlayerLandscapeElementsViewFilter(
            selected = selected,
            resourceId = { name -> res.getIdentifier(name, "id", HOST) },
            targets = availableTargets,
            onHidden = ::record
        )

        val supported = createFilter(resources).supported
        if (supported.isEmpty()) {
            reportAll(environment, emptySet())
            environment.reportStatus(CHANNEL_STATUS, "missing-player-landscape-elements")
            return FeatureInstallResult.Skipped("missing-player-landscape-elements")
        }

        val attachedControllers: MutableSet<View> =
            Collections.newSetFromMap(WeakHashMap())
        var hooks = 0

        controllers.forEachIndexed { classIndex, controllerClass ->
            val ctors = KavaMemberLookup.declaredConstructors(controllerClass, makeAccessible = true) {
                !it.isSynthetic && it.parameterTypes.firstOrNull() == Context::class.java
            }
            ctors.forEachIndexed { ctorIndex, ctor ->
                runCatching {
                    environment.registrar.constructor("$ID.ctrl.$classIndex.$ctorIndex", ctor) {
                        after {
                            if (hasThrowable) return@after
                            val controller = instance as? ViewGroup ?: return@after
                            val firstAttach = synchronized(attachedControllers) {
                                attachedControllers.add(controller)
                            }
                            if (!firstAttach) return@after
                            val res = controller.resources ?: return@after
                            ControllerWindow(controller, createFilter(res)).install()
                        }
                    }
                    hooks++
                }.onFailure { throwable ->
                    environment.logError(
                        "${ID}_ctrl_${classIndex}_$ctorIndex",
                        "[BIL] 视频横屏播放器组件屏蔽 Hook 注册失败(${controllerClass.name}): $throwable"
                    )
                }
            }
        }

        val installed = if (hooks > 0) supported else emptySet()
        reportAll(environment, installed)
        if (hooks == 0) {
            environment.reportStatus(CHANNEL_STATUS, "registration-failed")
            return FeatureInstallResult.Skipped("registration-failed")
        }
        val complete = installed.size == selected.size
        environment.reportStatus(
            CHANNEL_STATUS,
            if (complete) "success" else "partial:${installed.size}/${selected.size}"
        )
        return FeatureInstallResult.Installed(hooks, complete = complete)
    }

    private fun reportAll(environment: HookEnvironment, installed: Set<PlayerLandscapeElement>) {
        for (element in selected) {
            val ready = element in installed
            environment.reportCapabilityCoverage(element.capabilityId, true, if (ready) 1 else 0, 1)
            if (ready) {
                environment.reportRuntimeEvidence(element.capabilityId, FeatureRuntimeStage.ADAPTED)
            }
        }
    }

    /** 绑定在单个控制器根视图上的轻量观察器；离窗时主动清理所有监听并归还视图所有权。 */
    internal class ControllerWindow(
        private val root: View,
        private val filter: PlayerLandscapeElementsViewFilter
    ) : View.OnAttachStateChangeListener,
        ViewTreeObserver.OnGlobalLayoutListener,
        ViewTreeObserver.OnPreDrawListener {
        private var observer: ViewTreeObserver? = null
        private var watchingInvisible = false

        fun install() {
            root.addOnAttachStateChangeListener(this)
            if (root.isAttachedToWindow) onViewAttachedToWindow(root)
        }

        override fun onViewAttachedToWindow(view: View) = HostThreadGuard.run("player_landscape_elements.attach") {
            if (observer == null) {
                observer = view.viewTreeObserver.also { it.addOnGlobalLayoutListener(this) }
            }
            applyCurrent()
        }

        override fun onViewDetachedFromWindow(view: View) = HostThreadGuard.run("player_landscape_elements.detach") {
            observer?.takeIf { it.isAlive }?.let {
                it.removeOnGlobalLayoutListener(this)
                if (watchingInvisible) it.removeOnPreDrawListener(this)
            }
            watchingInvisible = false
            observer = null
            filter.release()
        }

        override fun onGlobalLayout() = HostThreadGuard.run("player_landscape_elements.layout") {
            applyCurrent()
        }

        override fun onPreDraw(): Boolean {
            HostThreadGuard.run("player_landscape_elements.predraw") {
                if (observer == null) return@run
                filter.reapplyInvisible(isLandscape())
                updateInvisibleWatch()
            }
            return true
        }

        private fun applyCurrent() {
            // A dispatch already in progress keeps its listener snapshot after detach.
            if (observer == null) return
            filter.apply(root, landscape = isLandscape())
            if (observer == null) filter.release() else updateInvisibleWatch()
        }

        private fun isLandscape(): Boolean =
            root.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

        private fun updateInvisibleWatch() {
            val next = filter.hasHiddenInvisible
            val tree = observer?.takeIf { it.isAlive } ?: return
            if (watchingInvisible == next) return
            if (next) tree.addOnPreDrawListener(this) else tree.removeOnPreDrawListener(this)
            watchingInvisible = next
        }
    }

    companion object {
        const val ID = "player_landscape_elements"
        private const val HOST = "tv.danmaku.bili"
        private const val CHANNEL_STATUS = "player_landscape_elements_status"
    }
}
