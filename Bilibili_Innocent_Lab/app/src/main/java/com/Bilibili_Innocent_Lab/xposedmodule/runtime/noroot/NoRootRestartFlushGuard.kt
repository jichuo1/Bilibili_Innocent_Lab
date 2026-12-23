// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot

/** 重启前 flush 接受精确快照的当前直达发布；远端镜像成功仍是兼容的独立证据。 */
internal object NoRootRestartFlushGuard {
    fun accepts(
        generationMatches: Boolean,
        desiredEnabled: Boolean,
        expectedEnabled: Boolean,
        snapshotEnabled: Boolean?,
        snapshotRevision: Long,
        expectedRevision: Long,
        remoteWriteConfirmed: Boolean,
        directWriteConfirmed: Boolean = false
    ): Boolean = (remoteWriteConfirmed || directWriteConfirmed) &&
        generationMatches &&
        desiredEnabled == expectedEnabled &&
        snapshotEnabled == expectedEnabled &&
        expectedRevision > 0L &&
        snapshotRevision == expectedRevision
}
