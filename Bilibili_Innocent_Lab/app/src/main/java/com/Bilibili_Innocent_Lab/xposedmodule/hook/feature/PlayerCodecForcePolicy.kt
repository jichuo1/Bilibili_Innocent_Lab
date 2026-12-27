// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.os.Bundle

/** 请求侧编码偏好；0 必须保持宿主原值。 */
internal enum class PlayerCodecPreference(val value: Int, val codeId: Int) {
    FOLLOW_HOST(0, 0),
    H264(1, 7),
    H265(2, 12),
    AV1(3, 13);

    companion object {
        fun fromValue(value: Int): PlayerCodecPreference = entries.firstOrNull { it.value == value } ?: FOLLOW_HOST
    }
}

internal enum class PlayerDecodeMode(val value: Int) {
    FOLLOW_HOST(0),
    FORCE_HARDWARE(1),
    FORCE_SOFTWARE(2);

    companion object {
        fun fromValue(value: Int): PlayerDecodeMode = entries.firstOrNull { it.value == value } ?: FOLLOW_HOST
    }
}

internal object PlayerCodecForcePolicy {
    const val AV1_FNVAL = 2048L
    const val IJK_OPT_CATEGORY_PLAYER = 4
    const val OPT_HDR_VIDEO_TYPE = "hdr-video-type"
    val DECODER_RACE_KEYS: Set<String> = linkedSetOf("enable-decoder-race", "enable_decoder_race")

    internal data class BundleRewrite(val bundle: Bundle, val changed: Int)
    internal data class DecoderRaceRewrite(val bundle: Bundle, val matchedKey: String)

    fun expectedFnval(original: Long, preference: PlayerCodecPreference): Long? = when (preference) {
        PlayerCodecPreference.FOLLOW_HOST -> null
        PlayerCodecPreference.AV1 -> original or AV1_FNVAL
        PlayerCodecPreference.H264, PlayerCodecPreference.H265 -> original and AV1_FNVAL.inv()
    }

    /**
     * 请求侧实际生效的编码偏好。
     *
     * 方案硬约束（`docs/player_codec_force_plan.md` 风险 R4）：AV1 × 强制软解不可用组合一律降级 H.264。
     * B 站 ijk fork 的软解对 AV1 覆盖不确定，实测风险是黑屏/无法起播。
     */
    fun effectivePreference(preference: PlayerCodecPreference, mode: PlayerDecodeMode): PlayerCodecPreference =
        if (mode == PlayerDecodeMode.FORCE_SOFTWARE && preference == PlayerCodecPreference.AV1) {
            PlayerCodecPreference.H264
        } else {
            preference
        }

    /** 跟随宿主编码 + 强制软解：不改偏好，只清掉 AV1 能力位，让服务端不下发 AV1 流。 */
    fun stripsAv1Only(preference: PlayerCodecPreference, mode: PlayerDecodeMode): Boolean =
        mode == PlayerDecodeMode.FORCE_SOFTWARE && preference == PlayerCodecPreference.FOLLOW_HOST

    fun withoutAv1(fnval: Long): Long = fnval and AV1_FNVAL.inv()

    fun optionValue(key: String, mode: PlayerDecodeMode): Long? = when (mode) {
        PlayerDecodeMode.FOLLOW_HOST -> null
        PlayerDecodeMode.FORCE_HARDWARE -> when (key) {
            "decoder_type", "decoder-type" -> 0L
            in DECODER_RACE_KEYS -> 0L
            in MEDIA_CODEC_KEYS -> 1L
            else -> null
        }
        PlayerDecodeMode.FORCE_SOFTWARE -> when (key) {
            "decoder_type", "decoder-type" -> 1L
            in DECODER_RACE_KEYS -> 0L
            in MEDIA_CODEC_KEYS -> 0L
            else -> null
        }
    }

    /** 两条 ijk 写入路径共用的严格值解释；未知类型、文本和值域均保持原样。 */
    fun recognizedOptionValue(key: String, value: Any?): Long? {
        val parsed = when (value) {
            is Int -> value.toLong()
            is Long -> value
            is String -> value.takeIf { it == "0" || it == "1" }?.toLongOrNull()
            else -> null
        } ?: return null
        return parsed.takeIf { it in 0L..1L && key in OPTION_KEYS }
    }

    fun rewriteBundle(bundle: Bundle, mode: PlayerDecodeMode): BundleRewrite? {
        if (mode == PlayerDecodeMode.FOLLOW_HOST) return null
        val edits = mutableListOf<Pair<String, Long>>()
        for (key in OPTION_KEYS) {
            if (!bundle.containsKey(key)) continue
            val target = optionValue(key, mode) ?: continue
            val currentValue = bundle.get(key)
            val current = recognizedOptionValue(key, currentValue) ?: continue
            if (current == target) continue
            edits += key to target
        }
        if (edits.isEmpty()) return null
        val copy = Bundle(bundle)
        edits.forEach { (key, value) ->
            when (bundle.get(key)) {
                is Int -> copy.putInt(key, value.toInt())
                is String -> copy.putString(key, value.toString())
                is Long -> copy.putLong(key, value)
            }
        }
        return BundleRewrite(copy, edits.size)
    }

    /**
     * Checks whether an ijk option value represents an enabled / non-zero flag across `Int`, `Long`,
     * `Short`, and numeric `String` payloads used across Bilibili 8.84–9.25.
     */
    fun isNonZeroOptionValue(value: Any?): Boolean = when (value) {
        is Long -> value != 0L
        is Int -> value != 0
        is Short -> value.toInt() != 0
        is String -> value.trim().let { it.isNotEmpty() && it != "0" }
        else -> false
    }

    fun findActiveDecoderRaceKey(readValue: (String) -> Any?): String? =
        DECODER_RACE_KEYS.firstOrNull { key -> isNonZeroOptionValue(readValue(key)) }

    /**
     * Copy-on-change rewrite that disables ijk soft/hard decoder race (`enable-decoder-race` /
     * `enable_decoder_race`) on non-native-HDR streams so MediaCodec binds directly to the target
     * Surface instead of routing through an 8-bit `JNISurfaceTexture` middleman.
     */
    fun rewriteDecoderRaceOffBundle(
        bundle: Bundle,
        hdrVideoTypeKey: String = OPT_HDR_VIDEO_TYPE
    ): DecoderRaceRewrite? {
        if (isNonZeroOptionValue(readBundleOption(bundle, hdrVideoTypeKey))) return null
        val matchedKey = findActiveDecoderRaceKey { key -> readBundleOption(bundle, key) } ?: return null
        val copy = Bundle(bundle)
        var changed = false
        for (key in DECODER_RACE_KEYS) {
            val current = readBundleOption(bundle, key) ?: continue
            if (!isNonZeroOptionValue(current)) continue
            when (current) {
                is Int -> {
                    copy.putInt(key, 0)
                    changed = true
                }
                is Long -> {
                    copy.putLong(key, 0L)
                    changed = true
                }
                is String -> {
                    copy.putString(key, "0")
                    changed = true
                }
            }
        }
        return if (changed) DecoderRaceRewrite(copy, matchedKey) else null
    }

    /**
     * Rewrites a single `_setOption(category, key, value)` argument to `0` / `0L` / `"0"` when
     * [key] is in [DECODER_RACE_KEYS] and [current] is non-zero; returns `null` when unchanged.
     */
    fun rewriteDecoderRaceOptionArg(key: String, current: Any?): Any? {
        if (key !in DECODER_RACE_KEYS || !isNonZeroOptionValue(current)) return null
        return when (current) {
            is Long -> 0L
            is Int -> 0
            is String -> "0"
            else -> null
        }
    }

    @Suppress("DEPRECATION")
    private fun readBundleOption(bundle: Bundle, key: String): Any? =
        if (bundle.containsKey(key)) bundle.get(key) else null

    val OPTION_KEYS: Set<String> = setOf(
        "decoder_type", "decoder-type",
        "mediacodec", "mediacodec-hevc",
        "mediacodec-av1", "mediacodec-vvc", "mediacodec-all-videos"
    ) + DECODER_RACE_KEYS
    private val MEDIA_CODEC_KEYS: Set<String> = OPTION_KEYS - setOf("decoder_type", "decoder-type") - DECODER_RACE_KEYS
}
