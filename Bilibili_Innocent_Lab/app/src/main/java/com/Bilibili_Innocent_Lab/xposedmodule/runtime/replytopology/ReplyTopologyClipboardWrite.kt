// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.runtime.replytopology

/** 只放行面板在本线程同步写入的确切 ClipData；同文案的官方复制仍走原拦截。 */
internal object ReplyTopologyClipboardWrite {
    private val activeClip = ThreadLocal<Any>()

    fun owns(clip: Any): Boolean = activeClip.get() === clip

    fun <T> write(clip: Any, block: () -> T): T {
        val previous = activeClip.get()
        activeClip.set(clip)
        try {
            return block()
        } finally {
            if (previous == null) activeClip.remove() else activeClip.set(previous)
        }
    }
}
