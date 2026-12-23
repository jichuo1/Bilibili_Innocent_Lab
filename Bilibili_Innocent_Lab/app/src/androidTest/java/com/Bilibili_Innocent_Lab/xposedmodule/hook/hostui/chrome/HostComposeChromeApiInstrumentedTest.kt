// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.chrome

import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dalvik.system.PathClassLoader
import java.io.File
import java.lang.reflect.Modifier
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HostComposeChromeApiInstrumentedTest {
    @Test fun modifierApplicationResolvesConcreteLayoutNodeMethod() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val app = try {
            context.packageManager.getApplicationInfo("tv.danmaku.bili", 0)
        } catch (missing: PackageManager.NameNotFoundException) {
            assumeNoException("Official host is not installed for this user", missing)
            throw missing
        }
        val paths = listOf(app.sourceDir) + app.splitSourceDirs.orEmpty()
        val loader = PathClassLoader(paths.joinToString(File.pathSeparator), ClassLoader.getSystemClassLoader().parent)

        val api = HostComposeChromeApi.resolve(loader)

        assertNotNull("Installed host must expose the Compose chrome ABI", api)
        val resolved = requireNotNull(api)
        val updater = resolved.updater
        assertTrue("Composition-phase Updater.set-impl must be static", Modifier.isStatic(updater.modifiers))
        assertFalse("Composition-phase Updater.set-impl must be concrete", Modifier.isAbstract(updater.modifiers))
        assertTrue(updater.name == "set" || updater.name.startsWith("set-"))
        val f2 = Class.forName("kotlin.jvm.functions.Function2", false, loader)
        assertTrue("ComposeUiNode.Companion.getSetModifier() must return Function2", f2.isInstance(resolved.setter))

        val method = resolved.applyModifier
        val uiNode = Class.forName("androidx.compose.ui.node.ComposeUiNode", false, loader)
        assertFalse("Xposed cannot hook the abstract ComposeUiNode interface method", Modifier.isAbstract(method.modifiers))
        assertFalse(method.declaringClass.isInterface)
        assertTrue(uiNode.isAssignableFrom(method.declaringClass))
        val layoutModifierClass = runCatching {
            Class.forName("androidx.compose.ui.layout.LayoutModifierKt", false, loader)
        }.getOrNull()
        if (layoutModifierClass != null) {
            assertTrue("Installed host with LayoutModifierKt must expose measure-time DynamicDockLayout ABI", resolved.hasDynamicLayout)
        }
    }
}
