// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import com.Bilibili_Innocent_Lab.xposedmodule.contract.after
import com.Bilibili_Innocent_Lab.xposedmodule.contract.before
import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookEntrySource
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 9.23.0（9230300）视频完播推荐伪装广告过滤源码契约：
 * 1. 严格零误杀普通视频：正向商业广告判据（`RelateCardType.CM` + 排斥有机 `AV`/冲突 `CardCase` +
 *    `hasCm`/`RelateCMCard` 负载或 `hasCmStock` + `ViewEndPageCard.hasRelate`），缺省/歧义 fail-open；
 * 2. 双栈渲染兜底：覆盖旧 `theseus` `UGCEndPageCMRelatedComponentsTransformer` 与 9.23 `theseus2`
 *    `AndroidEndPageSlots`，绝不触碰普通视频渲染器或整栏合并列表，且失败单位留在覆盖分母中；
 * 3. 热路径与隐私护栏：回调内零反射扫描/DEX/I/O，保留 `PlayerEndPageResponseHooks` 共用通道且不泄露异常原文。
 */
class PlayerEndPageAdContractTest {

    @Test
    fun `ad classifier enforces positive commercial evidence and organic fail-open guards`() {
        val installerSource = SourceContract.read("hook/feature/PlayerEndPageAdFeatureInstaller.kt")
        val cardTypeBlock = installerSource
            .after("class CardType internal constructor(")
            .before("class Access(")
        assertTrue("先验类型匹配防非法参数", cardTypeBlock.contains("if (value == null || !card.isInstance(value)) return false"))
        assertTrue("首选门禁必须精确命中 CM", cardTypeBlock.contains("if (getType.invoke(value) !== cm) return false"))
        assertTrue("必须校验 CardCase 冲突排斥普通视频", cardTypeBlock.contains("if (getCardCase != null && cardCaseCm != null)"))
        assertTrue("必须显式保护 hasAv 有机视频", cardTypeBlock.contains("if (hasAv != null && hasAv.invoke(value) == true && !cmPresent) return false"))
        assertTrue("完整协议必须核验正向商业载荷", cardTypeBlock.contains("if (!hasCommercialPayloadContract) return true"))
        assertTrue("CM 负载须检查正向商业信号", cardTypeBlock.contains("cmPayload.hasPositiveSignal(value)"))

        val cmPayloadBlock = installerSource
            .after("internal class CmPayload(")
            .before("class CardType internal constructor(")
        assertTrue(cmPayloadBlock.contains("hasSourceContent.invoke(cm) == true"))
        assertTrue(cmPayloadBlock.contains("(getNatureAd.invoke(cm) as? Int) == 1"))
        assertTrue(cmPayloadBlock.contains("hasLive.invoke(cm) == true"))

        val responseSource = SourceContract.read("hook/feature/PlayerEndPageAdResponse.kt")
        val cleanBlock = responseSource
            .after("fun clean(original: Any): PlayerEndPageCleanedReply? {")
            .before("companion object {")
        assertTrue("优先校验 ViewEndPageCard.hasRelate", cleanBlock.contains("if (hasRelate != null && hasRelate.invoke(item) != true) false"))
        assertTrue("必须使用 CopyOnFilter 仅在变更时复制", cleanBlock.contains("CopyOnFilter.list(source)"))
        assertTrue("无广告命中必须返回 null 不复制", cleanBlock.contains("if (filtered === source) return null"))
        assertFalse("广告响应策略不得整栏清空", cleanBlock.contains("emptyList<Any>()"))
    }

    @Test
    fun `installer covers legacy and 923 theseus2 ad slots without touching normal video renderers`() {
        val installerSource = SourceContract.read("hook/feature/PlayerEndPageAdFeatureInstaller.kt")
        val code = HookEntrySource.code(installerSource)

        assertTrue(
            "保留旧版 theseus CM 渲染器锚点",
            code.contains("com.bilibili.ship.theseus.ugc.endpage.relatedrecommand.cm.UGCEndPageCMRelatedComponentsTransformer")
        )
        assertTrue(
            "补齐 9.23 theseus2 广告槽锚点",
            code.contains("com.bilibili.ship.theseus2.ugc.endpage.relatedrecommand.AndroidEndPageSlots")
        )
        assertFalse("严禁触碰旧版普通视频渲染器", code.contains("UGCEndPageRelatedComponentsTransformer"))
        assertFalse("严禁触碰整栏合并列表", code.contains("merged-list"))
        assertFalse("严禁硬编码混淆字段名访问 theseus2 RelateCard", code.contains("getDeclaredField(\"a\")"))

        val locatorBlock = installerSource
            .after("internal fun theseus2CardType(")
            .before("private fun uniquePredicate(")
        assertTrue("theseus2 字段歧义必须 fail-closed", locatorBlock.contains("if (typeFields.size > 1) return null"))
        assertTrue("按嵌套抽象 oneof 结构识别载荷", locatorBlock.contains("it.type.declaringClass == card"))
        assertTrue("按 KAny 结构识别 cmStock 载荷", locatorBlock.contains("it.type.name == KOTLIN_ANY"))

        val installBlock = installerSource
            .after("override fun install(environment: HookEnvironment): FeatureInstallResult {")
            .before("private fun installPredicateGate(")
        assertTrue("theseus2 槽失败必须留在分母中", installBlock.contains("val theseus2Expected = if (theseus2Present) 1 else 0"))
        assertTrue("保持共用响应装配入口", installBlock.contains("PlayerEndPageAdResponse.install("))
        assertTrue(installBlock.contains("complete = installedCount == expected"))
    }

    @Test
    fun `renderer callbacks keep hot path free of reflection scans and leak-free diagnostics`() {
        val installerSource = SourceContract.read("hook/feature/PlayerEndPageAdFeatureInstaller.kt")
        val gateBlock = installerSource
            .after("private fun installPredicateGate(")
            .before("companion object {")
        assertTrue("渲染回调显式只读参数访问", gateBlock.contains("after(ParameterAccess.READ_ARGS_VIEW)"))
        assertTrue("仅在原方法返回 true 时介入", gateBlock.contains("if (!hasThrowable && result == true)"))
        assertTrue("异常 fail-open 并记录 ERROR", gateBlock.contains("FeatureRuntimeStage.ERROR"))
        for (forbidden in HOT_PATH_FORBIDDEN_OPS) {
            assertFalse("渲染热路径不得包含 $forbidden", gateBlock.contains(forbidden))
        }

        val responseHooks = SourceContract.read("hook/feature/PlayerEndPageResponseHooks.kt")
        val errorBlock = responseHooks
            .after("return runCatching { cleanReply?.invoke(original) }.onFailure {")
            .before("fun applied(")
        assertFalse("错误日志不得输出原始异常文本", errorBlock.contains("\$it") || errorBlock.contains("\$error"))
    }

    private companion object {
        val HOT_PATH_FORBIDDEN_OPS = listOf(
            "classOrNull", "declaredFields", "declaredMethods", "DexKit", "DexMeguviz", "DexAssist", "DexRefHookBridge"
        )
    }
}
