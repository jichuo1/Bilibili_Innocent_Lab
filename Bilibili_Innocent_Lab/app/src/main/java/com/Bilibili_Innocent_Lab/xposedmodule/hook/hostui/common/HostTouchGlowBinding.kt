// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common

import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** 独立光晕只占用覆盖层；宿主的布局、背景和触摸监听器继续由宿主管理。 */
internal class HostTouchGlowBinding private constructor(
    private val host: ViewGroup
) : View.OnAttachStateChangeListener {
    private val theme = HostChromeTheme(host.context)
    private val density = host.resources.displayMetrics.density
    private var lastAccent = theme.read().accent
    private val glow = HostGlowView(host.context, lastAccent, density, 4f * density)
    private var observer: ViewTreeObserver? = null
    private var overlayAdded = false
    private var touching = false
    private var x = 0f
    private var y = 0f
    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        HostThreadGuard.call("host.touch_glow.predraw", true) {
            val w = host.width
            val h = host.height
            val sizeChanged = glow.left != 0 || glow.top != 0 || glow.right != w || glow.bottom != h
            if (sizeChanged) glow.layout(0, 0, w, h)
            val nextAccent = theme.read().accent
            val accentChanged = nextAccent != lastAccent
            if (accentChanged) {
                lastAccent = nextAccent
                glow.recolor(nextAccent)
            }
            if (touching && (sizeChanged || accentChanged)) updateGlow()
            true
        }
    }

    private fun connect() {
        bindings[host] = WeakReference(this)
        if (!overlayAdded) {
            host.overlay.add(glow)
            overlayAdded = true
        }
        val w = host.width
        val h = host.height
        if (glow.left != 0 || glow.top != 0 || glow.right != w || glow.bottom != h) {
            glow.layout(0, 0, w, h)
        }
        val current = host.viewTreeObserver
        if (observer === current && current.isAlive) return
        observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(preDraw)
        current.addOnPreDrawListener(preDraw)
        observer = current
    }

    private fun updateGlow() {
        glow.updateGesture(1f, 0f, 0f, x, y, host.width, host.height, cornerRadius = 0f)
    }

    private fun observe(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touching = event.pointerCount == 1
                x = event.x
                y = event.y
                if (touching) updateGlow()
            }
            MotionEvent.ACTION_MOVE -> if (touching) {
                x = event.x
                y = event.y
                updateGlow()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                touching = false
                glow.resetGestureState()
            }
        }
    }

    override fun onViewAttachedToWindow(v: View) = HostThreadGuard.run("host.touch_glow.attach") { connect() }

    override fun onViewDetachedFromWindow(v: View) = HostThreadGuard.run("host.touch_glow.detach") {
        if (bindings[host]?.get() === this) bindings.remove(host)
        observer?.takeIf { it.isAlive }?.removeOnPreDrawListener(preDraw)
        observer = null
        touching = false
        glow.resetGestureState()
        if (overlayAdded) {
            host.overlay.remove(glow)
            overlayAdded = false
        }
    }

    companion object {
        // 两端都用弱引用：全局触摸 Hook 不持有已离开的宿主页或 Activity。
        private val bindings = WeakHashMap<ViewGroup, WeakReference<HostTouchGlowBinding>>()

        fun attach(host: ViewGroup) {
            bindings[host]?.get()?.let { return }
            val binding = HostTouchGlowBinding(host)
            bindings[host] = WeakReference(binding)
            host.addOnAttachStateChangeListener(binding)
            if (host.isAttachedToWindow) binding.connect()
        }

        fun observeTouch(host: ViewGroup, event: MotionEvent) {
            bindings[host]?.get()?.observe(event)
        }
    }
}
