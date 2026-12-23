// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.follow

import android.view.View
import com.lumen.coacervation.engine.host.LumenVersionedContentSource
import com.lumen.coacervation.engine.host.LumenViewportContentSource

/** 宿主只提供融合带和模糊余量，视口、坐标和录制生命周期由引擎维护。 */
internal class FollowFeedStatusContentSource private constructor(private val source: LumenViewportContentSource) :
    LumenVersionedContentSource by source, AutoCloseable by source {
    constructor(content: View, band: View, paddingPx: Float) : this(
        LumenViewportContentSource(content, band, paddingPx = paddingPx))

    fun sync() { source.sync() }
}
