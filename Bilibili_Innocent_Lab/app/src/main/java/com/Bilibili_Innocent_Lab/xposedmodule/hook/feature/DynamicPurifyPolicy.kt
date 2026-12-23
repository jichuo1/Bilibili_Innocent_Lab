// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

/**
 * 动态页净化的纯判定层：只吃已经读好的信号，不接触 protobuf、反射和 Hook 边界。
 *
 * 关键词**按文本片段逐段匹配**，不把整条动态的各段正文拼成一个大字符串再匹配。拼接会产生
 * 跨段落的假命中（前一段结尾 + 后一段开头恰好凑出关键词），也会给每张卡片多一次字符串分配。
 */
internal object DynamicPurifyPolicy {

    /**
     * 带货商品卡与「UP 主推荐」附加卡的枚举常量名（8.84–9.24 跨代矩阵实证）。
     *
     * 严禁包含 `additional_type_up_reservation`（8，对应 `hasUp()` / `AdditionUP`，UP 主预约）
     * 与 `additional_type_toy`（16，对应 `AdditionToy` / `ContentToyCard`，UP 主互动小玩具），
     * 避免误杀正常动态。运行期优先读宿主 `AdditionalType` 上的同名 `int` 常量；单个读不到时按同序兜底。
     */
    val PROMOTION_ADDITIONAL_TYPE_FIELDS = listOf(
        "additional_type_goods_VALUE",
        "additional_type_up_rcmd_VALUE"
    )

    /** 与上面同序的兜底数值，仅在宿主常量读不出来时按项补齐。 */
    val FALLBACK_PROMOTION_ADDITIONAL_TYPES = setOf(2, 6)

    /** `DynamicType` 中属于独立广告/Banner 推荐卡片的枚举常量名（仅用于 `cardTypeValue`，不含普通投稿/图文/转发）。 */
    val PROMOTION_DYNAMIC_TYPE_FIELDS = listOf(
        "ad_VALUE",
        "banner_VALUE"
    )
    val FALLBACK_PROMOTION_DYNAMIC_TYPES = listOf(15, 19)

    /** `DynamicType.ad` 常量名与兜底值：用于 `itemTypeValue` 与 `Extend.getOrigDynTypeValue()` 转发广告原卡。 */
    const val AD_DYNAMIC_TYPE_FIELD = "ad_VALUE"
    const val FALLBACK_AD_DYNAMIC_TYPE = 15

    /**
     * `DynModuleType` 中可整条移除的独立广告/Banner 推荐模块常量名。
     *
     * `module_sneaking_ad`（37）会挂在正常 UP 动态中作为潜伏广告挂载槽，绝不能触发整条删除，
     * 只能走 [SNEAKING_AD_MODULE_TYPE_FIELD] 对保留条目做模块级 copy-on-write 剔除。
     */
    val PROMOTION_MODULE_TYPE_FIELDS = listOf(
        "module_ad_VALUE",
        "module_banner_VALUE"
    )
    val FALLBACK_PROMOTION_MODULE_TYPES = listOf(14, 15)

    /** 潜伏广告槽模块类型（`ModuleSneakingAd`）：仅剥离该模块，保留宿主正常动态本体。 */
    const val SNEAKING_AD_MODULE_TYPE_FIELD = "module_sneaking_ad_VALUE"
    const val FALLBACK_SNEAKING_AD_MODULE_TYPE = 37

    /** `DescType` 中属于正文内联带货/淘宝商品蓝链的枚举常量名（不含普通网页链接 `desc_type_web=13`）。 */
    val PROMOTION_DESC_TYPE_FIELDS = listOf(
        "desc_type_goods_VALUE",
        "desc_type_taobao_VALUE"
    )
    val FALLBACK_PROMOTION_DESC_TYPES = listOf(6, 14)

    /**
     * `LinkNodeType` 中属于图文（Opus）带货商品卡片与内联带货蓝链的枚举常量名
     * （刻意排除演出票务 `MEMBER_TICKET=31`、普通外链 `URL=16`、预约 `RESERVE=2` 与互动玩具 `TOY`）。
     */
    val PROMOTION_LINK_NODE_TYPE_FIELDS = listOf(
        "GOODS_VALUE",
        "MEMBER_GOODS_VALUE",
        "OPENMALL_UP_ITEMS_VALUE",
        "ARTICLE_GOODS_VALUE"
    )
    val FALLBACK_PROMOTION_LINK_NODE_TYPES = listOf(7, 26, 27, 35)

    /** `MdlDynDrawTagType` 中图片内嵌带货小黄车商品标签（不含普通文字/用户/话题/地点标签）。 */
    const val GOODS_DRAW_TAG_TYPE_FIELD = "mdl_draw_tag_goods_VALUE"
    const val FALLBACK_GOODS_DRAW_TAG_TYPE = 2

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
