// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio

/** The diagnostic wire carries fixed codes only, never exception text or filesystem paths. */
internal object AudioModelStatus {
    val allowed = setOf("not_requested", "unsupported_abi", "materializing", "loading", "warming", "ready",
        "remote_missing", "cache_io", "size_overflow", "size_mismatch", "hash_mismatch", "unsafe_directory",
        "busy", "cancelled", "runtime_failed", "fallback")
}
