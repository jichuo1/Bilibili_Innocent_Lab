// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

internal class SponsorRequestCancellation {
    private val cancelled = AtomicBoolean(false)
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    val isCancelled: Boolean get() = cancelled.get() || Thread.currentThread().isInterrupted

    fun onCancel(action: () -> Unit) {
        if (cancelled.get()) {
            runCatching(action)
            return
        }
        listeners += action
        if (cancelled.get() && listeners.remove(action)) {
            runCatching(action)
        }
    }

    // 取消可能来自主线程；不在调用方执行可能等待网络锁的操作，仅置位并通知轻量回调。
    fun cancel() {
        if (!cancelled.compareAndSet(false, true)) return
        val pending = listeners.toList()
        listeners.clear()
        for (action in pending) {
            runCatching(action)
        }
    }

    fun check() {
        check(!cancelled.get() && !Thread.currentThread().isInterrupted) { "cancelled" }
    }
}

internal fun interface SponsorSegmentSource {
    fun fetch(video: SponsorVideoId, cancellation: SponsorRequestCancellation): SponsorFetchResult
}
