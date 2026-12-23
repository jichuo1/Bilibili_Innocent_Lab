// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilab.plugin.frame.rife

import android.view.Surface

/** JNI bridge bound inside `host.media.frame_qcom` to `libbil_frame_window.so`. */
internal object FrameWindowGeometryNative {
    external fun extent(surface: Surface): Long
    external fun probeGpuCapabilities(): Long
}
