// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.wire

import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.wire.ProtobufWireCodec.WIRE_TYPE_LENGTH_DELIMITED
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import java.lang.reflect.Modifier

/**
 * 零 `bapis` 依赖纯 KMP Wire 层协议适配器集合（[ReplyMainListWireAdapter] / [DynListWireAdapter] / [ViewUniteWireAdapter] / [KmpWireSchemaProber]），
 * 统一保持 copy-on-change（未改返回原 `ByteArray` `===`）并逐字节保留未知字段。
 */

// 1. ReplyMainListWireAdapter
internal data class ReplyWireSchema(
    val replyListFields: Set<Int> = DEFAULT_REPLY_LIST_FIELDS,
    val singleReplyFields: Set<Int> = DEFAULT_SINGLE_REPLY_FIELDS,
    val nestedRepliesField: Int = 1, val replyIdField: Int = 2, val replyOidField: Int = 3,
    val replyTypeField: Int = 4, val replyMidField: Int = 5, val replyMemberField: Int = 13,
    val replyContentField: Int = 12, val replyMemberV2Field: Int = 15, val contentMessageField: Int = 1,
    val memberMidField: Int = 1, val memberNameField: Int = 2, val memberLevelField: Int = 5,
    /** 旧 schema 曾误配为 6（Member#6 实为 official_verify_type_）；0 表示默认关闭嵌套读取。 */
    val memberLevelInfoField: Int = 0, val levelInfoCurrentField: Int = 1,
    val memberV2BasicField: Int = 1, val memberV2BasicMidField: Int = 1,
    val memberV2BasicNameField: Int = 2, val memberV2BasicLevelField: Int = 5
) {
    companion object {
        val DEFAULT_REPLY_LIST_FIELDS = setOf(2, 14) // replies(2), top_replies(14)
        val DEFAULT_SINGLE_REPLY_FIELDS = setOf(4, 5, 6) // up_top(4), admin_top(5), vote_top(6)
        val DEFAULT = ReplyWireSchema()
    }
}

internal data class ReplyWireSignal(
    val id: Long?, val oid: Long?, val type: Long?, val mid: Long?,
    val message: String?, val authorName: String?, val level: Int?, val nestedReplyCount: Int
)

internal object ReplyMainListWireAdapter {

    private data class MemberExtracted(val mid: Long? = null, val name: String? = null, val level: Int? = null)

    fun extractTopLevelReplies(bytes: ByteArray, schema: ReplyWireSchema = ReplyWireSchema.DEFAULT): List<ReplyWireSignal> =
        ArrayList<ReplyWireSignal>().also { out ->
            ProtobufWireCodec.forEachField(bytes) { s ->
                if (s.wireType == WIRE_TYPE_LENGTH_DELIMITED && (s.fieldNumber in schema.replyListFields || s.fieldNumber in schema.singleReplyFields)) {
                    extractReplySignal(bytes, s.payloadStart, s.payloadEnd, schema)?.let(out::add)
                }
                true
            }
        }

    fun extractReplySignal(
        bytes: ByteArray, start: Int = 0, end: Int = bytes.size, schema: ReplyWireSchema = ReplyWireSchema.DEFAULT
    ): ReplyWireSignal? {
        if (start < 0 || end < start || end > bytes.size) return null
        var id: Long? = null; var oid: Long? = null; var type: Long? = null; var mid: Long? = null
        var message: String? = null; var nestedCount = 0
        var mMid: Long? = null; var mName: String? = null; var mLevel: Int? = null
        var v2Mid: Long? = null; var v2Name: String? = null; var v2Level: Int? = null
        val ok = ProtobufWireCodec.forEachField(bytes, start, end - start) { s ->
            when {
                s.isVarint(schema.replyIdField) -> id = s.varintValue
                s.isVarint(schema.replyOidField) -> oid = s.varintValue
                s.isVarint(schema.replyTypeField) -> type = s.varintValue
                s.isVarint(schema.replyMidField) -> mid = s.varintValue
                s.isDelimited(schema.nestedRepliesField) -> nestedCount++
                s.isDelimited(schema.replyContentField) ->
                    ProtobufWireCodec.readLastUtf8Field(bytes, s.payloadStart, s.payloadLength, schema.contentMessageField)?.let { message = it }
                s.isDelimited(schema.replyMemberField) -> extractMember(bytes, s.payloadStart, s.payloadLength, schema).let {
                    mMid = it.mid ?: mMid; mName = it.name ?: mName; mLevel = it.level ?: mLevel
                }
                s.isDelimited(schema.replyMemberV2Field) -> extractMemberV2(bytes, s.payloadStart, s.payloadLength, schema).let {
                    v2Mid = it.mid ?: v2Mid; v2Name = it.name ?: v2Name; v2Level = it.level ?: v2Level
                }
            }
            true
        }
        if (!ok) return null
        return ReplyWireSignal(id, oid, type, mid ?: v2Mid ?: mMid, message, v2Name ?: mName, v2Level ?: mLevel, nestedCount)
    }

    fun filterReplies(
        bytes: ByteArray, schema: ReplyWireSchema = ReplyWireSchema.DEFAULT,
        filterNested: Boolean = true, maxDepth: Int = 3, shouldDrop: (ReplyWireSignal) -> Boolean
    ): ByteArray = ProtobufWireCodec.rewriteFields(bytes) { s ->
        if (s.wireType != WIRE_TYPE_LENGTH_DELIMITED || (s.fieldNumber !in schema.replyListFields && s.fieldNumber !in schema.singleReplyFields)) {
            return@rewriteFields WireRewriteAction.Keep
        }
        rewriteReplySlice(bytes, s, schema, if (filterNested) maxDepth else 0, shouldDrop)
    }

    private fun rewriteReplySlice(
        bytes: ByteArray, slice: WireFieldSlice, schema: ReplyWireSchema,
        remainingDepth: Int, shouldDrop: (ReplyWireSignal) -> Boolean
    ): WireRewriteAction {
        val signal = extractReplySignal(bytes, slice.payloadStart, slice.payloadEnd, schema) ?: return WireRewriteAction.Keep
        if (shouldDrop(signal)) return WireRewriteAction.Drop
        if (remainingDepth <= 0 || signal.nestedReplyCount == 0) return WireRewriteAction.Keep
        val updated = ProtobufWireCodec.rewriteSubMessageOrNullIfKeep(bytes, slice.payloadStart, slice.payloadLength) { child ->
            if (child.isDelimited(schema.nestedRepliesField)) rewriteReplySlice(bytes, child, schema, remainingDepth - 1, shouldDrop)
            else WireRewriteAction.Keep
        }
        return if (updated == null) WireRewriteAction.Keep else WireRewriteAction.ReplaceLengthDelimited(slice.fieldNumber, updated)
    }

    private fun readMemberFields(
        bytes: ByteArray, offset: Int, length: Int, midField: Int, nameField: Int, levelField: Int,
        levelInfoField: Int = 0, levelInfoCurrentField: Int = 0
    ): MemberExtracted {
        var mid: Long? = null; var name: String? = null; var level: Int? = null
        ProtobufWireCodec.forEachField(bytes, offset, length) { s ->
            when {
                s.fieldNumber == midField -> mid = s.varintOrUtf8Long(bytes) ?: mid
                s.isDelimited(nameField) -> name = s.utf8(bytes) ?: name
                s.isVarint(levelField) -> level = s.varintValue.toInt()
                levelInfoField > 0 && s.isDelimited(levelInfoField) ->
                    ProtobufWireCodec.readLastVarintField(bytes, s.payloadStart, s.payloadLength, levelInfoCurrentField)
                        ?.let { if (level == null) level = it.toInt() }
            }
            true
        }
        return MemberExtracted(mid, name, level)
    }

    private fun extractMember(bytes: ByteArray, offset: Int, length: Int, s: ReplyWireSchema) =
        readMemberFields(bytes, offset, length, s.memberMidField, s.memberNameField, s.memberLevelField, s.memberLevelInfoField, s.levelInfoCurrentField)

    private fun extractMemberV2(bytes: ByteArray, offset: Int, length: Int, schema: ReplyWireSchema): MemberExtracted {
        var extracted = MemberExtracted()
        ProtobufWireCodec.forEachField(bytes, offset, length) { s ->
            if (s.isDelimited(schema.memberV2BasicField)) {
                extracted = readMemberFields(bytes, s.payloadStart, s.payloadLength, schema.memberV2BasicMidField, schema.memberV2BasicNameField, schema.memberV2BasicLevelField)
            }
            true
        }
        return extracted
    }
}

// 2. DynListWireAdapter (DynAll / DynVideo)
internal data class DynWireSchema(
    val dynamicListField: Int = 1, val itemListField: Int = 1, val directItemFields: Set<Int> = emptySet(),
    val itemCardTypeField: Int = 1, val itemItemTypeField: Int = 2, val itemModulesField: Int = 3,
    val itemExtendField: Int = 4, val extendDynIdStrField: Int = 1, val extendOrigDescField: Int = 6,
    val extendOrigNameField: Int = 4, val extendUidField: Int = 14, val extendDescField: Int = 7,
    val moduleTypeField: Int = 1, val moduleAuthorField: Int = 2, val moduleDynamicField: Int = 5,
    val moduleDescField: Int = 4, val descriptionTextField: Int = 1, val moduleDescTextField: Int = 1,
    val moduleDescPlainTextField: Int = 3, val authorDirectMidField: Int = 1, val authorUserField: Int = 3,
    val authorMidField: Int = 1, val authorNameField: Int = 2
) {
    companion object { val DEFAULT = DynWireSchema() }
}

internal data class DynWireItemSignal(
    val cardType: Long?, val itemType: Long?, val dynamicId: String?, val authorName: String?,
    val authorUid: Long?, val moduleTypes: List<Int>, val texts: List<String>
)

internal object DynListWireAdapter {

    fun extractDynamicItems(bytes: ByteArray, schema: DynWireSchema = DynWireSchema.DEFAULT): List<DynWireItemSignal> =
        ArrayList<DynWireItemSignal>().also { items ->
            ProtobufWireCodec.forEachField(bytes) { s ->
                if (s.wireType == WIRE_TYPE_LENGTH_DELIMITED) when {
                    s.fieldNumber == schema.dynamicListField ->
                        ProtobufWireCodec.forEachField(bytes, s.payloadStart, s.payloadLength) { ls ->
                            if (ls.isDelimited(schema.itemListField)) extractItemSignal(bytes, ls.payloadStart, ls.payloadEnd, schema)?.let(items::add)
                            true
                        }
                    s.fieldNumber in schema.directItemFields ->
                        extractItemSignal(bytes, s.payloadStart, s.payloadEnd, schema)?.let(items::add)
                }
                true
            }
        }

    fun extractItemSignal(
        bytes: ByteArray, start: Int = 0, end: Int = bytes.size, schema: DynWireSchema = DynWireSchema.DEFAULT
    ): DynWireItemSignal? {
        if (start < 0 || end < start || end > bytes.size) return null
        var cardType: Long? = null; var itemType: Long? = null; var dynId: String? = null
        var authorName: String? = null; var authorUid: Long? = null
        val moduleTypes = ArrayList<Int>(); val texts = ArrayList<String>()
        val ok = ProtobufWireCodec.forEachField(bytes, start, end - start) { s ->
            when {
                s.isVarint(schema.itemCardTypeField) -> cardType = s.varintValue
                s.isVarint(schema.itemItemTypeField) -> itemType = s.varintValue
                s.isDelimited(schema.itemModulesField) -> extractModule(bytes, s.payloadStart, s.payloadLength, schema, moduleTypes, texts) { n, u ->
                    if (authorName == null && n != null) authorName = n
                    if (authorUid == null && u != null) authorUid = u
                }
                s.isDelimited(schema.itemExtendField) -> ProtobufWireCodec.forEachField(bytes, s.payloadStart, s.payloadLength) { ext ->
                    when {
                        ext.isDelimited(schema.extendDynIdStrField) -> dynId = ext.utf8(bytes) ?: dynId
                        ext.isDelimited(schema.extendOrigNameField) -> authorName = ext.utf8(bytes) ?: authorName
                        ext.fieldNumber == schema.extendUidField -> ext.varintOrUtf8Long(bytes)?.let { authorUid = it }
                        (ext.fieldNumber == schema.extendOrigDescField || (schema.extendDescField > 0 && ext.fieldNumber == schema.extendDescField)) &&
                            ext.wireType == WIRE_TYPE_LENGTH_DELIMITED ->
                            ProtobufWireCodec.readLastUtf8Field(bytes, ext.payloadStart, ext.payloadLength, schema.descriptionTextField)?.let(texts::add)
                    }
                    true
                }
            }
            true
        }
        return if (ok) DynWireItemSignal(cardType, itemType, dynId, authorName, authorUid, moduleTypes, texts) else null
    }

    fun filterDynamicList(
        bytes: ByteArray, schema: DynWireSchema = DynWireSchema.DEFAULT, shouldDrop: (DynWireItemSignal) -> Boolean
    ): ByteArray {
        fun dropIfMatched(slice: WireFieldSlice) =
            extractItemSignal(bytes, slice.payloadStart, slice.payloadEnd, schema)?.let {
                if (shouldDrop(it)) WireRewriteAction.Drop else WireRewriteAction.Keep
            } ?: WireRewriteAction.Keep
        return ProtobufWireCodec.rewriteFields(bytes) { s ->
            if (s.wireType != WIRE_TYPE_LENGTH_DELIMITED) return@rewriteFields WireRewriteAction.Keep
            when {
                s.fieldNumber == schema.dynamicListField ->
                    ProtobufWireCodec.rewriteSubMessageOrNullIfKeep(bytes, s.payloadStart, s.payloadLength) { ls ->
                        if (ls.isDelimited(schema.itemListField)) dropIfMatched(ls) else WireRewriteAction.Keep
                    }?.let { WireRewriteAction.ReplaceLengthDelimited(s.fieldNumber, it) } ?: WireRewriteAction.Keep
                s.fieldNumber in schema.directItemFields -> dropIfMatched(s)
                else -> WireRewriteAction.Keep
            }
        }
    }

    private fun extractModule(
        bytes: ByteArray, offset: Int, length: Int, schema: DynWireSchema,
        moduleTypes: MutableList<Int>, texts: MutableList<String>, onAuthor: (String?, Long?) -> Unit
    ) {
        ProtobufWireCodec.forEachField(bytes, offset, length) { s ->
            when {
                s.isVarint(schema.moduleTypeField) -> moduleTypes.add(s.varintValue.toInt())
                s.isDelimited(schema.moduleAuthorField) -> extractAuthor(bytes, s.payloadStart, s.payloadLength, schema, onAuthor)
                s.isDelimited(schema.moduleDescField) -> {
                    var extracted = false; var fallback: String? = null
                    ProtobufWireCodec.forEachField(bytes, s.payloadStart, s.payloadLength) { d ->
                        if (d.isDelimited(schema.moduleDescTextField)) {
                            ProtobufWireCodec.readLastUtf8Field(bytes, d.payloadStart, d.payloadLength, schema.descriptionTextField)
                                ?.let { texts.add(it); extracted = true }
                        } else if (!extracted && schema.moduleDescPlainTextField > 0 && d.isDelimited(schema.moduleDescPlainTextField)) {
                            fallback = d.utf8(bytes)
                        }
                        true
                    }
                    if (!extracted) fallback?.let(texts::add)
                }
                s.isDelimited(schema.moduleDynamicField) -> ProtobufWireCodec.forEachField(bytes, s.payloadStart, s.payloadLength) { d ->
                    if (d.wireType == WIRE_TYPE_LENGTH_DELIMITED) {
                        ProtobufWireCodec.readLastUtf8Field(bytes, d.payloadStart, d.payloadLength, schema.descriptionTextField)?.let(texts::add)
                    }
                    true
                }
            }
            true
        }
    }

    private fun extractAuthor(bytes: ByteArray, offset: Int, length: Int, schema: DynWireSchema, onAuthor: (String?, Long?) -> Unit) {
        var name: String? = null; var uid: Long? = null; var directMid: Long? = null
        ProtobufWireCodec.forEachField(bytes, offset, length) { s ->
            when {
                schema.authorDirectMidField > 0 && s.isVarint(schema.authorDirectMidField) -> directMid = s.varintValue
                s.isDelimited(schema.authorUserField) -> ProtobufWireCodec.forEachField(bytes, s.payloadStart, s.payloadLength) { u ->
                    when {
                        u.isVarint(schema.authorMidField) -> uid = u.varintValue
                        u.isDelimited(schema.authorNameField) -> name = u.utf8(bytes) ?: name
                    }
                    true
                }
            }
            true
        }
        onAuthor(name, uid ?: directMid)
    }
}

// 3. ViewUniteWireAdapter (ViewUnite / PlayViewUnite)
internal data class ViewUniteWireSchema(
    val viewBaseField: Int = 1, val arcField: Int = 2, val ownerField: Int = 4, val tabField: Int = 5,
    val ecodeField: Int = 8, val ecodeConfigField: Int = 9, val supplementField: Int = 6,
    val tabModuleListField: Int = 1, val tabModuleIntroductionField: Int = 2,
    val introductionModulesField: Int = 2, val moduleTypeField: Int = 1,
    val playVodInfoField: Int = 1, val playSupplementField: Int = 5
) {
    companion object { val DEFAULT = ViewUniteWireSchema() }
}

internal data class ViewUniteWireSummary(
    val topLevelFieldNumbers: Set<Int>, val hasViewBase: Boolean, val hasArc: Boolean, val hasOwner: Boolean,
    val hasTab: Boolean, val hasSupplement: Boolean, val hasPlayVodInfo: Boolean, val ecode: Long?, val tabModuleTypes: List<Int>
)

internal object ViewUniteWireAdapter {

    fun extractSummary(
        bytes: ByteArray, schema: ViewUniteWireSchema = ViewUniteWireSchema.DEFAULT, isPlayView: Boolean = false
    ): ViewUniteWireSummary? {
        val fields = LinkedHashSet<Int>(); val moduleTypes = ArrayList<Int>()
        var hasViewBase = false; var hasArc = false; var hasOwner = false
        var hasTab = false; var hasSupplement = false; var hasPlayVodInfo = false; var ecode: Long? = null
        val tabPath = intArrayOf(schema.tabModuleListField, schema.tabModuleIntroductionField, schema.introductionModulesField)
        val ok = ProtobufWireCodec.forEachField(bytes) { s ->
            fields.add(s.fieldNumber)
            if (isPlayView) {
                if (s.isDelimited(schema.playVodInfoField)) hasPlayVodInfo = true
                if (s.isDelimited(schema.playSupplementField)) hasSupplement = true
            } else when {
                s.isDelimited(schema.viewBaseField) -> hasViewBase = true
                s.isDelimited(schema.arcField) -> hasArc = true
                s.isDelimited(schema.ownerField) -> hasOwner = true
                s.isDelimited(schema.tabField) -> {
                    hasTab = true
                    ProtobufWireCodec.forEachAtPath(bytes, s.payloadStart, s.payloadLength, tabPath) { mod ->
                        moduleTypes.add(ProtobufWireCodec.readLastVarintField(bytes, mod.payloadStart, mod.payloadLength, schema.moduleTypeField)?.toInt() ?: 0)
                    }
                }
                s.isVarint(schema.ecodeField) -> ecode = s.varintValue
                s.isDelimited(schema.supplementField) -> hasSupplement = true
            }
            true
        }
        return if (ok) ViewUniteWireSummary(fields, hasViewBase, hasArc, hasOwner, hasTab, hasSupplement, hasPlayVodInfo, ecode, moduleTypes) else null
    }

    fun filterTabModules(
        bytes: ByteArray, schema: ViewUniteWireSchema = ViewUniteWireSchema.DEFAULT,
        shouldDropModule: (moduleType: Int, moduleSlice: WireFieldSlice) -> Boolean
    ): ByteArray = ProtobufWireCodec.rewriteAtPath(
        bytes, intArrayOf(schema.tabField, schema.tabModuleListField, schema.tabModuleIntroductionField), schema.introductionModulesField
    ) { mod ->
        val modType = ProtobufWireCodec.readLastVarintField(bytes, mod.payloadStart, mod.payloadLength, schema.moduleTypeField)?.toInt() ?: 0
        if (shouldDropModule(modType, mod)) WireRewriteAction.Drop else WireRewriteAction.Keep
    }

    fun rewriteTargetFields(bytes: ByteArray, targetFieldNumbers: Set<Int>, transform: (WireFieldSlice) -> WireRewriteAction): ByteArray =
        if (targetFieldNumbers.isEmpty()) bytes else ProtobufWireCodec.rewriteFields(bytes) { if (it.fieldNumber in targetFieldNumbers) transform(it) else WireRewriteAction.Keep }

    fun stripTopLevelFields(bytes: ByteArray, dropFieldNumbers: Set<Int>): ByteArray =
        rewriteTargetFields(bytes, dropFieldNumbers) { WireRewriteAction.Drop }
}

// 4. KmpWireSchemaProber (运行期 *_FIELD_NUMBER 探针，fail-closed 回退已验真默认)
internal object KmpWireSchemaProber {
    private const val MAX_PROTO_FIELD_NUMBER = ProtobufWireCodec.MAX_FIELD_NUMBER
    private class Abort : RuntimeException()

    private inline fun <T> probing(loader: ClassLoader, fallback: T, block: Scope.() -> T): T =
        try { Scope(loader).block() } catch (_: Throwable) { fallback }

    private class Scope(private val loader: ClassLoader) {
        fun cls(name: String): Class<*>? = KavaMemberLookup.classOrNull(loader, name)
        fun Class<*>?.num(stem: String, defaultValue: Int): Int {
            if (this == null) return defaultValue
            val f = KavaMemberLookup.publicFieldOrNull(this, "${stem}_FIELD_NUMBER") ?: return defaultValue
            if (!Modifier.isStatic(f.modifiers) || !Modifier.isFinal(f.modifiers) || f.type != Int::class.javaPrimitiveType) throw Abort()
            return runCatching { f.getInt(null) }.getOrNull()?.takeIf { it in 1..MAX_PROTO_FIELD_NUMBER } ?: throw Abort()
        }
        fun Class<*>?.optNum(stem: String, defaultValue: Int): Int = if (defaultValue > 0) num(stem, defaultValue) else 0
        fun requireDistinct(vararg v: Int) { if (v.any { it !in 1..MAX_PROTO_FIELD_NUMBER } || v.distinct().size != v.size) throw Abort() }
        fun requireNoConflict(optional: Int, vararg others: Int) { if (optional > 0 && optional in others) throw Abort() }
    }

    fun probeReplySchema(loader: ClassLoader, fallback: ReplyWireSchema = ReplyWireSchema.DEFAULT): ReplyWireSchema = probing(loader, fallback) {
        val f = fallback
        val pkg = "com.bapis.bilibili.main.community.reply.v1"
        val mainList = cls("$pkg.MainListReply"); val replyInfo = cls("$pkg.ReplyInfo"); val content = cls("$pkg.Content")
        val member = cls("$pkg.Member"); val memberV2 = cls("$pkg.MemberV2"); val memberV2Basic = cls("$pkg.MemberV2\$Basic")
        val replies = mainList.num("REPLIES", 2); val topReplies = mainList.num("TOP_REPLIES", 14)
        val upTop = mainList.num("UP_TOP", 4); val adminTop = mainList.num("ADMIN_TOP", 5); val voteTop = mainList.num("VOTE_TOP", 6)
        requireDistinct(replies, topReplies, upTop, adminTop, voteTop)
        val nested = replyInfo.num("REPLIES", f.nestedRepliesField); val id = replyInfo.num("ID", f.replyIdField)
        val oid = replyInfo.num("OID", f.replyOidField); val type = replyInfo.num("TYPE", f.replyTypeField); val mid = replyInfo.num("MID", f.replyMidField)
        val mem = replyInfo.num("MEMBER", f.replyMemberField); val cnt = replyInfo.num("CONTENT", f.replyContentField); val memV2 = replyInfo.num("MEMBER_V2", f.replyMemberV2Field)
        requireDistinct(nested, id, oid, type, mid, mem, cnt, memV2)
        val mMid = member.num("MID", f.memberMidField); val mName = member.num("NAME", f.memberNameField); val mLevel = member.num("LEVEL", f.memberLevelField)
        requireDistinct(mMid, mName, mLevel); requireNoConflict(f.memberLevelInfoField, mMid, mName, mLevel)
        val v2Mid = memberV2Basic.num("MID", f.memberV2BasicMidField); val v2Name = memberV2Basic.num("NAME", f.memberV2BasicNameField); val v2Level = memberV2Basic.num("LEVEL", f.memberV2BasicLevelField)
        requireDistinct(v2Mid, v2Name, v2Level)
        f.copy(
            replyListFields = setOf(replies, topReplies), singleReplyFields = setOf(upTop, adminTop, voteTop),
            nestedRepliesField = nested, replyIdField = id, replyOidField = oid, replyTypeField = type, replyMidField = mid,
            replyMemberField = mem, replyContentField = cnt, replyMemberV2Field = memV2, contentMessageField = content.num("MESSAGE", f.contentMessageField),
            memberMidField = mMid, memberNameField = mName, memberLevelField = mLevel,
            memberV2BasicField = memberV2.num("BASIC", f.memberV2BasicField), memberV2BasicMidField = v2Mid, memberV2BasicNameField = v2Name, memberV2BasicLevelField = v2Level
        )
    }

    fun probeDynSchema(loader: ClassLoader, fallback: DynWireSchema = DynWireSchema.DEFAULT): DynWireSchema = probing(loader, fallback) {
        val f = fallback
        val pkg = "com.bapis.bilibili.app.dynamic.v2"
        val dynAll = cls("$pkg.DynAllReply"); val dynList = cls("$pkg.DynamicList"); val dynItem = cls("$pkg.DynamicItem")
        val extend = cls("$pkg.Extend"); val module = cls("$pkg.Module"); val moduleDesc = cls("$pkg.ModuleDesc")
        val description = cls("$pkg.Description"); val moduleAuthor = cls("$pkg.ModuleAuthor"); val userInfo = cls("$pkg.UserInfo")
        val cardType = dynItem.num("CARD_TYPE", f.itemCardTypeField); val itemType = dynItem.num("ITEM_TYPE", f.itemItemTypeField)
        val modules = dynItem.num("MODULES", f.itemModulesField); val itemExtend = dynItem.num("EXTEND", f.itemExtendField)
        requireDistinct(cardType, itemType, modules, itemExtend)
        val dynIdStr = extend.num("DYN_ID_STR", f.extendDynIdStrField); val origDesc = extend.num("ORIG_DESC", f.extendOrigDescField)
        val origName = extend.num("ORIG_NAME", f.extendOrigNameField); val uid = extend.num("UID", f.extendUidField); val extDesc = extend.optNum("DESC", f.extendDescField)
        requireDistinct(dynIdStr, origDesc, origName, uid); requireNoConflict(extDesc, dynIdStr, origDesc, origName, uid)
        val modType = module.num("MODULE_TYPE", f.moduleTypeField); val modAuthor = module.num("MODULE_AUTHOR", f.moduleAuthorField)
        val modDyn = module.num("MODULE_DYNAMIC", f.moduleDynamicField); val modDesc = module.num("MODULE_DESC", f.moduleDescField)
        requireDistinct(modType, modAuthor, modDyn, modDesc)
        val modDescItems = moduleDesc.num("DESC", f.moduleDescTextField); val modDescPlain = moduleDesc.optNum("TEXT", f.moduleDescPlainTextField)
        requireNoConflict(modDescPlain, modDescItems)
        val directMid = moduleAuthor.optNum("MID", f.authorDirectMidField); val authorUser = moduleAuthor.num("AUTHOR", f.authorUserField)
        requireNoConflict(directMid, authorUser)
        val userMid = userInfo.num("MID", f.authorMidField); val userName = userInfo.num("NAME", f.authorNameField)
        requireDistinct(userMid, userName)
        f.copy(
            dynamicListField = dynAll.num("DYNAMIC_LIST", f.dynamicListField), itemListField = dynList.num("LIST", f.itemListField),
            itemCardTypeField = cardType, itemItemTypeField = itemType, itemModulesField = modules, itemExtendField = itemExtend,
            extendDynIdStrField = dynIdStr, extendOrigDescField = origDesc, extendOrigNameField = origName, extendUidField = uid, extendDescField = extDesc,
            moduleTypeField = modType, moduleAuthorField = modAuthor, moduleDynamicField = modDyn, moduleDescField = modDesc,
            descriptionTextField = description.num("TEXT", f.descriptionTextField), moduleDescTextField = modDescItems, moduleDescPlainTextField = modDescPlain,
            authorDirectMidField = directMid, authorUserField = authorUser, authorMidField = userMid, authorNameField = userName
        )
    }

    fun probeViewUniteSchema(loader: ClassLoader, fallback: ViewUniteWireSchema = ViewUniteWireSchema.DEFAULT): ViewUniteWireSchema = probing(loader, fallback) {
        val f = fallback
        val v1 = "com.bapis.bilibili.app.viewunite.v1"
        val viewReply = cls("$v1.ViewReply"); val tab = cls("$v1.Tab"); val tabModule = cls("$v1.TabModule")
        val introTab = cls("$v1.IntroductionTab"); val commonModule = cls("com.bapis.bilibili.app.viewunite.common.Module")
        val playView = cls("com.bapis.bilibili.app.playerunite.v1.PlayViewUniteReply")
        val viewBase = viewReply.num("VIEW_BASE", f.viewBaseField); val arc = viewReply.num("ARC", f.arcField); val owner = viewReply.num("OWNER", f.ownerField)
        val tabF = viewReply.num("TAB", f.tabField); val ecode = viewReply.num("ECODE", f.ecodeField)
        val ecodeCfg = viewReply.num("ECODE_CONFIG", f.ecodeConfigField); val supp = viewReply.num("SUPPLEMENT", f.supplementField)
        requireDistinct(viewBase, arc, owner, tabF, ecode, ecodeCfg, supp)
        val playVod = playView.num("VOD_INFO", f.playVodInfoField); val playSupp = playView.num("SUPPLEMENT", f.playSupplementField)
        requireDistinct(playVod, playSupp)
        f.copy(
            viewBaseField = viewBase, arcField = arc, ownerField = owner, tabField = tabF, ecodeField = ecode, ecodeConfigField = ecodeCfg, supplementField = supp,
            tabModuleListField = tab.num("TAB_MODULE", f.tabModuleListField), tabModuleIntroductionField = tabModule.num("INTRODUCTION", f.tabModuleIntroductionField),
            introductionModulesField = introTab.num("MODULES", f.introductionModulesField), moduleTypeField = commonModule.num("TYPE", f.moduleTypeField),
            playVodInfoField = playVod, playSupplementField = playSupp
        )
    }
}
