// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.privacy

import java.security.MessageDigest

/** Stable local IDs are never account IDs and never sent to the host service. */
internal object NativeFavoriteFolders {
    fun id(state: LocalVirtualLibrary.Collections, name: String): Long =
        state.folderInfo[name]?.id ?: id(name)

    fun id(name: String): Long = MessageDigest.getInstance("SHA-256").digest(name.toByteArray(Charsets.UTF_8))
        .take(6).fold(0L) { value, byte -> (value shl 8) or (byte.toLong() and 255) } + 1
}
