// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.wire

import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.CommentDislikeAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import java.lang.reflect.Modifier

/**
 * Clears `ReplyControl.is_folded_reply` strictly when `ReplyControl.action == 2` (disliked by the
 * current user) on raw protobuf wire bytes, preserving `action == 2`, unrelated fields, and
 * non-disliked platform-folded comments.
 *
 * Field numbers are resolved from the host's generated protobuf classes at install time.
 * Zero `bapis` compile dependency; copy-on-change returns the exact input reference when unchanged.
 */
internal class CommentDislikeFoldWireFilter(
    private val listFields: Set<Int>,
    private val singleFields: Set<Int>,
    private val replyControlField: Int,
    private val nestedRepliesField: Int,
    private val actionField: Int,
    private val isFoldedReplyField: Int
) {
    fun rewrite(bytes: ByteArray): ByteArray =
        rewriteContainer(bytes, 0, bytes.size, listFields, singleFields, depth = 0) ?: bytes

    private fun rewriteContainer(
        bytes: ByteArray,
        offset: Int,
        length: Int,
        lists: Set<Int>,
        singles: Set<Int>,
        depth: Int
    ): ByteArray? {
        if (depth >= MAX_DEPTH) return null
        return ProtobufWireCodec.rewriteSubMessageOrNullIfKeep(bytes, offset, length) { slice ->
            if (slice.wireType == ProtobufWireCodec.WIRE_TYPE_LENGTH_DELIMITED &&
                (slice.fieldNumber in lists || slice.fieldNumber in singles)
            ) {
                rewriteReplyInfo(bytes, slice.payloadStart, slice.payloadLength, depth)
                    ?.let { WireRewriteAction.ReplaceLengthDelimited(slice.fieldNumber, it) }
                    ?: WireRewriteAction.Keep
            } else {
                WireRewriteAction.Keep
            }
        }
    }

    private fun rewriteReplyInfo(bytes: ByteArray, offset: Int, length: Int, depth: Int): ByteArray? {
        val (mergedAction, mergedFolded) = readMergedControlState(bytes, offset, length)
        val shouldClearFold = mergedAction == CommentDislikeAdapter.ACTION_DISLIKED && mergedFolded != 0L
        return ProtobufWireCodec.rewriteSubMessageOrNullIfKeep(bytes, offset, length) { slice ->
            when {
                shouldClearFold && slice.isDelimited(replyControlField) ->
                    clearFoldFlag(bytes, slice.payloadStart, slice.payloadLength)
                        ?.let { WireRewriteAction.ReplaceLengthDelimited(slice.fieldNumber, it) }
                        ?: WireRewriteAction.Keep
                depth + 1 < MAX_DEPTH && slice.isDelimited(nestedRepliesField) ->
                    rewriteReplyInfo(bytes, slice.payloadStart, slice.payloadLength, depth + 1)
                        ?.let { WireRewriteAction.ReplaceLengthDelimited(slice.fieldNumber, it) }
                        ?: WireRewriteAction.Keep
                else -> WireRewriteAction.Keep
            }
        }
    }

    private fun readMergedControlState(bytes: ByteArray, offset: Int, length: Int): Pair<Long, Long> {
        var action = 0L
        var folded = 0L
        var innerOk = true
        val valid = ProtobufWireCodec.forEachField(bytes, offset, length) { slice ->
            if (slice.isDelimited(replyControlField)) {
                val ok = ProtobufWireCodec.forEachField(bytes, slice.payloadStart, slice.payloadLength) { f ->
                    when {
                        f.isVarint(actionField) -> action = f.varintValue
                        f.isVarint(isFoldedReplyField) -> folded = f.varintValue
                    }
                    true
                }
                if (!ok) innerOk = false
                ok
            } else {
                true
            }
        }
        return if (valid && innerOk) action to folded else 0L to 0L
    }

    private fun clearFoldFlag(bytes: ByteArray, offset: Int, length: Int): ByteArray? =
        ProtobufWireCodec.rewriteSubMessageOrNullIfKeep(bytes, offset, length) { slice ->
            if (slice.isVarint(isFoldedReplyField) && slice.varintValue != 0L) {
                WireRewriteAction.Drop
            } else {
                WireRewriteAction.Keep
            }
        }

    companion object {
        const val MAX_DEPTH = 3
        private const val MAX_FIELD_NUMBER = ProtobufWireCodec.MAX_FIELD_NUMBER

        fun resolve(
            replyClass: Class<*>,
            replyInfoClass: Class<*>,
            replyControlClass: Class<*>,
            listFieldConsts: List<String>,
            singleFieldConsts: List<String>
        ): CommentDislikeFoldWireFilter? = runCatching {
            val replyControl = fieldNumber(replyInfoClass, "REPLY_CONTROL_FIELD_NUMBER") ?: return@runCatching null
            val nestedReplies = fieldNumber(replyInfoClass, "REPLIES_FIELD_NUMBER") ?: return@runCatching null
            if (replyControl == nestedReplies) return@runCatching null
            val action = fieldNumber(replyControlClass, "ACTION_FIELD_NUMBER") ?: return@runCatching null
            val isFolded = fieldNumber(replyControlClass, "IS_FOLDED_REPLY_FIELD_NUMBER") ?: return@runCatching null
            if (action == isFolded) return@runCatching null

            val lists = listFieldConsts.mapNotNull { fieldNumber(replyClass, it) }.toSet()
            val singles = singleFieldConsts.mapNotNull { fieldNumber(replyClass, it) }.toSet()
            if (lists.isEmpty() && singles.isEmpty()) return@runCatching null
            if (lists.intersect(singles).isNotEmpty()) return@runCatching null

            CommentDislikeFoldWireFilter(
                listFields = lists,
                singleFields = singles,
                replyControlField = replyControl,
                nestedRepliesField = nestedReplies,
                actionField = action,
                isFoldedReplyField = isFolded
            )
        }.getOrNull()

        private fun fieldNumber(owner: Class<*>, name: String): Int? =
            KavaMemberLookup.fieldOrNull(owner, name)?.takeIf {
                it.type == Int::class.javaPrimitiveType &&
                    Modifier.isStatic(it.modifiers) &&
                    Modifier.isFinal(it.modifiers)
            }?.getInt(null)?.takeIf { it in 1..MAX_FIELD_NUMBER }
    }
}
