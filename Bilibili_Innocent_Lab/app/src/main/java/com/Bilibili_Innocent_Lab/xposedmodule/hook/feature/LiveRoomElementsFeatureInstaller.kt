// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Bundle
import android.view.View
import android.view.ViewTreeObserver
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import java.lang.reflect.Modifier

internal class LiveRoomElementsFeatureInstaller(
    private val enabled: Boolean,
    private val selected: Set<LiveRoomElement>,
    private val resources: Resources
) : FeatureInstaller {
    override val id = ID
    override val capabilityIds: List<String> get() = if (enabled) selected.map { it.capabilityId } else emptyList()

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!enabled || selected.isEmpty()) return FeatureInstallResult.Skipped("disabled")
        if (environment.processName != HOST) return FeatureInstallResult.Skipped("non-main-process")
        val loader = environment.classLoader ?: return FeatureInstallResult.Skipped("missing-class-loader")
        val room = KavaMemberLookup.classOrNull(loader, ROOM)?.takeIf(Activity::class.java::isAssignableFrom)
            ?: return FeatureInstallResult.Skipped("missing-live-room-activity")
        val installed = mutableSetOf<LiveRoomElement>()
        var hooks = 0
        fun record(element: LiveRoomElement, changed: Int) {
            environment.reportRuntimeEvidence(element.capabilityId, FeatureRuntimeStage.OBSERVED)
            environment.reportRuntimeEvidence(element.capabilityId, FeatureRuntimeStage.APPLIED, changed)
        }
        val viewOptions = selected - LiveRoomElement.SHOPPING_CART
        if (viewOptions.isNotEmpty()) {
            val ready = runCatching {
                fun available(targets: List<LiveRoomTarget>) = targets.filter { target ->
                    target.element in viewOptions && (target.className == null ||
                        KavaMemberLookup.classOrNull(loader, target.className)?.let(View::class.java::isAssignableFrom) == true)
                }
                val landscape = available(LiveRoomControlTargets.landscape)
                val portrait = available(LiveRoomControlTargets.portrait)
                val shared = if (LiveRoomElement.MORE_LIVE in viewOptions) available(LiveRoomControlTargets.shared(loader))
                    else emptyList()
                fun filter(res: Resources) = LiveRoomElementsViewFilter(viewOptions,
                    { name -> res.getIdentifier(name, "id", HOST) }, landscape, portrait, shared, CONTROLLERS
                ) { element -> record(element, 1) }
                val supported = filter(resources).supported
                if (supported.isEmpty()) return@runCatching emptySet()
                val create = KavaMemberLookup.declaredMethods(room, makeAccessible = true) {
                    it.name == "onCreate" && it.parameterTypes.contentEquals(arrayOf(Bundle::class.java)) &&
                        it.returnType == Void.TYPE && !Modifier.isStatic(it.modifiers) && !Modifier.isAbstract(it.modifiers)
                }.singleOrNull() ?: return@runCatching emptySet()
                environment.registrar.exact("$ID.room", room, create.name, *create.parameterTypes) {
                    after {
                        if (hasThrowable) return@after
                        val activity = instance as? Activity ?: return@after
                        if (!room.isInstance(activity) || activity.isFinishing || activity.isDestroyed) return@after
                        RoomWindow(activity.window.decorView, filter(activity.resources)).install()
                    }
                }
                supported
            }.onFailure { environment.logError("${ID}_room", "Live room view registration failed: $it") }.getOrDefault(emptySet())
            if (ready.isNotEmpty()) {
                hooks++
                installed += ready
                if (LiveRoomElement.SHOPPING_CARD in ready && LiveRoomShoppingPrefetch.install(environment)) hooks++
            }
        }
        if (LiveRoomElement.SHOPPING_CART in selected) {
            val element = LiveRoomElement.SHOPPING_CART
            val registered = runCatching {
                val access = LiveRoomShoppingCart.resolve(loader) ?: return@runCatching false
                val binder = access.binder
                environment.registrar.exact("$ID.cart", binder.declaringClass, binder.name, *binder.parameterTypes) {
                    before {
                        val panel = instance as? View ?: return@before
                        if (!inRoom(panel.context, room)) return@before
                        val input = argOrNull(0) as? List<*> ?: return@before
                        val result = runCatching { access.filter(input) }.getOrElse {
                            environment.reportRuntimeEvidence(element.capabilityId, FeatureRuntimeStage.ERROR)
                            return@before
                        }
                        if (result !== input) {
                            setArg(0, result)
                            record(element, input.size - result.size)
                        }
                    }
                }
                true
            }.onFailure { environment.logError("${ID}_cart", "Live cart registration failed: $it") }.getOrDefault(false)
            if (registered) {
                hooks++
                installed += element
            }
        }
        for (element in selected) {
            val ready = element in installed
            environment.reportCapabilityCoverage(element.capabilityId, true, if (ready) 1 else 0, 1)
            if (ready) environment.reportRuntimeEvidence(element.capabilityId, FeatureRuntimeStage.ADAPTED)
        }
        if (hooks == 0) return FeatureInstallResult.Skipped("missing-live-room-elements")
        return FeatureInstallResult.Installed(hooks, complete = installed.size == selected.size)
    }

    /** Only real room layouts scan the hierarchy. While a lock icon is hidden a draw also
     * checks that one icon so an external lock-state change can immediately return the unlock action. */
    internal class RoomWindow(private val root: View, private val filter: LiveRoomElementsViewFilter) :
        View.OnAttachStateChangeListener, ViewTreeObserver.OnGlobalLayoutListener, ViewTreeObserver.OnPreDrawListener {
        private var observer: ViewTreeObserver? = null
        private var watchingLock = false
        fun install() {
            root.addOnAttachStateChangeListener(this)
            if (root.isAttachedToWindow) onViewAttachedToWindow(root)
        }
        override fun onViewAttachedToWindow(view: View) = HostThreadGuard.run("live_elements.attach") {
            if (observer == null) observer = view.viewTreeObserver.also { it.addOnGlobalLayoutListener(this) }
        }
        override fun onViewDetachedFromWindow(view: View) = HostThreadGuard.run("live_elements.detach") {
            observer?.takeIf { it.isAlive }?.let {
                it.removeOnGlobalLayoutListener(this)
                if (watchingLock) it.removeOnPreDrawListener(this)
            }
            watchingLock = false
            observer = null
            filter.release()
        }
        override fun onGlobalLayout() = HostThreadGuard.run("live_elements.layout") {
            if (observer == null) return@run
            when (root.resources.configuration.orientation) {
                Configuration.ORIENTATION_LANDSCAPE -> filter.apply(root, landscape = true)
                Configuration.ORIENTATION_PORTRAIT -> filter.apply(root, landscape = false)
            }
            if (observer == null) filter.release() else updateLockWatch()
        }

        override fun onPreDraw(): Boolean {
            HostThreadGuard.run("live_elements.unlock") {
                if (observer == null) return@run
                filter.restoreUnlockButtons(root.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
                updateLockWatch()
            }
            return true
        }

        private fun updateLockWatch() {
            val next = filter.hasHiddenLock
            val tree = observer?.takeIf { it.isAlive } ?: return
            if (watchingLock == next) return
            if (next) tree.addOnPreDrawListener(this) else tree.removeOnPreDrawListener(this)
            watchingLock = next
        }
    }

    companion object {
        const val ID = "live_room_elements"
        private const val HOST = "tv.danmaku.bili"
        private const val ROOM = "com.bilibili.bililive.room.ui.roomv3.LiveRoomActivityV3"
        private const val CONTROLLER = "com.bilibili.bililive.room.ui.roomv3.player.controller."
        private val CONTROLLERS = setOf(CONTROLLER + "LiveController", CONTROLLER + "LiveResidentController",
            CONTROLLER + "LiveHidingController")

        private fun inRoom(context: Context, type: Class<*>): Boolean {
            var current = context
            repeat(16) {
                if (type.isInstance(current)) return true
                current = (current as? ContextWrapper)?.baseContext ?: return false
            }
            return false
        }
    }
}
