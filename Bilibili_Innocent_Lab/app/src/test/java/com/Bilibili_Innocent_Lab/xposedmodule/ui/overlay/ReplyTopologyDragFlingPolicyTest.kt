// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Test

class ReplyTopologyDragFlingPolicyTest {

    @Test
    fun clampsDragPositionWithinScreenBoundsWithoutOvershoot() {
        assertEquals(200f, ReplyTopologyDragFlingPolicy.clampAxis(200f, 20f, 600f), 0f)
        assertEquals(20f, ReplyTopologyDragFlingPolicy.clampAxis(-120f, 20f, 600f), 0f)
        assertEquals(600f, ReplyTopologyDragFlingPolicy.clampAxis(980f, 20f, 600f), 0f)
        assertEquals(20f, ReplyTopologyDragFlingPolicy.clampAxis(20f, 20f, 20f), 0f)
    }

    @Test
    fun fallsBackSafelyOnNonFiniteInputAndInvertedBounds() {
        assertEquals(180f, ReplyTopologyDragFlingPolicy.clampAxis(Float.NaN, 20f, 600f, fallback = 180f), 0f)
        assertEquals(600f, ReplyTopologyDragFlingPolicy.clampAxis(Float.POSITIVE_INFINITY, 20f, 600f, fallback = 999f), 0f)
        assertEquals(20f, ReplyTopologyDragFlingPolicy.clampAxis(Float.NEGATIVE_INFINITY, 20f, 600f, fallback = Float.NaN), 0f)
        assertEquals(250f, ReplyTopologyDragFlingPolicy.clampAxis(250f, 600f, 20f), 0f)
        assertEquals(80f, ReplyTopologyDragFlingPolicy.clampAxis(250f, Float.NaN, 600f, fallback = 80f), 0f)
        assertEquals(0f, ReplyTopologyDragFlingPolicy.clampAxis(250f, Float.NaN, Float.POSITIVE_INFINITY, fallback = Float.NaN), 0f)
    }
}
