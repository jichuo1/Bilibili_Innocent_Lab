// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

/** One active job and at most one latest provider request on the feature's existing worker. */
internal class MediaPreparationQueue<T>(
    private val worker: Executor,
    private val onRejected: () -> Unit = {}
) {
    private class Work<T>(val provider: T, var demanded: Boolean, val prepare: (() -> Boolean) -> Unit) {
        var cancelled = false
        var cancellationObserved = false
    }

    private val lock = Any()
    private var scheduled = false
    private var running: Work<T>? = null
    private var pending: Work<T>? = null

    fun submit(provider: T, demanded: Boolean, prepare: (() -> Boolean) -> Unit) {
        synchronized(lock) {
            // A -> B -> A needs a new A run: the first A may have already given way to B.
            val latest = pending ?: running
            if (latest != null && latest.provider === provider && !latest.cancellationObserved) {
                latest.cancelled = false
                if (demanded) {
                    latest.demanded = true
                }
                return
            }
            pending = Work(provider, demanded, prepare)
            if (scheduled) return
            scheduled = true
        }
        enqueue()
    }

    fun cancelOptional() = synchronized(lock) {
        if (pending?.demanded == false) pending = null
        val active = running
        if (active != null && !active.demanded) active.cancelled = true
    }

    private fun enqueue() {
        try {
            worker.execute(::runNext)
        } catch (_: RejectedExecutionException) {
            synchronized(lock) {
                scheduled = false
                pending = null
            }
            onRejected()
        }
    }

    private fun runNext() {
        val work = synchronized(lock) {
            val next = pending
            if (next == null) {
                scheduled = false
                return
            }
            pending = null
            running = next
            next
        }
        try {
            work.prepare {
                synchronized(lock) {
                    // Once the worker sees cancellation it may already be returning or closing its model.
                    if (work.cancelled) work.cancellationObserved = true
                    !work.cancelled
                }
            }
        } finally {
            val again = synchronized(lock) {
                running = null
                if (pending == null) scheduled = false
                scheduled
            }
            if (again) enqueue()
        }
    }
}
