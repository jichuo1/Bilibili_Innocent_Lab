// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.overlays

import org.junit.Assert.assertEquals
import org.junit.Test

class HostCopyBubbleFlingPolicyTest {

    @Test
    fun maxScrollYComputesOverflowAndClampsNonScrollableTextToZero() {
        assertEquals(420, HostCopyBubbleFlingPolicy.maxScrollY(layoutHeight = 1000, viewHeight = 600, paddingTop = 10, paddingBottom = 10))
        assertEquals(0, HostCopyBubbleFlingPolicy.maxScrollY(layoutHeight = 400, viewHeight = 600, paddingTop = 10, paddingBottom = 10))
        assertEquals(0, HostCopyBubbleFlingPolicy.maxScrollY(layoutHeight = 0, viewHeight = 600, paddingTop = 0, paddingBottom = 0))
        assertEquals(0, HostCopyBubbleFlingPolicy.maxScrollY(layoutHeight = 500, viewHeight = 0, paddingTop = 0, paddingBottom = 0))
    }

    @Test
    fun resolveFlingVelocityNegatesPointerDirectionAndClampsToMax() {
        // 手指上滑（负速度）应增加 scrollY（正滚动速度）。
        assertEquals(
            1800,
            HostCopyBubbleFlingPolicy.resolveFlingVelocityY(
                pointerVelocityY = -1800f,
                currentScrollY = 120,
                maxScrollY = 500,
                minFlingVelocity = 150f,
                maxFlingVelocity = 8000f,
                scrolledVertically = true,
                selectionChanged = false,
                multiTouch = false,
                selectable = true
            )
        )
        // 手指下滑（正速度）应减小 scrollY（负滚动速度），且上限截断到 maxFlingVelocity。
        assertEquals(
            -8000,
            HostCopyBubbleFlingPolicy.resolveFlingVelocityY(
                pointerVelocityY = 12000f,
                currentScrollY = 300,
                maxScrollY = 500,
                minFlingVelocity = 150f,
                maxFlingVelocity = 8000f,
                scrolledVertically = true,
                selectionChanged = false,
                multiTouch = false,
                selectable = true
            )
        )
    }

    @Test
    fun resolveFlingVelocityRejectsSelectionMultiTouchUnscrolledThresholdAndNonFinite() {
        fun call(
            velocity: Float = -1200f,
            scrollY: Int = 100,
            maxScrollY: Int = 500,
            scrolled: Boolean = true,
            selectionChanged: Boolean = false,
            multiTouch: Boolean = false,
            selectable: Boolean = true
        ) = HostCopyBubbleFlingPolicy.resolveFlingVelocityY(
            pointerVelocityY = velocity,
            currentScrollY = scrollY,
            maxScrollY = maxScrollY,
            minFlingVelocity = 150f,
            maxFlingVelocity = 8000f,
            scrolledVertically = scrolled,
            selectionChanged = selectionChanged,
            multiTouch = multiTouch,
            selectable = selectable
        )

        assertEquals(0, call(velocity = -149.9f))
        assertEquals(0, call(scrolled = false))
        assertEquals(0, call(selectionChanged = true))
        assertEquals(0, call(multiTouch = true))
        assertEquals(0, call(selectable = false))
        assertEquals(0, call(maxScrollY = 0))
        assertEquals(0, call(velocity = Float.NaN))
        assertEquals(0, call(velocity = Float.POSITIVE_INFINITY))
        assertEquals(0, call(velocity = Float.NEGATIVE_INFINITY))
    }

    @Test
    fun resolveFlingVelocitySkipsOutwardDirectionAtBoundsButAllowsInwardFling() {
        // 顶边继续下滑（scrollVelocity < 0）不启动；上滑（scrollVelocity > 0）放行。
        assertEquals(
            0,
            HostCopyBubbleFlingPolicy.resolveFlingVelocityY(
                pointerVelocityY = 900f,
                currentScrollY = 0,
                maxScrollY = 400,
                minFlingVelocity = 150f,
                maxFlingVelocity = 8000f,
                scrolledVertically = true,
                selectionChanged = false,
                multiTouch = false,
                selectable = true
            )
        )
        assertEquals(
            900,
            HostCopyBubbleFlingPolicy.resolveFlingVelocityY(
                pointerVelocityY = -900f,
                currentScrollY = 0,
                maxScrollY = 400,
                minFlingVelocity = 150f,
                maxFlingVelocity = 8000f,
                scrolledVertically = true,
                selectionChanged = false,
                multiTouch = false,
                selectable = true
            )
        )
        // 底边继续上滑（scrollVelocity > 0）不启动；下滑（scrollVelocity < 0）放行。
        assertEquals(
            0,
            HostCopyBubbleFlingPolicy.resolveFlingVelocityY(
                pointerVelocityY = -900f,
                currentScrollY = 400,
                maxScrollY = 400,
                minFlingVelocity = 150f,
                maxFlingVelocity = 8000f,
                scrolledVertically = true,
                selectionChanged = false,
                multiTouch = false,
                selectable = true
            )
        )
        assertEquals(
            -900,
            HostCopyBubbleFlingPolicy.resolveFlingVelocityY(
                pointerVelocityY = 900f,
                currentScrollY = 400,
                maxScrollY = 400,
                minFlingVelocity = 150f,
                maxFlingVelocity = 8000f,
                scrolledVertically = true,
                selectionChanged = false,
                multiTouch = false,
                selectable = true
            )
        )
    }
}
