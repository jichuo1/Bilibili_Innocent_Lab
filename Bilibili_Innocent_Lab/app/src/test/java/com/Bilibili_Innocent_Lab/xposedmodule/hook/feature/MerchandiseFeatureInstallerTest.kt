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
        @Suppress("unused", "UNUSED_PARAMETER")
        fun createViewEntry(context: Context?, parent: ViewGroup?): Any? = null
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

    @org.junit.Test
    fun verifyAllCases() {
        fun runIsolated(block: (MerchandiseFeatureInstallerTest) -> Unit) {
            val s = MerchandiseFeatureInstallerTest()
            block(s)
        }
        runIsolated { s -> s.`skips cleanly when disabled`() }
        runIsolated { s -> s.`skips cleanly when host component is absent`() }
        runIsolated { s -> s.`caches getRoot method across lookups and handles null root safely`() }
    }
}
