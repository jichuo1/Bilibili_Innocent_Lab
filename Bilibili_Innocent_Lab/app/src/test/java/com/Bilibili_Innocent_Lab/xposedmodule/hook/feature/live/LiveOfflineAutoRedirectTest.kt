// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.live

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstallResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.LiveOfflineAutoRedirectFeatureInstaller
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerPortTestRegistrar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveOfflineAutoRedirectTest {

    private enum class FakeBehaviorType {
        LIVE_FEEDS_NOW_LIVE_CLOSE,
        LIVE_FEEDS_MANUAL_SWIPE
    }

    private enum class RenamedBehaviorType {
        LIVE_FEEDS_MANUAL_SWIPE
    }

    private class FakeBehavior(val type: FakeBehaviorType, val roomId: Long)

    private class AmbiguousBehavior(val first: FakeBehaviorType, val second: FakeBehaviorType)

    private class FakeFfkvUtil {
        fun getLiveRoomCloseScrollNext(): Boolean = false
    }

    private class FakeKConfig {
        fun ff(key: String, defaultValue: Boolean): Boolean = defaultValue
    }

    private class FakeGlobalFeedService {
        fun sh(behavior: FakeBehavior) = Unit
        fun qh(roomId: Long) = Unit
        companion object {
            @JvmStatic
            fun staticHelper(behavior: FakeBehavior) = Unit
        }
    }

    private class AmbiguousGlobalFeedService {
        fun first(behavior: FakeBehavior) = Unit
        fun second(behavior: FakeBehavior) = Unit
    }

    @Test
    fun `kconfig key matching is exact and never intercepts unrelated keys`() {
        assertTrue(LiveOfflineAutoRedirectPolicy.shouldOverrideKConfigFlag("dd.live_room_close_scroll_next"))
        assertFalse(LiveOfflineAutoRedirectPolicy.shouldOverrideKConfigFlag("live_room_close_scroll_next"))
        assertFalse(LiveOfflineAutoRedirectPolicy.shouldOverrideKConfigFlag("dd.live_room_close_scroll_next_v2"))
        assertFalse(LiveOfflineAutoRedirectPolicy.shouldOverrideKConfigFlag(""))
        assertFalse(LiveOfflineAutoRedirectPolicy.shouldOverrideKConfigFlag(null))
    }

    @Test
    fun `behavior type guard only suppresses offline room close behavior`() {
        assertTrue(LiveOfflineAutoRedirectPolicy.shouldSuppressBehaviorTypeName("LIVE_FEEDS_NOW_LIVE_CLOSE"))
        assertFalse(LiveOfflineAutoRedirectPolicy.shouldSuppressBehaviorTypeName("LIVE_FEEDS_MANUAL_SWIPE"))
        assertFalse(LiveOfflineAutoRedirectPolicy.shouldSuppressBehaviorTypeName("LIVE_FEEDS_RELOAD"))
        assertFalse(LiveOfflineAutoRedirectPolicy.shouldSuppressBehaviorTypeName(null))
    }

    @Test
    fun `structural resolvers pick unique classic behavior field sink and validate enum constant`() {
        assertTrue(LiveOfflineAutoRedirectFeatureInstaller.hasNowLiveCloseConstant(FakeBehaviorType::class.java))
        assertFalse(LiveOfflineAutoRedirectFeatureInstaller.hasNowLiveCloseConstant(RenamedBehaviorType::class.java))
        assertFalse(LiveOfflineAutoRedirectFeatureInstaller.hasNowLiveCloseConstant(String::class.java))

        val field = LiveOfflineAutoRedirectFeatureInstaller.resolveBehaviorTypeField(
            FakeBehavior::class.java,
            FakeBehaviorType::class.java
        )
        assertNotNull(field)
        val instance = FakeBehavior(FakeBehaviorType.LIVE_FEEDS_NOW_LIVE_CLOSE, 1001L)
        assertEquals(FakeBehaviorType.LIVE_FEEDS_NOW_LIVE_CLOSE, field!!.get(instance))

        assertNull(
            LiveOfflineAutoRedirectFeatureInstaller.resolveBehaviorTypeField(
                AmbiguousBehavior::class.java,
                FakeBehaviorType::class.java
            )
        )

        val sink = LiveOfflineAutoRedirectFeatureInstaller.resolveBehaviorSinkMethod(
            FakeGlobalFeedService::class.java,
            FakeBehavior::class.java
        )
        assertNotNull(sink)
        assertEquals("sh", sink!!.name)

        assertNull(
            LiveOfflineAutoRedirectFeatureInstaller.resolveBehaviorSinkMethod(
                AmbiguousGlobalFeedService::class.java,
                FakeBehavior::class.java
            )
        )
    }

    @Test
    fun `installer reports complete coverage keeps denominator on missing global feed and skips cleanly`() {
        fun loaderWith(mapping: Map<String, Class<*>>): ClassLoader = object : ClassLoader(javaClass.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> =
                mapping[name] ?: if (name.startsWith("com.bilibili.") || name.startsWith("kntr.")) {
                    throw ClassNotFoundException(name)
                } else {
                    super.loadClass(name, resolve)
                }
        }

        fun envFor(loader: ClassLoader?, process: String = "tv.danmaku.bili"): Triple<HookEnvironment, MutableMap<String, String>, MutableList<Pair<String, FeatureInstallResult>>> {
            val status = mutableMapOf<String, String>()
            val cov = mutableListOf<Pair<String, FeatureInstallResult>>()
            val env = HookEnvironment(
                processName = process,
                classLoader = loader,
                hookPoints = HookPointRegistry(loader ?: javaClass.classLoader),
                registrar = PlayerPortTestRegistrar(),
                logInfo = { _, _ -> },
                logError = { _, _ -> },
                reportStatus = { k, v -> status[k] = v },
                capabilityEvidence = { id, res -> cov += id to res }
            )
            return Triple(env, status, cov)
        }

        // Disabled & non-main process skip cleanly
        val (disabledEnv, disabledStatus, _) = envFor(javaClass.classLoader)
        assertTrue(LiveOfflineAutoRedirectFeatureInstaller(enabled = false).install(disabledEnv) is FeatureInstallResult.Skipped)
        assertEquals("disabled", disabledStatus["live_block_offline_auto_redirect_status"])

        val (subEnv, _, _) = envFor(javaClass.classLoader, process = "tv.danmaku.bili:web")
        assertTrue(LiveOfflineAutoRedirectFeatureInstaller(enabled = true).install(subEnv) is FeatureInstallResult.Skipped)

        // Missing classLoader reports ready = false (Skipped, not registration-failed)
        val (nullLoaderEnv, _, nullCov) = envFor(null)
        assertTrue(LiveOfflineAutoRedirectFeatureInstaller(enabled = true).install(nullLoaderEnv) is FeatureInstallResult.Skipped)
        assertEquals(1, nullCov.size)
        assertTrue(nullCov.single().second is FeatureInstallResult.Skipped)

        // Full 3/3 coverage (FFKV + GlobalFeedBehavior + KConfig)
        val fullLoader = loaderWith(
            mapOf(
                LiveOfflineAutoRedirectFeatureInstaller.LIVE_FFKV_UTIL_CLASS to FakeFfkvUtil::class.java,
                LiveOfflineAutoRedirectFeatureInstaller.LIVE_GLOBAL_FEED_SERVICE_CLASS to FakeGlobalFeedService::class.java,
                LiveOfflineAutoRedirectFeatureInstaller.LIVE_ROOM_FEED_BEHAVIOR_CLASS to FakeBehavior::class.java,
                LiveOfflineAutoRedirectFeatureInstaller.LIVE_ROOM_FEED_BEHAVIOR_TYPE_CLASS to FakeBehaviorType::class.java,
                LiveOfflineAutoRedirectFeatureInstaller.KCONFIG_CLASS to FakeKConfig::class.java
            )
        )
        val (fullEnv, fullStatus, _) = envFor(fullLoader)
        val fullRes = LiveOfflineAutoRedirectFeatureInstaller(enabled = true).install(fullEnv)
        assertTrue(fullRes is FeatureInstallResult.Installed && fullRes.complete && fullRes.hookCount == 3)
        assertEquals("success", fullStatus["live_block_offline_auto_redirect_status"])

        // When LiveRoomFeedBehavior exists but LiveGlobalFeedServiceImpl is missing/obfuscated, denominator stays 3 -> partial:2/3
        val partialLoader = loaderWith(
            mapOf(
                LiveOfflineAutoRedirectFeatureInstaller.LIVE_FFKV_UTIL_CLASS to FakeFfkvUtil::class.java,
                LiveOfflineAutoRedirectFeatureInstaller.LIVE_ROOM_FEED_BEHAVIOR_CLASS to FakeBehavior::class.java,
                LiveOfflineAutoRedirectFeatureInstaller.LIVE_ROOM_FEED_BEHAVIOR_TYPE_CLASS to FakeBehaviorType::class.java,
                LiveOfflineAutoRedirectFeatureInstaller.KCONFIG_CLASS to FakeKConfig::class.java
            )
        )
        val (partialEnv, partialStatus, _) = envFor(partialLoader)
        val partialRes = LiveOfflineAutoRedirectFeatureInstaller(enabled = true).install(partialEnv)
        assertTrue(partialRes is FeatureInstallResult.Installed && !partialRes.complete && partialRes.hookCount == 2)
        assertEquals("partial:2/3", partialStatus["live_block_offline_auto_redirect_status"])
    }
}
