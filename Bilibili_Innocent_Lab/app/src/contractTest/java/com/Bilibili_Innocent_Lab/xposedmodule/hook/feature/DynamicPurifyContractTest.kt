// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.contract.KotlinSourceScanner
import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import com.Bilibili_Innocent_Lab.xposedmodule.contract.after
import com.Bilibili_Innocent_Lab.xposedmodule.contract.before
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 动态页带货/商单净化防误删源码契约：
 * - `ModuleSneakingAd` 只能做模块级 copy-on-write 剔除，严禁重新放回整条删除集合；
 * - `ModuleAdditional` 严禁按 `hasUp()`（实为 UP 主预约）或 `additional_type_toy`（实为互动小玩具）整条误删；
 * - `DynamicItem.itemType` 仅匹配明确广告类型，不误用 `banner`。
 */
class DynamicPurifyContractTest {

    @Test
    fun `policy keeps sneaking ad separate from whole-item deletion and excludes reservation and toy cards`() {
        val policy = SourceContract.read("hook/feature/DynamicPurifyPolicy.kt")

        val additionalBlock = KotlinSourceScanner.masked(
            policy.after("val PROMOTION_ADDITIONAL_TYPE_FIELDS")
                .before("val PROMOTION_DYNAMIC_TYPE_FIELDS")
        )
        assertTrue(
            policy.after("val PROMOTION_ADDITIONAL_TYPE_FIELDS")
                .before("val PROMOTION_DYNAMIC_TYPE_FIELDS")
                .contains("\"additional_type_goods_VALUE\"")
        )
        assertTrue(
            policy.after("val PROMOTION_ADDITIONAL_TYPE_FIELDS")
                .before("val PROMOTION_DYNAMIC_TYPE_FIELDS")
                .contains("\"additional_type_up_rcmd_VALUE\"")
        )
        assertFalse("additional_type_toy is UGC interactive toy, never promotion", policy.after("val PROMOTION_ADDITIONAL_TYPE_FIELDS").before("val PROMOTION_DYNAMIC_TYPE_FIELDS").contains("\"additional_type_toy_VALUE\""))
        assertFalse("up reservation must never be treated as promotion", policy.after("val PROMOTION_ADDITIONAL_TYPE_FIELDS").before("val PROMOTION_DYNAMIC_TYPE_FIELDS").contains("\"additional_type_up_reservation_VALUE\""))
        assertTrue(additionalBlock.contains("FALLBACK_PROMOTION_ADDITIONAL_TYPES"))

        val moduleRaw = policy.after("val PROMOTION_MODULE_TYPE_FIELDS")
            .before("const val SNEAKING_AD_MODULE_TYPE_FIELD")
        assertTrue(moduleRaw.contains("\"module_ad_VALUE\""))
        assertTrue(moduleRaw.contains("\"module_banner_VALUE\""))
        assertFalse("module_sneaking_ad must not trigger whole-item deletion", moduleRaw.contains("\"module_sneaking_ad_VALUE\""))
    }

    @Test
    fun `inspector never deletes whole item for sneaking ad, up reservation, or toy and installer strips sneaking slot copy-on-write`() {
        val inspector = KotlinSourceScanner.masked(SourceContract.read("hook/feature/DynamicItemProtoInspector.kt"))
        val installer = KotlinSourceScanner.masked(SourceContract.read("hook/feature/DynamicPurifyFeatureInstaller.kt"))

        val additionalCheck = inspector.after("private fun isPromotionAdditional(")
            .before("private fun hasPromotionDescriptionList(")
        assertTrue(additionalCheck.contains("members.hasGoods"))
        assertFalse("hasUp() is AdditionUP reservation, must not drop item", additionalCheck.contains("hasUp"))
        assertFalse("hasToy() is UGC interactive toy, must not drop item", additionalCheck.contains("hasToy"))

        val headerCheck = inspector.after("private fun isPromotionItemHeader(")
            .before("private fun isPromotionExtend(")
        assertTrue(headerCheck.contains("itemType == promotion.adDynamicType"))
        assertFalse(headerCheck.contains("itemType in promotion.promotedDynamicTypes"))

        val moduleCheck = inspector.after("private fun isPromotionModule(")
            .before("private fun isPromotionAdditional(")
        assertFalse("isPromotionModule must not delete whole item for sneaking ad", moduleCheck.contains("hasModuleSneakingAd"))
        assertFalse("isPromotionModule must not call isSneakingAdModule", moduleCheck.contains("isSneakingAdModule"))

        val purifyItems = installer.after("private fun purifyItems(")
            .before("private fun purifyUpList(")
        assertTrue("purifyItems must strip sneaking ad modules on retained items", purifyItems.contains("stripSneakingAdModules("))
    }
}
