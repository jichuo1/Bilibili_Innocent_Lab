// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.content.Context
import android.view.View
import android.view.ViewGroup
import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.testsupport.TestRenamingClassLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue

class MerchandiseFeatureInstallerTest {

    class EntryWithGetRoot {
        @Suppress("unused")
        fun getRoot(): View? = null
    }

    class EntryWithoutGetRoot

    class MerchComponentTemplate {
        @Suppress("UNUSED_PARAMETER")
        fun createViewEntry(context: Context?, parent: ViewGroup?): Any? = null
    }

    interface TemplateDecoder

    class TemplateMerchandiseData(val items: List<String>) {
        constructor() : this(emptyList())
    }

    class TemplateMerchandiseDataSerializer {
        @Suppress("UNUSED_PARAMETER")
        fun deserialize(decoder: TemplateDecoder): Any = TemplateMerchandiseData(listOf("promo-item"))
    }

    private val environment = HookEnvironment(
        processName = "tv.danmaku.bili",
        classLoader = javaClass.classLoader,
        hookPoints = HookPointRegistry(javaClass.classLoader),
        registrar = TestHookRegistrar,
        logInfo = { _, _ -> },
        logError = { _, _ -> },
        reportStatus = { _, _ -> }
    )

    fun `skips cleanly when disabled`() {
        assertEquals(
            FeatureInstallResult.Skipped("disabled"),
            MerchandiseFeatureInstaller(enabled = false).install(environment)
        )
    }

    fun `skips cleanly when host component is absent`() {
        assertEquals(
            true,
            (MerchandiseFeatureInstaller(enabled = true).install(environment)
                as FeatureInstallResult.Skipped).reason.startsWith("missing:")
        )
    }

    fun `caches getRoot method across lookups and handles null root safely`() {
        val installer = MerchandiseFeatureInstaller(enabled = true)
        val first = installer.resolveGetRoot(EntryWithGetRoot::class.java)
        val second = installer.resolveGetRoot(EntryWithGetRoot::class.java)
        assertSame(first, second)
        assertEquals("getRoot", first?.name)
        assertNull(installer.resolveGetRoot(EntryWithoutGetRoot::class.java))
        assertNull(installer.resolveGetRoot(EntryWithoutGetRoot::class.java))

        val loader = TestRenamingClassLoader(
            parent = requireNotNull(javaClass.classLoader),
            templates = mapOf(
                "com.bilibili.ship.theseus.united.page.intro.module.merchandise.MerchandiseComponent" to
                    MerchComponentTemplate::class.java
            )
        )
        val registrar = PlayerPortTestRegistrar()
        val result = installer.install(
            HookEnvironment(
                processName = "tv.danmaku.bili",
                classLoader = loader,
                hookPoints = HookPointRegistry(loader),
                registrar = registrar,
                logInfo = { _, _ -> },
                logError = { _, _ -> },
                reportStatus = { _, _ -> }
            )
        )
        assertEquals(FeatureInstallResult.Installed(), result)
        assertTrue(registrar.hooks.containsKey(MerchandiseFeatureInstaller.HOOK_CREATE_VIEW_ENTRY))
        val entry = EntryWithGetRoot()
        val returned = registrar.invoke(
            MerchandiseFeatureInstaller.HOOK_CREATE_VIEW_ENTRY,
            loader.loadClass("com.bilibili.ship.theseus.united.page.intro.module.merchandise.MerchandiseComponent")
                .getDeclaredConstructor().newInstance(),
            arrayOf(null, null)
        ) { entry }
        assertSame(entry, returned)
    }

    fun `theseus2 serializer after-hook replaces deserialized MerchandiseData with empty default`() {
        val loader = TestRenamingClassLoader(
            parent = requireNotNull(javaClass.classLoader),
            templates = mapOf(
                "kotlinx.serialization.encoding.Decoder" to TemplateDecoder::class.java,
                MerchandiseFeatureInstaller.THESEUS2_DATA_CLASS to TemplateMerchandiseData::class.java,
                MerchandiseFeatureInstaller.THESEUS2_SERIALIZER_CLASS to TemplateMerchandiseDataSerializer::class.java
            ),
            replacements = mapOf(
                TemplateDecoder::class.java.name.replace('.', '/') to "kotlinx/serialization/encoding/Decoder",
                TemplateMerchandiseData::class.java.name.replace('.', '/') to
                    MerchandiseFeatureInstaller.THESEUS2_DATA_CLASS.replace('.', '/')
            )
        )
        val registrar = PlayerPortTestRegistrar()
        val stages = mutableListOf<FeatureRuntimeStage>()
        val result = MerchandiseFeatureInstaller(enabled = true).install(
            HookEnvironment(
                processName = "tv.danmaku.bili",
                classLoader = loader,
                hookPoints = HookPointRegistry(loader),
                registrar = registrar,
                logInfo = { _, _ -> },
                logError = { _, _ -> },
                reportStatus = { _, _ -> },
                runtimeEvidence = { _, stage, _ -> stages += stage }
            )
        )
        assertEquals(FeatureInstallResult.Installed(1), result)
        assertTrue(registrar.hooks.containsKey(MerchandiseFeatureInstaller.HOOK_THESEUS2_DESERIALIZE))
        val dataClass = loader.loadClass(MerchandiseFeatureInstaller.THESEUS2_DATA_CLASS)
        val populated = dataClass.getDeclaredConstructor(List::class.java).newInstance(listOf("promo-item"))
        val serializer = loader.loadClass(MerchandiseFeatureInstaller.THESEUS2_SERIALIZER_CLASS)
            .getDeclaredConstructor().newInstance()
        val replaced = registrar.invoke(
            MerchandiseFeatureInstaller.HOOK_THESEUS2_DESERIALIZE,
            serializer,
            arrayOf(null)
        ) { populated }
        assertTrue(dataClass.isInstance(replaced))
        val items = dataClass.getDeclaredMethod("getItems").invoke(replaced) as List<*>
        assertTrue(items.isEmpty())
        assertEquals(listOf(FeatureRuntimeStage.OBSERVED, FeatureRuntimeStage.APPLIED), stages)
    }

    @org.junit.Test
    fun verifyAllCases() {
        fun runIsolated(block: (MerchandiseFeatureInstallerTest) -> Unit) {
            val s = MerchandiseFeatureInstallerTest()
            block(s)
        }
        runIsolated { s -> s.`skips cleanly when disabled`() }
        runIsolated { s -> s.`skips cleanly when host component is absent`() }
        runIsolated { s -> s.`caches getRoot method across lookups and handles null root safely`() }
        runIsolated { s -> s.`theseus2 serializer after-hook replaces deserialized MerchandiseData with empty default`() }
    }
}
