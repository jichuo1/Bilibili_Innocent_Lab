package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.CommentDislikeAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.wire.CommentDislikeFoldWireFilter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.wire.ProtobufWireCodec
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentReportUnblockPolicy
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentActionsIssue54Test {

    // Fixture protobuf shapes matching host reply.v1 generated field constants.
    class FakeReplyControl {
        companion object {
            const val ACTION_FIELD_NUMBER = 1
            const val IS_FOLDED_REPLY_FIELD_NUMBER = 11
        }
    }

    class FakeReplyInfo {
        companion object {
            const val REPLIES_FIELD_NUMBER = 6
            const val REPLY_CONTROL_FIELD_NUMBER = 12
        }
    }

    class FakeMainListReply {
        companion object {
            const val REPLIES_FIELD_NUMBER = 2
            const val TOP_REPLIES_FIELD_NUMBER = 3
            const val UP_TOP_FIELD_NUMBER = 4
            const val ADMIN_TOP_FIELD_NUMBER = 5
            const val VOTE_TOP_FIELD_NUMBER = 6
        }
    }

    private fun buildControl(action: Long?, isFolded: Boolean?, extraTag: Int? = null, extraVal: Long? = null): ByteArray {
        val buf = ProtobufWireCodec.ByteBuf()
        if (action != null) buf.writeVarintField(FakeReplyControl.ACTION_FIELD_NUMBER, action)
        if (isFolded != null) buf.writeVarintField(FakeReplyControl.IS_FOLDED_REPLY_FIELD_NUMBER, if (isFolded) 1L else 0L)
        if (extraTag != null && extraVal != null) buf.writeVarintField(extraTag, extraVal)
        return buf.toByteArray()
    }

    private fun buildReply(id: Long, control: ByteArray?, nested: List<ByteArray> = emptyList(), splitControl: ByteArray? = null): ByteArray {
        val buf = ProtobufWireCodec.ByteBuf()
        buf.writeVarintField(1, id)
        if (control != null) buf.writeLengthDelimited(FakeReplyInfo.REPLY_CONTROL_FIELD_NUMBER, control)
        if (splitControl != null) buf.writeLengthDelimited(FakeReplyInfo.REPLY_CONTROL_FIELD_NUMBER, splitControl)
        nested.forEach { buf.writeLengthDelimited(FakeReplyInfo.REPLIES_FIELD_NUMBER, it) }
        return buf.toByteArray()
    }

    private fun readControl(replyBytes: ByteArray): Pair<Long?, Long?> {
        var action: Long? = null
        var folded: Long? = null
        ProtobufWireCodec.forEachField(replyBytes) { slice ->
            if (slice.isDelimited(FakeReplyInfo.REPLY_CONTROL_FIELD_NUMBER)) {
                ProtobufWireCodec.forEachField(replyBytes, slice.payloadStart, slice.payloadLength) { f ->
                    if (f.isVarint(FakeReplyControl.ACTION_FIELD_NUMBER)) action = f.varintValue
                    if (f.isVarint(FakeReplyControl.IS_FOLDED_REPLY_FIELD_NUMBER)) folded = f.varintValue
                    true
                }
            }
            true
        }
        return action to folded
    }

    @Test
    fun `wire filter clears is_folded_reply only when action equals 2 and preserves action and unknown fields`() {
        val filter = requireNotNull(
            CommentDislikeFoldWireFilter.resolve(
                FakeMainListReply::class.java,
                FakeReplyInfo::class.java,
                FakeReplyControl::class.java,
                listOf("REPLIES_FIELD_NUMBER", "TOP_REPLIES_FIELD_NUMBER"),
                listOf("UP_TOP_FIELD_NUMBER", "ADMIN_TOP_FIELD_NUMBER", "VOTE_TOP_FIELD_NUMBER")
            )
        )
        val dislikedFolded = buildReply(101L, buildControl(action = 2L, isFolded = true, extraTag = 99, extraVal = 42L))
        val normalFolded = buildReply(102L, buildControl(action = 0L, isFolded = true))
        val likedFolded = buildReply(103L, buildControl(action = 1L, isFolded = true))
        val nestedDisliked = buildReply(
            104L,
            buildControl(action = 0L, isFolded = false),
            nested = listOf(buildReply(204L, buildControl(action = 2L, isFolded = true)))
        )

        val mainBuf = ProtobufWireCodec.ByteBuf()
        mainBuf.writeLengthDelimited(FakeMainListReply.REPLIES_FIELD_NUMBER, dislikedFolded)
        mainBuf.writeLengthDelimited(FakeMainListReply.REPLIES_FIELD_NUMBER, normalFolded)
        mainBuf.writeLengthDelimited(FakeMainListReply.REPLIES_FIELD_NUMBER, likedFolded)
        mainBuf.writeLengthDelimited(FakeMainListReply.UP_TOP_FIELD_NUMBER, nestedDisliked)
        val original = mainBuf.toByteArray()

        val updated = filter.rewrite(original)
        assertNotSame(original, updated)

        val replies = ArrayList<ByteArray>()
        var upTop: ByteArray? = null
        ProtobufWireCodec.forEachField(updated) { slice ->
            if (slice.isDelimited(FakeMainListReply.REPLIES_FIELD_NUMBER)) {
                replies += updated.copyOfRange(slice.payloadStart, slice.payloadEnd)
            } else if (slice.isDelimited(FakeMainListReply.UP_TOP_FIELD_NUMBER)) {
                upTop = updated.copyOfRange(slice.payloadStart, slice.payloadEnd)
            }
            true
        }
        assertEquals(3, replies.size)
        // Disliked comment: action=2 kept, is_folded_reply cleared, unknown field 99=42 kept.
        assertEquals(2L to null, readControl(replies[0]))
        var extra: Long? = null
        ProtobufWireCodec.forEachField(replies[0]) { s ->
            if (s.isDelimited(FakeReplyInfo.REPLY_CONTROL_FIELD_NUMBER)) {
                extra = ProtobufWireCodec.readLastVarintField(replies[0], s.payloadStart, s.payloadLength, 99)
            }
            true
        }
        assertEquals(42L, extra)
        // Non-disliked platform-folded comments remain folded.
        assertEquals(0L to 1L, readControl(replies[1]))
        assertEquals(1L to 1L, readControl(replies[2]))
        // Nested sub-reply under UP_TOP was also unfolded while parent remained intact.
        var nestedChild: ByteArray? = null
        ProtobufWireCodec.forEachField(requireNotNull(upTop)) { s ->
            if (s.isDelimited(FakeReplyInfo.REPLIES_FIELD_NUMBER)) {
                nestedChild = upTop!!.copyOfRange(s.payloadStart, s.payloadEnd)
            }
            true
        }
        assertEquals(2L to null, readControl(requireNotNull(nestedChild)))
    }

    @Test
    fun `wire filter returns exact input reference when unchanged or malformed`() {
        val filter = requireNotNull(
            CommentDislikeFoldWireFilter.resolve(
                FakeMainListReply::class.java,
                FakeReplyInfo::class.java,
                FakeReplyControl::class.java,
                listOf("REPLIES_FIELD_NUMBER"),
                emptyList()
            )
        )
        val cleanBuf = ProtobufWireCodec.ByteBuf()
        cleanBuf.writeLengthDelimited(FakeMainListReply.REPLIES_FIELD_NUMBER, buildReply(1L, buildControl(action = 2L, isFolded = false)))
        cleanBuf.writeLengthDelimited(FakeMainListReply.REPLIES_FIELD_NUMBER, buildReply(2L, buildControl(action = 0L, isFolded = true)))
        val clean = cleanBuf.toByteArray()
        assertSame(clean, filter.rewrite(clean))

        val malformed = byteArrayOf(0x12.toByte(), 0x7F.toByte(), 0x01.toByte())
        assertSame(malformed, filter.rewrite(malformed))
    }

    @Test
    fun `wire filter handles split merged reply_control occurrences`() {
        val filter = requireNotNull(
            CommentDislikeFoldWireFilter.resolve(
                FakeMainListReply::class.java,
                FakeReplyInfo::class.java,
                FakeReplyControl::class.java,
                listOf("REPLIES_FIELD_NUMBER"),
                emptyList()
            )
        )
        val split = buildReply(
            55L,
            buildControl(action = null, isFolded = true),
            splitControl = buildControl(action = 2L, isFolded = null)
        )
        val mainBuf = ProtobufWireCodec.ByteBuf()
        mainBuf.writeLengthDelimited(FakeMainListReply.REPLIES_FIELD_NUMBER, split)
        val original = mainBuf.toByteArray()
        val updated = filter.rewrite(original)
        assertNotSame(original, updated)
        var child: ByteArray? = null
        ProtobufWireCodec.forEachField(updated) { s ->
            if (s.isDelimited(FakeMainListReply.REPLIES_FIELD_NUMBER)) {
                child = updated.copyOfRange(s.payloadStart, s.payloadEnd)
            }
            true
        }
        assertEquals(2L to null, readControl(requireNotNull(child)))
    }

    @Test
    fun `kmp dislike adapter verifies method signatures regardless of boolean position`() {
        val dummyOwner = Class.forName("kntr.common.comment.common.api.FakeDislikeHttpOwner")
        val m1 = dummyOwner.getDeclaredMethod("standardOrder", Map::class.java, Continuation::class.java, Boolean::class.javaPrimitiveType)
        val r1 = requireNotNull(CommentDislikeAdapter.verifyMethod(m1))
        assertEquals(2, r1.boolParamIndex)
        assertEquals(0, r1.mapParamIndex)

        val m2 = dummyOwner.getDeclaredMethod("reordered", Boolean::class.javaPrimitiveType, Map::class.java, Continuation::class.java)
        val r2 = requireNotNull(CommentDislikeAdapter.verifyMethod(m2))
        assertEquals(0, r2.boolParamIndex)
        assertEquals(1, r2.mapParamIndex)

        val bad = dummyOwner.getDeclaredMethod("wrongReturn", Map::class.java, Continuation::class.java, Boolean::class.javaPrimitiveType)
        assertNull(CommentDislikeAdapter.verifyMethod(bad))

        val outside = CommentActionsIssue54Test::class.java.getDeclaredMethod("dummyOutside", Map::class.java, Continuation::class.java, Boolean::class.javaPrimitiveType)
        assertNull(CommentDislikeAdapter.verifyMethod(outside))
    }

    @Test
    fun `comment report url matcher strictly accepts official report paths and rejects spoofs`() {
        assertTrue(CommentReportUnblockPolicy.isCommentReportUrl("https://www.bilibili.com/h5/comment/report"))
        assertTrue(CommentReportUnblockPolicy.isCommentReportUrl("https://www.bilibili.com/h5/comment/report?oid=1&rpid=2&pageType=1"))
        assertTrue(CommentReportUnblockPolicy.isCommentReportUrl("https://m.bilibili.com/h5/comment/report/"))
        assertTrue(CommentReportUnblockPolicy.isCommentReportUrl("https://BILIBILI.COM/h5/comment/report?mid=9"))

        assertFalse(CommentReportUnblockPolicy.isCommentReportUrl(null))
        assertFalse(CommentReportUnblockPolicy.isCommentReportUrl(""))
        assertFalse(CommentReportUnblockPolicy.isCommentReportUrl("javascript:alert(1)"))
        assertFalse(CommentReportUnblockPolicy.isCommentReportUrl("https://evil.com/h5/comment/report"))
        assertFalse(CommentReportUnblockPolicy.isCommentReportUrl("https://evil.com@www.bilibili.com/h5/comment/report"))
        assertFalse(CommentReportUnblockPolicy.isCommentReportUrl("https://www.bilibili.com/h5/comment/report/extra"))
        assertFalse(CommentReportUnblockPolicy.isCommentReportUrl("https://www.bilibili.com/h5/live/report"))
        assertFalse(CommentReportUnblockPolicy.isCommentReportUrl("https://www.bilibili.com/video/BV1xx411c7mD"))
        assertFalse(CommentReportUnblockPolicy.isCommentReportUrl("https://www.bilibili.com/h5/../h5/comment/report"))
        assertFalse(CommentReportUnblockPolicy.isCommentReportUrl("https://www.bilibili.com.evil.com/h5/comment/report"))
    }

    @Test
    fun `comment report unblock script preserves delete-comment and stops on trusted user click`() {
        val script = CommentReportUnblockPolicy.UNCHECK_SCRIPT
        assertTrue(script.contains("pull-black-option"))
        assertTrue(script.contains("pull-black-checkbox.checked"))
        assertTrue(script.contains("ev.isTrusted!==true"))
        assertTrue(script.contains("删除|刪除|delete"))
        assertTrue(script.contains("拉黑|黑名单|黑名單|blacklist|block"))
        assertTrue(script.contains("not_report_page"))
        assertTrue(script.contains("3500"))
        assertTrue(script.contains("s.sawOpt=true"))
        assertTrue(script.contains("150-elapsed"))
        assertTrue(script.contains("s.count>=2"))
        assertFalse(script.contains("add_blacklist"))
        assertFalse(script.contains("storage.setItem"))
        assertNotNull(EmptyCoroutineContext)
    }

    companion object {
        @JvmStatic
        fun dummyOutside(map: Map<String, String>, cont: Continuation<Any>, flag: Boolean): Any? = null
    }
}
