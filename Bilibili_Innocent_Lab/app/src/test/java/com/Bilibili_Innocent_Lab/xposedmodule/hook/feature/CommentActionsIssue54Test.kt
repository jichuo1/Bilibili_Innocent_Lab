// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.CommentDislikeAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.wire.CommentDislikeFoldWireFilter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.wire.ProtobufWireCodec
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentReportUnblockPolicy
import kotlin.coroutines.Continuation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        val resolvedUpTop = requireNotNull(upTop)
        var nestedChild: ByteArray? = null
        ProtobufWireCodec.forEachField(resolvedUpTop) { s ->
            if (s.isDelimited(FakeReplyInfo.REPLIES_FIELD_NUMBER)) {
                nestedChild = resolvedUpTop.copyOfRange(s.payloadStart, s.payloadEnd)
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

        // First reply_control is valid (action=2, folded=true), second merged reply_control is malformed:
        // must fail-closed and return the exact original input reference without partial rewrite.
        val badSecondBuf = ProtobufWireCodec.ByteBuf()
        badSecondBuf.writeLengthDelimited(
            FakeMainListReply.REPLIES_FIELD_NUMBER,
            buildReply(
                99L,
                buildControl(action = 2L, isFolded = true),
                splitControl = byteArrayOf(0x08.toByte(), 0x80.toByte(), 0x80.toByte())
            )
        )
        val badSecond = badSecondBuf.toByteArray()
        assertSame(badSecond, filter.rewrite(badSecond))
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
        assertTrue(
            CommentReportUnblockPolicy.isCommentReportUrl(
                "https://www.bilibili.com/h5/comment/report?oid=1&extra={\"k\":[1,2]}&msg=测试#section"
            )
        )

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
        assertTrue(script.contains("s.appliedCount++"))
        assertTrue(script.contains(".pull-black-checkbox"))
        assertFalse(script.contains("add_blacklist"))
        assertFalse(script.contains("storage.setItem"))
        assertTrue(CommentReportUnblockPolicy.START_UNCHECK_SCRIPT.contains("isFinish=false"))
        assertTrue(CommentReportUnblockPolicy.STATUS_PROBE_SCRIPT.contains("reportedApplied"))
    }

    // Minimal Java-protobuf-like fixtures to verify JavaReplyUnfolder copy-on-change & KotlinMossChannel.raw behavior.
    class FakeJavaControl(val actionValue: Long, val foldedValue: Boolean) {
        class Builder(private var actionValue: Long, private var foldedValue: Boolean) {
            fun setIsFoldedReply(value: Boolean): Builder = apply { foldedValue = value }
            fun build(): FakeJavaControl = FakeJavaControl(actionValue, foldedValue)
        }

        fun getAction(): Long = actionValue
        fun getIsFoldedReply(): Boolean = foldedValue
        fun toBuilder(): Builder = Builder(actionValue, foldedValue)

        companion object {
            private val DEFAULT = FakeJavaControl(0L, false)
            @JvmStatic fun getDefaultInstance(): FakeJavaControl = DEFAULT
        }
    }

    class FakeJavaReply(private val control: FakeJavaControl?) {
        class Builder(private var control: FakeJavaControl?) {
            fun setReplyControl(value: FakeJavaControl): Builder = apply { control = value }
            fun build(): FakeJavaReply = FakeJavaReply(control)
        }

        fun hasReplyControl(): Boolean = control != null
        fun getReplyControl(): FakeJavaControl = control ?: FakeJavaControl.getDefaultInstance()
        fun toBuilder(): Builder = Builder(control)

        companion object {
            private val DEFAULT = FakeJavaReply(null)
            @JvmStatic fun getDefaultInstance(): FakeJavaReply = DEFAULT
        }
    }

    @Test
    fun `java reply unfolder clears folded only for disliked replies and leaves defaults untouched`() {
        val unfolder = requireNotNull(
            CommentDislikeFoldFeatureInstaller.JavaReplyUnfolder.resolve(
                FakeJavaReply::class.java,
                FakeJavaControl::class.java
            )
        )
        assertSame(FakeJavaReply.getDefaultInstance(), unfolder.unfoldIfDisliked(FakeJavaReply.getDefaultInstance()))

        val platformFolded = FakeJavaReply(FakeJavaControl(actionValue = 0L, foldedValue = true))
        assertSame(platformFolded, unfolder.unfoldIfDisliked(platformFolded))

        val dislikedFolded = FakeJavaReply(FakeJavaControl(actionValue = 2L, foldedValue = true))
        val unfolded = unfolder.unfoldIfDisliked(dislikedFolded) as FakeJavaReply
        assertNotSame(dislikedFolded, unfolded)
        assertEquals(2L, unfolded.getReplyControl().getAction())
        assertFalse(unfolded.getReplyControl().getIsFoldedReply())
        // Verify raw scope is clean after invocation.
        assertFalse(KotlinMossChannel.isRaw())
    }

    @Test
    fun `kmp dislike adapter resolves valid cached hook point and rejects invalid points`() {
        val owner = Class.forName("kntr.common.comment.common.api.FakeDislikeHttpOwner")
        val loader = owner.classLoader!!
        val validPoint = VersionAdapter.HookPoint(
            className = owner.name,
            methodName = "standardOrder",
            paramClassNames = listOf(Map::class.java.name, Continuation::class.java.name, "boolean")
        )
        val resolved = requireNotNull(CommentDislikeAdapter.resolve(loader, validPoint))
        assertEquals(2, resolved.boolParamIndex)
        assertEquals(0, resolved.mapParamIndex)

        val badPoint = VersionAdapter.HookPoint(
            className = owner.name,
            methodName = "wrongReturn",
            paramClassNames = listOf(Map::class.java.name, Continuation::class.java.name, "boolean")
        )
        assertNull(CommentDislikeAdapter.resolve(loader, badPoint))
        assertNull(CommentDislikeAdapter.resolve(loader, null))
    }

    @Test
    fun `comment report unblock installer covers main and web processes and skips others`() {
        val loader = javaClass.classLoader!!
        fun envFor(process: String, registrar: PlayerPortTestRegistrar) = HookEnvironment(
            processName = process,
            classLoader = loader,
            hookPoints = HookPointRegistry(loader),
            registrar = registrar,
            logInfo = { _, _ -> },
            logError = { _, _ -> },
            reportStatus = { _, _ -> },
            postToMain = { it() }
        )

        val disabled = CommentReportUnblockFeatureInstaller(enabled = false)
            .install(envFor("tv.danmaku.bili", PlayerPortTestRegistrar()))
        assertTrue(disabled is FeatureInstallResult.Skipped)

        val download = CommentReportUnblockFeatureInstaller(enabled = true)
            .install(envFor("tv.danmaku.bili:download", PlayerPortTestRegistrar()))
        assertTrue(download is FeatureInstallResult.Skipped)

        val mainReg = PlayerPortTestRegistrar()
        val mainResult = CommentReportUnblockFeatureInstaller(enabled = true)
            .install(envFor("tv.danmaku.bili", mainReg))
        assertTrue(mainResult is FeatureInstallResult.Installed)
        assertEquals(3, (mainResult as FeatureInstallResult.Installed).hookCount)

        val webReg = PlayerPortTestRegistrar()
        val webResult = CommentReportUnblockFeatureInstaller(enabled = true)
            .install(envFor("tv.danmaku.bili:web", webReg))
        assertTrue(webResult is FeatureInstallResult.Installed)
        assertEquals(3, (webResult as FeatureInstallResult.Installed).hookCount)
    }

    companion object {
        @JvmStatic
        fun dummyOutside(map: Map<String, String>, cont: Continuation<Any>, flag: Boolean): Any? = null
    }
}
