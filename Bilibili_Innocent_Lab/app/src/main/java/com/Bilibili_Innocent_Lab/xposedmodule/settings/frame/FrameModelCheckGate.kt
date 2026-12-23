// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.settings.frame

/** Main-thread ownership of a model row. Events coalesce while a read/download is running. */
internal class FrameModelCheckGate {
    var attached = false
        private set
    private var revision = 0L
    private var busy = false
    fun attach(value: Boolean) { attached = value; invalidate() }
    fun invalidate() { revision++ }
    fun begin(): Long? = if (!attached || busy) null else revision.also { busy = true }
    fun current(token: Long): Boolean = attached && token == revision
    fun finish(token: Long): Boolean { busy = false; return attached && token != revision }
}
