// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.content.Context
import android.content.ContextWrapper
import android.view.View
import android.view.ViewGroup
import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.GamePromotionFeatureInstaller.MentionViewEntry
import com.Bilibili_Innocent_Lab.xposedmodule.testsupport.TestRenamingClassLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GameMentionCompatibilityTest {
    interface Entry
    class Renamed(val root: View) : Entry
    class Alternative(val root: View) : Entry
    class Typed<T : View>(val root: T) : Entry
    class TypedHeader : Body() {
        override fun createViewEntry(context: Context, parent: ViewGroup): Typed<android.widget.FrameLayout> =
            error("fixture")
    }
    open class Body {
        open fun createViewEntry(context: Context, parent: ViewGroup): Entry = error("fixture")
        fun createViewEntry(context: Context): String = "other overload"
    }
    class Header : Body() {
        override fun createViewEntry(context: Context, parent: ViewGroup): Renamed = error("fixture")
    }

    class Broken(val root: View) { init { error("fixture") } }
    class BrokenBody {
        fun createViewEntry(context: Context, parent: ViewGroup): Broken = error("fixture")
    }
    class Mentions {
        fun getTitle() = "native"
        fun getTitle(position: Int) = position
    }

    @Test fun entryUsesCompatibleCovariantReturnAcrossBridgeAndOverload() {
        val body = checkNotNull(MentionViewEntry.resolve(Body::class.java))
        val header = checkNotNull(MentionViewEntry.resolve(Header::class.java))
        assertEquals(2, header.methods.size)
        assertFalse(header.implementation.isBridge)
        assertEquals(1, body.methods.size)
        assertNull(body.emptyViewConstructor(null))
        assertSame(Renamed::class.java, body.emptyViewConstructor(header)?.declaringClass)
        assertSame(Renamed::class.java, header.emptyViewConstructor(body)?.declaringClass)
        assertSame(View::class.java, header.rootConstructor()?.declaringClass)
        val typed = checkNotNull(MentionViewEntry.resolve(TypedHeader::class.java))
        assertSame(android.widget.FrameLayout::class.java, typed.rootConstructor()?.declaringClass)
    }

    @Test fun failedPlaceholderPreservesHostResultAndOnlyZeroArgumentGetterIsRegistered() {
        val loader = TestRenamingClassLoader(javaClass.classLoader!!, templates = mapOf(
            "com.bilibili.biligame.videocard.GameVideoMentionedComponent" to BrokenBody::class.java,
            "com.bapis.bilibili.app.viewunite.common.VideoMentions" to Mentions::class.java
        ))
        val registrar = PlayerPortTestRegistrar()
        val environment = HookEnvironment("tv.danmaku.bili", loader, HookPointRegistry(loader), registrar,
            { _, _ -> }, { _, _ -> }, { _, _ -> })
        GamePromotionFeatureInstaller(true).install(environment)
        val getter = registrar.hooks.getValue("game_mentioned.video_mentions_title").member
        assertEquals(0, getter.parameterCount)
        val hostResult = Any()
        val received = registrar.invoke("game_mentioned.component_view_entry",
            args = arrayOf(ContextWrapper(null), null)) { hostResult }
        assertSame(hostResult, received)
    }

    class TemplateVideoMentionedCard
    class TemplateClickArea
    class TemplateHalfEntry
    class TemplateTheseusGameHalfDetailHost {
        @Suppress("UNUSED_PARAMETER")
        fun a(
            card: TemplateVideoMentionedCard,
            area: TemplateClickArea,
            entry: TemplateHalfEntry,
            source: String,
            cb: (Boolean) -> Unit
        ): Boolean = true
    }

    @Test fun theseus2GameHalfDetailHostIsResolvedAndDisabled() {
        val cardName = "com.bilibili.playerbizcommon3.videomentioned.VideoMentionedCard"
        val loader = TestRenamingClassLoader(
            parent = javaClass.classLoader!!,
            templates = mapOf(
                cardName to TemplateVideoMentionedCard::class.java,
                GamePromotionFeatureInstaller.THESEUS2_HALF_DETAIL_HOST to TemplateTheseusGameHalfDetailHost::class.java,
                "com.bapis.bilibili.app.viewunite.common.VideoMentions" to Mentions::class.java
            ),
            replacements = mapOf(
                TemplateVideoMentionedCard::class.java.name.replace('.', '/') to cardName.replace('.', '/')
            )
        )
        val registrar = PlayerPortTestRegistrar()
        val environment = HookEnvironment(
            "tv.danmaku.bili",
            loader,
            HookPointRegistry(loader),
            registrar,
            { _, _ -> },
            { _, _ -> },
            { _, _ -> }
        )
        val result = GamePromotionFeatureInstaller(true).install(environment)
        assertTrue(result is FeatureInstallResult.Installed)
        assertTrue(GamePromotionFeatureInstaller.HOOK_THESEUS2_HALF_DETAIL in registrar.hooks)
        val blocked = registrar.invoke(
            GamePromotionFeatureInstaller.HOOK_THESEUS2_HALF_DETAIL,
            args = arrayOf(null, null, null, "detail", null)
        ) { true }
        assertEquals(false, blocked)
    }
}
