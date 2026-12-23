// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation

import android.media.MediaFormat
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameMediaPolicy.Evidence
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameMediaPolicy.Range
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameMediaPolicy.Signal
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameMediaPolicy.Standard
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.FrameMediaPolicy.Transfer

/**
 * MediaFormat 键值 → [FrameMediaPolicy.Signal]。只接收原始整数与字符串，便于纯 JVM 测试；
 * 常量取自 android.media.MediaFormat / MediaCodecInfo.CodecProfileLevel，未知值一律映射为 UNKNOWN。
 *
 * 宿主 configure 时的格式常缺颜色键（ijk 只填尺寸与 csd）；缺失项用解码器输出格式补齐，
 * 两层都缺才是 UNKNOWN。补齐只填空缺，任何一层出现的 HDR/广色域证据都会保留并使准入失败。
 */
internal object FrameHostMediaSignals {
    const val CRYPTO_ASYNC_FLAG = 4
    private const val COLOR_FORMAT_YUV420_PLANAR = 19
    private const val COLOR_FORMAT_YUV420_PACKED_PLANAR = 20
    private const val COLOR_FORMAT_YUV420_SEMI_PLANAR = 21
    private const val COLOR_FORMAT_YUV420_PACKED_SEMI_PLANAR = 39
    private const val COLOR_FORMAT_YUV_P010 = 54
    private const val COLOR_FORMAT_SURFACE = 0x7F000789
    private const val COLOR_FORMAT_YUV420_FLEXIBLE = 0x7F420888
    private const val COLOR_FORMAT_ABGR2101010 = 0x7F00AAA0

    data class Values(
        val mime: String? = null,
        val colorStandard: Int? = null,
        val colorTransfer: Int? = null,
        val colorRange: Int? = null,
        val hdrStaticInfo: Boolean = false,
        val hdr10PlusInfo: Boolean = false,
        val profile: Int? = null,
        val codecs: String? = null,
        val colorFormat: Int? = null,
        val colorTransferRequest: Int? = null,
        val securePlayback: Boolean = false,
        val tunneledPlayback: Boolean = false,
        val cryptoAsync: Boolean = false
    ) {
        // Android uses zero for unspecified color aspects and for an unsupported transfer request.
        private fun Int?.orColor(other: Int?) = this?.takeUnless { it == 0 } ?: other?.takeUnless { it == 0 }

        fun fillFrom(other: Values) = Values(
            mime = mime ?: other.mime,
            colorStandard = colorStandard.orColor(other.colorStandard),
            colorTransfer = colorTransfer.orColor(other.colorTransfer),
            colorRange = colorRange.orColor(other.colorRange),
            hdrStaticInfo = hdrStaticInfo || other.hdrStaticInfo,
            hdr10PlusInfo = hdr10PlusInfo || other.hdr10PlusInfo,
            profile = profile ?: other.profile,
            codecs = codecs ?: other.codecs,
            colorFormat = colorFormat ?: other.colorFormat,
            colorTransferRequest = colorTransferRequest.orColor(other.colorTransferRequest),
            securePlayback = securePlayback || other.securePlayback,
            tunneledPlayback = tunneledPlayback || other.tunneledPlayback,
            cryptoAsync = cryptoAsync || other.cryptoAsync
        )
    }

    fun signal(values: Values, decodedBitDepth: Int? = null): Signal {
        val effectiveTransfer = when {
            values.colorTransfer == 6 || values.colorTransfer == 7 -> values.colorTransfer
            values.colorTransferRequest != null && values.colorTransferRequest != 0 && values.colorTransferRequest != 3 ->
                values.colorTransferRequest
            else -> values.colorTransfer
        }
        // A decoded RGB8 surface does not cancel a positive high-bit-depth source/profile.
        val depth = maxOf(decodedBitDepth ?: 0, colorFormatBitDepth(values.colorFormat) ?: 0,
            bitDepth(values.mime, values.profile) ?: 0).takeIf { it > 0 }
        return Signal(
            mime = values.mime,
            codecs = values.codecs,
            transfer = when (effectiveTransfer) {
                1 -> Transfer.LINEAR
                3 -> Transfer.SDR
                6 -> Transfer.PQ
                7 -> Transfer.HLG
                null -> Transfer.UNKNOWN
                else -> Transfer.UNKNOWN
            },
            standard = when (values.colorStandard) {
                1 -> Standard.BT709
                2, 4 -> Standard.BT601
                6 -> Standard.BT2020
                null, 0 -> Standard.UNKNOWN
                else -> Standard.OTHER
            },
            range = when (values.colorRange) {
                1 -> Range.FULL
                2 -> Range.LIMITED
                else -> Range.UNKNOWN
            },
            bitDepth = depth,
            hdrStatic = if (values.hdrStaticInfo) Evidence.YES else Evidence.NO,
            hdrDynamic = if (values.hdr10PlusInfo) Evidence.YES else Evidence.NO
        )
    }

    /** Android color standard to the H.273 primaries and matrix used by an SDR window. */
    fun windowColorCode(colorStandard: Int?): Int? = when (colorStandard) {
        MediaFormat.COLOR_STANDARD_BT709 -> 1
        MediaFormat.COLOR_STANDARD_BT601_PAL -> 5
        MediaFormat.COLOR_STANDARD_BT601_NTSC -> 6
        else -> null
    }

    fun colorFormatBitDepth(colorFormat: Int?): Int? = when (colorFormat) {
        COLOR_FORMAT_YUV_P010, COLOR_FORMAT_ABGR2101010 -> 10
        COLOR_FORMAT_YUV420_PLANAR,
        COLOR_FORMAT_YUV420_PACKED_PLANAR,
        COLOR_FORMAT_YUV420_SEMI_PLANAR,
        COLOR_FORMAT_YUV420_PACKED_SEMI_PLANAR,
        COLOR_FORMAT_YUV420_FLEXIBLE,
        COLOR_FORMAT_SURFACE -> 8
        else -> null
    }

    /** 统一优先读取 crop 有效显示区域，缺失时退回 coded width/height。 */
    fun displayExtent(size: Int?, cropLow: Int?, cropHigh: Int?): Int? {
        if (cropLow != null && cropHigh != null && cropHigh >= cropLow) {
            return cropHigh - cropLow + 1
        }
        return size?.takeIf { it > 0 }
    }

    /**
     * 捕获链路为 8-bit Surface / RGBA_8888，但当解码器或输入显式上报 P010 等 10-bit 色彩格式或
     * 解码层本身为 10-bit 时，绝不能再硬编码为 8 bit 掩盖真实位深。
     */
    fun decodedBitDepth(decoded: Values, source: Values = Values()): Int {
        val encodedMime = decoded.mime?.takeUnless { it == "video/raw" } ?: source.mime
        return maxOf(8, colorFormatBitDepth(decoded.colorFormat) ?: 0,
            colorFormatBitDepth(source.colorFormat) ?: 0,
            bitDepth(encodedMime, decoded.profile) ?: 0,
            bitDepth(encodedMime, source.profile) ?: 0)
    }

    fun isCryptoAsyncFlag(configureFlags: Int): Boolean = (configureFlags and CRYPTO_ASYNC_FLAG) != 0

    fun hasProtectedSignal(values: Values, configureFlags: Int = 0): Boolean =
        values.cryptoAsync || isCryptoAsyncFlag(configureFlags)

    fun hasSecureSignal(values: Values): Boolean = values.securePlayback

    fun hasTunneledSignal(values: Values): Boolean = values.tunneledPlayback

    /**
     * 真机（高通 Codec2）：SDR 流的输出格式也带 hdr-static-info（全零）与 hdr10-plus-info（空缓冲）。
     * 只有存在非零元数据才算 HDR 证据；缺失、空与全零都视为没有该类 HDR 元数据。
     */
    fun hdrMetadataPresent(bytes: ByteArray?): Boolean = bytes != null && bytes.any { it.toInt() != 0 }

    /** BT.601 = 0、BT.709 = 1；其余返回 null（转换器不支持，捕获不能声称已验证）。 */
    fun converterStandard(standard: Standard): Int? = when (standard) {
        Standard.BT601 -> 0; Standard.BT709 -> 1; else -> null
    }

    private fun bitDepth(mime: String?, profile: Int?): Int? = when (mime?.lowercase()) {
        // Android 硬解不支持 AVC High10；缺 profile 时按 8 bit，High10(0x10)/High422(0x20)/High444(0x40) 视为非 8 bit。
        "video/avc" -> if (profile == null || profile !in setOf(0x10, 0x20, 0x40)) 8 else 10
        "video/hevc" -> when (profile) { 1 -> 8; 2, 0x1000, 0x2000 -> 10; else -> null }
        "video/x-vnd.on2.vp9" -> when (profile) { 1, 2 -> 8; 4, 8, 0x1000, 0x2000, 0x4000, 0x8000 -> 10; else -> null }
        "video/av01" -> when (profile) { 1 -> 8; 2, 0x1000, 0x2000 -> 10; else -> null }
        else -> null
    }
}
