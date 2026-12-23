// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.graphics.Canvas
import android.os.Bundle
import android.view.View
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.RecyclerView
import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.FollowFeedPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernMemberHookCreator
import com.Bilibili_Innocent_Lab.xposedmodule.testsupport.TestRenamingClassLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowFeedFeatureInstallerTest {

    @Suppress("unused", "UNUSED_PARAMETER")
    class FakeItem {
        @JvmField val n: List<Any> = emptyList()
        @JvmField val j: FakeItem? = null
        fun a(): Long = 1L
        fun b(): List<Any> = emptyList()
        fun h(): Boolean = false
    }

    @Suppress("unused")
    class FakeModule {
        @JvmField val a: FakeItem = FakeItem()
        fun M(): FakeItem = a
        fun O(): Boolean = false
    }

    @Suppress("unused", "UNUSED_PARAMETER")
    open class FakePainter : RecyclerView.ItemDecoration() {
        fun paint(canvas: Canvas, recycler: RecyclerView, view: View, module: FakeModule) = Unit
    }

    class FakeHomeDecoration : FakePainter()

    @Suppress("unused", "UNUSED_PARAMETER")
    class MediatorFragmentNoPauseOverrideTemplate : Fragment() {
        override fun onViewCreated(view: View, savedInstanceState: Bundle?) = Unit
        override fun onDestroyView() = Unit
    }

    @Test
    fun baseFrameworkFragmentPauseResumeIsSkippedAndRegistrationFailureSkipsCleanly() {
        val loader = TestRenamingClassLoader(
            parent = requireNotNull(javaClass.classLoader),
            templates = mapOf(
                "com.bilibili.bplus.followinglist.home.mediator.MediatorFragment" to
                    MediatorFragmentNoPauseOverrideTemplate::class.java
            )
        )
        val points = FollowFeedPoints(
            painterOwnerClass = FakePainter::class.java.name,
            painterMethod = "paint",
            moduleClass = FakeModule::class.java.name,
            itemClass = FakeItem::class.java.name,
            homeDecorationClass = FakeHomeDecoration::class.java.name,
            modelFamily = "current"
        )
        val registrar = PlayerPortTestRegistrar()
        val env = HookEnvironment(
            processName = "tv.danmaku.bili",
            classLoader = loader,
            hookPoints = HookPointRegistry(loader),
            registrar = registrar,
            logInfo = { _, _ -> },
            logError = { _, _ -> },
            reportStatus = { _, _ -> }
        )

        val installed = FollowFeedFeatureInstaller(enabled = true, points = points).install(env)
        assertTrue(installed is FeatureInstallResult.Installed)
        assertTrue(registrar.hooks.containsKey("follow_feed.create"))
        assertTrue(registrar.hooks.containsKey("follow_feed.destroy"))
        assertFalse(registrar.hooks.containsKey("follow_feed.onPause"))
        assertFalse(registrar.hooks.containsKey("follow_feed.onResume"))

        val errors = mutableListOf<String>()
        val failingRegistrar = object : HookRegistrar by TestHookRegistrar {
            override fun exact(
                id: String,
                owner: Class<*>,
                methodName: String,
                vararg parameterTypes: Class<*>,
                block: ModernMemberHookCreator.() -> Unit
            ) {
                if (id == "follow_feed.bind") error("simulated hook registration failure")
            }
        }
        val failed = runCatching {
            FollowFeedFeatureInstaller(enabled = true, points = points).install(
                env.copy(registrar = failingRegistrar, logError = { key, _ -> errors += key })
            )
        }
        assertTrue(failed.isFailure)
        assertTrue("follow_feed_register_failed" in errors)
    }
}
