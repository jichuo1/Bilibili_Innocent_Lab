// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.testsupport.TestRenamingClassLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemMediaNotificationFeatureInstallerTest {

    interface TemplateGDeviceDecision {
        fun getBoolean(key: String, defaultValue: Boolean): Boolean
    }

    class TemplateDeviceDecisionFacade {
        @Suppress("UNUSED_PARAMETER")
        fun getBoolean(key: String, defaultValue: Boolean): Boolean = defaultValue
    }

    class TemplateDeviceDecisionImpl : TemplateGDeviceDecision {
        override fun getBoolean(key: String, defaultValue: Boolean): Boolean = defaultValue
    }

    object TemplateKotlinDd {
        @JvmStatic
        @Suppress("UNUSED_PARAMETER")
        fun getBool(decision: Any?, key: String, defaultValue: Boolean): Boolean = defaultValue
    }

    class TemplateKConfig {
        @Suppress("UNUSED_PARAMETER")
        fun ff(key: String, defaultValue: Boolean): Boolean = defaultValue
    }

    @Test
    fun `disabled non-main and missing boundaries skip cleanly`() {
        val emptyLoader = object : ClassLoader(null) {}
        val statuses = linkedMapOf<String, String>()
        val env = HookEnvironment(
            processName = "tv.danmaku.bili",
            classLoader = emptyLoader,
            hookPoints = HookPointRegistry(emptyLoader),
            registrar = PlayerPortTestRegistrar(),
            logInfo = { _, _ -> },
            logError = { _, _ -> },
            reportStatus = { k, v -> statuses[k] = v }
        )
        assertEquals(
            FeatureInstallResult.Skipped("disabled"),
            SystemMediaNotificationFeatureInstaller(false).install(env)
        )
        assertEquals(
            FeatureInstallResult.Skipped("non-main-process"),
            SystemMediaNotificationFeatureInstaller(true).install(env.copy(processName = "tv.danmaku.bili:web"))
        )
        assertEquals(
            FeatureInstallResult.Skipped("missing-config-boundary"),
            SystemMediaNotificationFeatureInstaller(true).install(env)
        )
        assertEquals("missing-config-boundary", statuses["system_media_notification_status"])
    }

    @Test
    fun `covers DeviceDecision GDeviceDecision impl IDeviceDecisionKt and KConfig boundaries`() {
        val gddName = "com.bilibili.lib.dd.GDeviceDecision"
        val implName = "com.bilibili.lib.dd.a"
        val loader = TestRenamingClassLoader(
            parent = requireNotNull(javaClass.classLoader),
            templates = mapOf(
                "com.bilibili.lib.dd.DeviceDecision" to TemplateDeviceDecisionFacade::class.java,
                gddName to TemplateGDeviceDecision::class.java,
                implName to TemplateDeviceDecisionImpl::class.java,
                "kntr.base.dd.IDeviceDecisionKt" to TemplateKotlinDd::class.java,
                "kntr.base.config.KConfig" to TemplateKConfig::class.java
            ),
            replacements = mapOf(
                TemplateGDeviceDecision::class.java.name.replace('.', '/') to gddName.replace('.', '/')
            )
        )
        val registrar = PlayerPortTestRegistrar()
        val statuses = linkedMapOf<String, String>()
        val env = HookEnvironment(
            processName = "tv.danmaku.bili",
            classLoader = loader,
            hookPoints = HookPointRegistry(loader),
            registrar = registrar,
            logInfo = { _, _ -> },
            logError = { _, _ -> },
            reportStatus = { k, v -> statuses[k] = v }
        )
        val result = SystemMediaNotificationFeatureInstaller(true).install(env)
        assertEquals(FeatureInstallResult.Installed(4, complete = true), result)
        assertEquals("success", statuses["system_media_notification_status"])
        assertTrue("system.media.dd.0" in registrar.hooks)
        assertTrue("system.media.dd_impl.0.0" in registrar.hooks)
        assertTrue("system.media.kotlin_dd.0" in registrar.hooks)
        assertTrue("system.media.kconfig.0" in registrar.hooks)

        val targetKey = SystemMediaNotificationFeatureInstaller.DEVICE_DECISION_KEY
        // Facade, GDeviceDecision impl, and KConfig check key at index 0.
        for (hookId in listOf("system.media.dd.0", "system.media.dd_impl.0.0", "system.media.kconfig.0")) {
            assertEquals(true, registrar.invoke(hookId, args = arrayOf(targetKey, false)) { false })
            assertEquals(false, registrar.invoke(hookId, args = arrayOf("unrelated_key", false)) { false })
        }
        // IDeviceDecisionKt.getBool(decision, key, default) checks key at index 1.
        assertEquals(true, registrar.invoke("system.media.kotlin_dd.0", args = arrayOf(Any(), targetKey, false)) { false })
        assertEquals(false, registrar.invoke("system.media.kotlin_dd.0", args = arrayOf(Any(), "unrelated_key", false)) { false })
    }
}
