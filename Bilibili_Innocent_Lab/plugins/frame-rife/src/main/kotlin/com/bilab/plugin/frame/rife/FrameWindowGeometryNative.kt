// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilab.plugin.frame.rife

import android.view.Surface

/** JNI bridge bound inside `host.media.frame_qcom` to `libbil_frame_window.so`. */
internal object FrameWindowGeometryNative {
    external fun extent(surface: Surface): Long
    external fun probeGpuCapabilities(): Long
}
