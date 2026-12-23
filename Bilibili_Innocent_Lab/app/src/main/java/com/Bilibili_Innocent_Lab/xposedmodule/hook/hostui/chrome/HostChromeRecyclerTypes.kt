// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.chrome

import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostRecyclerTypes

/** Cache class metadata only; the bounded name walk also supports host/plugin class loaders. */
internal class HostChromeRecyclerTypes {
    private val delegate = HostRecyclerTypes()

    fun matches(type: Class<*>): Boolean = delegate.matches(type)
}
