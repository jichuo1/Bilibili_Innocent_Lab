// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.settings.remote

/** 发布器、诊断详情及入口必须共用同一旁路判据。 */
internal object StandardPublisherPolicy {
    const val NPATCH_SELECTED = "NPatch selected"

    fun isBypassed(noRootDesiredEnabled: Boolean): Boolean = noRootDesiredEnabled
}

internal val RemoteHookConfigPublishResult.Failure.isStandardPublisherBypass: Boolean
    get() = reason == StandardPublisherPolicy.NPATCH_SELECTED
