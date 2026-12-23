// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.os.Looper
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.PopupWindow
import androidx.annotation.DoNotInline
import androidx.annotation.RequiresApi
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.lumen.coacervation.engine.motion.modal.ModalBackdropBlurSpec
import java.util.WeakHashMap
import java.util.function.Consumer

/** One listener per visible modal. The registry never owns a view or its listener. */
@RequiresApi(31)
internal class HostWindowBlur(
    private val packageName: String,
    private val observeSystemBlur: (View, WindowManager, Consumer<Boolean>) -> (() -> Unit) = ::defaultObserveSystemBlur,
    private val report: (FeatureRuntimeStage) -> Unit
) {
    private val watched = WeakHashMap<View, Boolean>()

    @DoNotInline
    fun window(window: Window) {
        if (window.context.packageName != packageName || Looper.myLooper() != Looper.getMainLooper()) return
        val p = window.attributes
        if (!window.isFloating && p.flags and LayoutParams.FLAG_DIM_BEHIND == 0) return
        val manager = window.windowManager ?: return
        bind(window.decorView, manager, { window.attributes }) { params, detaching ->
            // Keep a reusable Dialog's attributes clean without relayout during removeView.
            if (detaching) window.attributes.copyFrom(params) else window.attributes = params
        }
    }

    @DoNotInline
    fun popup(popup: PopupWindow, anchor: View) {
        if (!popup.isShowing || !popup.isFocusable || !popup.isTouchable) return
        if (anchor.context.packageName != packageName || Looper.myLooper() != Looper.getMainLooper()) return
        val parent = anchor.rootView.layoutParams as? LayoutParams ?: return
        if (parent.flags and LayoutParams.FLAG_SECURE != 0) return
        val root = popup.contentView?.rootView ?: return
        if (root === anchor.rootView || root.context.packageName != packageName) return
        val manager = root.context.getSystemService(WindowManager::class.java) ?: return
        bind(root, manager, { root.layoutParams as? LayoutParams }) { params, detaching ->
            // PopupWindow builds a fresh set of layout params for every show.
            if (!detaching) manager.updateViewLayout(root, params)
        }
    }

    @DoNotInline
    private fun bind(
        root: View,
        manager: WindowManager,
        read: () -> LayoutParams?,
        write: (LayoutParams, Boolean) -> Unit
    ) {
        if (watched.containsKey(root)) return
        val original = read() ?: return
        if (!eligible(original) || original.flags and LayoutParams.FLAG_BLUR_BEHIND != 0) return
        val radius = (ModalBackdropBlurSpec.MAX_RADIUS_DP * root.resources.displayMetrics.density).toInt()
        if (radius <= 0) return
        val state = HostWindowBlurRequest(ModalBackdropBlurSpec.radiusPx(1f, radius))
        watched[root] = true
        report(FeatureRuntimeStage.OBSERVED)
        val binding = object : View.OnAttachStateChangeListener, Consumer<Boolean> {
            private var listening = false
            private var unregister: (() -> Unit)? = null

            private fun update(enabled: Boolean, detaching: Boolean = false) {
                val current = read() ?: return
                val next = state.update(current, enabled && eligible(current)) ?: return
                write(next, detaching)
                if (enabled && state.ownsRequest && read()?.let(state::matchesRequest) == true) {
                    report(FeatureRuntimeStage.APPLIED)
                }
            }

            override fun accept(enabled: Boolean) = HostThreadGuard.run("host_window_blur.changed") {
                if (listening && root.isAttachedToWindow) update(enabled)
            }

            override fun onViewAttachedToWindow(v: View) = HostThreadGuard.run("host_window_blur.attach") {
                if (!listening) {
                    listening = true
                    // The platform delivers the current state upon registration, then each system change.
                    try {
                        val release = observeSystemBlur(v, manager, this)
                        // Applying the initial state may synchronously dismiss the window.
                        if (listening) unregister = release else release()
                    } catch (failure: Throwable) {
                        if (listening) releaseBinding(v, detaching = false)
                        throw failure
                    }
                }
            }

            override fun onViewDetachedFromWindow(v: View) = releaseBinding(v, detaching = true)

            private fun releaseBinding(v: View, detaching: Boolean) {
                watched.remove(v)
                v.removeOnAttachStateChangeListener(this)
                if (listening) {
                    listening = false
                    HostThreadGuard.run("host_window_blur.unregister") {
                        unregister?.invoke()
                    }
                    unregister = null
                }
                HostThreadGuard.run("host_window_blur.detach") { update(false, detaching) }
            }
        }
        root.addOnAttachStateChangeListener(binding)
        if (root.isAttachedToWindow) binding.onViewAttachedToWindow(root)
    }

    private fun eligible(params: LayoutParams): Boolean =
        params.type in LayoutParams.FIRST_APPLICATION_WINDOW..LayoutParams.LAST_SUB_WINDOW &&
            params.flags and LayoutParams.FLAG_SECURE == 0

    private companion object {
        @RequiresApi(31)
        @DoNotInline
        fun defaultObserveSystemBlur(
            view: View,
            manager: WindowManager,
            listener: Consumer<Boolean>
        ): () -> Unit {
            manager.addCrossWindowBlurEnabledListener(view.context.mainExecutor, listener)
            return { unregisterSystemBlur(manager, listener) }
        }

        @RequiresApi(31)
        @DoNotInline
        fun unregisterSystemBlur(manager: WindowManager, listener: Consumer<Boolean>) {
            manager.removeCrossWindowBlurEnabledListener(listener)
        }
    }
}

/** Copies only on a change and relinquishes ownership if the host replaces our request. */
@RequiresApi(31)
internal class HostWindowBlurRequest(private val radius: Int) {
    private var previousRadius: Int? = null
    private var hostTookOver = false
    val ownsRequest: Boolean get() = previousRadius != null

    @DoNotInline
    fun matchesRequest(params: LayoutParams): Boolean =
        params.flags and LayoutParams.FLAG_BLUR_BEHIND != 0 && params.blurBehindRadius == radius

    @DoNotInline
    fun update(current: LayoutParams, enabled: Boolean): LayoutParams? {
        val previous = previousRadius
        if (previous != null && !matchesRequest(current)) {
            previousRadius = null
            hostTookOver = true
        }
        if (hostTookOver) return null
        if (enabled) {
            if (ownsRequest || current.flags and LayoutParams.FLAG_BLUR_BEHIND != 0) return null
            return LayoutParams().apply {
                copyFrom(current)
                previousRadius = current.blurBehindRadius
                flags = flags or LayoutParams.FLAG_BLUR_BEHIND
                blurBehindRadius = radius
            }
        }
        if (previous == null) return null
        return LayoutParams().apply {
            copyFrom(current)
            flags = flags and LayoutParams.FLAG_BLUR_BEHIND.inv()
            blurBehindRadius = previous
            previousRadius = null
        }
    }
}
