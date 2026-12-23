// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.ui.activity

import java.util.ArrayDeque
import java.util.concurrent.Executor

/** At most one submitted task, so submission order survives caller/Activity replacement. */
internal class SettingsFavoritesTaskQueue(private val executor: Executor) : Executor {
    private val pending = ArrayDeque<Runnable>()
    private var active: Runnable? = null

    @Synchronized
    override fun execute(command: Runnable) {
        pending.addLast(Runnable {
            try { command.run() } finally { scheduleNext() }
        })
        if (active == null) scheduleNext()
    }

    @Synchronized
    private fun scheduleNext() {
        active = pending.pollFirst()
        active?.let(executor::execute)
    }
}
