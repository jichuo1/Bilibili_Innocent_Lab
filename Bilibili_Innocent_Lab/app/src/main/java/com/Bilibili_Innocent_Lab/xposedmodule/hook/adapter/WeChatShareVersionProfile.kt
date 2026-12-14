package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

/** 宿主混淆名来自 Hostlab 固定样本；未核验的版本不推测相邻版本的名称。 */
internal data class WeChatShareVersionProfile(
    val legacyOwner: String?,
    val modernOwner: String?,
    val usesLegacyConstructors: Boolean,
    /** DEX 候选发现反推的 initialize 名；版本表命中时为 null，仍按构造代次派生。 */
    val legacyInitializeOverride: String? = null,
    val modernInitializeOverride: String? = null
) {
    val legacyInitialize: String? get() = legacyOwner?.let { legacyInitializeOverride ?: if (usesLegacyConstructors) "t" else "l" }
    val modernInitialize: String get() = modernInitializeOverride ?: if (usesLegacyConstructors) "j" else "b"
    val expectedWrappers: Int get() = (if (legacyOwner != null) 1 else 0) + (if (modernOwner != null) 1 else 0)

    companion object {
        private const val WX = "kntr.common.share.common.handler.wx."

        private fun wx(name: String): String = WX + name

        fun forVersion(version: Int): WeChatShareVersionProfile? {
            val owners: Pair<String?, String?> = when (version) {
                8840200 -> "ft3.a" to null
                8860400 -> "lx3.a" to null
                8870400 -> "gz3.a" to wx("k")
                8880300 -> "fz3.a" to wx("k")
                8890400, 8902100 -> "kz3.a" to wx("k")
                8910300 -> "xz3.a" to wx("k")
                8921100 -> "j04.a" to wx("k")
                8930400 -> "Cr0.a" to wx("k")
                8940300 -> "Ir0.a" to wx("k")
                8950600 -> "Rr0.a" to wx("k")
                8960400 -> "Hr0.a" to wx("k")
                8970300 -> "Ov0.a" to wx("i")
                8980200 -> "Lv0.a" to wx("i")
                8990400 -> "Mv0.a" to wx("i")
                9010300, 9011100 -> "tw0.a" to wx("i")
                9020300 -> "zw0.a" to wx("j")
                9030300 -> "Jw0.a" to wx("i")
                9040200 -> "Lx0.a" to wx("i")
                9050300 -> "oy0.a" to wx("i")
                9060300 -> "gz0.a" to wx("i")
                9070300 -> "lz0.a" to wx("i")
                9080300 -> "rz0.a" to wx("j")
                9090300 -> "Xz0.a" to wx("i")
                9100200 -> "Vz0.a" to wx("j")
                9110200 -> "Qz0.a" to wx("j")
                9110400 -> "Sz0.a" to wx("j")
                9120100 -> "sz0.a" to wx("j")
                9130300, 9130500 -> "gz0.a" to wx("k")
                9140200, 9140400 -> "qz0.a" to wx("j")
                9150100, 9150200, 9150300 -> "iA0.a" to wx("j")
                9160200, 9161100 -> "mA0.a" to wx("k")
                9170100 -> "hD0.a" to wx("k")
                9170300 -> "hD0.a" to wx("l")
                9180100, 9180200, 9180300 -> "jD0.a" to wx("k")
                // 9.19–9.22 R8 根包扁平化（MeguvizDexDash 1.2.2 16 真包验真）：
                // legacy（l()V）与 modern KNTR（b()Z）均落入无点根包名，仍经 WeChatShareCompatAccess 全量结构复验。
                9190400 -> "p5f" to "soq2"
                9200300 -> "imf" to "l713"
                9210300 -> "yhf" to "bp03"
                9220200 -> "tkf" to "yn23"
                9220300 -> "hkf" to "hq23"
                else -> return null
            }
            return WeChatShareVersionProfile(owners.first, owners.second, version <= 8960400)
        }
    }
}
