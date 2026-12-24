// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.app.Activity
import android.content.Context
import android.os.IBinder
import android.view.View
import androidx.compose.ui.Modifier
import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.CommentComposeMenuAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.locators.CommentTopologyLocator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentActionBarModelAccess
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.ReplyTopologyComposeActionBar
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.HookExceptionPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernMemberHookCreator
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.replytopology.ReplyTopologyThreadKey
import com.Bilibili_Innocent_Lab.xposedmodule.testsupport.TestRenamingClassLoader
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import sun.misc.Unsafe

class ReplyTopologyComposeActionBarTest {

    class FixtureCompositionLocal
    object FixtureAndroidLocals {
        private val localView = FixtureCompositionLocal()
        @JvmStatic
        fun getLocalView(): FixtureCompositionLocal = localView
    }

    interface FixtureComposer {
        fun consume(key: FixtureCompositionLocal): Any?
        fun startReplaceGroup(key: Int)
        fun endReplaceGroup()
    }

    class FixtureTextStyle
    class FixturePaddingValues
    class FixtureRole
    class FixtureCardContext
    class FixtureCommentModel

    @Suppress("unused")
    enum class FixtureActionBarButtonType {
        TIME_AND_IP,
        REPLY,
        TRANSLATION,
        LIKE,
        DISLIKE,
        MORE
    }

    @Suppress("unused")
    class FixtureActionBarModel(
        @JvmField val a: Long,
        @JvmField val b: Long,
        @JvmField val c: Long,
        @JvmField val d: Long
    )

    @Suppress("unused")
    class FixtureNamedActionBarModel(
        @JvmField val commentId: Long,
        @JvmField val rootCommentId: Long,
        @JvmField val parentCommentId: Long
    )

    @Suppress("unused")
    class FixtureBadModel(@JvmField val x: String)

    @Suppress("unused")
    interface FixtureRendererBase<T> {
        fun a(model: T, ctx: FixtureCardContext, composer: FixtureComposer, changed: Int)
    }

    @Suppress("unused", "UNUSED_PARAMETER")
    class FixtureActionBarRenderer924 : FixtureRendererBase<FixtureActionBarModel> {
        override fun a(model: FixtureActionBarModel, ctx: FixtureCardContext, composer: FixtureComposer, changed: Int) = Unit
        fun d(model: FixtureActionBarModel, ctx: FixtureCardContext, flag: Boolean, composer: FixtureComposer, changed: Int) = Unit
        fun e(model: FixtureActionBarModel, ctx: FixtureCardContext, composer: FixtureComposer, changed: Int) = Unit
        fun g(model: FixtureActionBarModel, ctx: FixtureCardContext, flag: Boolean, composer: FixtureComposer, changed: Int) = Unit
        fun i(model: FixtureActionBarModel, ctx: FixtureCardContext, flag: Boolean, composer: FixtureComposer, changed: Int) = Unit
        fun f(
            type: FixtureActionBarButtonType,
            model: FixtureActionBarModel,
            likedState: Any?,
            ctx: FixtureCardContext,
            modifier: Modifier?,
            extraState: Any?,
            flag: Boolean,
            composer: FixtureComposer,
            changed1: Int,
            changed2: Int
        ) = Unit
    }

    @Suppress("unused", "UNUSED_PARAMETER")
    class FixtureActionBarRendererBadExtraParam : FixtureRendererBase<FixtureActionBarModel> {
        override fun a(model: FixtureActionBarModel, ctx: FixtureCardContext, composer: FixtureComposer, changed: Int) = Unit
        fun d(model: FixtureActionBarModel, ctx: FixtureCardContext, extra: String, composer: FixtureComposer, changed: Int) = Unit
        fun f(
            type: FixtureActionBarButtonType,
            model: FixtureActionBarModel,
            liked: Boolean,
            likeCount: Long,
            disliked: Boolean,
            ctx: FixtureCardContext,
            modifier: Modifier?,
            widthPx: Int,
            composer: FixtureComposer,
            changed1: Int,
            changed2: Int
        ) = Unit
    }

    @Suppress("unused", "UNUSED_PARAMETER")
    class FixtureActionBarRenderer : FixtureRendererBase<FixtureActionBarModel> {
        override fun a(model: FixtureActionBarModel, ctx: FixtureCardContext, composer: FixtureComposer, changed: Int) = Unit
        fun d(model: FixtureActionBarModel, ctx: FixtureCardContext, composer: FixtureComposer, changed: Int) = Unit
        fun g(model: FixtureActionBarModel, ctx: FixtureCardContext, composer: FixtureComposer, changed: Int) = Unit
        fun i(model: FixtureActionBarModel, ctx: FixtureCardContext, composer: FixtureComposer, changed: Int) = Unit
        fun f(
            type: FixtureActionBarButtonType,
            model: FixtureActionBarModel,
            liked: Boolean,
            likeCount: Long,
            disliked: Boolean,
            ctx: FixtureCardContext,
            modifier: Modifier?,
            widthPx: Int,
            composer: FixtureComposer,
            changed1: Int,
            changed2: Int
        ) = Unit
    }

    @Suppress("unused")
    class FixtureStateValue(
        @JvmField val a: Any?,
        @JvmField val b: Any?,
        @JvmField val c: Any?
    )

    @Suppress("unused")
    class FixtureColorPair(
        @JvmField val a: FixtureStateValue,
        @JvmField val b: FixtureStateValue
    )

    @Suppress("unused", "UNUSED_PARAMETER")
    object FixtureActionButtonHost {
        @JvmField var emitCount: Int = 0
        @JvmField var lastOnClick: Any? = null
        @JvmField var lastIcon: Any? = null
        @JvmField var lastText: Any? = null
        @JvmField var lastColors: Any? = null
        @JvmField var lastFontSize: Long = 0L
        @JvmField var lastLabel: String? = null
        @JvmField var lastDescription: String? = null

        @JvmStatic
        fun a(
            onClick: () -> Unit,
            modifier: Modifier,
            enabled: Boolean,
            selected: Boolean,
            icon: FixtureStateValue?,
            iconSize: Float,
            text: FixtureStateValue?,
            textStyle: FixtureTextStyle?,
            fontSize: Long,
            colors: FixtureColorPair,
            spacing: Float,
            p1: FixturePaddingValues?,
            p2: FixturePaddingValues?,
            p3: FixturePaddingValues?,
            animate: Boolean,
            i1: Int,
            i2: Int,
            contentDescription: String?,
            role: FixtureRole?,
            a11yLabel: String?,
            a11yAction: String?,
            a11ySelected: Boolean?,
            composer: FixtureComposer,
            c1: Int,
            c2: Int,
            c3: Int,
            defaultMask: Int
        ) = Unit

        @JvmStatic
        fun b(
            onClick: () -> Unit,
            modifier: Modifier,
            enabled: Boolean,
            selected: Boolean,
            icon: FixtureStateValue?,
            iconSize: Float,
            text: FixtureStateValue?,
            textStyle: FixtureTextStyle?,
            fontSize: Long,
            colors: FixtureColorPair,
            spacing: Float,
            p1: FixturePaddingValues?,
            p2: FixturePaddingValues?,
            p3: FixturePaddingValues?,
            animate: Boolean,
            contentDescription: String?,
            role: FixtureRole?,
            a11yLabel: String?,
            a11ySelected: Boolean?,
            composer: FixtureComposer,
            c1: Int,
            c2: Int,
            c3: Int
        ) {
            emitCount++
            lastOnClick = onClick
            lastIcon = icon
            lastText = text
            lastColors = colors
            lastFontSize = fontSize
            lastLabel = contentDescription
            lastDescription = a11yLabel
        }
    }

    // 9.23.0 (9230300) proto & vn60 mapper fixtures
    @Suppress("unused")
    class FixtureContent {
        fun getMessage(): String = ""
    }

    @Suppress("unused")
    class FixtureMemberBasic {
        fun getName(): String = ""
    }

    @Suppress("unused")
    class FixtureMemberV2 {
        fun getBasic(): FixtureMemberBasic = FixtureMemberBasic()
    }

    @Suppress("unused")
    class FixtureReplyInfo {
        fun getId(): Long = 0L
        fun getOid(): Long = 0L
        fun getType(): Long = 0L
        fun getRoot(): Long = 0L
        fun getParent(): Long = 0L
        fun getDialog(): Long = 0L
        fun getCtime(): Long = 0L
        fun getCount(): Long = 0L
        fun getMid(): Long = 0L
        fun getContent(): FixtureContent = FixtureContent()
        fun getMemberV2(): FixtureMemberV2 = FixtureMemberV2()
        fun getRepliesList(): List<FixtureReplyInfo> = emptyList()
    }

    @Suppress("unused")
    class FixtureSubjectControl

    @Suppress("unused")
    class FixtureRmw

    @Suppress("unused")
    class FixtureCommentItem {
        fun getId(): Long = 0L
    }

    @Suppress("unused", "UNUSED_PARAMETER")
    object Fixture923Mapper {
        @JvmStatic
        fun B(
            reply: FixtureReplyInfo,
            control: FixtureSubjectControl,
            flag: Boolean,
            tag: String?,
            extra: FixtureRmw
        ): FixtureCommentItem = FixtureCommentItem()
    }

    @Suppress("unused", "UNUSED_PARAMETER")
    class FixtureFeedPagination {
        class Builder {
            fun setOffset(offset: String): Builder = this
            fun build(): FixtureFeedPagination = FixtureFeedPagination()
        }
        companion object {
            @JvmStatic
            fun newBuilder(): Builder = Builder()
        }
    }

    @Suppress("unused", "UNUSED_PARAMETER")
    class FixtureDetailListReq {
        class Builder {
            fun setOid(oid: Long): Builder = this
            fun setType(type: Long): Builder = this
            fun setModeValue(mode: Int): Builder = this
            fun setPagination(pagination: FixtureFeedPagination): Builder = this
            fun setRoot(root: Long): Builder = this
            fun setRpid(rpid: Long): Builder = this
            fun build(): FixtureDetailListReq = FixtureDetailListReq()
        }
        companion object {
            @JvmStatic
            fun newBuilder(): Builder = Builder()
        }
    }

    @Suppress("unused")
    class FixturePaginationReply {
        fun getNextOffset(): String = ""
    }

    @Suppress("unused")
    class FixtureDetailListReply {
        fun getRoot(): FixtureReplyInfo = FixtureReplyInfo()
        fun getPaginationReply(): FixturePaginationReply = FixturePaginationReply()
    }

    @Suppress("unused")
    interface FixtureMossHandler

    @Suppress("unused", "UNUSED_PARAMETER")
    class FixtureReplyMoss {
        fun detailList(req: FixtureDetailListReq, handler: FixtureMossHandler) = Unit
    }

    private open class FakeActivity : Activity() {
        override fun getSystemService(name: String): Any? = null
    }

    private open class FakeView : View(null) {
        var fakeContext: Context? = null
        var attached = true
        var shown = true
        var fakeRoot: View? = null
        var fakeToken: IBinder? = null
        override fun isAttachedToWindow(): Boolean = attached
        override fun isShown(): Boolean = shown
        override fun getRootView(): View? = fakeRoot
        override fun getWindowToken(): IBinder? = fakeToken
    }

    private fun stubAnchor(): FakeView {
        val unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) as Unsafe
        val activity = unsafe.allocateInstance(FakeActivity::class.java) as FakeActivity
        val token = Proxy.newProxyInstance(
            IBinder::class.java.classLoader,
            arrayOf(IBinder::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "hashCode" -> 1
                "equals" -> false
                else -> null
            }
        } as IBinder
        return (unsafe.allocateInstance(FakeView::class.java) as FakeView).apply {
            fakeContext = activity
            attached = true
            shown = true
            fakeRoot = this
            fakeToken = token
        }
    }

    private fun internal(cls: Class<*>): String = cls.name.replace('.', '/')

    private fun composeActionBarLoader(
        includeProtoAndMoss: Boolean = false,
        include923Mapper: Boolean = false,
        includeCommentItem: Boolean = false,
        rendererTemplate: Class<*> = FixtureActionBarRenderer::class.java
    ): ClassLoader {
        val templates = linkedMapOf<String, Class<*>>(
            "androidx.compose.ui.platform.AndroidCompositionLocals_androidKt" to FixtureAndroidLocals::class.java,
            "androidx.compose.runtime.CompositionLocal" to FixtureCompositionLocal::class.java,
            "androidx.compose.runtime.Composer" to FixtureComposer::class.java,
            "androidx.compose.ui.text.TextStyle" to FixtureTextStyle::class.java,
            "androidx.compose.foundation.layout.PaddingValues" to FixturePaddingValues::class.java,
            "androidx.compose.ui.semantics.Role" to FixtureRole::class.java,
            "lgo" to FixtureCardContext::class.java,
            "who" to FixtureRendererBase::class.java,
            "z71" to FixtureStateValue::class.java,
            "o71" to FixtureColorPair::class.java,
            CommentComposeMenuAdapter.COMMENT_MODEL to FixtureCommentModel::class.java,
            ReplyTopologyComposeActionBar.BUTTON_TYPE to FixtureActionBarButtonType::class.java,
            "kntr.common.comment.card.model.comment.a" to FixtureActionBarModel::class.java,
            ReplyTopologyComposeActionBar.RENDERER to rendererTemplate,
            "kntr.common.comment.common.ui.a" to FixtureActionButtonHost::class.java
        )
        val replacements = linkedMapOf(
            internal(FixtureAndroidLocals::class.java) to "androidx/compose/ui/platform/AndroidCompositionLocals_androidKt",
            internal(FixtureCompositionLocal::class.java) to "androidx/compose/runtime/CompositionLocal",
            internal(FixtureComposer::class.java) to "androidx/compose/runtime/Composer",
            internal(FixtureTextStyle::class.java) to "androidx/compose/ui/text/TextStyle",
            internal(FixturePaddingValues::class.java) to "androidx/compose/foundation/layout/PaddingValues",
            internal(FixtureRole::class.java) to "androidx/compose/ui/semantics/Role",
            internal(FixtureCardContext::class.java) to "lgo",
            internal(FixtureRendererBase::class.java) to "who",
            internal(FixtureStateValue::class.java) to "z71",
            internal(FixtureColorPair::class.java) to "o71",
            internal(FixtureCommentModel::class.java) to CommentComposeMenuAdapter.COMMENT_MODEL.replace('.', '/'),
            internal(FixtureActionBarButtonType::class.java) to ReplyTopologyComposeActionBar.BUTTON_TYPE.replace('.', '/'),
            internal(FixtureActionBarModel::class.java) to "kntr/common/comment/card/model/comment/a",
            internal(rendererTemplate) to ReplyTopologyComposeActionBar.RENDERER.replace('.', '/'),
            internal(FixtureActionButtonHost::class.java) to "kntr/common/comment/common/ui/a"
        )
        if (includeProtoAndMoss) {
            val replyPkg = "com.bapis.bilibili.main.community.reply.v1"
            val protoMap = listOf(
                "$replyPkg.Content" to FixtureContent::class.java,
                "$replyPkg.MemberV2\$Basic" to FixtureMemberBasic::class.java,
                "$replyPkg.MemberV2" to FixtureMemberV2::class.java,
                "$replyPkg.ReplyInfo" to FixtureReplyInfo::class.java,
                "$replyPkg.SubjectControl" to FixtureSubjectControl::class.java,
                "com.bapis.bilibili.pagination.FeedPagination" to FixtureFeedPagination::class.java,
                "com.bapis.bilibili.pagination.FeedPagination\$Builder" to FixtureFeedPagination.Builder::class.java,
                "com.bapis.bilibili.pagination.FeedPagination\$Companion" to FixtureFeedPagination.Companion::class.java,
                "$replyPkg.DetailListReq" to FixtureDetailListReq::class.java,
                "$replyPkg.DetailListReq\$Builder" to FixtureDetailListReq.Builder::class.java,
                "$replyPkg.DetailListReq\$Companion" to FixtureDetailListReq.Companion::class.java,
                "$replyPkg.PaginationReply" to FixturePaginationReply::class.java,
                "$replyPkg.DetailListReply" to FixtureDetailListReply::class.java,
                "com.bilibili.lib.moss.api.MossResponseHandler" to FixtureMossHandler::class.java,
                "$replyPkg.ReplyMoss" to FixtureReplyMoss::class.java
            )
            protoMap.forEach { (target, cls) ->
                templates[target] = cls
                replacements[internal(cls)] = target.replace('.', '/')
            }
        }
        if (includeCommentItem) {
            templates[CommentTopologyLocator.COMMENT_ITEM_CLASS] = FixtureCommentItem::class.java
            replacements[internal(FixtureCommentItem::class.java)] =
                CommentTopologyLocator.COMMENT_ITEM_CLASS.replace('.', '/')
        }
        if (include923Mapper) {
            templates["rmw"] = FixtureRmw::class.java
            replacements[internal(FixtureRmw::class.java)] = "rmw"
            templates["vn60"] = Fixture923Mapper::class.java
            replacements[internal(Fixture923Mapper::class.java)] = "vn60"
        }
        return TestRenamingClassLoader(
            parent = requireNotNull(javaClass.classLoader),
            templates = templates,
            replacements = replacements
        )
    }

    private fun testRegistrar(recorder: PlayerPortTestRegistrar) = object : HookRegistrar by recorder {
        override fun adapted(
            id: String,
            point: VersionAdapter.HookPoint,
            exceptionPolicy: HookExceptionPolicy,
            block: ModernMemberHookCreator.() -> Unit
        ) = error("Unexpected adapted: $id")
    }

    private fun env(
        loader: ClassLoader,
        registrar: HookRegistrar,
        evidence: MutableList<FeatureRuntimeStage> = mutableListOf()
    ) = HookEnvironment(
        processName = "tv.danmaku.bili",
        classLoader = loader,
        hookPoints = HookPointRegistry(loader),
        registrar = registrar,
        logInfo = { _, _ -> },
        logError = { _, _ -> },
        reportStatus = { _, _ -> },
        runtimeEvidence = { id, stage, _ -> if (id == CommentTopologyFeatureInstaller.ID) evidence += stage }
    )

    @Test
    fun `compose action bar injects inline topology button before MoreButton, keeps slot table balanced, skips sub-replies and unseeded comments`() {
        val loader = composeActionBarLoader()
        val recorder = PlayerPortTestRegistrar()
        val evidence = mutableListOf<FeatureRuntimeStage>()
        val opened = mutableListOf<Pair<View, ReplyTopologySeed>>()
        val seed = ReplyTopologySeed(ReplyTopologyThreadKey(1L, 1L, 9001L), 10, emptyList())
        val seeds = mapOf(9001L to seed)

        val actionBar = ReplyTopologyComposeActionBar(
            findSeed = seeds::get,
            viewContext = { view -> requireNotNull((view as FakeView).fakeContext) }
        ) { view, target -> opened += view to target }

        val installResult = actionBar.install(env(loader, testRegistrar(recorder), evidence))
        assertEquals(FeatureInstallResult.Installed(5, complete = true), installResult)
        assertTrue("reply.topology.compose.actionbar.render" in recorder.hooks)
        assertTrue("reply.topology.compose.actionbar.slot.0" in recorder.hooks)
        assertTrue("reply.topology.compose.actionbar.slot.1" in recorder.hooks)
        assertTrue("reply.topology.compose.actionbar.slot.2" in recorder.hooks)
        assertTrue("reply.topology.compose.actionbar.emit" in recorder.hooks)

        val anchor = stubAnchor()
        val groupEvents = mutableListOf<String>()
        val composerClass = loader.loadClass("androidx.compose.runtime.Composer")
        val composer = Proxy.newProxyInstance(loader, arrayOf(composerClass)) { _, method, args ->
            when (method.name) {
                "consume" -> anchor
                "startReplaceGroup" -> {
                    groupEvents += "start:${args!![0]}"
                    Unit
                }
                "endReplaceGroup" -> {
                    groupEvents += "end"
                    Unit
                }
                else -> null
            }
        }

        val buttonTypeClass = loader.loadClass(ReplyTopologyComposeActionBar.BUTTON_TYPE)
        val moreEnum = buttonTypeClass.enumConstants.single { (it as Enum<*>).name == "MORE" }
        val modelClass = loader.loadClass("kntr.common.comment.card.model.comment.a")
        val modelCtor = modelClass.getDeclaredConstructor(
            java.lang.Long.TYPE,
            java.lang.Long.TYPE,
            java.lang.Long.TYPE,
            java.lang.Long.TYPE
        )
        val ctx = loader.loadClass("lgo").getDeclaredConstructor().newInstance()
        val stateClass = loader.loadClass("z71")
        val stateCtor = stateClass.getDeclaredConstructor(Any::class.java, Any::class.java, Any::class.java)
        val colorClass = loader.loadClass("o71")
        val colorCtor = colorClass.getDeclaredConstructor(stateClass, stateClass)
        val hostIconColor = stateCtor.newInstance("CARD_ACTION_ICON_NORMAL", null, null)
        val emptyState = stateCtor.newInstance(null, null, null)
        val moreColors = colorCtor.newInstance(hostIconColor, emptyState)
        val moreIcon = stateCtor.newInstance("more_vertical_icon", null, null)
        val uiHost = loader.loadClass("kntr.common.comment.common.ui.a")

        fun invokeMoreActionButton(model: Any) {
            val actionArgs = arrayOfNulls<Any?>(27).apply {
                this[0] = { }
                this[1] = Modifier
                this[2] = false
                this[3] = false
                this[4] = moreIcon
                this[5] = 0f
                this[6] = null
                this[7] = null
                this[8] = 0L
                this[9] = moreColors
                this[10] = 0f
                this[14] = false
                this[15] = 0
                this[16] = 0
                this[17] = "more"
                this[19] = "more_desc"
                this[22] = composer
                this[23] = 0
                this[24] = 0
                this[25] = 0
                this[26] = 0
            }
            recorder.invoke("reply.topology.compose.actionbar.emit", args = actionArgs) { null }
        }

        val seededRootModel = modelCtor.newInstance(1L, 9001L, 0L, 0L)
        // Initial RenderButton(MORE) -> MoreButton(slot.0 = d) -> ActionButton.a
        recorder.invoke(
            "reply.topology.compose.actionbar.render",
            args = arrayOf(moreEnum, seededRootModel, false, 0L, false, ctx, Modifier, 0, composer, 0, 0)
        ) {
            recorder.invoke(
                "reply.topology.compose.actionbar.slot.0",
                args = arrayOf(seededRootModel, ctx, composer, 0)
            ) {
                invokeMoreActionButton(seededRootModel)
                null
            }
            null
        }

        assertEquals(listOf("start:1381257040", "end"), groupEvents)
        assertEquals(1, uiHost.getDeclaredField("emitCount").getInt(null))
        assertEquals(listOf(FeatureRuntimeStage.OBSERVED), evidence)
        val emittedColors = uiHost.getDeclaredField("lastColors").get(null)
        assertSame(hostIconColor, colorClass.getDeclaredField("b").get(emittedColors))
        val emittedText = uiHost.getDeclaredField("lastText").get(null)
        assertNotNull(stateClass.getDeclaredField("a").get(emittedText))

        // Clicking injected button opens topology for this comment seed.
        val onClick = uiHost.getDeclaredField("lastOnClick").get(null)
        onClick.javaClass.getMethod("invoke").invoke(onClick)
        assertEquals(1, opened.size)
        assertSame(anchor, opened.single().first)
        assertSame(seed, opened.single().second)

        // Detached anchor is safely ignored on click.
        anchor.attached = false
        onClick.javaClass.getMethod("invoke").invoke(onClick)
        assertEquals(1, opened.size)
        anchor.attached = true

        // Targeted MoreButton recomposition (without RenderButton) still emits balanced button.
        groupEvents.clear()
        recorder.invoke(
            "reply.topology.compose.actionbar.slot.0",
            args = arrayOf(seededRootModel, ctx, composer, 0)
        ) {
            invokeMoreActionButton(seededRootModel)
            null
        }
        assertEquals(listOf("start:1381257040", "end"), groupEvents)
        assertEquals(2, uiHost.getDeclaredField("emitCount").getInt(null))

        // Sub-reply comment keeps balanced empty group and emits no button.
        groupEvents.clear()
        val subReplyModel = modelCtor.newInstance(2L, 9002L, 9001L, 9001L)
        recorder.invoke(
            "reply.topology.compose.actionbar.slot.0",
            args = arrayOf(subReplyModel, ctx, composer, 0)
        ) {
            invokeMoreActionButton(subReplyModel)
            null
        }
        assertEquals(listOf("start:1381257040", "end"), groupEvents)
        assertEquals(2, uiHost.getDeclaredField("emitCount").getInt(null))

        // Top-level comment without replies/seed keeps balanced empty group and emits no button.
        groupEvents.clear()
        val unseededRootModel = modelCtor.newInstance(3L, 9999L, 0L, 0L)
        recorder.invoke(
            "reply.topology.compose.actionbar.slot.0",
            args = arrayOf(unseededRootModel, ctx, composer, 0)
        ) {
            invokeMoreActionButton(unseededRootModel)
            null
        }
        assertEquals(listOf("start:1381257040", "end"), groupEvents)
        assertEquals(2, uiHost.getDeclaredField("emitCount").getInt(null))

        // TranslationButton (slot.2 = i, also icon-only 4-param method) must never emit topology button.
        groupEvents.clear()
        recorder.invoke(
            "reply.topology.compose.actionbar.slot.2",
            args = arrayOf(seededRootModel, ctx, composer, 0)
        ) {
            invokeMoreActionButton(seededRootModel)
            null
        }
        assertTrue(groupEvents.isEmpty())
        assertEquals(2, uiHost.getDeclaredField("emitCount").getInt(null))
    }

    @Test
    fun `locator resolves 9230300 vn60 mapper directly and compose fallback installs when legacy mapper is absent`() {
        assertEquals(
            CommentTopologyLocator.VerifiedCommentReplyMapper("mc60", "B", "zfw"),
            CommentTopologyLocator.VERIFIED_COMMENT_REPLY_MAPPERS[9220200]
        )
        assertEquals(
            CommentTopologyLocator.VerifiedCommentReplyMapper("vb60", "B", "hfw"),
            CommentTopologyLocator.VERIFIED_COMMENT_REPLY_MAPPERS[9220300]
        )
        assertEquals(
            CommentTopologyLocator.VerifiedCommentReplyMapper("vn60", "B", "rmw"),
            CommentTopologyLocator.VERIFIED_COMMENT_REPLY_MAPPERS[9230300]
        )
        assertEquals(
            CommentTopologyLocator.VerifiedCommentReplyMapper("db60", "B", "usw"),
            CommentTopologyLocator.VERIFIED_COMMENT_REPLY_MAPPERS[9240200]
        )
        assertEquals(
            CommentTopologyLocator.VerifiedCommentReplyMapper("ob60", "B", "ktw"),
            CommentTopologyLocator.VERIFIED_COMMENT_REPLY_MAPPERS[9240300]
        )
        assertEquals(
            CommentTopologyLocator.VerifiedCommentReplyMapper("e670", "B", "uhx"),
            CommentTopologyLocator.VERIFIED_COMMENT_REPLY_MAPPERS[9250200]
        )
        assertEquals(
            CommentTopologyLocator.VerifiedCommentReplyMapper("p670", "B", "eix"),
            CommentTopologyLocator.VERIFIED_COMMENT_REPLY_MAPPERS[9250300]
        )

        val loader923 = composeActionBarLoader(
            includeProtoAndMoss = true,
            include923Mapper = true,
            includeCommentItem = true
        )
        val outcome923 = CommentTopologyLocator.locateWithDiagnostic(loader923, hostVersionCode = 9230300)
        val points923 = requireNotNull(outcome923.points) { outcome923.failureDetail }
        assertEquals(1, points923.mapperMethods.size)
        assertEquals("vn60", points923.mapperMethods.single().className)
        assertEquals("B", points923.mapperMethods.single().methodName)

        // Future build where legacy ReplyInfo->CommentItem mapper drifted: full locate fails,
        // but Compose host points & installer fallback still install Compose ActionBar immediately.
        val futureLoader = composeActionBarLoader(
            includeProtoAndMoss = true,
            include923Mapper = false,
            includeCommentItem = false
        )
        assertNull(CommentTopologyLocator.locateWithDiagnostic(futureLoader, hostVersionCode = 9240100).points)
        val composePoints = requireNotNull(CommentTopologyLocator.resolveComposeHostPoints(futureLoader))
        assertTrue(composePoints.mapperMethods.isEmpty())

        val recorder = PlayerPortTestRegistrar()
        val environment = env(futureLoader, testRegistrar(recorder))
        assertNotNull(ReplyTopologyHostAccess.resolveForCompose(environment, composePoints))

        val installer = CommentTopologyFeatureInstaller(
            enabled = true,
            points = null,
            lowBindPoint = null,
            highBindPoint = null
        )
        val fallbackResult = installer.install(environment)
        assertTrue(fallbackResult is FeatureInstallResult.Installed)
        assertTrue((fallbackResult as FeatureInstallResult.Installed).hookCount >= 5)
        assertTrue(installer.requiresAdaptationRetry)
        assertTrue("reply.topology.compose.actionbar.emit" in recorder.hooks)

        // Compose-only install (installedOnce == false) must still execute retryComposeInstallIfNeeded
        // when background adapt finishes without legacy commentTopology but with compose/wire points.
        assertTrue(installer.requiresComposeAdaptationRetry)
        val composeOnlyAdapt = VersionAdapter.AdaptResult(
            biliVersionCode = 9240100, ts = 1L, commentLow = null, commentHigh = null, mineEntry = null,
            pause = VersionAdapter.PausePoints(emptyList(), null, null, null),
            banner = null, homeTopBar = null, mineVip = null, blockUpdate = null, dynamicTabs = null,
            fullNumbers = null, playerPortrait = null, playerInteractiveOverlays = null, pgcAutoActivityPopup = null,
            playerStatusBar = null, homeRecommendFeed = null, videoRelate = null, homeTabs = null,
            homeComponents = null, mineComponents = null, mineAccountMine = null, storyFeed = null, bottomBar = null,
            playerQuality = null, teenagersMode = null, commentPurify = null, commentFilter = null,
            commentTopology = null, commentSection = null, splashAds = null,
            hostFingerprint = "fp", protocolFingerprint = "proto", diagnostics = emptyList(),
            kmpGrpcWireEngine = VersionAdapter.HookPoint("kmp.Engine", "invoke", emptyList())
        )
        assertTrue(installer.prepareAdaptedRetry(composeOnlyAdapt))
        assertFalse(installer.requiresAdaptationRetry)
        assertTrue(installer.requiresComposeAdaptationRetry)
        installer.retryComposeInstallIfNeeded(environment)
        assertFalse("retryComposeInstallIfNeeded must run even when installedOnce is false", installer.requiresComposeAdaptationRetry)
    }

    @Test
    fun `action bar model access classifies root and sub-reply and rejects invalid models`() {
        val obfuscated = requireNotNull(CommentActionBarModelAccess.resolve(FixtureActionBarModel::class.java))
        assertEquals(100L, obfuscated.topLevelRootId(FixtureActionBarModel(1L, 100L, 0L, 0L)))
        assertEquals(100L, obfuscated.topLevelRootId(FixtureActionBarModel(1L, 100L, 100L, 0L)))
        assertNull(obfuscated.topLevelRootId(FixtureActionBarModel(2L, 101L, 100L, 100L)))
        assertNull(obfuscated.topLevelRootId(FixtureActionBarModel(3L, 102L, 100L, 0L)))
        assertNull(obfuscated.topLevelRootId(FixtureActionBarModel(4L, 0L, 0L, 0L)))

        val named = requireNotNull(CommentActionBarModelAccess.resolve(FixtureNamedActionBarModel::class.java))
        assertEquals(55L, named.topLevelRootId(FixtureNamedActionBarModel(55L, 0L, 0L)))
        assertNull(named.topLevelRootId(FixtureNamedActionBarModel(56L, 55L, 55L)))

        assertNull(CommentActionBarModelAccess.resolve(FixtureBadModel::class.java))
    }

    @Suppress("unused", "UNUSED_PARAMETER")
    object FixtureMultiVersionActionButtons {
        // 8.99.0: ActionButton 18 参 (14 + Composer + 3 ints) / AnimatedActionButton 18 参 (15 + Composer + 2 ints)
        @JvmStatic
        fun a899(
            onClick: () -> Unit, m: Modifier, e: Boolean, s: Boolean, i: FixtureStateValue?, isz: Float,
            t: FixtureStateValue?, ts: FixtureTextStyle?, fs: Long, c: FixtureColorPair, sp: Float,
            p1: FixturePaddingValues?, p2: FixturePaddingValues?, p3: FixturePaddingValues?,
            composer: FixtureComposer, c1: Int, c2: Int, d: Int
        ) = Unit

        @JvmStatic
        fun b899(
            onClick: () -> Unit, m: Modifier, e: Boolean, s: Boolean, i: FixtureStateValue?, isz: Float,
            t: FixtureStateValue?, ts: FixtureTextStyle?, fs: Long, c: FixtureColorPair, sp: Float,
            p1: FixturePaddingValues?, p2: FixturePaddingValues?, p3: FixturePaddingValues?,
            anim: Boolean, composer: FixtureComposer, c1: Int, c2: Int
        ) = Unit

        // 9.06.0: ActionButton 21 参 (17 + Composer + 3 ints)
        @JvmStatic
        fun a906(
            onClick: () -> Unit, m: Modifier, e: Boolean, s: Boolean, i: FixtureStateValue?, isz: Float,
            t: FixtureStateValue?, ts: FixtureTextStyle?, fs: Long, c: FixtureColorPair, sp: Float,
            p1: FixturePaddingValues?, p2: FixturePaddingValues?, p3: FixturePaddingValues?,
            anim: Boolean, i1: Int, i2: Int, composer: FixtureComposer, c1: Int, c2: Int, d: Int
        ) = Unit

        // 9.12.0–9.18.0: ActionButton 28 参 / AnimatedActionButton 25 参（末尾 3 String + Boolean）
        @JvmStatic
        fun a918(
            onClick: () -> Unit, m: Modifier, e: Boolean, s: Boolean, i: FixtureStateValue?, isz: Float,
            t: FixtureStateValue?, ts: FixtureTextStyle?, fs: Long, c: FixtureColorPair, sp: Float,
            p1: FixturePaddingValues?, p2: FixturePaddingValues?, p3: FixturePaddingValues?,
            anim: Boolean, i1: Int, i2: Int, cd: String?, role: FixtureRole?, s1: String?, s2: String?, s3: String?,
            sel: Boolean?, composer: FixtureComposer, c1: Int, c2: Int, c3: Int, d: Int
        ) = Unit

        @JvmStatic
        fun b918(
            onClick: () -> Unit, m: Modifier, e: Boolean, s: Boolean, i: FixtureStateValue?, isz: Float,
            t: FixtureStateValue?, ts: FixtureTextStyle?, fs: Long, c: FixtureColorPair, sp: Float,
            p1: FixturePaddingValues?, p2: FixturePaddingValues?, p3: FixturePaddingValues?,
            anim: Boolean, cd: String?, role: FixtureRole?, s1: String?, s2: String?, s3: String?,
            sel: Boolean?, composer: FixtureComposer, c1: Int, c2: Int, c3: Int
        ) = Unit
    }

    @Test
    fun `action bar matcher covers 8_99 through 9_23 signatures and builds safe defaultMask`() {
        val templates = linkedMapOf<String, Class<*>>(
            "androidx.compose.runtime.Composer" to FixtureComposer::class.java,
            "androidx.compose.ui.text.TextStyle" to FixtureTextStyle::class.java,
            "androidx.compose.foundation.layout.PaddingValues" to FixturePaddingValues::class.java,
            "androidx.compose.ui.semantics.Role" to FixtureRole::class.java,
            "kntr.common.comment.common.ui.StateValue" to FixtureStateValue::class.java,
            "kntr.common.comment.common.ui.ColorPair" to FixtureColorPair::class.java,
            "kntr.common.comment.common.ui.MultiHost" to FixtureMultiVersionActionButtons::class.java
        )
        val replacements = templates.entries.associate { (target, cls) ->
            internal(cls) to target.replace('.', '/')
        }
        val loader = TestRenamingClassLoader(
            parent = requireNotNull(javaClass.classLoader),
            templates = templates,
            replacements = replacements
        )
        val composerCls = loader.loadClass("androidx.compose.runtime.Composer")
        val stateCls = loader.loadClass("kntr.common.comment.common.ui.StateValue")
        val colorCls = loader.loadClass("kntr.common.comment.common.ui.ColorPair")
        val hostCls = loader.loadClass("kntr.common.comment.common.ui.MultiHost")
        val methods = hostCls.declaredMethods.associateBy { it.name }

        assertTrue(ReplyTopologyComposeActionBar.isActionButton(methods.getValue("a899"), composerCls))
        assertTrue(ReplyTopologyComposeActionBar.isActionButton(methods.getValue("a906"), composerCls))
        assertTrue(ReplyTopologyComposeActionBar.isActionButton(methods.getValue("a918"), composerCls))
        assertFalse(ReplyTopologyComposeActionBar.isActionButton(methods.getValue("b899"), composerCls))
        assertFalse(ReplyTopologyComposeActionBar.isActionButton(methods.getValue("b918"), composerCls))

        assertTrue(ReplyTopologyComposeActionBar.isAnimatedActionButton(methods.getValue("b899"), stateCls, colorCls, composerCls))
        assertTrue(ReplyTopologyComposeActionBar.isAnimatedActionButton(methods.getValue("b918"), stateCls, colorCls, composerCls))
        assertFalse(ReplyTopologyComposeActionBar.isAnimatedActionButton(methods.getValue("a899"), stateCls, colorCls, composerCls))
        assertFalse(ReplyTopologyComposeActionBar.isAnimatedActionButton(methods.getValue("a918"), stateCls, colorCls, composerCls))

        // 9.18 (25 参: 21 用户参 + Composer + 3 changed ints, 无 defaultMask): 尾部 3 int 均为 0 且第 1/2 String 为 label/description
        val b918 = methods.getValue("b918")
        val b918Args = ReplyTopologyComposeActionBar.buildAnimatedButtonArgs(
            parameterTypes = b918.parameterTypes,
            composerIndex = 21,
            hasDefaultMask = false,
            onClick = "click",
            modifier = "mod",
            emptyStateValue = "empty",
            labelState = "lblState",
            hostTextStyle = "hostStyle",
            textSp12 = 12L,
            textColors = "colors",
            hostPadding1 = "p1",
            hostPadding2 = "p2",
            hostPadding3 = "p3",
            label = "脉络",
            description = "查看脉络",
            composer = "composer"
        )
        assertEquals(25, b918Args.size)
        assertEquals("hostStyle", b918Args[7])
        assertEquals("p1", b918Args[11])
        assertEquals("脉络", b918Args[15])
        assertEquals("查看脉络", b918Args[17])
        assertNull(b918Args[18])
        assertEquals("composer", b918Args[21])
        assertEquals(0, b918Args[24])

        // 9.19-9.23 (23 参: 19 用户参 + Composer + 2 changed + 1 defaultMask): 缺省参数位必须置入 defaultMask
        val b923Types = FixtureActionButtonHost::class.java.declaredMethods.single { it.name == "b" }.parameterTypes
        val b923Args = ReplyTopologyComposeActionBar.buildAnimatedButtonArgs(
            parameterTypes = b923Types,
            composerIndex = 19,
            hasDefaultMask = true,
            onClick = "click",
            modifier = "mod",
            emptyStateValue = "empty",
            labelState = "lblState",
            hostTextStyle = null,
            textSp12 = 12L,
            textColors = "colors",
            hostPadding1 = "p1",
            hostPadding2 = null,
            hostPadding3 = null,
            label = "脉络",
            description = "查看脉络",
            composer = "composer"
        )
        val mask = b923Args[22] as Int
        val expectedMask = (1 shl 7) or (1 shl 12) or (1 shl 13) or (1 shl 16) or (1 shl 18)
        assertEquals(expectedMask, mask)
    }

    @Test
    fun `partial compose action bar install reports incomplete and retries missing hooks idempotently`() {
        val loader = composeActionBarLoader()
        val recorder = PlayerPortTestRegistrar()
        val baseRegistrar = testRegistrar(recorder)
        var failEmit = true
        val flakyRegistrar = object : HookRegistrar by baseRegistrar {
            override fun exact(
                id: String,
                owner: Class<*>,
                methodName: String,
                vararg parameterTypes: Class<*>,
                block: ModernMemberHookCreator.() -> Unit
            ) {
                if (failEmit && id == "reply.topology.compose.actionbar.emit") {
                    error("Injected emit hook failure")
                }
                baseRegistrar.exact(id, owner, methodName, *parameterTypes, block = block)
            }
        }
        val actionBar = ReplyTopologyComposeActionBar(findSeed = { null }) { _, _ -> }
        val first = actionBar.install(env(loader, flakyRegistrar, mutableListOf()))
        assertEquals(FeatureInstallResult.Installed(4, complete = false), first)
        assertFalse("reply.topology.compose.actionbar.emit" in recorder.hooks)

        failEmit = false
        val second = actionBar.install(env(loader, flakyRegistrar, mutableListOf()))
        assertEquals(FeatureInstallResult.Installed(5, complete = true), second)
        assertTrue("reply.topology.compose.actionbar.emit" in recorder.hooks)
    }

    @Test
    fun `installer preserves compose action bar retry through prepareAdaptedRetry(null)`() {
        val loader = composeActionBarLoader(
            includeProtoAndMoss = true,
            include923Mapper = false,
            includeCommentItem = false
        )
        val recorder = PlayerPortTestRegistrar()
        val baseRegistrar = testRegistrar(recorder)
        var failEmit = true
        val flakyRegistrar = object : HookRegistrar by baseRegistrar {
            override fun exact(
                id: String,
                owner: Class<*>,
                methodName: String,
                vararg parameterTypes: Class<*>,
                block: ModernMemberHookCreator.() -> Unit
            ) {
                if (failEmit && id == "reply.topology.compose.actionbar.emit") {
                    error("Injected emit hook failure")
                }
                baseRegistrar.exact(id, owner, methodName, *parameterTypes, block = block)
            }
        }
        val environment = env(loader, flakyRegistrar, mutableListOf())
        val cachedWire = VersionAdapter.HookPoint("kmp.CachedEngine", "invoke", emptyList())
        val installer = CommentTopologyFeatureInstaller(
            enabled = true,
            points = null,
            lowBindPoint = null,
            highBindPoint = null,
            kmpGrpcWireEngine = cachedWire
        )
        val first = installer.install(environment)
        assertTrue(first is FeatureInstallResult.Installed)
        assertFalse((first as FeatureInstallResult.Installed).complete)
        assertFalse("reply.topology.compose.actionbar.emit" in recorder.hooks)
        assertTrue(installer.requiresComposeAdaptationRetry)

        // adapted == null (no new commentComposeMenu / kmpGrpcWireEngine) must still retain retry for partial actionBar
        // and must NOT wipe previously cached compose/wire points
        assertTrue(installer.prepareAdaptedRetry(null))
        assertFalse(installer.requiresAdaptationRetry)
        assertTrue(installer.requiresComposeAdaptationRetry)

        failEmit = false
        installer.retryAdapted(environment, FeatureInstallCoordinator(environment))
        assertFalse(installer.requiresComposeAdaptationRetry)
        assertTrue("reply.topology.compose.actionbar.emit" in recorder.hooks)
        val wireField = CommentTopologyFeatureInstaller::class.java.getDeclaredField("kmpGrpcWireRef").apply {
            isAccessible = true
        }
        assertSame(cachedWire, (wireField.get(installer) as java.util.concurrent.atomic.AtomicReference<*>).get())
    }

    @Test
    fun `compose action bar supports 924 and 925 five-parameter boolean slot methods and rejects non-boolean extras`() {
        val loader924 = composeActionBarLoader(rendererTemplate = FixtureActionBarRenderer924::class.java)
        val resolved = requireNotNull(ReplyTopologyComposeActionBar.resolveMembers(loader924))
        assertEquals(listOf("d", "e", "g", "i"), resolved.slotButtonMethods.map { it.name })
        assertEquals(listOf(5, 4, 5, 5), resolved.slotButtonMethods.map { it.parameterCount })

        val recorder = PlayerPortTestRegistrar()
        val evidence = mutableListOf<FeatureRuntimeStage>()
        val anchor = stubAnchor()
        val seed = ReplyTopologySeed(ReplyTopologyThreadKey(1L, 1L, 92401L), 3, emptyList())
        val actionBar = ReplyTopologyComposeActionBar(
            findSeed = { id -> if (id == 92401L) seed else null },
            viewContext = { view -> requireNotNull((view as FakeView).fakeContext) }
        ) { _, _ -> }
        val result = actionBar.install(env(loader924, testRegistrar(recorder), evidence))
        assertEquals(FeatureInstallResult.Installed(6, complete = true), result)

        val groupEvents = mutableListOf<String>()
        val composerClass = loader924.loadClass("androidx.compose.runtime.Composer")
        val composer = Proxy.newProxyInstance(loader924, arrayOf(composerClass)) { _, method, args ->
            when (method.name) {
                "consume" -> anchor
                "startReplaceGroup" -> {
                    groupEvents += "start:${args!![0]}"
                    Unit
                }
                "endReplaceGroup" -> {
                    groupEvents += "end"
                    Unit
                }
                else -> null
            }
        }

        val buttonType = loader924.loadClass(ReplyTopologyComposeActionBar.BUTTON_TYPE)
        val moreEnum = buttonType.enumConstants!!.single { (it as Enum<*>).name == "MORE" }
        val otherEnum = buttonType.enumConstants!!.first { (it as Enum<*>).name != "MORE" }
        val modelClass = loader924.loadClass("kntr.common.comment.card.model.comment.a")
        val ctx = loader924.loadClass("lgo").getDeclaredConstructor().newInstance()
        val model = modelClass.getDeclaredConstructor(
            java.lang.Long.TYPE, java.lang.Long.TYPE, java.lang.Long.TYPE, java.lang.Long.TYPE
        ).newInstance(1L, 92401L, 0L, 0L)

        val uiHost = loader924.loadClass("kntr.common.comment.common.ui.a")
        val stateClass = loader924.loadClass("z71")
        val stateCtor = stateClass.getDeclaredConstructor(Any::class.java, Any::class.java, Any::class.java)
        val colorClass = loader924.loadClass("o71")
        val colorCtor = colorClass.getDeclaredConstructor(stateClass, stateClass)
        val moreColors = colorCtor.newInstance(
            stateCtor.newInstance("CARD_ACTION_ICON_NORMAL", null, null),
            stateCtor.newInstance(null, null, null)
        )
        val moreIcon = stateCtor.newInstance("more_vertical_icon", null, null)
        val nonNullText = stateCtor.newInstance("99", null, null)

        // Dispatch MORE -> outer e#4 (slot.1) -> nested OTHER -> g#5 (slot.2) must NOT steal lock;
        // text-bearing button under MORE must NOT steal lock; real icon-only emit in d#5 (slot.0) locks d#5.
        val actionArgs = arrayOfNulls<Any?>(27).apply {
            this[0] = { }
            this[1] = Modifier
            this[2] = false
            this[3] = false
            this[4] = moreIcon
            this[5] = 0f
            this[6] = null
            this[7] = null
            this[8] = 0L
            this[9] = moreColors
            this[10] = 0f
            this[14] = false
            this[15] = 0
            this[16] = 0
            this[17] = "more"
            this[19] = "more_desc"
            this[22] = composer
            this[23] = 0
            this[24] = 0
            this[25] = 0
            this[26] = 0
        }
        val textButtonArgs = actionArgs.copyOf().apply { this[6] = nonNullText }
        recorder.invoke(
            "reply.topology.compose.actionbar.render",
            args = arrayOf(moreEnum, model, null, ctx, Modifier, null, false, composer, 0, 0)
        ) {
            // Nested RenderButton(OTHER) inside MORE must mask capture and restore MORE afterward.
            recorder.invoke(
                "reply.topology.compose.actionbar.render",
                args = arrayOf(otherEnum, model, null, ctx, Modifier, null, false, composer, 0, 0)
            ) {
                recorder.invoke(
                    "reply.topology.compose.actionbar.slot.2",
                    args = arrayOf(model, ctx, false, composer, 0)
                ) {
                    recorder.invoke("reply.topology.compose.actionbar.emit", args = actionArgs) { null }
                    null
                }
                null
            }
            // Text-bearing ActionButton inside MORE must not lock g#5.
            recorder.invoke(
                "reply.topology.compose.actionbar.slot.2",
                args = arrayOf(model, ctx, false, composer, 0)
            ) {
                recorder.invoke("reply.topology.compose.actionbar.emit", args = textButtonArgs) { null }
                null
            }
            // Outer Render e#4 (slot.1) calling d#5 (slot.0) -> emit must lock d#5, never e#4.
            recorder.invoke(
                "reply.topology.compose.actionbar.slot.1",
                args = arrayOf(model, ctx, composer, 0)
            ) {
                recorder.invoke(
                    "reply.topology.compose.actionbar.slot.0",
                    args = arrayOf(model, ctx, false, composer, 0)
                ) {
                    recorder.invoke("reply.topology.compose.actionbar.emit", args = actionArgs) { null }
                    null
                }
                null
            }
            null
        }
        assertEquals(listOf("start:1381257040", "end"), groupEvents)
        assertEquals(1, uiHost.getDeclaredField("emitCount").getInt(null))
        assertEquals(listOf(FeatureRuntimeStage.OBSERVED), evidence)

        // Direct e#4 (slot.1) must never emit after d#5 is locked, while direct d#5 recomposition does emit.
        groupEvents.clear()
        recorder.invoke(
            "reply.topology.compose.actionbar.slot.1",
            args = arrayOf(model, ctx, composer, 0)
        ) {
            recorder.invoke("reply.topology.compose.actionbar.emit", args = actionArgs) { null }
            null
        }
        assertTrue(groupEvents.isEmpty())
        assertEquals(1, uiHost.getDeclaredField("emitCount").getInt(null))

        recorder.invoke(
            "reply.topology.compose.actionbar.slot.0",
            args = arrayOf(model, ctx, false, composer, 0)
        ) {
            recorder.invoke("reply.topology.compose.actionbar.emit", args = actionArgs) { null }
            null
        }
        assertEquals(listOf("start:1381257040", "end"), groupEvents)
        assertEquals(2, uiHost.getDeclaredField("emitCount").getInt(null))

        // Non-Boolean extra parameter must fail closed.
        val badLoader = composeActionBarLoader(rendererTemplate = FixtureActionBarRendererBadExtraParam::class.java)
        assertNull(ReplyTopologyComposeActionBar.resolveMembers(badLoader))
    }
}
