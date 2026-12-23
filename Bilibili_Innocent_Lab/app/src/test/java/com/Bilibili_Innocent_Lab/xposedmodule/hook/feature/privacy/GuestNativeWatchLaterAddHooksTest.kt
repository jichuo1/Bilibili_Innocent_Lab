// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.privacy

import android.app.Activity
import androidx.fragment.app.Fragment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerPortTestRegistrar
import com.Bilibili_Innocent_Lab.xposedmodule.testsupport.TestRenamingClassLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

class GuestNativeWatchLaterAddHooksTest {

    @Suppress("unused", "UNUSED_PARAMETER")
    class WatchLaterManagerTemplate {
        fun j(a: Activity, s1: String, s2: String, s3: String, i1: Int, b: Boolean, i2: Int) = Unit
        fun k(f: Fragment, s1: String, s2: String, s3: String, i1: Int, i2: Int) = Unit
        fun p(a: Activity, s1: String, s2: String, i1: Int, i2: Int) = Unit
        fun i(resources: String, s1: String, s2: String, cont: Continuation<*>): Any? = null
        fun u(resources: String, s1: String, cont: Continuation<*>): Any? = null

        companion object {
            @JvmStatic fun m(s1: String, a: Activity, s2: String, s3: String, i1: Int, b: Boolean, i2: Int) = Unit
            @JvmStatic fun l(s1: String, f: Fragment, s2: String, s3: String, i1: Int, i2: Int) = Unit
            @JvmStatic fun r(s1: String, a: Activity, s2: String, i1: Int, i2: Int) = Unit
        }
    }

    @Suppress("unused")
    class WatchLaterToastTemplate {
        @JvmField var toast: String? = null
        @JvmField var avids: String? = null
        fun setShowToast(value: Boolean) = Unit
        fun setIconType(value: Int) = Unit
        fun setToast(value: String) { toast = value }
        fun setJumpText(value: String) = Unit
        fun setAppJumpLink(value: String) = Unit
        fun setAvids(value: String) { avids = value }
    }

    @Suppress("unused")
    object JobKtTemplate {
        @JvmStatic
        fun isActive(context: CoroutineContext): Boolean = true
    }

    @Test
    fun slowMetadataFetchRunsOffSingleThreadDiskIoExecutor() {
        val baseLoader = requireNotNull(javaClass.classLoader)
        val templates = linkedMapOf<String, Class<*>>(
            "tv.danmaku.bili.ui.watchlater.widget.WatchLaterManagerV2" to WatchLaterManagerTemplate::class.java,
            "tv.danmaku.bili.ui.watchlater.widget.WatchLaterManagerV2\$Companion" to WatchLaterManagerTemplate.Companion::class.java,
            "tv.danmaku.bili.ui.watchlater.data.WatchLaterAddToast" to WatchLaterToastTemplate::class.java
        )
        if (runCatching { baseLoader.loadClass("kotlinx.coroutines.JobKt") }.isFailure) {
            templates["kotlinx.coroutines.JobKt"] = JobKtTemplate::class.java
        }
        val loader = TestRenamingClassLoader(parent = baseLoader, templates = templates)
        val registrar = PlayerPortTestRegistrar()
        val env = HookEnvironment(
            "tv.danmaku.bili",
            loader,
            HookPointRegistry(loader),
            registrar,
            { _, _ -> },
            { _, _ -> },
            { _, _ -> }
        )

        val store = LocalVirtualLibrary(load = { null }, save = { })
        val singleIo = Executors.newSingleThreadExecutor { r -> Thread(r, "test-single-io").apply { isDaemon = true } }
        val metaWorker = Executors.newSingleThreadExecutor { r -> Thread(r, "test-meta-net").apply { isDaemon = true } }
        val fetchStarted = CountDownLatch(1)
        val releaseFetch = CountDownLatch(1)
        val done = CountDownLatch(1)
        val resumed = AtomicReference<Result<Any?>?>()

        val hooks = GuestNativeWatchLaterAddHooks.forTest(
            isGuest = { true },
            fetchMetadata = { _, aid ->
                fetchStarted.countDown()
                assertTrue(releaseFetch.await(5, TimeUnit.SECONDS))
                LocalVirtualLibrary.Video(aid, aid * 10, "video-$aid", 60_000L, 0L, 0L)
            },
            metadataExecutor = metaWorker,
            dispatchNative = { operation, complete ->
                singleIo.execute {
                    val out = runCatching { operation(store) }
                    complete(out)
                }
            }
        )

        try {
            hooks.install(env)
            val managerInstance = loader.loadClass("tv.danmaku.bili.ui.watchlater.widget.WatchLaterManagerV2")
                .getDeclaredConstructor().newInstance()
            val continuation = object : Continuation<Any?> {
                override val context: CoroutineContext = EmptyCoroutineContext
                override fun resumeWith(result: Result<Any?>) {
                    resumed.set(result)
                    done.countDown()
                }
            }
            registrar.invoke(
                "guest.native.later.add.u",
                managerInstance,
                arrayOf("12345", "", continuation)
            ) { null }

            assertTrue("metadata fetch should start off disk io thread", fetchStarted.await(5, TimeUnit.SECONDS))
            // Prove the single-thread disk io executor remains completely unblocked while fetchMetadata blocks!
            val diskReadWhileFetching = CountDownLatch(1)
            singleIo.execute { diskReadWhileFetching.countDown() }
            assertTrue("single-thread disk io must not block on network fetch", diskReadWhileFetching.await(5, TimeUnit.SECONDS))

            releaseFetch.countDown()
            assertTrue("watch later add should complete", done.await(5, TimeUnit.SECONDS))
            assertTrue(resumed.get()!!.isSuccess)
            assertEquals(listOf(12345L), store.readSnapshot().collections.watchLater.map { it.aid })
        } finally {
            releaseFetch.countDown()
            singleIo.shutdownNow()
            metaWorker.shutdownNow()
        }
    }
}
