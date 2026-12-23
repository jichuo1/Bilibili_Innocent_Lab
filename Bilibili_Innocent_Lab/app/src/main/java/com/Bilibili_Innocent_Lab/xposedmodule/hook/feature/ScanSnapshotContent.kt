// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

/** 仅纯数据；调用方必须交付集合副本，编码时间由后台发布时生成，不参与内容去重。 */
internal data class ScanSnapshotContent(
    val processName: String,
    val capabilities: Set<String>,
    val entries: List<MineComponentScanEntry>
)
