// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

/** 宿主混淆名来自 Hostlab 固定样本；未核验的版本不推测相邻版本的名称。 */
internal data class WeChatShareVersionProfile(
    val legacyOwner: String?, val modernOwner: String?, val usesLegacyConstructors: Boolean,
    val legacyInitializeOverride: String? = null, val modernInitializeOverride: String? = null
) {
    val legacyInitialize: String? get() = legacyOwner?.let { legacyInitializeOverride ?: if (usesLegacyConstructors) "t" else "l" }
    val modernInitialize: String get() = modernInitializeOverride ?: if (usesLegacyConstructors) "j" else "b"
    val expectedWrappers: Int get() = (if (legacyOwner != null) 1 else 0) + (if (modernOwner != null) 1 else 0)

    companion object {
        private const val WX = "kntr.common.share.common.handler.wx."
        private fun wx(name: String): String = WX + name

        private val OWNERS: Map<Int, Pair<String?, String?>> = mapOf(
            8840200 to ("ft3.a" to null), 8860400 to ("lx3.a" to null),
            8870400 to ("gz3.a" to wx("k")), 8880300 to ("fz3.a" to wx("k")),
            8890400 to ("kz3.a" to wx("k")), 8902100 to ("kz3.a" to wx("k")),
            8910300 to ("xz3.a" to wx("k")), 8921100 to ("j04.a" to wx("k")),
            8930400 to ("Cr0.a" to wx("k")), 8940300 to ("Ir0.a" to wx("k")),
            8950600 to ("Rr0.a" to wx("k")), 8960400 to ("Hr0.a" to wx("k")),
            8970300 to ("Ov0.a" to wx("i")), 8980200 to ("Lv0.a" to wx("i")),
            8990400 to ("Mv0.a" to wx("i")), 9010300 to ("tw0.a" to wx("i")), 9011100 to ("tw0.a" to wx("i")),
            9020300 to ("zw0.a" to wx("j")), 9030300 to ("Jw0.a" to wx("i")),
            9040200 to ("Lx0.a" to wx("i")), 9050300 to ("oy0.a" to wx("i")),
            9060300 to ("gz0.a" to wx("i")), 9070300 to ("lz0.a" to wx("i")),
            9080300 to ("rz0.a" to wx("j")), 9090300 to ("Xz0.a" to wx("i")),
            9100200 to ("Vz0.a" to wx("j")), 9110200 to ("Qz0.a" to wx("j")),
            9110400 to ("Sz0.a" to wx("j")), 9120100 to ("sz0.a" to wx("j")),
            9130300 to ("gz0.a" to wx("k")), 9130500 to ("gz0.a" to wx("k")),
            9140200 to ("qz0.a" to wx("j")), 9140400 to ("qz0.a" to wx("j")),
            9150100 to ("iA0.a" to wx("j")), 9150200 to ("iA0.a" to wx("j")), 9150300 to ("iA0.a" to wx("j")),
            9160200 to ("mA0.a" to wx("k")), 9161100 to ("mA0.a" to wx("k")),
            9170100 to ("hD0.a" to wx("k")), 9170300 to ("hD0.a" to wx("l")),
            9180100 to ("jD0.a" to wx("k")), 9180200 to ("jD0.a" to wx("k")), 9180300 to ("jD0.a" to wx("k")),
            9190400 to ("p5f" to "soq2"), 9200300 to ("imf" to "l713"),
            9210300 to ("yhf" to "bp03"), 9220200 to ("tkf" to "yn23"), 9220300 to ("hkf" to "hq23")
        )

        fun forVersion(version: Int): WeChatShareVersionProfile? =
            OWNERS[version]?.let { (legacy, modern) -> WeChatShareVersionProfile(legacy, modern, version <= 8960400) }
    }
}
