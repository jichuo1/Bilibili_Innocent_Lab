// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isSubclassOf
import java.lang.reflect.Method

/**
 * 动态条目（`DynamicItem`）协议结构解析、商单/带货识别、潜伏广告槽剥离与正文/作者提取。
 *
 * 与 [DynamicPurifyFeatureInstaller] 分离职责：本文件只处理单条 `DynamicItem` 的成员解析与纯读/单卡写回，
 * 不涉及 Hook 注册、通道桥接或响应级容器改写。所有 `Class`/`Method` 均在安装期预解析，运行期零强缓存、
 * 零磁盘/网络/IPC，任何单字段缺失在旧版或变体宿主上按能力优雅降级。
 */
internal object DynamicItemProtoInspector {

    private const val MAX_FORWARD_DEPTH = 1
    private const val MAX_SEMANTIC_PARAGRAPH_CHARS = 900
    private const val MAX_SEMANTIC_TOTAL_CHARS = 1400

    private const val DYNAMIC_PACKAGE = "com.bapis.bilibili.app.dynamic.v2"
    private const val DYNAMIC_ITEM_CLASS = "$DYNAMIC_PACKAGE.DynamicItem"
    private const val MODULE_CLASS = "$DYNAMIC_PACKAGE.Module"
    private const val DESCRIPTION_CLASS = "$DYNAMIC_PACKAGE.Description"
    private const val DESC_TYPE_CLASS = "$DYNAMIC_PACKAGE.DescType"
    private const val ADDITIONAL_TYPE_CLASS = "$DYNAMIC_PACKAGE.AdditionalType"
    private const val DYNAMIC_TYPE_CLASS = "$DYNAMIC_PACKAGE.DynamicType"
    private const val DYN_MODULE_TYPE_CLASS = "$DYNAMIC_PACKAGE.DynModuleType"
    private const val LINK_NODE_TYPE_CLASS = "$DYNAMIC_PACKAGE.LinkNodeType"
    private const val PARAGRAPH_CLASS = "$DYNAMIC_PACKAGE.Paragraph"
    private const val TEXT_NODE_CLASS = "$DYNAMIC_PACKAGE.TextNode"
    private const val MDL_DYN_DRAW_ITEM_CLASS = "$DYNAMIC_PACKAGE.MdlDynDrawItem"
    private const val MDL_DYN_DRAW_TAG_CLASS = "$DYNAMIC_PACKAGE.MdlDynDrawTag"
    private const val MDL_DYN_DRAW_TAG_TYPE_CLASS = "$DYNAMIC_PACKAGE.MdlDynDrawTagType"
    private const val GOODS_ITEM_CLASS = "$DYNAMIC_PACKAGE.GoodsItem"

    internal class Members(
        val extendGetter: Method?,
        val modulesGetter: Method?,
        val itemBuilder: ProtobufBuilderPlan?,
        val clearItemModules: Method?,
        val addAllItemModules: Method?,
        val defaultItem: Any?,
        val opus: OpusMembers?,
        val dynamicModule: DynamicModuleMembers?,
        val additional: AdditionalMembers?,
        val drawTag: DrawTagMembers?,
        val text: TextMembers?,
        val author: AuthorMembers?,
        val promotion: PromotionMembers?,
        val chargeOnly: ChargeOnlyMembers?,
        val dynIdStrGetter: Method?,
        val cardTypeGetter: Method?
    ) {
        val hasTextSource: Boolean get() = text != null
        val hasAuthorSource: Boolean
            get() = author != null &&
                ((extendGetter != null && (author.origName != null || author.uid != null)) ||
                    (modulesGetter != null && author.hasModuleAuthorFallback))
    }

    internal class OpusMembers(
        val hasModuleParagraph: Method?,
        val moduleParagraphGetter: Method?,
        val hasParagraph: Method?,
        val paragraphGetter: Method?,
        val hasModuleOpusSummary: Method?,
        val moduleOpusSummaryGetter: Method?,
        val hasOpusSummaryTitle: Method?,
        val opusSummaryTitleGetter: Method?,
        val hasOpusSummaryBody: Method?,
        val opusSummaryBodyGetter: Method?,
        val opusSummaryListGetter: Method?,
        val opusSummaryCoversGetter: Method?,
        val hasParagraphLinkCard: Method?,
        val paragraphLinkCardGetter: Method?,
        val hasCardAdditional: Method?,
        val cardAdditionalGetter: Method?,
        val cardBizTypeValue: Method?,
        val hasParagraphText: Method?,
        val paragraphTextGetter: Method?,
        val textParagraphNodesList: Method?,
        val hasNodeWord: Method?,
        val nodeWordGetter: Method?,
        val wordWordsGetter: Method?,
        val hasNodeLink: Method?,
        val nodeLinkGetter: Method?,
        val hasLinkShowText: Method?,
        val linkShowTextGetter: Method?,
        val nodeRawTextGetter: Method?,
        val linkHasGoodsItem: Method?,
        val linkTypeEnumValue: Method?,
        val hasLinkPics: Method?,
        val linkPicsGetter: Method?,
        val hasParagraphPic: Method?,
        val paragraphPicGetter: Method?,
        val hasPicParagraphPics: Method?,
        val picParagraphPicsGetter: Method?,
        val promotedLinkNodeTypes: Set<Int>
    ) {
        val hasTextCapability: Boolean
            get() = textParagraphNodesList != null && (wordWordsGetter != null || nodeRawTextGetter != null)

        fun hasPromotionCapability(additional: AdditionalMembers?, drawTag: DrawTagMembers?): Boolean =
            (hasParagraphLinkCard != null && paragraphLinkCardGetter != null &&
                (cardBizTypeValue != null || (cardAdditionalGetter != null && additional?.hasPromotionPredicate == true))) ||
                (hasParagraphText != null && paragraphTextGetter != null && textParagraphNodesList != null &&
                    hasNodeLink != null && nodeLinkGetter != null &&
                    (linkHasGoodsItem != null || linkTypeEnumValue != null || (linkPicsGetter != null && drawTag != null))) ||
                (hasParagraphPic != null && paragraphPicGetter != null && picParagraphPicsGetter != null && drawTag != null) ||
                (opusSummaryCoversGetter != null && drawTag != null)
    }

    internal class DynamicModuleMembers(
        val hasModuleDynamic: Method,
        val moduleDynamicGetter: Method,
        val hasDynDraw: Method?,
        val dynDrawGetter: Method?,
        val hasDynForward: Method?,
        val dynForwardGetter: Method?,
        val hasForwardItem: Method?,
        val forwardItemGetter: Method?,
        val hasDynArchive: Method?,
        val dynArchiveGetter: Method?,
        val archiveTitle: Method?,
        val hasDynArticle: Method?,
        val dynArticleGetter: Method?,
        val articleTitle: Method?,
        val articleDesc: Method?,
        val hasDynCommon: Method?,
        val dynCommonGetter: Method?,
        val commonTitle: Method?,
        val commonDesc: Method?,
        val commonLabel: Method?,
        val hasDynApplet: Method?,
        val dynAppletGetter: Method?,
        val appletTitle: Method?,
        val appletSubTitle: Method?,
        val appletLabel: Method?
    ) {
        val hasTextCapability: Boolean
            get() = archiveTitle != null || articleTitle != null || articleDesc != null ||
                commonTitle != null || commonDesc != null || commonLabel != null ||
                appletTitle != null || appletSubTitle != null || appletLabel != null ||
                (hasDynForward != null && dynForwardGetter != null && forwardItemGetter != null)

        fun hasPromotionCapability(drawTag: DrawTagMembers?): Boolean =
            (hasDynDraw != null && dynDrawGetter != null && drawTag != null) ||
                (hasDynForward != null && dynForwardGetter != null && forwardItemGetter != null)
    }

    internal class AdditionalMembers(
        val hasModuleAdditional: Method?,
        val moduleAdditionalGetter: Method?,
        val typeValue: Method?,
        val hasGoods: Method?,
        val goodsGetter: Method?,
        val goodsRcmdDesc: Method?,
        val goodsItemsList: Method?,
        val goodsItemTitle: Method?,
        val hasCommon: Method?,
        val commonGetter: Method?,
        val commonHeadText: Method?,
        val commonTitle: Method?,
        val commonDesc1: Method?,
        val commonBadge: Method?,
        val hasUp: Method?,
        val upGetter: Method?,
        val upTitle: Method?,
        val upBadgeText: Method?,
        val promotedTypes: Set<Int>
    ) {
        val hasPromotionPredicate: Boolean
            get() = typeValue != null || hasGoods != null

        val hasTextCapability: Boolean
            get() = goodsRcmdDesc != null || goodsItemTitle != null ||
                commonHeadText != null || commonTitle != null || commonDesc1 != null || commonBadge != null ||
                upTitle != null || upBadgeText != null
    }

    internal class DrawTagMembers(
        val drawItemsList: Method?,
        val drawItemTagsList: Method,
        val drawTagTypeValue: Method,
        val goodsTagType: Int
    )

    internal class TextMembers(
        val hasModuleDesc: Method?,
        val moduleDescGetter: Method?,
        val moduleDescText: Method?,
        val hasModuleTitle: Method?,
        val moduleTitleGetter: Method?,
        val moduleTitleText: Method?,
        val origDescList: Method?,
        val descList: Method?,
        val descOrigText: Method?,
        val hasOpusText: Boolean,
        val hasDynamicCardText: Boolean,
        val hasAdditionalText: Boolean
    )

    internal class AuthorMembers(
        val origName: Method?,
        val uid: Method?,
        val hasModuleAuthor: Method?,
        val moduleAuthorGetter: Method?,
        val moduleAuthorMid: Method?,
        val hasAuthorUser: Method?,
        val authorUserGetter: Method?,
        val authorUserName: Method?,
        val authorUserMid: Method?
    ) {
        val hasModuleAuthorFallback: Boolean
            get() = moduleAuthorGetter != null &&
                (moduleAuthorMid != null || (authorUserGetter != null && (authorUserName != null || authorUserMid != null)))
        val hasNameSource: Boolean
            get() = origName != null || (moduleAuthorGetter != null && authorUserGetter != null && authorUserName != null)
        val hasMidSource: Boolean
            get() = uid != null || (moduleAuthorGetter != null && (moduleAuthorMid != null || (authorUserGetter != null && authorUserMid != null)))
    }

    internal class PromotionMembers(
        val cardTypeValue: Method?,
        val itemTypeValue: Method?,
        val origDynTypeValue: Method?,
        val promotedDynamicTypes: Set<Int>,
        val adDynamicType: Int,
        val moduleTypeValue: Method?,
        val promotedModuleTypes: Set<Int>,
        val sneakingAdModuleType: Int,
        val hasModuleAd: Method?,
        val hasModuleSneakingAd: Method?,
        val hasModuleBanner: Method?,
        val hasModuleRecommend: Method?,
        val moduleRecommendGetter: Method?,
        val recommendAdCount: Method?,
        val hasModuleDesc: Method?,
        val moduleDescGetter: Method?,
        val moduleDescList: Method?,
        val extendDescList: Method?,
        val extendOrigDescList: Method?,
        val descHasGoods: Method?,
        val descTypeValue: Method?,
        val promotedDescTypes: Set<Int>,
        val hasAdditionalSource: Boolean,
        val hasOpusPromotion: Boolean,
        val hasDynamicModulePromotion: Boolean,
        val hasExtendChecks: Boolean,
        val hasModuleChecks: Boolean
    )

    internal class ChargeOnlyMembers(
        val hasProperty: Method,
        val propertyGetter: Method,
        val hasPrivilege: Method
    )

    // ---- 安装期成员解析 ----------------------------------------------------

    fun resolve(loader: ClassLoader, includePluginMeta: Boolean): Members? {
        val itemClass = KavaMemberLookup.classOrNull(loader, DYNAMIC_ITEM_CLASS) ?: return null
        val extendGetter = objectGetter(itemClass, "getExtend")
        val modulesGetter = listGetter(itemClass, "getModulesList")
        val itemBuilder = ProtobufBuilderPlan.resolve(itemClass)
        val clearItemModules = itemBuilder?.method("clearModules")
        val addAllItemModules = itemBuilder?.method("addAllModules", classOf<Iterable<*>>())
        val defaultItem = defaultInstance(itemClass)
        val moduleClass = KavaMemberLookup.classOrNull(loader, MODULE_CLASS)
        val descriptionClass = KavaMemberLookup.classOrNull(loader, DESCRIPTION_CLASS)

        val hasModuleDesc = moduleClass?.let { booleanNoArg(it, "hasModuleDesc") }
        val moduleDescGetter = moduleClass?.let { objectGetter(it, "getModuleDesc") }
        val moduleDescClass = moduleDescGetter?.returnType
        val moduleDescText = moduleDescClass?.let { stringNoArg(it, "getText") }
        val moduleDescList = moduleDescClass?.let { listGetter(it, "getDescList") }
        val origDescList = extendGetter?.returnType?.let { listGetter(it, "getOrigDescList") }
        val descList = extendGetter?.returnType?.let { listGetter(it, "getDescList") }

        val opus = resolveOpus(loader, moduleClass, modulesGetter)
        val dynamicModule = resolveDynamicModule(moduleClass, modulesGetter)
        val additional = resolveAdditional(loader, moduleClass, opus?.cardAdditionalGetter?.returnType, modulesGetter)
        val drawTag = resolveDrawTag(
            loader = loader,
            drawClass = dynamicModule?.dynDrawGetter?.returnType
                ?: opus?.picParagraphPicsGetter?.returnType
                ?: opus?.linkPicsGetter?.returnType,
            opusSummaryClass = opus?.moduleOpusSummaryGetter?.returnType
        )

        val text = resolveText(
            moduleClass = moduleClass,
            descriptionClass = descriptionClass,
            modulesGetter = modulesGetter,
            hasModuleDesc = hasModuleDesc,
            moduleDescGetter = moduleDescGetter,
            moduleDescText = moduleDescText,
            origDescList = origDescList,
            descList = descList,
            opus = opus,
            dynamicModule = dynamicModule,
            additional = additional
        )

        val author = resolveAuthor(moduleClass, extendGetter, modulesGetter)

        val promotion = resolvePromotion(
            loader = loader,
            itemClass = itemClass,
            moduleClass = moduleClass,
            descriptionClass = descriptionClass,
            extendGetter = extendGetter,
            modulesGetter = modulesGetter,
            hasModuleDesc = hasModuleDesc,
            moduleDescGetter = moduleDescGetter,
            moduleDescList = moduleDescList,
            descList = descList,
            origDescList = origDescList,
            additional = additional,
            opus = opus,
            dynamicModule = dynamicModule,
            drawTag = drawTag
        )

        val chargeOnly = extendGetter?.returnType?.let { extendClass ->
            val hasProperty = booleanNoArg(extendClass, "hasOnlyFansProperty")
            val propertyGetter = objectGetter(extendClass, "getOnlyFansProperty")
            val hasPrivilege = propertyGetter?.returnType?.let { booleanNoArg(it, "getHasPrivilege") }
            if (hasProperty == null || propertyGetter == null || hasPrivilege == null) {
                null
            } else {
                ChargeOnlyMembers(hasProperty, propertyGetter, hasPrivilege)
            }
        }

        val dynIdStrGetter = if (includePluginMeta) extendGetter?.returnType?.let { stringNoArg(it, "getDynIdStr") } else null
        val cardTypeGetter = if (includePluginMeta) {
            objectGetter(itemClass, "getCardType") ?: intNoArg(itemClass, "getCardTypeValue")
        } else null

        val canEditModules = itemBuilder != null && clearItemModules != null && addAllItemModules != null
        return Members(
            extendGetter = extendGetter,
            modulesGetter = modulesGetter,
            itemBuilder = itemBuilder.takeIf { canEditModules },
            clearItemModules = clearItemModules.takeIf { canEditModules },
            addAllItemModules = addAllItemModules.takeIf { canEditModules },
            defaultItem = defaultItem,
            opus = opus,
            dynamicModule = dynamicModule,
            additional = additional,
            drawTag = drawTag,
            text = text,
            author = author,
            promotion = promotion,
            chargeOnly = chargeOnly,
            dynIdStrGetter = dynIdStrGetter,
            cardTypeGetter = cardTypeGetter
        )
    }

    private fun resolveOpus(
        loader: ClassLoader,
        moduleClass: Class<*>?,
        modulesGetter: Method?
    ): OpusMembers? {
        if (modulesGetter == null || moduleClass == null) return null
        val hasModuleParagraph = booleanNoArg(moduleClass, "hasModuleParagraph")
        val moduleParagraphGetter = objectGetter(moduleClass, "getModuleParagraph")
        val moduleParagraphClass = moduleParagraphGetter?.returnType
        val hasParagraph = moduleParagraphClass?.let { booleanNoArg(it, "hasParagraph") }
        val paragraphGetter = moduleParagraphClass?.let { objectGetter(it, "getParagraph") }

        val hasModuleOpusSummary = booleanNoArg(moduleClass, "hasModuleOpusSummary")
        val moduleOpusSummaryGetter = objectGetter(moduleClass, "getModuleOpusSummary")
        val opusSummaryClass = moduleOpusSummaryGetter?.returnType
        val hasOpusSummaryTitle = opusSummaryClass?.let { booleanNoArg(it, "hasTitle") }
        val opusSummaryTitleGetter = opusSummaryClass?.let { objectGetter(it, "getTitle") }
        val hasOpusSummaryBody = opusSummaryClass?.let { booleanNoArg(it, "hasSummary") }
        val opusSummaryBodyGetter = opusSummaryClass?.let { objectGetter(it, "getSummary") }
        val opusSummaryListGetter = opusSummaryClass?.let { listGetter(it, "getSummariesList") }
        val opusSummaryCoversGetter = opusSummaryClass?.let { listGetter(it, "getCoversList") }

        val hasParagraphCarrier = hasModuleParagraph != null && moduleParagraphGetter != null && paragraphGetter != null
        val hasSummaryCarrier = hasModuleOpusSummary != null && moduleOpusSummaryGetter != null
        if (!hasParagraphCarrier && !hasSummaryCarrier) return null

        val paragraphClass = paragraphGetter?.returnType
            ?: opusSummaryTitleGetter?.returnType
            ?: opusSummaryBodyGetter?.returnType
            ?: opusSummaryClass?.let { KavaMemberLookup.methodOrNull(it, "getSummaries", classOf<Int>())?.returnType }
            ?: KavaMemberLookup.classOrNull(loader, PARAGRAPH_CLASS)
        val hasParagraphLinkCard = paragraphClass?.let { booleanNoArg(it, "hasLinkCard") }
        val paragraphLinkCardGetter = paragraphClass?.let { objectGetter(it, "getLinkCard") }
        val cardParagraphClass = paragraphLinkCardGetter?.returnType
        val hasCardAdditional = cardParagraphClass?.let { booleanNoArg(it, "hasAdditionalCard") }
        val cardAdditionalGetter = cardParagraphClass?.let { objectGetter(it, "getAdditionalCard") }
        val cardBizTypeValue = cardParagraphClass?.let { intNoArg(it, "getBizTypeValue") }

        val hasParagraphText = paragraphClass?.let { booleanNoArg(it, "hasText") }
        val paragraphTextGetter = paragraphClass?.let { objectGetter(it, "getText") }
        val textParagraphNodesList = paragraphTextGetter?.returnType?.let { listGetter(it, "getNodesList") }
        val textNodeClass = paragraphTextGetter?.returnType?.let {
            KavaMemberLookup.methodOrNull(it, "getNodes", classOf<Int>())?.returnType
        } ?: KavaMemberLookup.classOrNull(loader, TEXT_NODE_CLASS)
        val hasNodeWord = textNodeClass?.let { booleanNoArg(it, "hasWord") }
        val nodeWordGetter = textNodeClass?.let { objectGetter(it, "getWord") }
        val hasNodeLink = textNodeClass?.let { booleanNoArg(it, "hasLink") }
        val nodeLinkGetter = textNodeClass?.let { objectGetter(it, "getLink") }
        val nodeRawTextGetter = textNodeClass?.let { stringNoArg(it, "getRawText") }
        val linkNodeClass = nodeLinkGetter?.returnType
        val hasLinkShowText = linkNodeClass?.let { booleanNoArg(it, "hasShowText") }
        val linkShowTextGetter = linkNodeClass?.let { objectGetter(it, "getShowText") }
        val wordNodeClass = nodeWordGetter?.returnType ?: linkShowTextGetter?.returnType
        val wordWordsGetter = wordNodeClass?.let { stringNoArg(it, "getWords") }
        val linkHasGoodsItem = linkNodeClass?.let { booleanNoArg(it, "hasGoodsItem") }
        val linkTypeEnumValue = linkNodeClass?.let { intNoArg(it, "getLinkTypeEnumValue") }
        val hasLinkPics = linkNodeClass?.let { booleanNoArg(it, "hasLinkPics") }
        val linkPicsGetter = linkNodeClass?.let { objectGetter(it, "getLinkPics") }

        val hasParagraphPic = paragraphClass?.let { booleanNoArg(it, "hasPic") }
        val paragraphPicGetter = paragraphClass?.let { objectGetter(it, "getPic") }
        val picParagraphClass = paragraphPicGetter?.returnType
        val hasPicParagraphPics = picParagraphClass?.let { booleanNoArg(it, "hasPics") }
        val picParagraphPicsGetter = picParagraphClass?.let { objectGetter(it, "getPics") }

        val members = OpusMembers(
            hasModuleParagraph = hasModuleParagraph.takeIf { hasParagraphCarrier },
            moduleParagraphGetter = moduleParagraphGetter.takeIf { hasParagraphCarrier },
            hasParagraph = hasParagraph.takeIf { hasParagraphCarrier },
            paragraphGetter = paragraphGetter.takeIf { hasParagraphCarrier },
            hasModuleOpusSummary = hasModuleOpusSummary.takeIf { hasSummaryCarrier },
            moduleOpusSummaryGetter = moduleOpusSummaryGetter.takeIf { hasSummaryCarrier },
            hasOpusSummaryTitle = hasOpusSummaryTitle.takeIf { hasSummaryCarrier },
            opusSummaryTitleGetter = opusSummaryTitleGetter.takeIf { hasSummaryCarrier },
            hasOpusSummaryBody = hasOpusSummaryBody.takeIf { hasSummaryCarrier },
            opusSummaryBodyGetter = opusSummaryBodyGetter.takeIf { hasSummaryCarrier },
            opusSummaryListGetter = opusSummaryListGetter.takeIf { hasSummaryCarrier },
            opusSummaryCoversGetter = opusSummaryCoversGetter.takeIf { hasSummaryCarrier },
            hasParagraphLinkCard = hasParagraphLinkCard,
            paragraphLinkCardGetter = paragraphLinkCardGetter,
            hasCardAdditional = hasCardAdditional,
            cardAdditionalGetter = cardAdditionalGetter,
            cardBizTypeValue = cardBizTypeValue,
            hasParagraphText = hasParagraphText,
            paragraphTextGetter = paragraphTextGetter,
            textParagraphNodesList = textParagraphNodesList,
            hasNodeWord = hasNodeWord,
            nodeWordGetter = nodeWordGetter,
            wordWordsGetter = wordWordsGetter,
            hasNodeLink = hasNodeLink,
            nodeLinkGetter = nodeLinkGetter,
            hasLinkShowText = hasLinkShowText,
            linkShowTextGetter = linkShowTextGetter,
            nodeRawTextGetter = nodeRawTextGetter,
            linkHasGoodsItem = linkHasGoodsItem,
            linkTypeEnumValue = linkTypeEnumValue,
            hasLinkPics = hasLinkPics,
            linkPicsGetter = linkPicsGetter,
            hasParagraphPic = hasParagraphPic,
            paragraphPicGetter = paragraphPicGetter,
            hasPicParagraphPics = hasPicParagraphPics,
            picParagraphPicsGetter = picParagraphPicsGetter,
            promotedLinkNodeTypes = resolveIntConstants(
                loader,
                LINK_NODE_TYPE_CLASS,
                DynamicPurifyPolicy.PROMOTION_LINK_NODE_TYPE_FIELDS,
                DynamicPurifyPolicy.FALLBACK_PROMOTION_LINK_NODE_TYPES
            )
        )
        return members.takeIf { it.hasTextCapability || it.hasPromotionCapability(additional = null, drawTag = null) || it.cardAdditionalGetter != null || it.picParagraphPicsGetter != null || it.linkPicsGetter != null || it.opusSummaryCoversGetter != null }
    }

    private fun resolveDynamicModule(
        moduleClass: Class<*>?,
        modulesGetter: Method?
    ): DynamicModuleMembers? {
        if (modulesGetter == null || moduleClass == null) return null
        val hasModuleDynamic = booleanNoArg(moduleClass, "hasModuleDynamic") ?: return null
        val moduleDynamicGetter = objectGetter(moduleClass, "getModuleDynamic") ?: return null
        val dynClass = moduleDynamicGetter.returnType
        val hasDynDraw = booleanNoArg(dynClass, "hasDynDraw")
        val dynDrawGetter = objectGetter(dynClass, "getDynDraw")
        val hasDynForward = booleanNoArg(dynClass, "hasDynForward")
        val dynForwardGetter = objectGetter(dynClass, "getDynForward")
        val forwardClass = dynForwardGetter?.returnType
        val hasForwardItem = forwardClass?.let { booleanNoArg(it, "hasItem") }
        val forwardItemGetter = forwardClass?.let { objectGetter(it, "getItem") }

        val hasDynArchive = booleanNoArg(dynClass, "hasDynArchive")
        val dynArchiveGetter = objectGetter(dynClass, "getDynArchive")
        val archiveTitle = dynArchiveGetter?.returnType?.let { stringNoArg(it, "getTitle") }
        val hasDynArticle = booleanNoArg(dynClass, "hasDynArticle")
        val dynArticleGetter = objectGetter(dynClass, "getDynArticle")
        val articleTitle = dynArticleGetter?.returnType?.let { stringNoArg(it, "getTitle") }
        val articleDesc = dynArticleGetter?.returnType?.let { stringNoArg(it, "getDesc") }
        val hasDynCommon = booleanNoArg(dynClass, "hasDynCommon")
        val dynCommonGetter = objectGetter(dynClass, "getDynCommon")
        val commonTitle = dynCommonGetter?.returnType?.let { stringNoArg(it, "getTitle") }
        val commonDesc = dynCommonGetter?.returnType?.let { stringNoArg(it, "getDesc") }
        val commonLabel = dynCommonGetter?.returnType?.let { stringNoArg(it, "getLabel") }
        val hasDynApplet = booleanNoArg(dynClass, "hasDynApplet")
        val dynAppletGetter = objectGetter(dynClass, "getDynApplet")
        val appletTitle = dynAppletGetter?.returnType?.let { stringNoArg(it, "getTitle") }
        val appletSubTitle = dynAppletGetter?.returnType?.let { stringNoArg(it, "getSubTitle") }
        val appletLabel = dynAppletGetter?.returnType?.let { stringNoArg(it, "getLabel") }

        return DynamicModuleMembers(
            hasModuleDynamic = hasModuleDynamic,
            moduleDynamicGetter = moduleDynamicGetter,
            hasDynDraw = hasDynDraw,
            dynDrawGetter = dynDrawGetter,
            hasDynForward = hasDynForward,
            dynForwardGetter = dynForwardGetter,
            hasForwardItem = hasForwardItem,
            forwardItemGetter = forwardItemGetter,
            hasDynArchive = hasDynArchive,
            dynArchiveGetter = dynArchiveGetter,
            archiveTitle = archiveTitle,
            hasDynArticle = hasDynArticle,
            dynArticleGetter = dynArticleGetter,
            articleTitle = articleTitle,
            articleDesc = articleDesc,
            hasDynCommon = hasDynCommon,
            dynCommonGetter = dynCommonGetter,
            commonTitle = commonTitle,
            commonDesc = commonDesc,
            commonLabel = commonLabel,
            hasDynApplet = hasDynApplet,
            dynAppletGetter = dynAppletGetter,
            appletTitle = appletTitle,
            appletSubTitle = appletSubTitle,
            appletLabel = appletLabel
        )
    }

    private fun resolveAdditional(
        loader: ClassLoader,
        moduleClass: Class<*>?,
        fallbackAdditionalClass: Class<*>?,
        modulesGetter: Method?
    ): AdditionalMembers? {
        if (modulesGetter == null) return null
        val hasModuleAdditional = moduleClass?.let { booleanNoArg(it, "hasModuleAdditional") }
        val moduleAdditionalGetter = moduleClass?.let { objectGetter(it, "getModuleAdditional") }
        val additionalClass = moduleAdditionalGetter?.returnType ?: fallbackAdditionalClass ?: return null

        val typeValue = intNoArg(additionalClass, "getTypeValue")
        val hasGoods = booleanNoArg(additionalClass, "hasGoods")
        val goodsGetter = objectGetter(additionalClass, "getGoods")
        val goodsClass = goodsGetter?.returnType
        val goodsRcmdDesc = goodsClass?.let { stringNoArg(it, "getRcmdDesc") }
        val goodsItemsList = goodsClass?.let { listGetter(it, "getGoodsItemsList") }
        val goodsItemClass = goodsClass?.let {
            KavaMemberLookup.methodOrNull(it, "getGoodsItems", classOf<Int>())?.returnType
        } ?: KavaMemberLookup.classOrNull(loader, GOODS_ITEM_CLASS)
        val goodsItemTitle = goodsItemClass?.let { stringNoArg(it, "getTitle") }

        val hasCommon = booleanNoArg(additionalClass, "hasCommon")
        val commonGetter = objectGetter(additionalClass, "getCommon")
        val commonClass = commonGetter?.returnType
        val commonHeadText = commonClass?.let { stringNoArg(it, "getHeadText") }
        val commonTitle = commonClass?.let { stringNoArg(it, "getTitle") }
        val commonDesc1 = commonClass?.let { stringNoArg(it, "getDescText1") }
        val commonBadge = commonClass?.let { stringNoArg(it, "getBadge") }

        val hasUp = booleanNoArg(additionalClass, "hasUp")
        val upGetter = objectGetter(additionalClass, "getUp")
        val upClass = upGetter?.returnType
        val upTitle = upClass?.let { stringNoArg(it, "getTitle") }
        val upBadgeText = upClass?.let { stringNoArg(it, "getBadgeText") }

        val members = AdditionalMembers(
            hasModuleAdditional = hasModuleAdditional,
            moduleAdditionalGetter = moduleAdditionalGetter,
            typeValue = typeValue,
            hasGoods = hasGoods,
            goodsGetter = goodsGetter,
            goodsRcmdDesc = goodsRcmdDesc,
            goodsItemsList = goodsItemsList,
            goodsItemTitle = goodsItemTitle,
            hasCommon = hasCommon,
            commonGetter = commonGetter,
            commonHeadText = commonHeadText,
            commonTitle = commonTitle,
            commonDesc1 = commonDesc1,
            commonBadge = commonBadge,
            hasUp = hasUp,
            upGetter = upGetter,
            upTitle = upTitle,
            upBadgeText = upBadgeText,
            promotedTypes = resolveIntConstants(
                loader,
                ADDITIONAL_TYPE_CLASS,
                DynamicPurifyPolicy.PROMOTION_ADDITIONAL_TYPE_FIELDS,
                DynamicPurifyPolicy.FALLBACK_PROMOTION_ADDITIONAL_TYPES
            )
        )
        return members.takeIf { it.hasPromotionPredicate || it.hasTextCapability }
    }

    private fun resolveDrawTag(
        loader: ClassLoader,
        drawClass: Class<*>?,
        opusSummaryClass: Class<*>?
    ): DrawTagMembers? {
        val drawItemsList = drawClass?.let { listGetter(it, "getItemsList") }
        val drawItemClass = drawClass?.let { KavaMemberLookup.methodOrNull(it, "getItems", classOf<Int>())?.returnType }
            ?: opusSummaryClass?.let { KavaMemberLookup.methodOrNull(it, "getCovers", classOf<Int>())?.returnType }
            ?: KavaMemberLookup.classOrNull(loader, MDL_DYN_DRAW_ITEM_CLASS)
            ?: return null
        if (drawItemsList == null && opusSummaryClass == null) return null
        val drawItemTagsList = listGetter(drawItemClass, "getTagsList") ?: return null
        val drawTagClass = KavaMemberLookup.methodOrNull(drawItemClass, "getTags", classOf<Int>())?.returnType
            ?: KavaMemberLookup.classOrNull(loader, MDL_DYN_DRAW_TAG_CLASS)
            ?: return null
        val drawTagTypeValue = intNoArg(drawTagClass, "getTypeValue") ?: return null
        return DrawTagMembers(
            drawItemsList = drawItemsList,
            drawItemTagsList = drawItemTagsList,
            drawTagTypeValue = drawTagTypeValue,
            goodsTagType = resolveSingleIntConstant(
                loader,
                MDL_DYN_DRAW_TAG_TYPE_CLASS,
                DynamicPurifyPolicy.GOODS_DRAW_TAG_TYPE_FIELD,
                DynamicPurifyPolicy.FALLBACK_GOODS_DRAW_TAG_TYPE
            )
        )
    }

    private fun resolveText(
        moduleClass: Class<*>?,
        descriptionClass: Class<*>?,
        modulesGetter: Method?,
        hasModuleDesc: Method?,
        moduleDescGetter: Method?,
        moduleDescText: Method?,
        origDescList: Method?,
        descList: Method?,
        opus: OpusMembers?,
        dynamicModule: DynamicModuleMembers?,
        additional: AdditionalMembers?
    ): TextMembers? {
        val descOrigText = descriptionClass?.let { stringNoArg(it, "getOrigText") }
        val hasModuleTitle = moduleClass?.let { booleanNoArg(it, "hasModuleTitle") }
        val moduleTitleGetter = moduleClass?.let { objectGetter(it, "getModuleTitle") }
        val moduleTitleText = moduleTitleGetter?.returnType?.let { stringNoArg(it, "getTitle") }
        val hasModuleSource = modulesGetter != null && moduleDescGetter != null && moduleDescText != null
        val hasTitleSource = modulesGetter != null && hasModuleTitle != null && moduleTitleGetter != null && moduleTitleText != null
        val hasExtendSource = descOrigText != null && (origDescList != null || descList != null)
        val hasOpusText = opus?.hasTextCapability == true
        val hasDynamicCardText = dynamicModule?.hasTextCapability == true
        val hasAdditionalText = additional?.hasTextCapability == true
        if (!hasModuleSource && !hasTitleSource && !hasExtendSource && !hasOpusText && !hasDynamicCardText && !hasAdditionalText) {
            return null
        }
        return TextMembers(
            hasModuleDesc = hasModuleDesc,
            moduleDescGetter = moduleDescGetter?.takeIf { hasModuleSource },
            moduleDescText = moduleDescText?.takeIf { hasModuleSource },
            hasModuleTitle = hasModuleTitle?.takeIf { hasTitleSource },
            moduleTitleGetter = moduleTitleGetter?.takeIf { hasTitleSource },
            moduleTitleText = moduleTitleText?.takeIf { hasTitleSource },
            origDescList = origDescList?.takeIf { hasExtendSource },
            descList = descList?.takeIf { hasExtendSource },
            descOrigText = descOrigText?.takeIf { hasExtendSource },
            hasOpusText = hasOpusText,
            hasDynamicCardText = hasDynamicCardText,
            hasAdditionalText = hasAdditionalText
        )
    }

    private fun resolveAuthor(
        moduleClass: Class<*>?,
        extendGetter: Method?,
        modulesGetter: Method?
    ): AuthorMembers? {
        val origName = extendGetter?.returnType?.let { stringNoArg(it, "getOrigName") }
        val uid = extendGetter?.returnType?.let { longNoArg(it, "getUid") }
        val hasModuleAuthor = moduleClass?.let { booleanNoArg(it, "hasModuleAuthor") }
        val moduleAuthorGetter = moduleClass?.let { objectGetter(it, "getModuleAuthor") }
        val moduleAuthorClass = moduleAuthorGetter?.returnType
        val moduleAuthorMid = moduleAuthorClass?.let { longNoArg(it, "getMid") }
        val hasAuthorUser = moduleAuthorClass?.let { booleanNoArg(it, "hasAuthor") }
        val authorUserGetter = moduleAuthorClass?.let { objectGetter(it, "getAuthor") }
        val authorUserClass = authorUserGetter?.returnType
        val authorUserName = authorUserClass?.let { stringNoArg(it, "getName") }
        val authorUserMid = authorUserClass?.let { longNoArg(it, "getMid") }
        val hasFallback = modulesGetter != null && moduleAuthorGetter != null &&
            (moduleAuthorMid != null || (authorUserGetter != null && (authorUserName != null || authorUserMid != null)))
        if (origName == null && uid == null && !hasFallback) return null
        return AuthorMembers(
            origName = origName,
            uid = uid,
            hasModuleAuthor = hasModuleAuthor?.takeIf { hasFallback },
            moduleAuthorGetter = moduleAuthorGetter?.takeIf { hasFallback },
            moduleAuthorMid = moduleAuthorMid?.takeIf { hasFallback },
            hasAuthorUser = hasAuthorUser?.takeIf { hasFallback },
            authorUserGetter = authorUserGetter?.takeIf { hasFallback },
            authorUserName = authorUserName?.takeIf { hasFallback },
            authorUserMid = authorUserMid?.takeIf { hasFallback }
        )
    }

    private fun resolvePromotion(
        loader: ClassLoader,
        itemClass: Class<*>,
        moduleClass: Class<*>?,
        descriptionClass: Class<*>?,
        extendGetter: Method?,
        modulesGetter: Method?,
        hasModuleDesc: Method?,
        moduleDescGetter: Method?,
        moduleDescList: Method?,
        descList: Method?,
        origDescList: Method?,
        additional: AdditionalMembers?,
        opus: OpusMembers?,
        dynamicModule: DynamicModuleMembers?,
        drawTag: DrawTagMembers?
    ): PromotionMembers? {
        val cardTypeValue = intNoArg(itemClass, "getCardTypeValue")
        val itemTypeValue = intNoArg(itemClass, "getItemTypeValue")
        val origDynTypeValue = extendGetter?.returnType?.let { intNoArg(it, "getOrigDynTypeValue") }
        val moduleTypeValue = moduleClass?.let { intNoArg(it, "getModuleTypeValue") }
        val hasModuleAd = moduleClass?.let { booleanNoArg(it, "hasModuleAd") }
        val hasModuleSneakingAd = moduleClass?.let { booleanNoArg(it, "hasModuleSneakingAd") }
        val hasModuleBanner = moduleClass?.let { booleanNoArg(it, "hasModuleBanner") }
        val hasModuleRecommend = moduleClass?.let { booleanNoArg(it, "hasModuleRecommend") }
        val moduleRecommendGetter = moduleClass?.let { objectGetter(it, "getModuleRecommend") }
        val recommendAdCount = moduleRecommendGetter?.returnType?.let { intNoArg(it, "getAdCount") }

        val descHasGoods = descriptionClass?.let { booleanNoArg(it, "hasGoods") }
        val descTypeValue = descriptionClass?.let { intNoArg(it, "getTypeValue") }
        val hasDescChecks = descHasGoods != null || descTypeValue != null
        val hasAdditionalSource = modulesGetter != null && additional != null &&
            additional.hasModuleAdditional != null && additional.moduleAdditionalGetter != null &&
            additional.hasPromotionPredicate
        val hasModuleDescSource = modulesGetter != null && moduleDescGetter != null &&
            moduleDescList != null && hasDescChecks
        val hasExtendDescSource = extendGetter != null && (descList != null || origDescList != null) && hasDescChecks
        val hasOpusPromotion = opus?.hasPromotionCapability(additional, drawTag) == true
        val hasDynamicModulePromotion = dynamicModule?.hasPromotionCapability(drawTag) == true

        val hasModuleSource = modulesGetter != null && (
            hasAdditionalSource ||
                hasModuleDescSource ||
                hasOpusPromotion ||
                hasDynamicModulePromotion ||
                moduleTypeValue != null ||
                hasModuleAd != null ||
                hasModuleSneakingAd != null ||
                hasModuleBanner != null ||
                (hasModuleRecommend != null && moduleRecommendGetter != null && recommendAdCount != null)
            )
        val hasExtendSource = origDynTypeValue != null || hasExtendDescSource
        val hasItemSource = cardTypeValue != null || itemTypeValue != null || hasExtendSource
        if (!hasModuleSource && !hasItemSource) return null

        return PromotionMembers(
            cardTypeValue = cardTypeValue,
            itemTypeValue = itemTypeValue,
            origDynTypeValue = origDynTypeValue,
            promotedDynamicTypes = resolveIntConstants(
                loader,
                DYNAMIC_TYPE_CLASS,
                DynamicPurifyPolicy.PROMOTION_DYNAMIC_TYPE_FIELDS,
                DynamicPurifyPolicy.FALLBACK_PROMOTION_DYNAMIC_TYPES
            ),
            adDynamicType = resolveSingleIntConstant(
                loader,
                DYNAMIC_TYPE_CLASS,
                DynamicPurifyPolicy.AD_DYNAMIC_TYPE_FIELD,
                DynamicPurifyPolicy.FALLBACK_AD_DYNAMIC_TYPE
            ),
            moduleTypeValue = moduleTypeValue.takeIf { modulesGetter != null },
            promotedModuleTypes = resolveIntConstants(
                loader,
                DYN_MODULE_TYPE_CLASS,
                DynamicPurifyPolicy.PROMOTION_MODULE_TYPE_FIELDS,
                DynamicPurifyPolicy.FALLBACK_PROMOTION_MODULE_TYPES
            ),
            sneakingAdModuleType = resolveSingleIntConstant(
                loader,
                DYN_MODULE_TYPE_CLASS,
                DynamicPurifyPolicy.SNEAKING_AD_MODULE_TYPE_FIELD,
                DynamicPurifyPolicy.FALLBACK_SNEAKING_AD_MODULE_TYPE
            ),
            hasModuleAd = hasModuleAd.takeIf { modulesGetter != null },
            hasModuleSneakingAd = hasModuleSneakingAd.takeIf { modulesGetter != null },
            hasModuleBanner = hasModuleBanner.takeIf { modulesGetter != null },
            hasModuleRecommend = hasModuleRecommend.takeIf {
                modulesGetter != null && moduleRecommendGetter != null && recommendAdCount != null
            },
            moduleRecommendGetter = moduleRecommendGetter.takeIf {
                modulesGetter != null && hasModuleRecommend != null && recommendAdCount != null
            },
            recommendAdCount = recommendAdCount.takeIf {
                modulesGetter != null && hasModuleRecommend != null && moduleRecommendGetter != null
            },
            hasModuleDesc = hasModuleDesc.takeIf { hasModuleDescSource },
            moduleDescGetter = moduleDescGetter.takeIf { hasModuleDescSource },
            moduleDescList = moduleDescList.takeIf { hasModuleDescSource },
            extendDescList = descList.takeIf { hasExtendDescSource },
            extendOrigDescList = origDescList.takeIf { hasExtendDescSource },
            descHasGoods = descHasGoods.takeIf { hasModuleDescSource || hasExtendDescSource },
            descTypeValue = descTypeValue.takeIf { hasModuleDescSource || hasExtendDescSource },
            promotedDescTypes = resolveIntConstants(
                loader,
                DESC_TYPE_CLASS,
                DynamicPurifyPolicy.PROMOTION_DESC_TYPE_FIELDS,
                DynamicPurifyPolicy.FALLBACK_PROMOTION_DESC_TYPES
            ),
            hasAdditionalSource = hasAdditionalSource,
            hasOpusPromotion = hasOpusPromotion,
            hasDynamicModulePromotion = hasDynamicModulePromotion,
            hasExtendChecks = hasExtendSource,
            hasModuleChecks = hasModuleSource
        )
    }

    // ---- 运行期信号读取与潜伏广告剥离 --------------------------------------

    fun readSignals(
        item: Any,
        members: Members,
        plan: DynamicPurifyPolicy.Plan,
        semanticBlocked: Boolean = false,
        onSneakingModules: ((List<*>) -> Unit)? = null
    ): DynamicPurifyPolicy.Signals {
        // 语义判定自己读正文（semanticText），这里只在配了关键词时读，避免每条多几次反射。
        val needsKeywordText = plan.keywords.isNotEmpty()
        val promotion = members.promotion
        if (plan.removePromotion && promotion != null && isPromotionItemHeader(item, promotion)) {
            return PROMOTION
        }
        val extend = if (needsKeywordText || plan.needsAuthor || plan.removeLockedChargeOnly ||
            (plan.removePromotion && promotion?.hasExtendChecks == true)
        ) {
            members.extendGetter?.let { invoke(it, item) }
        } else {
            null
        }
        // All criteria are ORed. An explicitly locked card never needs its module list.
        if (plan.removeLockedChargeOnly && extend != null &&
            members.chargeOnly?.let { isLockedChargeOnly(extend, it) } == true
        ) {
            return LOCKED_CHARGE
        }
        if (plan.removePromotion && extend != null && promotion != null &&
            isPromotionExtend(extend, promotion)
        ) {
            return PROMOTION
        }

        var authorName: String? = null
        var authorMid: Long? = null
        if (plan.needsAuthor && extend != null) {
            authorName = (invoke(members.author?.origName, extend) as? String)?.takeIf(String::isNotBlank)
            authorMid = (invoke(members.author?.uid, extend) as? Number)?.toLong()?.takeIf { it > 0L }
        }
        val needsModuleAuthorFallback = plan.needsAuthor &&
            members.author?.hasModuleAuthorFallback == true &&
            (authorName == null || authorMid == null)

        val modules = if (needsKeywordText ||
            (plan.removePromotion && promotion?.hasModuleChecks == true) ||
            needsModuleAuthorFallback
        ) {
            members.modulesGetter?.let { invoke(it, item) as? List<*> }
        } else {
            null
        }

        if (plan.removePromotion && modules != null && promotion != null) {
            var hasSneakingAd = false
            for (index in modules.indices) {
                val module = modules[index] ?: continue
                if (isPromotionModule(module, item, members, promotion, depth = 0)) {
                    return PROMOTION
                }
                if (!hasSneakingAd && isSneakingAdModule(module, promotion)) {
                    hasSneakingAd = true
                }
            }
            if (hasSneakingAd && onSneakingModules != null) {
                onSneakingModules(modules)
            }
        }
        if (!needsKeywordText && !plan.needsAuthor && !semanticBlocked) return NO_ITEM_MATCH

        if (needsModuleAuthorFallback && modules != null) {
            val (fallbackName, fallbackMid) = readAuthorFromModules(modules, members.author)
            if (authorName == null) authorName = fallbackName
            if (authorMid == null) authorMid = fallbackMid
        }

        return DynamicPurifyPolicy.Signals(
            authorName = authorName,
            authorMid = authorMid,
            semanticBlocked = semanticBlocked,
            textFragments = { matches -> streamText(item, members, extend, modules, depth = 0, joinParagraphNodes = false, matches = matches) }
        )
    }

    /** 仅剥离正常动态里的 `ModuleSneakingAd` 挂载槽；不删动态本体、不改原实例与默认单例。 */
    fun stripSneakingAdModules(
        item: Any,
        modules: List<*>,
        members: Members,
        promotion: PromotionMembers
    ): Any {
        if (members.defaultItem != null && item === members.defaultItem) return item
        val builder = members.itemBuilder ?: return item
        val clear = members.clearItemModules ?: return item
        val addAll = members.addAllItemModules ?: return item
        val kept = ProtobufListRetention.retainOrNull(modules) { module ->
            !isSneakingAdModule(module, promotion)
        } ?: return item
        // 保护边界：若全部模块都被滤空则保守保留原动态，防止宿主渲染空壳卡片。
        if (kept.isEmpty()) return item
        return runCatching {
            builder.edit(item) { itemBuilder ->
                clear.invoke(itemBuilder)
                addAll.invoke(itemBuilder, kept)
            }
        }.getOrElse { item }
    }

    fun isPromotionItem(
        item: Any,
        extend: Any?,
        modules: List<*>?,
        members: Members,
        promotion: PromotionMembers,
        depth: Int = 0
    ): Boolean {
        if (isPromotionItemHeader(item, promotion)) return true
        if (extend != null && isPromotionExtend(extend, promotion)) return true
        if (modules == null || !promotion.hasModuleChecks) return false
        for (index in modules.indices) {
            val module = modules[index] ?: continue
            if (isPromotionModule(module, item, members, promotion, depth)) return true
        }
        return false
    }

    fun isLockedChargeOnly(extend: Any, charge: ChargeOnlyMembers): Boolean {
        if (invoke(charge.hasProperty, extend) as? Boolean != true) return false
        val property = invoke(charge.propertyGetter, extend) ?: return false
        // 只删明确"没有观看权限"的；读不出来时保留。
        return invoke(charge.hasPrivilege, property) as? Boolean == false
    }

    fun readAuthorFromModules(modules: List<*>, author: AuthorMembers): Pair<String?, Long?> {
        val getter = author.moduleAuthorGetter ?: return null to null
        var name: String? = null
        var mid: Long? = null
        for (index in modules.indices) {
            val module = modules[index] ?: continue
            if (author.hasModuleAuthor != null &&
                invoke(author.hasModuleAuthor, module) as? Boolean != true
            ) {
                continue
            }
            val moduleAuthor = invoke(getter, module) ?: continue
            if (mid == null) {
                mid = (invoke(author.moduleAuthorMid, moduleAuthor) as? Number)?.toLong()?.takeIf { it > 0L }
            }
            if (author.authorUserGetter != null &&
                (author.hasAuthorUser == null || invoke(author.hasAuthorUser, moduleAuthor) as? Boolean == true)
            ) {
                val user = invoke(author.authorUserGetter, moduleAuthor)
                if (user != null) {
                    if (name == null) {
                        name = (invoke(author.authorUserName, user) as? String)?.takeIf(String::isNotBlank)
                    }
                    if (mid == null) {
                        mid = (invoke(author.authorUserMid, user) as? Number)?.toLong()?.takeIf { it > 0L }
                    }
                }
            }
            if (name != null && mid != null) break
        }
        return name to mid
    }

    /** 送判文本：按行聚合正文、Opus 段落、附带卡片与转发文案，有界防超长长图文膨胀。 */
    fun semanticTextFrom(item: Any?, extend: Any?, modules: List<*>?, members: Members): String {
        val parts = LinkedHashSet<String>()
        var totalChars = 0
        var paragraphChars = 0
        streamText(
            ownerItem = item,
            members = members,
            extend = extend,
            modules = modules,
            depth = 0,
            joinParagraphNodes = true,
            onParagraphText = { fragment ->
                if (paragraphChars >= MAX_SEMANTIC_PARAGRAPH_CHARS) return@streamText false
                val trimmed = fragment.trim()
                if (trimmed.isNotEmpty() && parts.add(trimmed)) {
                    paragraphChars += trimmed.length
                    totalChars += trimmed.length
                }
                totalChars >= MAX_SEMANTIC_TOTAL_CHARS
            }
        ) { fragment ->
            val trimmed = fragment.trim()
            if (trimmed.isNotEmpty() && parts.add(trimmed)) {
                totalChars += trimmed.length
            }
            totalChars >= MAX_SEMANTIC_TOTAL_CHARS
        }
        return if (parts.isEmpty()) "" else parts.joinToString("\n")
    }

    // ---- 推广与商单结构判定 ------------------------------------------------

    private fun isPromotionItemHeader(item: Any, promotion: PromotionMembers): Boolean {
        val cardType = (invoke(promotion.cardTypeValue, item) as? Number)?.toInt()
        if (cardType != null && cardType in promotion.promotedDynamicTypes) return true
        // itemType 表示被转发原卡类型，仅匹配明确广告类型 ad(15)，避免误伤非广告原卡。
        val itemType = (invoke(promotion.itemTypeValue, item) as? Number)?.toInt()
        return itemType != null && itemType == promotion.adDynamicType
    }

    private fun isPromotionExtend(extend: Any, promotion: PromotionMembers): Boolean {
        val origType = (invoke(promotion.origDynTypeValue, extend) as? Number)?.toInt()
        if (origType != null && origType == promotion.adDynamicType) return true
        if (hasPromotionDescriptionList(promotion.extendDescList, extend, promotion)) return true
        return hasPromotionDescriptionList(promotion.extendOrigDescList, extend, promotion)
    }

    private fun isSneakingAdModule(module: Any?, promotion: PromotionMembers): Boolean {
        module ?: return false
        val moduleType = (invoke(promotion.moduleTypeValue, module) as? Number)?.toInt()
        if (moduleType != null && moduleType == promotion.sneakingAdModuleType) return true
        return invoke(promotion.hasModuleSneakingAd, module) as? Boolean == true
    }

    private fun isPromotionModule(
        module: Any?,
        ownerItem: Any,
        members: Members,
        promotion: PromotionMembers,
        depth: Int
    ): Boolean {
        module ?: return false
        val moduleType = (invoke(promotion.moduleTypeValue, module) as? Number)?.toInt()
        if (moduleType != null && moduleType in promotion.promotedModuleTypes) return true
        if (invoke(promotion.hasModuleAd, module) as? Boolean == true) return true
        if (invoke(promotion.hasModuleBanner, module) as? Boolean == true) return true
        if (promotion.recommendAdCount != null &&
            invoke(promotion.hasModuleRecommend, module) as? Boolean == true
        ) {
            val recommend = invoke(promotion.moduleRecommendGetter, module)
            val adCount = (invoke(promotion.recommendAdCount, recommend) as? Number)?.toInt() ?: 0
            if (adCount > 0) return true
        }
        val additional = members.additional
        if (promotion.hasAdditionalSource && additional != null &&
            invoke(additional.hasModuleAdditional, module) as? Boolean == true
        ) {
            val card = invoke(additional.moduleAdditionalGetter, module)
            if (card != null && isPromotionAdditional(card, additional)) return true
        }
        if (promotion.moduleDescList != null &&
            promotion.moduleDescGetter != null &&
            (promotion.hasModuleDesc == null || invoke(promotion.hasModuleDesc, module) as? Boolean == true)
        ) {
            val desc = invoke(promotion.moduleDescGetter, module)
            if (desc != null && hasPromotionDescriptionList(promotion.moduleDescList, desc, promotion)) {
                return true
            }
        }
        val opus = members.opus
        if (promotion.hasOpusPromotion && opus != null) {
            if (opus.moduleParagraphGetter != null &&
                invoke(opus.hasModuleParagraph, module) as? Boolean == true
            ) {
                val moduleParagraph = invoke(opus.moduleParagraphGetter, module)
                if (moduleParagraph != null &&
                    (opus.hasParagraph == null || invoke(opus.hasParagraph, moduleParagraph) as? Boolean == true)
                ) {
                    val paragraph = invoke(opus.paragraphGetter, moduleParagraph)
                    if (paragraph != null && isPromotionParagraph(paragraph, opus, additional, members.drawTag)) {
                        return true
                    }
                }
            }
            if (opus.moduleOpusSummaryGetter != null &&
                invoke(opus.hasModuleOpusSummary, module) as? Boolean == true
            ) {
                val summary = invoke(opus.moduleOpusSummaryGetter, module)
                if (summary != null && isPromotionOpusSummary(summary, opus, additional, members.drawTag)) {
                    return true
                }
            }
        }
        val dyn = members.dynamicModule
        if (promotion.hasDynamicModulePromotion && dyn != null &&
            invoke(dyn.hasModuleDynamic, module) as? Boolean == true
        ) {
            val moduleDynamic = invoke(dyn.moduleDynamicGetter, module)
            if (moduleDynamic != null && isPromotionDynamicModule(moduleDynamic, ownerItem, members, promotion, dyn, depth)) {
                return true
            }
        }
        return false
    }

    private fun isPromotionAdditional(additional: Any, members: AdditionalMembers): Boolean {
        val type = (invoke(members.typeValue, additional) as? Number)?.toInt()
        if (type != null && type in members.promotedTypes) return true
        // 仅检查 hasGoods()；绝不检查 hasUp()（实为 UP 主预约 AdditionUP=8）与 hasToy()（实为 UP 互动小玩具=16）。
        return invoke(members.hasGoods, additional) as? Boolean == true
    }

    private fun hasPromotionDescriptionList(
        listGetter: Method?,
        owner: Any,
        promotion: PromotionMembers
    ): Boolean {
        if (listGetter == null) return false
        val hasGoods = promotion.descHasGoods
        val typeValue = promotion.descTypeValue
        if (hasGoods == null && typeValue == null) return false
        val descriptions = invoke(listGetter, owner) as? List<*> ?: return false
        for (index in descriptions.indices) {
            val description = descriptions[index] ?: continue
            if (hasGoods != null && invoke(hasGoods, description) as? Boolean == true) return true
            if (typeValue != null) {
                val type = (invoke(typeValue, description) as? Number)?.toInt()
                if (type != null && type in promotion.promotedDescTypes) return true
            }
        }
        return false
    }

    private fun isPromotionOpusSummary(
        summary: Any,
        opus: OpusMembers,
        additional: AdditionalMembers?,
        drawTag: DrawTagMembers?
    ): Boolean {
        if (opus.opusSummaryTitleGetter != null &&
            (opus.hasOpusSummaryTitle == null || invoke(opus.hasOpusSummaryTitle, summary) as? Boolean == true)
        ) {
            val title = invoke(opus.opusSummaryTitleGetter, summary)
            if (title != null && isPromotionParagraph(title, opus, additional, drawTag)) return true
        }
        if (opus.opusSummaryBodyGetter != null &&
            (opus.hasOpusSummaryBody == null || invoke(opus.hasOpusSummaryBody, summary) as? Boolean == true)
        ) {
            val body = invoke(opus.opusSummaryBodyGetter, summary)
            if (body != null && isPromotionParagraph(body, opus, additional, drawTag)) return true
        }
        val list = opus.opusSummaryListGetter?.let { invoke(it, summary) as? List<*> }
        if (list != null) {
            for (index in list.indices) {
                val paragraph = list[index] ?: continue
                if (isPromotionParagraph(paragraph, opus, additional, drawTag)) return true
            }
        }
        val covers = opus.opusSummaryCoversGetter?.let { invoke(it, summary) as? List<*> }
        return covers != null && hasGoodsDrawTagInItems(covers, drawTag)
    }

    private fun isPromotionParagraph(
        paragraph: Any,
        opus: OpusMembers,
        additional: AdditionalMembers?,
        drawTag: DrawTagMembers?
    ): Boolean {
        if (opus.paragraphLinkCardGetter != null &&
            invoke(opus.hasParagraphLinkCard, paragraph) as? Boolean == true
        ) {
            val card = invoke(opus.paragraphLinkCardGetter, paragraph)
            if (card != null) {
                val bizType = (invoke(opus.cardBizTypeValue, card) as? Number)?.toInt()
                if (bizType != null && bizType in opus.promotedLinkNodeTypes) return true
                if (additional != null &&
                    opus.cardAdditionalGetter != null &&
                    (opus.hasCardAdditional == null || invoke(opus.hasCardAdditional, card) as? Boolean == true)
                ) {
                    val embedded = invoke(opus.cardAdditionalGetter, card)
                    if (embedded != null && isPromotionAdditional(embedded, additional)) return true
                }
            }
        }
        val hasLinkPromoChecks = opus.linkHasGoodsItem != null ||
            opus.linkTypeEnumValue != null ||
            (opus.linkPicsGetter != null && drawTag != null)
        if (hasLinkPromoChecks &&
            opus.paragraphTextGetter != null &&
            opus.textParagraphNodesList != null &&
            opus.nodeLinkGetter != null &&
            invoke(opus.hasParagraphText, paragraph) as? Boolean == true
        ) {
            val textPara = invoke(opus.paragraphTextGetter, paragraph)
            val nodes = textPara?.let { invoke(opus.textParagraphNodesList, it) as? List<*> }
            if (nodes != null) {
                for (index in nodes.indices) {
                    val node = nodes[index] ?: continue
                    if (invoke(opus.hasNodeLink, node) as? Boolean == true) {
                        val link = invoke(opus.nodeLinkGetter, node) ?: continue
                        if (invoke(opus.linkHasGoodsItem, link) as? Boolean == true) return true
                        val linkType = (invoke(opus.linkTypeEnumValue, link) as? Number)?.toInt()
                        if (linkType != null && linkType in opus.promotedLinkNodeTypes) return true
                        if (opus.linkPicsGetter != null &&
                            invoke(opus.hasLinkPics, link) as? Boolean == true
                        ) {
                            val pics = invoke(opus.linkPicsGetter, link)
                            if (pics != null && hasGoodsDrawTag(pics, drawTag)) return true
                        }
                    }
                }
            }
        }
        if (opus.paragraphPicGetter != null &&
            opus.picParagraphPicsGetter != null &&
            invoke(opus.hasParagraphPic, paragraph) as? Boolean == true
        ) {
            val picPara = invoke(opus.paragraphPicGetter, paragraph)
            if (picPara != null &&
                (opus.hasPicParagraphPics == null || invoke(opus.hasPicParagraphPics, picPara) as? Boolean == true)
            ) {
                val draw = invoke(opus.picParagraphPicsGetter, picPara)
                if (draw != null && hasGoodsDrawTag(draw, drawTag)) return true
            }
        }
        return false
    }

    private fun isPromotionDynamicModule(
        moduleDynamic: Any,
        ownerItem: Any,
        members: Members,
        promotion: PromotionMembers,
        dyn: DynamicModuleMembers,
        depth: Int
    ): Boolean {
        if (dyn.dynDrawGetter != null && invoke(dyn.hasDynDraw, moduleDynamic) as? Boolean == true) {
            val draw = invoke(dyn.dynDrawGetter, moduleDynamic)
            if (draw != null && hasGoodsDrawTag(draw, members.drawTag)) return true
        }
        if (depth < MAX_FORWARD_DEPTH &&
            dyn.dynForwardGetter != null &&
            dyn.forwardItemGetter != null &&
            invoke(dyn.hasDynForward, moduleDynamic) as? Boolean == true
        ) {
            val forward = invoke(dyn.dynForwardGetter, moduleDynamic)
            if (forward != null &&
                (dyn.hasForwardItem == null || invoke(dyn.hasForwardItem, forward) as? Boolean == true)
            ) {
                val nested = invoke(dyn.forwardItemGetter, forward)
                if (nested != null && nested !== ownerItem) {
                    val nestedExtend = if (promotion.hasExtendChecks) {
                        members.extendGetter?.let { invoke(it, nested) }
                    } else {
                        null
                    }
                    val nestedModules = members.modulesGetter?.let { invoke(it, nested) as? List<*> }
                    if (isPromotionItem(nested, nestedExtend, nestedModules, members, promotion, depth + 1)) {
                        return true
                    }
                }
            }
        }
        return false
    }

    private fun hasGoodsDrawTag(draw: Any, drawTag: DrawTagMembers?): Boolean {
        val itemsGetter = drawTag?.drawItemsList ?: return false
        val items = invoke(itemsGetter, draw) as? List<*> ?: return false
        return hasGoodsDrawTagInItems(items, drawTag)
    }

    private fun hasGoodsDrawTagInItems(items: List<*>, drawTag: DrawTagMembers?): Boolean {
        drawTag ?: return false
        for (index in items.indices) {
            val item = items[index] ?: continue
            val tags = invoke(drawTag.drawItemTagsList, item) as? List<*> ?: continue
            for (tagIndex in tags.indices) {
                val tag = tags[tagIndex] ?: continue
                val type = (invoke(drawTag.drawTagTypeValue, tag) as? Number)?.toInt()
                if (type != null && type == drawTag.goodsTagType) return true
            }
        }
        return false
    }

    // ---- 逐段正文提取（关键词 / AI 语义 / 插件共用） -------------------------

    private fun streamText(
        ownerItem: Any?,
        members: Members,
        extend: Any?,
        modules: List<*>?,
        depth: Int,
        joinParagraphNodes: Boolean,
        onParagraphText: ((String) -> Boolean)? = null,
        matches: (String) -> Boolean
    ): Boolean {
        val text = members.text ?: return false
        val paragraphSink = onParagraphText ?: matches
        if (modules != null) {
            val opus = members.opus.takeIf { text.hasOpusText }
            val dyn = members.dynamicModule.takeIf { text.hasDynamicCardText }
            val additional = members.additional.takeIf { text.hasAdditionalText }
            for (index in modules.indices) {
                val module = modules[index] ?: continue
                if (text.moduleDescText != null &&
                    (text.hasModuleDesc == null || invoke(text.hasModuleDesc, module) as? Boolean == true)
                ) {
                    val desc = invoke(text.moduleDescGetter, module)
                    val value = invoke(text.moduleDescText, desc) as? String
                    if (!value.isNullOrEmpty() && matches(value)) return true
                }
                if (text.moduleTitleText != null &&
                    invoke(text.hasModuleTitle, module) as? Boolean == true
                ) {
                    val titleObj = invoke(text.moduleTitleGetter, module)
                    val value = invoke(text.moduleTitleText, titleObj) as? String
                    if (!value.isNullOrEmpty() && matches(value)) return true
                }
                if (opus != null) {
                    if (opus.moduleParagraphGetter != null &&
                        invoke(opus.hasModuleParagraph, module) as? Boolean == true
                    ) {
                        val modulePara = invoke(opus.moduleParagraphGetter, module)
                        if (modulePara != null &&
                            (opus.hasParagraph == null || invoke(opus.hasParagraph, modulePara) as? Boolean == true)
                        ) {
                            val para = invoke(opus.paragraphGetter, modulePara)
                            if (para != null && streamParagraphText(para, opus, additional, joinParagraphNodes, paragraphSink, matches)) {
                                return true
                            }
                        }
                    }
                    if (opus.moduleOpusSummaryGetter != null &&
                        invoke(opus.hasModuleOpusSummary, module) as? Boolean == true
                    ) {
                        val summary = invoke(opus.moduleOpusSummaryGetter, module)
                        if (summary != null && streamOpusSummaryText(summary, opus, additional, joinParagraphNodes, paragraphSink, matches)) {
                            return true
                        }
                    }
                }
                if (dyn != null && invoke(dyn.hasModuleDynamic, module) as? Boolean == true) {
                    val moduleDynamic = invoke(dyn.moduleDynamicGetter, module)
                    if (moduleDynamic != null && streamDynamicCardText(moduleDynamic, ownerItem, members, dyn, depth, joinParagraphNodes, onParagraphText, matches)) {
                        return true
                    }
                }
                if (additional != null &&
                    additional.moduleAdditionalGetter != null &&
                    invoke(additional.hasModuleAdditional, module) as? Boolean == true
                ) {
                    val card = invoke(additional.moduleAdditionalGetter, module)
                    if (card != null && streamAdditionalText(card, additional, matches)) return true
                }
            }
        }
        if (extend == null || text.descOrigText == null) return false
        if (streamDescriptionList(text.origDescList, extend, text.descOrigText, matches)) return true
        return streamDescriptionList(text.descList, extend, text.descOrigText, matches)
    }

    private fun streamOpusSummaryText(
        summary: Any,
        opus: OpusMembers,
        additional: AdditionalMembers?,
        joinParagraphNodes: Boolean,
        paragraphSink: (String) -> Boolean,
        cardSink: (String) -> Boolean
    ): Boolean {
        if (opus.opusSummaryTitleGetter != null &&
            (opus.hasOpusSummaryTitle == null || invoke(opus.hasOpusSummaryTitle, summary) as? Boolean == true)
        ) {
            val titlePara = invoke(opus.opusSummaryTitleGetter, summary)
            if (titlePara != null && streamParagraphText(titlePara, opus, additional, joinParagraphNodes, cardSink, cardSink)) {
                return true
            }
        }
        if (opus.opusSummaryBodyGetter != null &&
            (opus.hasOpusSummaryBody == null || invoke(opus.hasOpusSummaryBody, summary) as? Boolean == true)
        ) {
            val bodyPara = invoke(opus.opusSummaryBodyGetter, summary)
            if (bodyPara != null && streamParagraphText(bodyPara, opus, additional, joinParagraphNodes, paragraphSink, cardSink)) {
                return true
            }
        }
        val list = opus.opusSummaryListGetter?.let { invoke(it, summary) as? List<*> } ?: return false
        for (index in list.indices) {
            val para = list[index] ?: continue
            if (streamParagraphText(para, opus, additional, joinParagraphNodes, paragraphSink, cardSink)) return true
        }
        return false
    }

    private fun streamParagraphText(
        paragraph: Any,
        opus: OpusMembers,
        additional: AdditionalMembers?,
        joinParagraphNodes: Boolean,
        paragraphSink: (String) -> Boolean,
        cardSink: (String) -> Boolean
    ): Boolean {
        if (opus.paragraphTextGetter != null &&
            invoke(opus.hasParagraphText, paragraph) as? Boolean == true
        ) {
            val textPara = invoke(opus.paragraphTextGetter, paragraph)
            val nodes = textPara?.let { invoke(opus.textParagraphNodesList, it) as? List<*> }
            if (!nodes.isNullOrEmpty()) {
                if (joinParagraphNodes) {
                    val sb = StringBuilder()
                    for (index in nodes.indices) {
                        val node = nodes[index] ?: continue
                        val part = readTextNodeString(node, opus)
                        if (!part.isNullOrEmpty()) sb.append(part)
                    }
                    if (sb.isNotEmpty() && paragraphSink(sb.toString())) return true
                } else {
                    for (index in nodes.indices) {
                        val node = nodes[index] ?: continue
                        val part = readTextNodeString(node, opus)
                        if (!part.isNullOrEmpty() && paragraphSink(part)) return true
                    }
                }
            }
        }
        if (additional != null &&
            opus.paragraphLinkCardGetter != null &&
            opus.cardAdditionalGetter != null &&
            invoke(opus.hasParagraphLinkCard, paragraph) as? Boolean == true
        ) {
            val card = invoke(opus.paragraphLinkCardGetter, paragraph)
            if (card != null &&
                (opus.hasCardAdditional == null || invoke(opus.hasCardAdditional, card) as? Boolean == true)
            ) {
                val embedded = invoke(opus.cardAdditionalGetter, card)
                if (embedded != null && streamAdditionalText(embedded, additional, cardSink)) return true
            }
        }
        return false
    }

    private fun readTextNodeString(node: Any, opus: OpusMembers): String? {
        if (opus.nodeWordGetter != null &&
            invoke(opus.hasNodeWord, node) as? Boolean == true
        ) {
            val word = invoke(opus.nodeWordGetter, node)
            val words = invoke(opus.wordWordsGetter, word) as? String
            if (!words.isNullOrEmpty()) return words
        }
        if (opus.nodeLinkGetter != null &&
            invoke(opus.hasNodeLink, node) as? Boolean == true
        ) {
            val link = invoke(opus.nodeLinkGetter, node)
            if (link != null &&
                opus.linkShowTextGetter != null &&
                (opus.hasLinkShowText == null || invoke(opus.hasLinkShowText, link) as? Boolean == true)
            ) {
                val showText = invoke(opus.linkShowTextGetter, link)
                val words = invoke(opus.wordWordsGetter, showText) as? String
                if (!words.isNullOrEmpty()) return words
            }
        }
        return (invoke(opus.nodeRawTextGetter, node) as? String)?.takeIf(String::isNotEmpty)
    }

    private fun streamDynamicCardText(
        moduleDynamic: Any,
        ownerItem: Any?,
        members: Members,
        dyn: DynamicModuleMembers,
        depth: Int,
        joinParagraphNodes: Boolean,
        onParagraphText: ((String) -> Boolean)?,
        matches: (String) -> Boolean
    ): Boolean {
        if (dyn.archiveTitle != null && invoke(dyn.hasDynArchive, moduleDynamic) as? Boolean == true) {
            val archive = invoke(dyn.dynArchiveGetter, moduleDynamic)
            val title = invoke(dyn.archiveTitle, archive) as? String
            if (!title.isNullOrEmpty() && matches(title)) return true
        }
        if (dyn.dynArticleGetter != null && invoke(dyn.hasDynArticle, moduleDynamic) as? Boolean == true) {
            val article = invoke(dyn.dynArticleGetter, moduleDynamic)
            if (article != null) {
                val title = invoke(dyn.articleTitle, article) as? String
                if (!title.isNullOrEmpty() && matches(title)) return true
                val desc = invoke(dyn.articleDesc, article) as? String
                if (!desc.isNullOrEmpty() && matches(desc)) return true
            }
        }
        if (dyn.dynCommonGetter != null && invoke(dyn.hasDynCommon, moduleDynamic) as? Boolean == true) {
            val common = invoke(dyn.dynCommonGetter, moduleDynamic)
            if (common != null) {
                val title = invoke(dyn.commonTitle, common) as? String
                if (!title.isNullOrEmpty() && matches(title)) return true
                val desc = invoke(dyn.commonDesc, common) as? String
                if (!desc.isNullOrEmpty() && matches(desc)) return true
                val label = invoke(dyn.commonLabel, common) as? String
                if (!label.isNullOrEmpty() && matches(label)) return true
            }
        }
        if (dyn.dynAppletGetter != null && invoke(dyn.hasDynApplet, moduleDynamic) as? Boolean == true) {
            val applet = invoke(dyn.dynAppletGetter, moduleDynamic)
            if (applet != null) {
                val title = invoke(dyn.appletTitle, applet) as? String
                if (!title.isNullOrEmpty() && matches(title)) return true
                val sub = invoke(dyn.appletSubTitle, applet) as? String
                if (!sub.isNullOrEmpty() && matches(sub)) return true
                val label = invoke(dyn.appletLabel, applet) as? String
                if (!label.isNullOrEmpty() && matches(label)) return true
            }
        }
        if (depth < MAX_FORWARD_DEPTH &&
            dyn.dynForwardGetter != null &&
            dyn.forwardItemGetter != null &&
            invoke(dyn.hasDynForward, moduleDynamic) as? Boolean == true
        ) {
            val forward = invoke(dyn.dynForwardGetter, moduleDynamic)
            if (forward != null &&
                (dyn.hasForwardItem == null || invoke(dyn.hasForwardItem, forward) as? Boolean == true)
            ) {
                val nested = invoke(dyn.forwardItemGetter, forward)
                if (nested != null && nested !== ownerItem) {
                    val nestedExtend = members.extendGetter?.let { invoke(it, nested) }
                    val nestedModules = members.modulesGetter?.let { invoke(it, nested) as? List<*> }
                    if (streamText(nested, members, nestedExtend, nestedModules, depth + 1, joinParagraphNodes, onParagraphText, matches)) {
                        return true
                    }
                }
            }
        }
        return false
    }

    private fun streamAdditionalText(
        additional: Any,
        members: AdditionalMembers,
        matches: (String) -> Boolean
    ): Boolean {
        if (members.goodsGetter != null && invoke(members.hasGoods, additional) as? Boolean == true) {
            val goods = invoke(members.goodsGetter, additional)
            if (goods != null) {
                val rcmd = invoke(members.goodsRcmdDesc, goods) as? String
                if (!rcmd.isNullOrEmpty() && matches(rcmd)) return true
                val items = members.goodsItemsList?.let { invoke(it, goods) as? List<*> }
                if (items != null && members.goodsItemTitle != null) {
                    for (index in items.indices) {
                        val item = items[index] ?: continue
                        val title = invoke(members.goodsItemTitle, item) as? String
                        if (!title.isNullOrEmpty() && matches(title)) return true
                    }
                }
            }
        }
        if (members.commonGetter != null && invoke(members.hasCommon, additional) as? Boolean == true) {
            val common = invoke(members.commonGetter, additional)
            if (common != null) {
                val head = invoke(members.commonHeadText, common) as? String
                if (!head.isNullOrEmpty() && matches(head)) return true
                val title = invoke(members.commonTitle, common) as? String
                if (!title.isNullOrEmpty() && matches(title)) return true
                val desc1 = invoke(members.commonDesc1, common) as? String
                if (!desc1.isNullOrEmpty() && matches(desc1)) return true
                val badge = invoke(members.commonBadge, common) as? String
                if (!badge.isNullOrEmpty() && matches(badge)) return true
            }
        }
        if (members.upGetter != null && invoke(members.hasUp, additional) as? Boolean == true) {
            val up = invoke(members.upGetter, additional)
            if (up != null) {
                val title = invoke(members.upTitle, up) as? String
                if (!title.isNullOrEmpty() && matches(title)) return true
                val badge = invoke(members.upBadgeText, up) as? String
                if (!badge.isNullOrEmpty() && matches(badge)) return true
            }
        }
        return false
    }

    private fun streamDescriptionList(
        getter: Method?,
        extend: Any,
        descOrigText: Method,
        matches: (String) -> Boolean
    ): Boolean {
        if (getter == null) return false
        val descriptions = invoke(getter, extend) as? List<*> ?: return false
        for (index in descriptions.indices) {
            val description = descriptions[index] ?: continue
            val value = invoke(descOrigText, description) as? String
            if (!value.isNullOrEmpty() && matches(value)) return true
        }
        return false
    }

    // ---- 反射辅助 ----------------------------------------------------------

    internal fun invoke(method: Method?, target: Any?): Any? {
        if (method == null || target == null || !method.declaringClass.isInstance(target)) return null
        return runCatching { method.invoke(target) }.getOrNull()
    }

    private fun resolveIntConstants(
        loader: ClassLoader,
        className: String,
        fieldNames: List<String>,
        fallbacks: Collection<Int>
    ): Set<Int> {
        val fallbackList = fallbacks.toList()
        val typeClass = KavaMemberLookup.classOrNull(loader, className) ?: return fallbackList.toSet()
        return fieldNames.mapIndexed { index, name ->
            KavaMemberLookup.fieldOrNull(typeClass, name)
                ?.takeIf { it.isStatic && it.type == classOf<Int>() }
                ?.let { runCatching { it.getInt(null) }.getOrNull() }
                ?: fallbackList[index]
        }.toSet()
    }

    private fun resolveSingleIntConstant(
        loader: ClassLoader,
        className: String,
        fieldName: String,
        fallback: Int
    ): Int {
        val typeClass = KavaMemberLookup.classOrNull(loader, className) ?: return fallback
        return KavaMemberLookup.fieldOrNull(typeClass, fieldName)
            ?.takeIf { it.isStatic && it.type == classOf<Int>() }
            ?.let { runCatching { it.getInt(null) }.getOrNull() }
            ?: fallback
    }

    private fun defaultInstance(owner: Class<*>): Any? =
        KavaMemberLookup.methodOrNull(owner, "getDefaultInstance")
            ?.takeIf { it.isStatic && it.parameterCount == 0 && it.returnType == owner }
            ?.let { runCatching { it.invoke(null) }.getOrNull() }

    private fun objectGetter(owner: Class<*>, name: String): Method? =
        KavaMemberLookup.methodOrNull(owner, name)?.takeIf {
            !it.isStatic && it.parameterCount == 0 && !it.returnType.isPrimitive
        }

    private fun listGetter(owner: Class<*>, name: String): Method? =
        KavaMemberLookup.methodOrNull(owner, name)?.takeIf {
            !it.isStatic && it.parameterCount == 0 && it.returnType isSubclassOf classOf<List<*>>()
        }

    private fun stringNoArg(owner: Class<*>, name: String): Method? =
        KavaMemberLookup.methodOrNull(owner, name)?.takeIf {
            !it.isStatic && it.parameterCount == 0 && it.returnType == classOf<String>()
        }

    private fun booleanNoArg(owner: Class<*>, name: String): Method? =
        KavaMemberLookup.methodOrNull(owner, name)?.takeIf {
            !it.isStatic && it.parameterCount == 0 && it.returnType == classOf<Boolean>()
        }

    private fun intNoArg(owner: Class<*>, name: String): Method? =
        KavaMemberLookup.methodOrNull(owner, name)?.takeIf {
            !it.isStatic && it.parameterCount == 0 && it.returnType == classOf<Int>()
        }

    private fun longNoArg(owner: Class<*>, name: String): Method? =
        KavaMemberLookup.methodOrNull(owner, name)?.takeIf {
            !it.isStatic && it.parameterCount == 0 && it.returnType == classOf<Long>()
        }

    private val LOCKED_CHARGE = DynamicPurifyPolicy.Signals(lockedChargeOnly = true)
    private val PROMOTION = DynamicPurifyPolicy.Signals(promotion = true)
    private val NO_ITEM_MATCH = DynamicPurifyPolicy.Signals()
}
