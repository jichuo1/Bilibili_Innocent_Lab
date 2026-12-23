// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.runtime

/** 两个发送通道共用的本地排序点。read 只读取内存快照，不能进行 IPC。 */
internal class ReceiptEnvelopeSequencer {
    data class Stamped<T>(val sequence: Long, val value: T)
    private var sequence = 0L
    @Synchronized fun <T> capture(read: () -> T): Stamped<T> {
        check(sequence < Long.MAX_VALUE)
        val immutable = read()
        return Stamped(++sequence, immutable)
    }
}
