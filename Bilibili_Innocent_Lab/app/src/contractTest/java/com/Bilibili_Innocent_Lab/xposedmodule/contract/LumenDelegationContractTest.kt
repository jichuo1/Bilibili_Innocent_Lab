// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.contract

import org.junit.Assert.assertTrue
import org.junit.Test

/** Confirms every module compatibility wrapper still delegates to published Lumen sources. */
class LumenDelegationContractTest {
    @Test
    fun allMotionAndLiquidWrappersDelegateToPublishedLumenSources() {
        assertTrue(LceMotionSource.delegates.isNotEmpty())
        for ((hostFile, target) in LceMotionSource.delegates) {
            val relative = when {
                target.first.startsWith("interaction/") -> "ui/interaction/$hostFile"
                else -> "ui/activity/$hostFile"
            }
            val code = LceMotionSource.read(relative)
            assertTrue("Expected non-empty Lumen source for $hostFile (${target.second})", code.isNotEmpty())
        }
        val stretchViewport = LceMotionSource.engine("core/liquid/LiquidStretchViewport.kt")
        assertTrue(stretchViewport.isNotEmpty())
        assertTrue(
            "Published Lumen LiquidStretchViewport must restore visible descendant isLaidOut after installAround reparenting (1.6.6+)",
            stretchViewport.contains("forceLayoutVisibleSubtree(scrollTarget)") &&
                stretchViewport.contains("viewport.requestLayout()")
        )
    }
}
