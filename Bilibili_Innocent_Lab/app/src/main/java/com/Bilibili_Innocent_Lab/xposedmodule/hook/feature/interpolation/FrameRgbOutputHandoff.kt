// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A decoder already writing to capture must keep that Surface until its display accepts it back. */
internal class FrameRgbOutputHandoff(
    private val isCurrent: () -> Boolean,
    private val restoreAfterDisconnect: () -> Unit,
    private val closeCapture: () -> Unit
) {
    fun presenterUnavailable(redirected: Boolean): Boolean {
        if (!redirected || !isCurrent()) return false
        // A timed-out setup may still connect EGL. Queue teardown behind setup on its owner.
        restoreAfterDisconnect()
        return true // publish the bridge so stop, reset or release can still retire it
    }

    fun <D : Any> restore(decoder: D?, switchOutput: (D) -> Boolean): Boolean {
        val switched = decoder != null && isCurrent() && switchOutput(decoder)
        if (switched || decoder == null || !isCurrent()) closeCapture()
        return switched
    }
}

/** An interrupted waiter has the same cleanup obligations as a timed-out one. */
internal fun CountDownLatch.awaitFrameSetup(timeoutMs: Long): Boolean = try {
    await(timeoutMs, TimeUnit.MILLISECONDS)
} catch (_: InterruptedException) {
    Thread.currentThread().interrupt()
    false
}
