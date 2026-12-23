// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.InjectedUiMessages
import java.util.Locale

/**
 * 「插帧状态提示」：每个视频解码器的插帧结果。生效只在第一帧插值帧实际呈现后报告；
 * 未生效带一个面向用户的原因（不暴露内部诊断码）。
 */
internal sealed interface FrameStatus {
    enum class Backend { QCOM, RIFE }
    data class Active(val sourceFps: Float?, val targetFps: Int, val backend: Backend = Backend.RIFE) : FrameStatus
    data class Inactive(val reason: Reason) : FrameStatus

    enum class Reason {
        /** 冷启动：模型仍在加载，就绪后自动接管（届时另报生效）。 */
        LOADING,
        /** 引擎不可用（模型缺失、原生库或能力测定失败）。 */
        ENGINE,
        /** 尺寸超出范围，或播放路径不适合插帧。 */
        FORMAT,
        /** 本机能力不足以处理此分辨率。 */
        CAPABILITY,
        /** 源帧率已达上限，或节奏不适合插帧。 */
        RATE,
        SPEED,
        /** 已确认 HDR 或受保护内容。 */
        MEDIA,
        /** 色彩信息不足，或色域、位深不受支持。 */
        COLOR,
        /** 设备温度过高。 */
        THERMAL,
        /** 播放中为保证流畅回到原生播放。 */
        FALLBACK
    }

    companion object {
        fun forMediaReason(reason: FrameMediaPolicy.Reason): Reason = when (reason) {
            FrameMediaPolicy.Reason.PROTECTED_CONTENT, FrameMediaPolicy.Reason.SECURE_DECODER,
            FrameMediaPolicy.Reason.DOLBY_VISION, FrameMediaPolicy.Reason.HDR_DYNAMIC, FrameMediaPolicy.Reason.HDR_PQ,
            FrameMediaPolicy.Reason.HDR_HLG, FrameMediaPolicy.Reason.HDR_METADATA -> Reason.MEDIA
            FrameMediaPolicy.Reason.UNKNOWN_COLOR, FrameMediaPolicy.Reason.WIDE_COLOR,
            FrameMediaPolicy.Reason.UNSUPPORTED_COLOR, FrameMediaPolicy.Reason.UNKNOWN_BIT_DEPTH,
            FrameMediaPolicy.Reason.UNSUPPORTED_BIT_DEPTH -> Reason.COLOR
            else -> Reason.FORMAT
        }

        fun text(status: FrameStatus, messages: InjectedUiMessages): String = when (status) {
            is Active -> {
                val rate = status.sourceFps?.let { messages.frameStatusActive.format(Locale.ROOT, fps(it), status.targetFps) }
                    ?: messages.frameStatusActiveTarget.format(Locale.ROOT, status.targetFps)
                "$rate · ${status.backend.name}"
            }
            is Inactive -> messages.frameStatusInactive.format(Locale.ROOT, when (status.reason) {
                Reason.LOADING -> messages.frameReasonLoading
                Reason.ENGINE -> messages.frameReasonEngine
                Reason.FORMAT -> messages.frameReasonFormat
                Reason.CAPABILITY -> messages.frameReasonCapability
                Reason.RATE -> messages.frameReasonRate
                Reason.SPEED -> messages.frameReasonSpeed
                Reason.COLOR -> messages.frameReasonColor
                Reason.MEDIA -> messages.frameReasonMedia
                Reason.THERMAL -> messages.frameReasonThermal
                Reason.FALLBACK -> messages.frameReasonFallback
            })
        }

        /** 29.97 这类 NTSC 帧率保留两位小数，其余取整。 */
        private fun fps(value: Float): String =
            if (kotlin.math.abs(value - Math.round(value)) < 0.01f) Math.round(value).toString()
            else String.format(Locale.ROOT, "%.2f", value)
    }
}
