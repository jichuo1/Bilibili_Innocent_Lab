package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

/**
 * 动态页净化的纯判定层：只吃已经读好的信号，不接触 protobuf、反射和 Hook 边界。
 *
 * 关键词**按文本片段逐段匹配**，不把整条动态的各段正文拼成一个大字符串再匹配。拼接会产生
 * 跨段落的假命中（前一段结尾 + 后一段开头恰好凑出关键词），也会给每张卡片多一次字符串分配。
 */
internal object DynamicPurifyPolicy {

    /**
     * 带货、盲盒/魔力赏与「UP 主推荐」附加卡的枚举常量名（9.23.0 AdditionalType 实证）。
     *
     * 运行期优先读宿主 `AdditionalType` 上的同名 `int` 常量；单个读不到时按同序兜底。
     */
    val PROMOTION_ADDITIONAL_TYPE_FIELDS = listOf(
        "additional_type_goods_VALUE",
        "additional_type_up_rcmd_VALUE",
        "additional_type_toy_VALUE"
    )

    /** 与上面同序的兜底数值，仅在宿主常量读不出来时按项补齐。 */
    val FALLBACK_PROMOTION_ADDITIONAL_TYPES = setOf(2, 6, 16)

    /** 9.23.0 `DynamicType` 中属于广告/Banner 推广卡片的枚举常量名（绝不含普通投稿/图文/转发）。 */
    val PROMOTION_DYNAMIC_TYPE_FIELDS = listOf(
        "ad_VALUE",
        "banner_VALUE"
    )
    val FALLBACK_PROMOTION_DYNAMIC_TYPES = listOf(15, 19)

    /** 9.23.0 `Extend.getOrigDynTypeValue()` 转发原动态为广告卡片的常量名与兜底值。 */
    const val AD_DYNAMIC_TYPE_FIELD = "ad_VALUE"
    const val FALLBACK_AD_DYNAMIC_TYPE = 15

    /** 9.23.0 `DynModuleType` 中属于广告/潜伏伪装广告/Banner 模块的枚举常量名。 */
    val PROMOTION_MODULE_TYPE_FIELDS = listOf(
        "module_ad_VALUE",
        "module_banner_VALUE",
        "module_sneaking_ad_VALUE"
    )
    val FALLBACK_PROMOTION_MODULE_TYPES = listOf(14, 15, 37)

    /** 单条动态读出来的判定信号；null 一律表示"这次没读到"，不能当成"没有"。 */
    internal class Signals(
        val authorName: String? = null,
        val authorMid: Long? = null,
        val promotion: Boolean = false,
        val lockedChargeOnly: Boolean = false,
        /** 语义判定（PoC）明确给出 block；UNKNOWN/KEEP 均为 false。 */
        val semanticBlocked: Boolean = false,
        /** 逐段回调正文；返回 true 表示已命中，调用方可以立刻停。 */
        val textFragments: ((String) -> Boolean) -> Boolean = { false }
    )

    /** 安装期定型的判据集合；热路径只读它。 */
    internal data class Plan(
        val keywords: Set<String>,
        val authorRules: AuthorRuleSet,
        val removePromotion: Boolean,
        val removeLockedChargeOnly: Boolean,
        /** 语义判定（PoC，仅 debug 调试文件启用）；需要读正文但不参与关键词匹配。 */
        val semanticEnabled: Boolean = false
    ) {
        val needsText: Boolean
            get() = keywords.isNotEmpty() || semanticEnabled

        val needsAuthor: Boolean
            get() = authorRules.isNotEmpty()

        val hasAnyItemJudgement: Boolean
            get() = needsText || needsAuthor || removePromotion || removeLockedChargeOnly

        fun describe(): String = buildList {
            if (keywords.isNotEmpty()) add("keyword=${keywords.size}")
            if (authorRules.isNotEmpty()) {
                add("author=${authorRules.mids.size}uid+${authorRules.names.size}name")
            }
            if (removePromotion) add("promotion")
            if (removeLockedChargeOnly) add("charge-only")
            if (semanticEnabled) add("semantic-poc")
        }.joinToString("/")
    }

    /**
     * 读取失败一律保守放行；只有明确命中某条判据才删除。
     * 语义判定排在所有规则之后：它只会在规则之外"多删"，规则的结果不受它影响。
     */
    fun shouldRemove(signals: Signals, plan: Plan): Boolean {
        if (plan.removePromotion && signals.promotion) return true
        if (plan.removeLockedChargeOnly && signals.lockedChargeOnly) return true
        if (plan.needsAuthor && plan.authorRules.matches(signals.authorName, signals.authorMid)) {
            return true
        }
        if (plan.keywords.isNotEmpty() &&
            signals.textFragments { fragment -> RuleSetCodec.matches(plan.keywords, fragment) }
        ) {
            return true
        }
        return plan.semanticEnabled && signals.semanticBlocked
    }
}
