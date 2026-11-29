package com.bilab.plugin.frame.rife

import android.view.Surface

/** JNI bridge bound inside `host.media.frame_qcom` to `libbil_frame_window.so`. */
internal object FrameWindowGeometryNative {
    external fun extent(surface: Surface): Long
    external fun probeGpuCapabilities(): Long
}
