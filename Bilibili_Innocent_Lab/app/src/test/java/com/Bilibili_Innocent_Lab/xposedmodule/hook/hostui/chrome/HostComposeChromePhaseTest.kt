// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.chrome

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Canvas
import android.util.DisplayMetrics
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerPortTestRegistrar
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.bottom.HostBottomBarFxConfig
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostDockClearance
import com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.HostChromeAppearance
import com.Bilibili_Innocent_Lab.xposedmodule.testsupport.TestRenamingClassLoader
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import sun.misc.Unsafe

/**
 * 模拟真实 Jetpack Compose 的两阶段执行：
 * 1. Composition 阶段：进入 Composable（压入作用域栈）→ `Updater.set-impl` 仅把 `(node, modifier)`
 *    排入 `ChangeList` → 退出 Composable（弹出作用域栈，`scopes.current() == null`）。
 * 2. `applyChanges` 阶段：所有 Composable 作用域均已清空后，才调用具体 `LayoutNode.setModifier`。
 *
 * 直接锁定 issue #47 的核心回归：装饰 Modifier 必须在阶段 1 完成，阶段 2 只按对象身份完成 `nativeApplied` 记账。
 */
class HostComposeChromePhaseTest {
    private val unsafe: Unsafe = Unsafe::class.java.getDeclaredField("theUnsafe")
        .apply { isAccessible = true }.get(null) as Unsafe

    @Suppress("UNCHECKED_CAST")
    private fun <T> alloc(clazz: Class<T>): T = unsafe.allocateInstance(clazz) as T

    private open class FakeResources : Resources(null, null, null) {
        lateinit var dm: DisplayMetrics
        lateinit var cfg: Configuration
        override fun getDisplayMetrics(): DisplayMetrics = dm
        override fun getConfiguration(): Configuration = cfg
        override fun getIdentifier(name: String, defType: String, defPackage: String): Int = 0
    }

    private open class FakeComposeView : View(null) {
        lateinit var fakeResources: Resources
        var fakeParent: ViewGroup? = null
        override fun getResources(): Resources = fakeResources
        override fun getRootWindowInsets(): WindowInsets? = null
        override fun getLayoutDirection(): Int = 0
        override fun isAttachedToWindow(): Boolean = false
        override fun hasWindowFocus(): Boolean = false
        override fun addOnAttachStateChangeListener(listener: OnAttachStateChangeListener?) = Unit
    }

    private open class FakeMarginParams : ViewGroup.MarginLayoutParams(0, 0) {
        var relStart: Int = 0
        var relEnd: Int = 0
    }

    private open class FakeCoordinatorParent : ViewGroup(null) {
        lateinit var fakeResources: Resources
        var fakeWidth: Int = 1080
        var fakeHeight: Int = 2520
        var fakePaddingLeft: Int = 0
        var fakePaddingRight: Int = 0
        override fun getResources(): Resources = fakeResources
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = Unit
    }

    private open class FakeWindowAwareComposeView : ViewGroup(null) {
        lateinit var fakeResources: Resources
        var fakeParent: ViewGroup? = null
        var fakeLayoutDirection: Int = View.LAYOUT_DIRECTION_LTR
        var fakeWidth: Int = 1080
        var fakeHeight: Int = 165
        var fakeTop: Int = 2355
        var fakeBottom: Int = 2520
        var fakeParams: ViewGroup.LayoutParams? = null
        var fakeOutline: ViewOutlineProvider? = null
        var fakeClipToOutline: Boolean = false
        var fakeElevation: Float = 8f
        var fakeAlpha: Float = 0.98f
        var layoutParamsWrites: Int = 0
        override fun getResources(): Resources = fakeResources
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = Unit
    }

    private val fakeHostOps = object : HostKhomeBottomFloat.HostOps {
        override fun parentOf(view: View): ViewGroup? = when (view) {
            is FakeComposeView -> view.fakeParent
            is FakeWindowAwareComposeView -> view.fakeParent
            else -> null
        }
        override fun widthOf(view: View): Int = when (view) {
            is FakeCoordinatorParent -> view.fakeWidth
            is FakeWindowAwareComposeView -> view.fakeWidth
            else -> 0
        }
        override fun heightOf(view: View): Int = when (view) {
            is FakeCoordinatorParent -> view.fakeHeight
            is FakeWindowAwareComposeView -> view.fakeHeight
            else -> 0
        }
        override fun topOf(view: View): Int = (view as? FakeWindowAwareComposeView)?.fakeTop ?: 0
        override fun bottomOf(view: View): Int = (view as? FakeWindowAwareComposeView)?.fakeBottom ?: 0
        override fun paddingLeftOf(view: View): Int = (view as? FakeCoordinatorParent)?.fakePaddingLeft ?: 0
        override fun paddingRightOf(view: View): Int = (view as? FakeCoordinatorParent)?.fakePaddingRight ?: 0
        override fun paddingStartOf(view: View): Int = paddingLeftOf(view)
        override fun paddingEndOf(view: View): Int = paddingRightOf(view)
        override fun isPaddingRelative(view: View): Boolean = false
        override fun layoutDirectionOf(view: View): Int =
            (view as? FakeWindowAwareComposeView)?.fakeLayoutDirection ?: View.LAYOUT_DIRECTION_LTR
        override fun layoutParamsOf(view: View): ViewGroup.LayoutParams? =
            (view as? FakeWindowAwareComposeView)?.fakeParams
        override fun setLayoutParams(view: View, params: ViewGroup.LayoutParams) {
            (view as? FakeWindowAwareComposeView)?.let {
                it.fakeParams = params
                it.layoutParamsWrites++
            }
        }
        override fun setRelativeMargins(lp: ViewGroup.MarginLayoutParams, start: Int, end: Int) {
            (lp as? FakeMarginParams)?.let {
                it.relStart = start
                it.relEnd = end
            }
        }
        override fun outlineOf(view: View): ViewOutlineProvider? = (view as? FakeWindowAwareComposeView)?.fakeOutline
        override fun setOutline(view: View, provider: ViewOutlineProvider?) {
            (view as? FakeWindowAwareComposeView)?.fakeOutline = provider
        }
        override fun clipToOutlineOf(view: View): Boolean = (view as? FakeWindowAwareComposeView)?.fakeClipToOutline ?: false
        override fun setClipToOutline(view: View, clip: Boolean) {
            (view as? FakeWindowAwareComposeView)?.fakeClipToOutline = clip
        }
        override fun elevationOf(view: View): Float = (view as? FakeWindowAwareComposeView)?.fakeElevation ?: 0f
        override fun setElevation(view: View, value: Float) {
            (view as? FakeWindowAwareComposeView)?.fakeElevation = value
        }
        override fun alphaOf(view: View): Float = (view as? FakeWindowAwareComposeView)?.fakeAlpha ?: 1f
        override fun setAlpha(view: View, value: Float) {
            (view as? FakeWindowAwareComposeView)?.fakeAlpha = value
        }
    }

    private fun newFakeResources(density: Float = 3f, widthPixels: Int = 1080): FakeResources {
        val dm = alloc(DisplayMetrics::class.java).apply {
            this.density = density
            this.widthPixels = widthPixels
        }
        val cfg = alloc(Configuration::class.java).apply {
            fontScale = 1f
            uiMode = Configuration.UI_MODE_NIGHT_NO
        }
        return alloc(FakeResources::class.java).apply {
            this.dm = dm
            this.cfg = cfg
        }
    }

    private fun newFakeView(density: Float = 3f, widthPixels: Int = 1080): FakeComposeView =
        alloc(FakeComposeView::class.java).apply {
            this.fakeResources = newFakeResources(density, widthPixels)
        }

    private fun newFoldableBottomHierarchy(
        parentWidthPx: Int = 1080,
        parentHeightPx: Int = 2520,
        density: Float = 2.625f
    ): Triple<FakeCoordinatorParent, FakeWindowAwareComposeView, FakeComposeView> {
        val res = newFakeResources(density, parentWidthPx)
        val parent = alloc(FakeCoordinatorParent::class.java).apply {
            fakeResources = res
            fakeWidth = parentWidthPx
            fakeHeight = parentHeightPx
        }
        val lp = alloc(FakeMarginParams::class.java).apply {
            width = ViewGroup.LayoutParams.MATCH_PARENT
            height = ViewGroup.LayoutParams.WRAP_CONTENT
            leftMargin = 0
            rightMargin = 0
            bottomMargin = 0
            relStart = 0
            relEnd = 0
        }
        val host = alloc(FakeWindowAwareComposeView::class.java).apply {
            fakeResources = res
            fakeParent = parent
            fakeWidth = parentWidthPx
            fakeHeight = 165
            fakeTop = parentHeightPx - 165
            fakeBottom = parentHeightPx
            fakeParams = lp
            fakeOutline = null
            fakeClipToOutline = false
            fakeElevation = 8f
            fakeAlpha = 0.98f
            layoutParamsWrites = 0
        }
        val owner = alloc(FakeComposeView::class.java).apply {
            fakeResources = res
            fakeParent = host
        }
        return Triple(parent, host, owner)
    }

    /**
     * 构造跳过 Android `Paint`/`Path`/`Rect` 桩构造器的真实 [HostComposeChromePainter]，
     * 保留完整 Compose 装饰、快照读、记账与失败还原链路。
     */
    private fun seedPainter(
        owner: View,
        family: String,
        api: HostComposeChromeApi,
        bottom: HostBottomBarFxConfig? = null,
        onError: (Throwable) -> Unit
    ): HostComposeChromePainter {
        val painter = alloc(HostComposeChromePainter::class.java)
        fun set(name: String, value: Any?) {
            val field = HostComposeChromePainter::class.java.getDeclaredField(name).apply { isAccessible = true }
            field.set(painter, value)
        }
        set("owner", WeakReference(owner))
        set("glass", true)
        set("touchGlow", false)
        set("appearance", HostChromeAppearance())
        set("bottom", bottom)
        set("api", api)
        set("onApplied", {})
        set("onError", onError)
        set("uptimeMs", { 1000L })
        set("viewWidth", { _: View -> 1080 })
        set("signal", api.signal())
        set("compositionSignal\$delegate", lazy(LazyThreadSafetyMode.NONE) { api.signal() })
        set("layoutSignal\$delegate", lazy(LazyThreadSafetyMode.NONE) { api.signal() })
        set("modifiers", mutableMapOf<HostChromeLayer, WeakHashMap<Any, WeakReference<Any>>>())
        set("originals", WeakHashMap<Any, Any>())
        set("nativeOwners", HostChromeModifierOwnership())
        set("backdropRecovery", HostChromeBackdropRecovery<android.view.ViewGroup>())
        set("theme", alloc(com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostChromeTheme::class.java))
        set("coalescer", alloc(com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.ContentRefreshCoalescer::class.java))
        set("tabCount", 4)
        set("layoutWidth", -1)
        set("layoutTabs", -1)
        set("measuredWidthPx", -1)

        @Suppress("UNCHECKED_CAST")
        val paintersMap = HostComposeChromeHooks::class.java.getDeclaredField("painters").apply { isAccessible = true }
            .get(HostComposeChromeHooks) as WeakHashMap<View, MutableMap<String, WeakReference<HostComposeChromePainter>>>
        paintersMap.getOrPut(owner) { linkedMapOf() }[family] = WeakReference(painter)
        return painter
    }

    private fun readNativeOwners(painter: HostComposeChromePainter): HostChromeModifierOwnership =
        HostComposeChromePainter::class.java.getDeclaredField("nativeOwners").apply { isAccessible = true }
            .get(painter) as HostChromeModifierOwnership

    private fun readCompositionObserved(painter: HostComposeChromePainter): Boolean =
        HostComposeChromePainter::class.java.getDeclaredField("compositionObserved").apply { isAccessible = true }
            .getBoolean(painter)

    private fun modifierTags(mod: Any): List<String> {
        val field = runCatching { mod.javaClass.getDeclaredField("tags").apply { isAccessible = true } }.getOrNull()
        @Suppress("UNCHECKED_CAST")
        return field?.get(mod) as? List<String> ?: emptyList()
    }

    private fun modifierCallbacks(mod: Any): List<Any> {
        val field = runCatching { mod.javaClass.getDeclaredField("callbacks").apply { isAccessible = true } }.getOrNull()
        @Suppress("UNCHECKED_CAST")
        return field?.get(mod) as? List<Any> ?: emptyList()
    }

    @Test
    fun `top chrome decorates in Composition Updater and tracks LayoutNode during deferred applyChanges`() {
        val loader = twoPhaseComposeHostLoader(requireNotNull(javaClass.classLoader))
        val registrar = PlayerPortTestRegistrar()
        val errors = mutableListOf<Throwable>()
        val env = HookEnvironment("tv.danmaku.bili", loader, HookPointRegistry(loader), registrar, { _, _ -> }, { _, _ -> }, { _, _ -> })
        val api = requireNotNull(HostComposeChromeApi.resolve(loader) { errors += it })
        val points = mapOf(
            "top" to HookPoint(
                "tv.danmaku.bili.khome.widget.topbar.HomeTopTabKt", "HomeTopTabRow",
                listOf("renamed.khome.TopModel", "androidx.compose.ui.Modifier", "float", "float", "float", "long", "long",
                    "boolean", "kotlin.jvm.functions.Function1", "kotlin.jvm.functions.Function1", "androidx.compose.runtime.Composer", "int")
            ),
            "top_backdrop" to HookPoint(
                "tv.danmaku.bili.khome.widget.topbar.HomeTopBarKt", "NormalScreenSecondRow",
                listOf("renamed.khome.TopModel", "kotlin.jvm.functions.Function1", "androidx.compose.runtime.Composer", "int")
            )
        )
        assertTrue(
            "Expected top compose chrome install success, errors=$errors",
            HostComposeChromeHooks.install(env, "top", points, glass = true, touchGlow = false,
                appearance = HostChromeAppearance(), bottom = null, onObserved = {}, onApplied = {}, onError = { errors += it })
        )
        assertEquals("androidx.compose.runtime.Updater", registrar.hooks.getValue("host_chrome.compose.modifier").member.declaringClass.name)
        assertEquals("renamed.compose.PhaseLayoutNode", registrar.hooks.getValue("host_chrome.compose.native_modifier").member.declaringClass.name)

        val ownerView = newFakeView()
        val painter = seedPainter(ownerView, "top", api, bottom = null, onError = { errors += it })
        val composer = loader.loadClass("renamed.compose.PhaseComposer").getDeclaredConstructor(View::class.java).newInstance(ownerView)
        val layoutNode = loader.loadClass("renamed.compose.PhaseLayoutNode").getDeclaredConstructor().newInstance()
        val modClass = loader.loadClass("androidx.compose.ui.Modifier")
        val original = loader.loadClass("renamed.compose.PhaseModifier").getDeclaredConstructor(List::class.java)
            .newInstance(listOf("native-height"))
        val unrelatedSetter = object : Function2<Any?, Any?, Any?> {
            override fun invoke(p1: Any?, p2: Any?): Any = Unit
        }
        val changeList = mutableListOf<Pair<Any, Any>>()

        // 阶段 1（Composition）：进入 NormalScreenSecondRow，触发无关 setter 和 SetModifier，随后退出作用域。
        var queuedModifier: Any? = null
        registrar.invoke("host_chrome.compose.scope.top_root", null, arrayOf(null, null, composer, 0)) {
            val ignoredArgs = arrayOf<Any?>(composer, original, unrelatedSetter)
            registrar.invoke("host_chrome.compose.modifier", null, ignoredArgs) { args ->
                assertSame("Non-SetModifier setter must not be modified", original, args[1])
                null
            }
            val setArgs = arrayOf<Any?>(composer, original, api.setter)
            registrar.invoke("host_chrome.compose.modifier", null, setArgs) { args ->
                queuedModifier = args[1]
                changeList += layoutNode to requireNotNull(args[1])
                null
            }
            null
        }
        assertTrue("Errors during top Composition: $errors", errors.isEmpty())
        val decorated = requireNotNull(queuedModifier)
        assertNotSame("Top root modifier must be decorated during Composition", original, decorated)
        assertTrue("Top decoration must attach position observer + drawBehind",
            modifierTags(decorated).containsAll(listOf("onGloballyPositioned", "drawBehind")))
        assertTrue("Composition signal must be observed inside the Composable scope", readCompositionObserved(painter))

        // 阶段 2（applyChanges）：此时 top_root 作用域早已退出，才真正调用 LayoutNode.setModifier。
        for ((node, mod) in changeList) {
            registrar.invoke("host_chrome.compose.native_modifier", node, arrayOf(mod)) { args ->
                api.applyModifier.invoke(node, args[0])
            }
        }
        val getModifier = modClass.classLoader!!.loadClass("androidx.compose.ui.node.ComposeUiNode")
            .getDeclaredMethod("getModifier")
        assertSame(decorated, getModifier.invoke(layoutNode))

        // 验证 nativeApplied 已按对象身份记账：失败降级可原地恢复为原始 Modifier。
        val leases = readNativeOwners(painter).drain()
        assertEquals(1, leases.size)
        leases.forEach { api.restore(it.node, it.expected, it.original) }
        assertSame("Failure restore must put back the exact original Modifier", original, getModifier.invoke(layoutNode))
        assertTrue("Unexpected errors: $errors", errors.isEmpty())
    }

    @Test
    fun `bottom chrome and icon-only labels work across two-phase Composition and deferred applyChanges`() {
        val loader = twoPhaseComposeHostLoader(requireNotNull(javaClass.classLoader))
        val registrar = PlayerPortTestRegistrar()
        val errors = mutableListOf<Throwable>()
        val env = HookEnvironment("tv.danmaku.bili", loader, HookPointRegistry(loader), registrar, { _, _ -> }, { _, _ -> }, { _, _ -> })
        val api = requireNotNull(HostComposeChromeApi.resolve(loader) { errors += it })
        val points = mapOf(
            "bottom" to HookPoint(
                "tv.danmaku.bili.khome.widget.bottomtab.HomeBottomTabContainerKt", "HomeBottomTabContainer",
                listOf("androidx.compose.ui.Modifier", "java.util.List", "kotlin.jvm.functions.Function1",
                    "kotlin.jvm.functions.Function1", "kotlin.jvm.functions.Function4", "renamed.khome.BottomModelA",
                    "boolean", "kotlin.jvm.functions.Function1", "renamed.khome.BottomModelB", "androidx.compose.runtime.Composer", "int")
            ),
            "bottom_content" to HookPoint(
                "tv.danmaku.bili.khome.widget.bottomtab.HomeBottomTabContainerKt", "BottomContentStatic",
                listOf("java.util.List", "renamed.khome.BottomModelA", "renamed.khome.BottomModelB", "boolean",
                    "kotlin.jvm.functions.Function1", "kotlin.jvm.functions.Function1", "kotlin.jvm.functions.Function1",
                    "kotlin.jvm.functions.Function4", "androidx.compose.runtime.MutableState",
                    "androidx.compose.runtime.snapshots.SnapshotStateMap", "androidx.compose.runtime.Composer", "int")
            ),
            "bottom_item" to HookPoint(
                "tv.danmaku.bili.khome.widget.bottomtab.HomeBottomTabItemViewKt", "HomeBottomTabItemView",
                listOf("int", "renamed.khome.BottomItemModel", "tv.danmaku.bili.khome.widget.bottomtab.ItemStyle",
                    "androidx.compose.ui.Modifier", "boolean", "kotlin.jvm.functions.Function3",
                    "androidx.compose.runtime.Composer", "int")
            )
        )
        val bottomConfig = HostBottomBarFxConfig(compact = true, iconOnly = true)
        assertTrue(
            "Expected bottom compose chrome + icon-only install success, errors=$errors",
            HostComposeChromeHooks.install(env, "bottom", points, glass = true, touchGlow = false,
                appearance = HostChromeAppearance(), bottom = bottomConfig, onObserved = {}, onApplied = {}, onError = { errors += it })
        )
        assertEquals("androidx.compose.runtime.Updater", registrar.hooks.getValue("host_chrome.compose.item_semantics").member.declaringClass.name)

        val ownerView = newFakeView()
        val painter = seedPainter(ownerView, "bottom", api, bottom = bottomConfig, onError = { errors += it })
        val composer = loader.loadClass("renamed.compose.PhaseComposer").getDeclaredConstructor(View::class.java).newInstance(ownerView)
        val outerNode = loader.loadClass("renamed.compose.PhaseLayoutNode").getDeclaredConstructor().newInstance()
        val rowNode = loader.loadClass("renamed.compose.PhaseLayoutNode").getDeclaredConstructor().newInstance()
        val itemNode = loader.loadClass("renamed.compose.PhaseLayoutNode").getDeclaredConstructor().newInstance()
        val phaseModCtor = loader.loadClass("renamed.compose.PhaseModifier").getDeclaredConstructor(List::class.java)
        val outerOrig = phaseModCtor.newInstance(listOf("outer-pointer"))
        val bgChildOrig = phaseModCtor.newInstance(listOf("bg-box"))
        val rowOrig = phaseModCtor.newInstance(listOf("row-fillMaxSize"))
        val itemOrig = phaseModCtor.newInstance(listOf("item-clickable"))

        val changeList = mutableListOf<Pair<Any, Any>>()
        var outerDecorated: Any? = null
        var rowDecorated: Any? = null
        var itemDecorated: Any? = null
        var textOriginalCalled = false

        // 阶段 1a：外层 HomeBottomTabContainer（BOTTOM_OUTER）
        registrar.invoke("host_chrome.compose.scope.bottom", null, arrayOf(outerOrig, listOf("a", "b", "c", "d"), null, null, null, null, false, null, null, composer, 0)) {
            val args = arrayOf<Any?>(composer, outerOrig, api.setter)
            registrar.invoke("host_chrome.compose.modifier", null, args) { proceeded ->
                outerDecorated = proceeded[1]
                changeList += outerNode to requireNotNull(proceeded[1])
                null
            }
            null
        }
        assertNotSame(outerOrig, outerDecorated)
        assertTrue(modifierTags(requireNotNull(outerDecorated)).containsAll(listOf("padding", "height", "drawWithContent")))

        // 阶段 1b：内层 BottomContentStatic（先经过背景 Box 不应抢占，再选通 rowMeasurePolicy，随后装饰前景 Row + 隐藏底栏文字）
        val bottomContentClass = loader.loadClass("tv.danmaku.bili.khome.widget.bottomtab.HomeBottomTabContainerKt")
        val dispatchRowPolicy = bottomContentClass.getDeclaredMethod("BottomContentStatic",
            List::class.java,
            loader.loadClass("renamed.khome.BottomModelA"),
            loader.loadClass("renamed.khome.BottomModelB"),
            Boolean::class.javaPrimitiveType,
            Function1::class.java,
            Function1::class.java,
            Function1::class.java,
            Function4::class.java,
            loader.loadClass("androidx.compose.runtime.MutableState"),
            loader.loadClass("androidx.compose.runtime.snapshots.SnapshotStateMap"),
            loader.loadClass("androidx.compose.runtime.Composer"),
            Int::class.javaPrimitiveType
        )
        // 用真实宿主类方法栈帧调用 TplPhaseRowKt.rowMeasurePolicy → host_chrome.compose.row，
        // 确保 HostChromeRowSelection.directCaller 沿着真实栈帧命中 HomeBottomTabContainerKt.BottomContentStatic。
        val rowKtClass = loader.loadClass("androidx.compose.foundation.layout.RowKt")
        val rowPolicyHookField = rowKtClass.getDeclaredField("onRowPolicy").apply { isAccessible = true }
        val beforeRowField = bottomContentClass.getDeclaredField("onBeforeRow").apply { isAccessible = true }
        val afterRowField = bottomContentClass.getDeclaredField("onAfterRow").apply { isAccessible = true }
        beforeRowField.set(null, Runnable {
            // 背景子项在 rowMeasurePolicy 之前调用 Updater.set-impl：不应被 BOTTOM_ROW 抢占。
            val bgArgs = arrayOf<Any?>(composer, bgChildOrig, api.setter)
            registrar.invoke("host_chrome.compose.modifier", null, bgArgs) { proceeded ->
                assertSame("Decorative background child must not claim BOTTOM_ROW", bgChildOrig, proceeded[1])
                null
            }
        })
        rowPolicyHookField.set(null, Runnable {
            registrar.invoke("host_chrome.compose.row", null, arrayOf(null, null, composer, 0)) { null }
        })
        afterRowField.set(null, Runnable {
            // 前景 Row 在 rowMeasurePolicy 选通后调用 Updater.set-impl
            val rowArgs = arrayOf<Any?>(composer, rowOrig, api.setter)
            registrar.invoke("host_chrome.compose.modifier", null, rowArgs) { proceeded ->
                rowDecorated = proceeded[1]
                changeList += rowNode to requireNotNull(proceeded[1])
                null
            }
            // 同一次组合内子项 HomeBottomTabItemView：先通过 Updater.set-impl 挂无障碍语义，再调 Text
            registrar.invoke("host_chrome.compose.bottom_item", null, arrayOf(0, null, null, itemOrig, false, null, composer, 0)) {
                val itemArgs = arrayOf<Any?>(composer, itemOrig, api.setter)
                registrar.invoke("host_chrome.compose.item_semantics", null, itemArgs) { proceeded ->
                    itemDecorated = proceeded[1]
                    changeList += itemNode to requireNotNull(proceeded[1])
                    null
                }
                registrar.invoke("host_chrome.compose.label.Text-Nvy7gAk", null, arrayOf("首頁", itemOrig, composer, 0, 0)) {
                    textOriginalCalled = true
                    null
                }
                null
            }
        })
        try {
            registrar.invoke(
                "host_chrome.compose.scope.bottom_content",
                null,
                arrayOf(listOf("a", "b", "c", "d"), null, null, false, null, null, null, null, null, null, composer, 0)
            ) { args ->
                dispatchRowPolicy.invoke(null, *args)
            }
        } finally {
            beforeRowField.set(null, null)
            rowPolicyHookField.set(null, null)
            afterRowField.set(null, null)
        }

        assertTrue("Unexpected errors in bottom composition: $errors", errors.isEmpty())
        assertNotSame("Foreground bottom Row must be decorated during Composition", rowOrig, rowDecorated)
        assertTrue(modifierTags(requireNotNull(rowDecorated)).containsAll(listOf("onGloballyPositioned", "drawBehind")))
        assertNotSame("Bottom item root must receive semantics modifier during Composition", itemOrig, itemDecorated)
        assertTrue(modifierTags(requireNotNull(itemDecorated)).contains("semantics"))
        assertFalse("Icon-only mode must omit child Text leaf once root semantics is attached in Composition", textOriginalCalled)

        // 验证挂到 item root 的无障碍语义能写回捕获到的底栏标题 "首頁"
        val receiver = loader.loadClass("renamed.compose.PhaseSemanticsReceiver").getDeclaredConstructor().newInstance()
        val semanticsLambda = modifierCallbacks(requireNotNull(itemDecorated)).single()
        semanticsLambda.javaClass.getMethod("invoke", Any::class.java).invoke(semanticsLambda, receiver)
        val written = receiver.javaClass.getDeclaredField("description").apply { isAccessible = true }.get(receiver)
        assertEquals("首頁", written)

        // 阶段 2（applyChanges）：此时所有作用域栈已清空，派发 LayoutNode.setModifier
        for ((node, mod) in changeList) {
            registrar.invoke("host_chrome.compose.native_modifier", node, arrayOf(mod)) { args ->
                api.applyModifier.invoke(node, args[0])
            }
        }
        val getModifier = loader.loadClass("androidx.compose.ui.node.ComposeUiNode").getDeclaredMethod("getModifier")
        assertSame(outerDecorated, getModifier.invoke(outerNode))
        assertSame(rowDecorated, getModifier.invoke(rowNode))

        // 验证两个 LayoutNode（BOTTOM_OUTER 与 BOTTOM_ROW）都完成 nativeApplied 记账并可原地恢复
        val leases = readNativeOwners(painter).drain()
        assertEquals(2, leases.size)
        leases.forEach { api.restore(it.node, it.expected, it.original) }
        assertSame(outerOrig, getModifier.invoke(outerNode))
        assertSame(rowOrig, getModifier.invoke(rowNode))
        assertTrue("Unexpected errors: $errors", errors.isEmpty())
    }

    @Test
    fun `top tab centering decorates TABS and ACTIONS in Composition Updater before deferred applyChanges`() {
        val loader = twoPhaseComposeHostLoader(requireNotNull(javaClass.classLoader))
        val registrar = PlayerPortTestRegistrar()
        val errors = mutableListOf<Throwable>()
        val env = HookEnvironment("tv.danmaku.bili", loader, HookPointRegistry(loader), registrar, { _, _ -> }, { _, _ -> }, { _, _ -> })
        val api = requireNotNull(HostComposeChromeApi.resolve(loader) { errors += it })
        val points = mapOf(
            "top" to HookPoint(
                "tv.danmaku.bili.khome.widget.topbar.HomeTopTabKt", "HomeTopTabRow",
                listOf("renamed.khome.TopModel", "androidx.compose.ui.Modifier", "float", "float", "float", "long", "long",
                    "boolean", "kotlin.jvm.functions.Function1", "kotlin.jvm.functions.Function1", "androidx.compose.runtime.Composer", "int")
            ),
            "top_content" to HookPoint(
                "tv.danmaku.bili.khome.widget.topbar.CustomScrollableTabRowKt", "TopContentStatic",
                listOf("androidx.compose.foundation.ScrollState", "float", "kotlin.jvm.functions.Function2", "float",
                    "androidx.compose.runtime.State", "kotlin.jvm.functions.Function2", "kotlin.jvm.functions.Function3", "int",
                    "androidx.compose.runtime.MutableIntState", "androidx.compose.runtime.Composer", "int")
            ),
            "top_right_actions" to HookPoint(
                "tv.danmaku.bili.khome.widget.topbar.HomeTopBarKt", "RightActionButtons",
                listOf("renamed.khome.TopModel", "androidx.compose.ui.Modifier", "kotlin.jvm.functions.Function1",
                    "androidx.compose.runtime.Composer", "int")
            )
        )
        assertTrue(
            "Expected top tab centering install success, errors=$errors",
            HostComposeTopTabCentering.install(env, points, edgeFade = false, onError = { errors += it })
        )
        assertEquals("androidx.compose.runtime.Updater", registrar.hooks.getValue("home.top.centering.position").member.declaringClass.name)

        val ownerView = newFakeView()
        val composer = loader.loadClass("renamed.compose.PhaseComposer").getDeclaredConstructor(View::class.java).newInstance(ownerView)
        val phaseModCtor = loader.loadClass("renamed.compose.PhaseModifier").getDeclaredConstructor(List::class.java)
        val tabsOrig = phaseModCtor.newInstance(listOf("tabs-orig"))
        val actionsOrig = phaseModCtor.newInstance(listOf("actions-orig"))
        val outsideOrig = phaseModCtor.newInstance(listOf("outside-orig"))

        var tabsDecorated: Any? = null
        var actionsDecorated: Any? = null

        registrar.invoke("home.top.centering.root.tabs", null,
            arrayOf(null, tabsOrig, 0f, 0f, 0f, 0L, 0L, false, null, null, composer, 0)) {
            val args = arrayOf<Any?>(composer, tabsOrig, api.setter)
            registrar.invoke("home.top.centering.position", null, args) { proceeded ->
                tabsDecorated = proceeded[1]
                null
            }
            null
        }
        registrar.invoke("home.top.centering.root.actions", null,
            arrayOf(null, actionsOrig, null, composer, 0)) {
            val args = arrayOf<Any?>(composer, actionsOrig, api.setter)
            registrar.invoke("home.top.centering.position", null, args) { proceeded ->
                actionsDecorated = proceeded[1]
                null
            }
            null
        }
        // 作用域外调用不应被误装饰
        registrar.invoke("home.top.centering.position", null, arrayOf(composer, outsideOrig, api.setter)) { proceeded ->
            assertSame(outsideOrig, proceeded[1])
            null
        }

        assertNotSame(tabsOrig, tabsDecorated)
        assertTrue(modifierTags(requireNotNull(tabsDecorated)).contains("onGloballyPositioned"))
        assertNotSame(actionsOrig, actionsDecorated)
        assertTrue(modifierTags(requireNotNull(actionsDecorated)).contains("onGloballyPositioned"))
        assertTrue("Unexpected errors: $errors", errors.isEmpty())
    }

    @Test
    fun `bottom content suppresses decorative Box Spacer and garb BiliImage before Row while protecting tab items`() {
        val loader = twoPhaseComposeHostLoader(requireNotNull(javaClass.classLoader))
        val registrar = PlayerPortTestRegistrar()
        val errors = mutableListOf<Throwable>()
        val env = HookEnvironment("tv.danmaku.bili", loader, HookPointRegistry(loader), registrar, { _, _ -> }, { _, _ -> }, { _, _ -> })
        val api = requireNotNull(HostComposeChromeApi.resolve(loader) { errors += it })
        val points = mapOf(
            "bottom" to HookPoint(
                "tv.danmaku.bili.khome.widget.bottomtab.HomeBottomTabContainerKt", "HomeBottomTabContainer",
                listOf("androidx.compose.ui.Modifier", "java.util.List", "kotlin.jvm.functions.Function1",
                    "kotlin.jvm.functions.Function1", "kotlin.jvm.functions.Function4", "renamed.khome.BottomModelA",
                    "boolean", "kotlin.jvm.functions.Function1", "renamed.khome.BottomModelB", "androidx.compose.runtime.Composer", "int")
            ),
            "bottom_content" to HookPoint(
                "tv.danmaku.bili.khome.widget.bottomtab.HomeBottomTabContainerKt", "BottomContentStatic",
                listOf("java.util.List", "renamed.khome.BottomModelA", "renamed.khome.BottomModelB", "boolean",
                    "kotlin.jvm.functions.Function1", "kotlin.jvm.functions.Function1", "kotlin.jvm.functions.Function1",
                    "kotlin.jvm.functions.Function4", "androidx.compose.runtime.MutableState",
                    "androidx.compose.runtime.snapshots.SnapshotStateMap", "androidx.compose.runtime.Composer", "int")
            )
        )
        val bottomConfig = HostBottomBarFxConfig(compact = true, iconOnly = false)
        assertTrue(
            "Expected bottom compose install with backdrop leaves, errors=$errors",
            HostComposeChromeHooks.install(env, "bottom", points, glass = true, touchGlow = false,
                appearance = HostChromeAppearance(), bottom = bottomConfig, onObserved = {}, onApplied = {}, onError = { errors += it })
        )
        assertTrue(registrar.hooks.containsKey("host_chrome.compose.backdrop.Box"))
        assertTrue(registrar.hooks.containsKey("host_chrome.compose.backdrop.Spacer"))
        assertTrue(registrar.hooks.containsKey("host_chrome.compose.backdrop.BiliImage"))

        val ownerView = newFakeView()
        val painter = seedPainter(ownerView, "bottom", api, bottom = bottomConfig, onError = { errors += it })
        val replacementReadyField = HostComposeChromePainter::class.java.getDeclaredField("replacementReady").apply { isAccessible = true }
        val failedField = HostComposeChromePainter::class.java.getDeclaredField("failed").apply { isAccessible = true }
        val composer = loader.loadClass("renamed.compose.PhaseComposer").getDeclaredConstructor(View::class.java).newInstance(ownerView)
        val phaseModCtor = loader.loadClass("renamed.compose.PhaseModifier").getDeclaredConstructor(List::class.java)
        val bgBoxOrig = phaseModCtor.newInstance(listOf("bg-box"))
        val dividerOrig = phaseModCtor.newInstance(listOf("divider-spacer"))
        val garbBgImgOrig = phaseModCtor.newInstance(listOf("garb-52dp-align-bottom"))
        val nestedPlaceholderOrig = phaseModCtor.newInstance(listOf("image-placeholder-box"))
        val tabIconImgOrig = phaseModCtor.newInstance(listOf("tab-icon-image"))
        val tabIconBoxOrig = phaseModCtor.newInstance(listOf("tab-icon-box"))
        val imgReq = loader.loadClass("kntr.base.imageloader.ImmutableImageRequest").getDeclaredConstructor().newInstance()

        val bottomContentClass = loader.loadClass("tv.danmaku.bili.khome.widget.bottomtab.HomeBottomTabContainerKt")
        val dispatchRowPolicy = bottomContentClass.getDeclaredMethod("BottomContentStatic",
            List::class.java,
            loader.loadClass("renamed.khome.BottomModelA"),
            loader.loadClass("renamed.khome.BottomModelB"),
            Boolean::class.javaPrimitiveType,
            Function1::class.java,
            Function1::class.java,
            Function1::class.java,
            Function4::class.java,
            loader.loadClass("androidx.compose.runtime.MutableState"),
            loader.loadClass("androidx.compose.runtime.snapshots.SnapshotStateMap"),
            loader.loadClass("androidx.compose.runtime.Composer"),
            Int::class.javaPrimitiveType
        )
        val rowKtClass = loader.loadClass("androidx.compose.foundation.layout.RowKt")
        val rowPolicyHookField = rowKtClass.getDeclaredField("onRowPolicy").apply { isAccessible = true }
        val beforeRowField = bottomContentClass.getDeclaredField("onBeforeRow").apply { isAccessible = true }
        val afterRowField = bottomContentClass.getDeclaredField("onAfterRow").apply { isAccessible = true }

        var decoratedBox: Any? = null
        var decoratedSpacer: Any? = null
        var frame1GarbImgMod: Any? = null
        var frame1GarbImgCalled = false
        var frame1NestedPlaceholderMod: Any? = null
        var frame2GarbImgCalled = false
        var tabImgMod: Any? = null
        var tabImgCalled = false
        var tabBoxMod: Any? = null

        fun runPass(frame2: Boolean) {
            beforeRowField.set(null, Runnable {
                registrar.invoke("host_chrome.compose.backdrop.Box", null, arrayOf(bgBoxOrig, composer, 0)) { args ->
                    decoratedBox = args[0]; null
                }
                registrar.invoke("host_chrome.compose.backdrop.Spacer", null, arrayOf(dividerOrig, composer, 0)) { args ->
                    decoratedSpacer = args[0]; null
                }
                registrar.invoke("host_chrome.compose.backdrop.BiliImage", null, arrayOf(imgReq, garbBgImgOrig, null, composer, 0)) { args ->
                    if (!frame2) {
                        frame1GarbImgCalled = true
                        frame1GarbImgMod = args[1]
                        registrar.invoke("host_chrome.compose.backdrop.Box", null, arrayOf(nestedPlaceholderOrig, composer, 0)) { pArgs ->
                            frame1NestedPlaceholderMod = pArgs[0]; null
                        }
                    } else {
                        frame2GarbImgCalled = true
                    }
                    null
                }
            })
            rowPolicyHookField.set(null, Runnable {
                registrar.invoke("host_chrome.compose.row", null, arrayOf(null, null, composer, 0)) { null }
            })
            afterRowField.set(null, Runnable {
                registrar.invoke("host_chrome.compose.backdrop.BiliImage", null, arrayOf(imgReq, tabIconImgOrig, null, composer, 0)) { args ->
                    tabImgCalled = true
                    tabImgMod = args[1]
                    null
                }
                registrar.invoke("host_chrome.compose.backdrop.Box", null, arrayOf(tabIconBoxOrig, composer, 0)) { args ->
                    tabBoxMod = args[0]; null
                }
            })
            try {
                registrar.invoke(
                    "host_chrome.compose.scope.bottom_content",
                    null,
                    arrayOf(listOf("a", "b", "c", "d"), null, null, false, null, null, null, null, null, null, composer, 0)
                ) { args -> dispatchRowPolicy.invoke(null, *args) }
            } finally {
                beforeRowField.set(null, null)
                rowPolicyHookField.set(null, null)
                afterRowField.set(null, null)
            }
        }

        // 帧 1（replacementReady = false）：Box/Spacer/装扮图挂上可逆 drawWithContent 边界，内部占位不重复包裹，前景 tab 图标完全免碰。
        runPass(frame2 = false)
        assertNotSame(bgBoxOrig, decoratedBox)
        assertTrue(modifierTags(requireNotNull(decoratedBox)).contains("drawWithContent"))
        assertNotSame(dividerOrig, decoratedSpacer)
        assertTrue(modifierTags(requireNotNull(decoratedSpacer)).contains("drawWithContent"))
        assertTrue("Frame 1 garb image must still render until replacementReady=true", frame1GarbImgCalled)
        assertNotSame(garbBgImgOrig, frame1GarbImgMod)
        assertSame("Nested placeholder Box inside garb BiliImage must stay untouched", nestedPlaceholderOrig, frame1NestedPlaceholderMod)
        assertTrue("Foreground tab icon BiliImage must never be omitted", tabImgCalled)
        assertSame("Foreground tab icon BiliImage must never be decorated", tabIconImgOrig, tabImgMod)
        assertSame("Foreground tab Box must never be decorated", tabIconBoxOrig, tabBoxMod)

        // 验证 drawWithContent 边界在 replacementReady 切换与失败降级时完全可逆。
        var drawContentCalls = 0
        val contentDrawScope = java.lang.reflect.Proxy.newProxyInstance(
            loader,
            arrayOf(loader.loadClass("androidx.compose.ui.graphics.drawscope.ContentDrawScope"))
        ) { _, method, _ ->
            if (method.name == "drawContent") drawContentCalls++
            null
        }
        val boxBoundary = modifierCallbacks(requireNotNull(decoratedBox)).single()
        val invokeFn = boxBoundary.javaClass.getMethod("invoke", Any::class.java)
        invokeFn.invoke(boxBoundary, contentDrawScope)
        assertEquals("Before replacementReady, native Box must draw", 1, drawContentCalls)
        replacementReadyField.setBoolean(painter, true)
        invokeFn.invoke(boxBoundary, contentDrawScope)
        assertEquals("Once replacementReady=true, native Box paint must be suppressed", 1, drawContentCalls)
        failedField.setBoolean(painter, true)
        invokeFn.invoke(boxBoundary, contentDrawScope)
        assertEquals("On failure, native Box paint must immediately recover", 2, drawContentCalls)

        // 帧 2（replacementReady = true, failed = false）：装扮底图直接整叶省略，tab 图标依旧完全不受影响。
        failedField.setBoolean(painter, false)
        tabImgCalled = false
        runPass(frame2 = true)
        assertFalse("Once replacementReady=true, decorative bottom garb BiliImage must be omitted", frame2GarbImgCalled)
        assertTrue("Tab icon BiliImage after Row must still render", tabImgCalled)
        assertSame(tabIconImgOrig, tabImgMod)
        assertTrue("Unexpected errors: $errors", errors.isEmpty())
    }

    @Test
    fun `khome bottom float manages WindowAwareComposeView across outer screen inner screen garb and restores cleanly`() {
        val (parent, host, owner) = newFoldableBottomHierarchy(parentWidthPx = 1080, parentHeightPx = 2520, density = 2.625f)
        val lp = host.fakeParams as FakeMarginParams
        var clearance = HostDockClearance(reservedBelowDp = 0f, navigationDp = 0f, tappableDp = 0f, sideLeftDp = 0f, sideRightDp = 0f)
        var sig = 1L
        val bottomFloat = HostKhomeBottomFloat(
            readClearance = { clearance },
            readSignature = { sig },
            ops = fakeHostOps
        )
        val compactIconOnly = HostBottomBarFxConfig(liquidGlass = true, touchGlow = true, compact = true, iconOnly = true)

        // 1. 折叠屏外屏（sw411dp，无装扮）：收窄边距、抬离底部 12dp、紧缩高度 44dp、圆角裁剪、去阴影与 0.98 残余 alpha。
        assertTrue(bottomFloat.sync(owner, compactIconOnly, tabCount = 4, hasGarb = false))
        assertTrue(bottomFloat.isManaged)
        assertTrue("Expected horizontal margins > 0 on outer screen", lp.leftMargin > 0 && lp.leftMargin == lp.rightMargin)
        assertEquals((12f * 2.625f).roundToInt(), lp.bottomMargin)
        assertEquals((44f * 2.625f).roundToInt(), lp.height)
        assertTrue(host.fakeClipToOutline)
        assertNotNull(host.fakeOutline)
        assertEquals(0f, host.fakeElevation, 0.001f)
        assertEquals(1f, host.fakeAlpha, 0.001f)

        // 稳态重复 sync 零写入。
        val writesAfterFirst = host.layoutParamsWrites
        assertTrue(bottomFloat.sync(owner, compactIconOnly, tabCount = 4, hasGarb = false))
        assertEquals("Steady-state sync must not rewrite layoutParams", writesAfterFirst, host.layoutParamsWrites)

        // 2. 装备个性装扮（图标 60x45dp）：无字紧缩胶囊保底 48dp，避免 45dp 装扮图标被圆角轮廓切边。
        assertTrue(bottomFloat.sync(owner, compactIconOnly, tabCount = 4, hasGarb = true))
        assertEquals((48f * 2.625f).roundToInt(), lp.height)

        // 3. 展开大折叠内屏（840dp = 2205px @ 2.625）：按宽屏槽位上限大幅收窄居中。
        parent.fakeWidth = 2205
        host.fakeWidth = 2205
        sig = 2L
        assertTrue(bottomFloat.sync(owner, compactIconOnly, tabCount = 4, hasGarb = false))
        assertTrue("Foldable inner screen must narrow capsule aggressively, got leftMargin=${lp.leftMargin}",
            lp.leftMargin >= (250f * 2.625f).roundToInt())
        assertEquals(lp.leftMargin, lp.rightMargin)
        assertEquals(lp.leftMargin, lp.relStart)
        assertEquals(lp.rightMargin, lp.relEnd)

        // 4. 宿主接管 elevation 后，restore 不覆写宿主新值，其余仍由模块持有的属性完整还原。
        host.fakeElevation = 12f
        assertTrue(bottomFloat.restore())
        assertFalse(bottomFloat.isManaged)
        assertEquals(0, lp.leftMargin)
        assertEquals(0, lp.rightMargin)
        assertEquals(0, lp.bottomMargin)
        assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, lp.height)
        assertFalse(host.fakeClipToOutline)
        assertNull(host.fakeOutline)
        assertEquals("Host-overwritten elevation must be preserved on restore", 12f, host.fakeElevation, 0.001f)
        assertEquals(0.98f, host.fakeAlpha, 0.001f)

        // 5. 竖向侧边栏（height > width）与上半屏顶栏拒绝接管。
        host.fakeWidth = 180; host.fakeHeight = 900; host.fakeTop = 1000; host.fakeBottom = 1900
        assertNull("Vertical side rail must never be managed by HostKhomeBottomFloat", HostKhomeBottomFloat.locate(owner, fakeHostOps))
        host.fakeWidth = 1080; host.fakeHeight = 120; host.fakeTop = 100; host.fakeBottom = 220
        assertNull("Top-half ComposeView must never be managed by HostKhomeBottomFloat", HostKhomeBottomFloat.locate(owner, fakeHostOps))
    }

    @Test
    fun `bottom host management prevents Compose double padding and SubcomposeLayout compositionSignal subscription`() {
        val loader = twoPhaseComposeHostLoader(requireNotNull(javaClass.classLoader))
        val errors = mutableListOf<Throwable>()
        val api = requireNotNull(HostComposeChromeApi.resolve(loader) { errors += it })
        val (_, _, owner) = newFoldableBottomHierarchy()
        val bottomConfig = HostBottomBarFxConfig(liquidGlass = true, compact = true, iconOnly = true)
        val painter = seedPainter(owner, "bottom", api, bottom = bottomConfig, onError = { errors += it })
        HostComposeChromePainter::class.java.getDeclaredField("bottomFloat").apply { isAccessible = true }
            .set(painter, HostKhomeBottomFloat(ops = fakeHostOps))

        val outerOrig = loader.loadClass("renamed.compose.PhaseModifier").getDeclaredConstructor(List::class.java)
            .newInstance(listOf("outer-fillMaxWidth"))
        assertNull("Managed WindowAwareComposeView must return null Compose dock layout to avoid double padding", painter.layout())
        val outerResult = painter.modifier(outerOrig, HostChromeLayer.BOTTOM_OUTER)
        assertSame("Managed WindowAwareComposeView must leave BOTTOM_OUTER modifier untouched", outerOrig, outerResult)
        assertFalse("BOTTOM_OUTER must not subscribe SubcomposeLayout to compositionSignal when View host owns geometry",
            readCompositionObserved(painter))
        assertTrue("Unexpected errors: $errors", errors.isEmpty())
    }

    @Test
    fun `critical pressure pause keeps snapshot subscription and restores native backdrop`() {
        val loader = twoPhaseComposeHostLoader(requireNotNull(javaClass.classLoader))
        val errors = mutableListOf<Throwable>()
        val api = requireNotNull(HostComposeChromeApi.resolve(loader) { errors += it })
        val (_, _, owner) = newFoldableBottomHierarchy()
        val painter = seedPainter(owner, "bottom", api, onError = { errors += it })

        val replacementReadyField = HostComposeChromePainter::class.java.getDeclaredField("replacementReady").apply { isAccessible = true }
        val criticalPauseField = HostComposeChromePainter::class.java.getDeclaredField("criticalPressurePaused").apply { isAccessible = true }
        replacementReadyField.setBoolean(painter, true)

        assertTrue(painter.backdropActive)
        assertTrue(painter.omitBackdropImage)

        val phaseModCtor = loader.loadClass("renamed.compose.PhaseModifier").getDeclaredConstructor(List::class.java)
        val boxOrig = phaseModCtor.newInstance(listOf("bg-box"))
        val decoratedBox = api.decorate(boxOrig, painter, HostChromeLayer.TOP_BACKDROP)
        var drawContentCalls = 0
        val contentDrawScope = java.lang.reflect.Proxy.newProxyInstance(
            loader,
            arrayOf(loader.loadClass("androidx.compose.ui.graphics.drawscope.ContentDrawScope"))
        ) { _, method, _ ->
            if (method.name == "drawContent") drawContentCalls++
            null
        }
        val boxBoundary = modifierCallbacks(decoratedBox).single()
        val invokeFn = boxBoundary.javaClass.getMethod("invoke", Any::class.java)

        invokeFn.invoke(boxBoundary, contentDrawScope)
        assertEquals("Active glass backdrop must suppress native drawContent", 0, drawContentCalls)

        criticalPauseField.setBoolean(painter, true)
        assertFalse(painter.backdropActive)
        assertFalse(painter.omitBackdropImage)
        invokeFn.invoke(boxBoundary, contentDrawScope)
        assertEquals("Critical pressure pause must restore native drawContent immediately", 1, drawContentCalls)

        criticalPauseField.setBoolean(painter, false)
        assertTrue(painter.backdropActive)
        assertTrue(painter.omitBackdropImage)
        invokeFn.invoke(boxBoundary, contentDrawScope)
        assertEquals("Recovering from critical pressure must resume backdrop suppression", 1, drawContentCalls)
        assertTrue("Unexpected errors: $errors", errors.isEmpty())
    }

    @Test
    fun `dynamic dock layout measures live parallel pane constraints despite stale tablet View width`() {
        val loader = dynamicTwoPhaseComposeHostLoader(requireNotNull(javaClass.classLoader))
        val errors = mutableListOf<Throwable>()
        val api = requireNotNull(HostComposeChromeApi.resolve(loader) { errors += it })
        assertTrue("Host Compose ABI must resolve HostComposeDynamicDockLayout", api.hasDynamicLayout)

        var reportedViewWidth = 3840 // 平板横屏 WideScreenRow 遗留的 1280dp @ 3x 宽度
        val ownerView = newFakeView(density = 3f, widthPixels = 1140)
        val painter = seedPainter(ownerView, "top", api, bottom = null, onError = { errors += it })
        HostComposeChromePainter::class.java.getDeclaredField("viewWidth").apply { isAccessible = true }
            .set(painter, { _: View -> reportedViewWidth })

        val phaseModCtor = loader.loadClass("renamed.compose.PhaseModifier").getDeclaredConstructor(List::class.java)
        val rowOrig = phaseModCtor.newInstance(listOf("second-row-fillMaxWidth"))
        val decorated = painter.modifier(rowOrig, HostChromeLayer.SURFACE)
        val f3Cls = loader.loadClass("kotlin.jvm.functions.Function3")
        val layoutBlock = modifierCallbacks(decorated).first { f3Cls.isInstance(it) }
        val invokeMeasure = layoutBlock.javaClass.getMethod("invoke", Any::class.java, Any::class.java, Any::class.java)

        val scope = loader.loadClass("androidx.compose.ui.layout.MeasureScope").getDeclaredConstructor().newInstance()
        val measurableClass = loader.loadClass("androidx.compose.ui.layout.Measurable")
        val measurable = measurableClass.getDeclaredConstructor().newInstance()
        val childMaxWidthField = measurableClass.getDeclaredField("lastMaxWidth").apply { isAccessible = true }
        val childMinHeightField = measurableClass.getDeclaredField("lastMinHeight").apply { isAccessible = true }
        val childMaxHeightField = measurableClass.getDeclaredField("lastMaxHeight").apply { isAccessible = true }

        val constraintsCls = loader.loadClass("androidx.compose.ui.unit.Constraints")
        val constraintsKt = loader.loadClass("androidx.compose.ui.unit.ConstraintsKt")
        val boxConstraints = constraintsCls.getMethod("box-impl", Long::class.javaPrimitiveType)
        val packConstraints = constraintsKt.getMethod(
            "Constraints",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType
        )
        val heightField = loader.loadClass("androidx.compose.ui.layout.MeasureResult").getDeclaredField("outerHeight").apply { isAccessible = true }
        val widthField = loader.loadClass("androidx.compose.ui.layout.MeasureResult").getDeclaredField("outerWidth").apply { isAccessible = true }
        val placeXField = loader.loadClass("androidx.compose.ui.layout.MeasureResult").getDeclaredField("placedX").apply { isAccessible = true }

        fun measureAt(maxW: Int, maxH: Int = 108): Pair<Int, Int> {
            val packed = packConstraints.invoke(null, 0, maxW, 0, maxH) as Long
            val result = invokeMeasure.invoke(layoutBlock, scope, measurable, boxConstraints.invoke(null, packed))
            return (childMaxWidthField.getInt(measurable)) to (placeXField.getInt(result))
        }

        // 1. 首次从 WideScreenRow 切到平行视界左半屏（380dp = 1140px）：owner.width 仍为 3840px 时绝不折叠成 0px。
        val (narrowInnerW, narrowX) = measureAt(1140)
        assertEquals(1140, narrowInnerW)
        assertEquals(0, narrowX)
        assertNull("380dp parallel pane must keep zero capsule margin", painter.measureLayout(1140))

        // 2. 同一 Modifier 在不重建、不重组的条件下直接拉宽至 650dp（1950px）：立即居中至 560dp（1680px）。
        val (wideInnerW, wideX) = measureAt(1950)
        assertEquals(1680, wideInnerW)
        assertEquals(135, wideX)

        // 3. 再次拖回平行视界窄窗 380dp（1140px）：同帧测量立即恢复全宽，无残余内缩。
        val (shrunkInnerW, shrunkX) = measureAt(1140)
        assertEquals(1140, shrunkInnerW)
        assertEquals(0, shrunkX)

        // 4. 若父约束显式传入 maxW = 0，保持 0 而不回退读取过时的 viewWidth(3840)。
        val zeroResult = invokeMeasure.invoke(
            layoutBlock, scope, measurable,
            boxConstraints.invoke(null, packConstraints.invoke(null, 0, 0, 0, 108) as Long)
        )
        assertEquals(0, childMaxWidthField.getInt(measurable))
        assertEquals(0, widthField.getInt(zeroResult))

        // 5. 底栏非托管回退在 Measure 期同样跟随实时约束缩放高度与左右边距，并保持 outerHeight 计入 bottomDp。
        val bottomCfg = HostBottomBarFxConfig(liquidGlass = true, compact = true, iconOnly = true)
        val bottomPainter = seedPainter(ownerView, "bottom", api, bottom = bottomCfg, onError = { errors += it })
        val bottomOrig = phaseModCtor.newInstance(listOf("bottom-outer"))
        val bottomMod = bottomPainter.modifier(bottomOrig, HostChromeLayer.BOTTOM_OUTER)
        val bottomBlock = modifierCallbacks(bottomMod).first { f3Cls.isInstance(it) }
        val bottomRes = invokeMeasure.invoke(
            bottomBlock, scope, measurable,
            boxConstraints.invoke(null, packConstraints.invoke(null, 0, 1200, 0, Int.MAX_VALUE) as Long)
        )
        assertTrue(childMaxWidthField.getInt(measurable) in 1 until 1200)
        assertEquals(childMinHeightField.getInt(measurable), childMaxHeightField.getInt(measurable))
        assertTrue(childMaxHeightField.getInt(measurable) > 0)
        assertTrue(placeXField.getInt(bottomRes) > 0)
        assertTrue(heightField.getInt(bottomRes) > childMaxHeightField.getInt(measurable))

        // 6. 紧高度约束（maxH == 1px / 20px < bottomDp）：固定高度底栏仍必须至少留出 1px 内容区，绝不压成 0px。
        invokeMeasure.invoke(
            bottomBlock, scope, measurable,
            boxConstraints.invoke(null, packConstraints.invoke(null, 0, 1200, 0, 20) as Long)
        )
        assertTrue("Tight bounded height must still preserve >= 1px inner height", childMaxHeightField.getInt(measurable) >= 1)
        invokeMeasure.invoke(
            bottomBlock, scope, measurable,
            boxConstraints.invoke(null, packConstraints.invoke(null, 0, 1200, 0, 1) as Long)
        )
        assertEquals(1, childMaxHeightField.getInt(measurable))

        // 7. 无界宽度（hasBoundedW == false）与 updateTabs 在动态布局下宽度变化时不误清 modifiers 缓存。
        val unboundedRes = invokeMeasure.invoke(
            layoutBlock, scope, measurable,
            boxConstraints.invoke(null, packConstraints.invoke(null, 0, Int.MAX_VALUE, 0, 108) as Long)
        )
        assertTrue(widthField.getInt(unboundedRes) > 0)
        bottomPainter.updateTabs(4) // 宽度变化（1080 -> 3840）、tabCount 不变：动态布局下必须保留修饰器身份。
        assertSame("Dynamic dock layout must retain BOTTOM_OUTER modifier identity across width updates",
            bottomMod, bottomPainter.modifier(bottomOrig, HostChromeLayer.BOTTOM_OUTER))
        assertTrue("Unexpected errors: $errors", errors.isEmpty())

        // 8. 延迟 Placement 抛异常（且为 InvocationTargetException 语义）时必须在代理内隔离并触发 failure，绝不向宿主逃逸。
        val psCls = loader.loadClass("androidx.compose.ui.layout.Placeable\$PlacementScope")
        val ps = psCls.getDeclaredConstructor().newInstance()
        psCls.getDeclaredField("throwOnPlace").apply { isAccessible = true }.setBoolean(ps, true)
        val deferPlacementField = scope.javaClass.getDeclaredField("deferPlacement").apply { isAccessible = true }
        val deferred = mutableListOf<Function1<Any?, Any?>>()
        deferPlacementField.set(scope, deferred)
        val deferredResult = invokeMeasure.invoke(
            bottomBlock, scope, measurable,
            boxConstraints.invoke(null, packConstraints.invoke(null, 0, 1200, 0, Int.MAX_VALUE) as Long)
        )
        assertNotNull(deferredResult)
        try {
            deferred.single().invoke(ps).let { }
        } finally {
            deferPlacementField.set(scope, null)
        }
        assertEquals("Placement failure must be reported cleanly to painter.failure without crashing host", 1, errors.size)
        val failedField = HostComposeChromePainter::class.java.getDeclaredField("failed").apply { isAccessible = true }
        assertTrue(failedField.getBoolean(bottomPainter))
    }

    @Test
    fun `fallback observer attaches before build and recovers stale PaddingKt layout without deadlock`() {
        val loader = twoPhaseComposeHostLoader(requireNotNull(javaClass.classLoader))
        val errors = mutableListOf<Throwable>()
        val api = requireNotNull(HostComposeChromeApi.resolve(loader) { errors += it })
        assertFalse(api.hasDynamicLayout)

        var attached = true
        var viewW = 3840 // 未 layout 前的过时平板宽度
        var postWakeCount = 0
        val res = newFakeResources(density = 3f, widthPixels = 1140)
        val view = object : View(null) {
            override fun getResources(): Resources = res
            override fun isAttachedToWindow(): Boolean = attached
            override fun hasWindowFocus(): Boolean = false
            override fun getRootWindowInsets(): WindowInsets? = null
            override fun getLayoutDirection(): Int = LAYOUT_DIRECTION_LTR
            override fun getViewTreeObserver(): android.view.ViewTreeObserver? = null
            override fun postOnAnimation(action: Runnable?) { postWakeCount++ }
        }
        val activeListeners = mutableListOf<android.view.ViewTreeObserver.OnGlobalLayoutListener?>()
        val ensureFn = HostComposeChromePainter::class.java.getDeclaredMethod("ensureRuntimeObservers", View::class.java).apply {
            isAccessible = true
        }
        val refreshFn = HostComposeChromePainter::class.java.getDeclaredMethod("refreshDockLayout").apply {
            isAccessible = true
        }
        val releaseFn = HostComposeChromePainter::class.java.getDeclaredMethod("release", Boolean::class.javaPrimitiveType).apply {
            isAccessible = true
        }
        val painter = seedPainter(view, "top", api, bottom = null, onError = { errors += it })
        HostComposeChromePainter::class.java.getDeclaredField("viewWidth").apply { isAccessible = true }
            .set(painter, { _: View -> viewW })
        HostComposeChromePainter::class.java.getDeclaredField("layoutObserverFactory").apply { isAccessible = true }
            .set(painter, { _: View, listener: android.view.ViewTreeObserver.OnGlobalLayoutListener ->
                activeListeners += listener
                AutoCloseable { activeListeners -= listener }
            })
        ensureFn.invoke(painter, view)

        val layoutLeaseField = HostComposeChromePainter::class.java.getDeclaredField("layoutLease").apply { isAccessible = true }
        assertNotNull("ensureRuntimeObservers must register global layout lease before build()", layoutLeaseField.get(painter))
        assertEquals(1, activeListeners.size)

        // 模拟回退分支首帧按过时 3840px 读取 dockLayout（仍被夹紧保留 >0 内容，不会 0px 卡死），随后 View.layout 变为 1140px。
        val phaseModCtor = loader.loadClass("renamed.compose.PhaseModifier").getDeclaredConstructor(List::class.java)
        val orig = phaseModCtor.newInstance(listOf("second-row-fillMaxWidth"))
        val firstDock = painter.layout()
        assertNotNull(firstDock)
        assertTrue("Even stale fallback margin must keep >0 inner width", firstDock!!.marginDp * 2f < 3840f / 3f)
        painter.modifier(orig, HostChromeLayer.SURFACE)

        viewW = 1140 // View.layout 落地为平行视界半屏 380dp
        refreshFn.invoke(painter)

        val dockLayoutField = HostComposeChromePainter::class.java.getDeclaredField("dockLayout").apply { isAccessible = true }
        val dirtyField = HostComposeChromePainter::class.java.getDeclaredField("compositionDirty").apply { isAccessible = true }
        assertNull("Global layout refresh must clear stale dockLayout once View settles to 380dp", dockLayoutField.get(painter))
        assertTrue("Refreshing fallback dock layout must mark compositionDirty", dirtyField.getBoolean(painter))
        assertTrue("Refreshing fallback dock layout must wake frame to trigger recomposition", postWakeCount > 0)

        attached = false
        releaseFn.invoke(painter, true)
        assertNull("Dispose must release layoutLease cleanly", layoutLeaseField.get(painter))
        assertTrue("Dispose must remove registered global layout listener", activeListeners.isEmpty())

        // 校验 dispose 后重置 hasMeasuredWidth/dockInsetsSeen，且 failed == true 后再次 ensureRuntimeObservers 不复活监听。
        val insetsSeenField = HostComposeChromePainter::class.java.getDeclaredField("dockInsetsSeen").apply { isAccessible = true }
        val hasMeasuredField = HostComposeChromePainter::class.java.getDeclaredField("hasMeasuredWidth").apply { isAccessible = true }
        assertFalse(insetsSeenField.getBoolean(painter))
        assertFalse(hasMeasuredField.getBoolean(painter))
        HostComposeChromePainter::class.java.getDeclaredField("failed").apply { isAccessible = true }.setBoolean(painter, true)
        ensureFn.invoke(painter, view)
        assertNull("Failed painter must never resurrect layoutLease on re-attach", layoutLeaseField.get(painter))
        assertTrue(activeListeners.isEmpty())
        assertTrue("Unexpected errors: $errors", errors.isEmpty())
    }
}

private fun twoPhaseComposeHostLoader(
    baseLoader: ClassLoader,
    extraTemplates: Map<String, Class<*>> = emptyMap()
): ClassLoader {
    val templates = linkedMapOf<String, Class<*>>(
        "androidx.compose.ui.Modifier" to TplPhaseModifier::class.java,
        "androidx.compose.ui.Modifier\$Companion" to TplPhaseModifier.Companion::class.java,
        "androidx.compose.ui.Modifier\$Element" to TplPhaseModifierElement::class.java,
        "renamed.compose.PhaseModifier" to TplPhaseWrappedModifier::class.java,
        "androidx.compose.ui.graphics.Brush" to TplPhaseBrush::class.java,
        "androidx.compose.ui.graphics.Shape" to TplPhaseShape::class.java,
        "androidx.compose.ui.graphics.RectangleShapeKt" to TplPhaseRectangleShapeKt::class.java,
        "renamed.compose.PhaseRectShape" to TplPhaseRectShape::class.java,
        "renamed.compose.PhaseBgElement" to TplPhaseBgElement::class.java,
        "androidx.compose.foundation.BackgroundKt" to TplPhaseBackgroundKt::class.java,
        "androidx.compose.foundation.layout.SizeKt" to TplPhaseSizeKt::class.java,
        "androidx.compose.foundation.layout.PaddingKt" to TplPhasePaddingKt::class.java,
        "androidx.compose.foundation.layout.BoxKt" to TplPhaseBoxKt::class.java,
        "androidx.compose.foundation.layout.SpacerKt" to TplPhaseSpacerKt::class.java,
        "androidx.compose.foundation.layout.RowKt" to TplPhaseRowKt::class.java,
        "androidx.compose.ui.layout.MeasurePolicy" to TplPhaseMeasurePolicy::class.java,
        "androidx.compose.foundation.layout.Arrangement\$Horizontal" to TplPhaseArrHorizontal::class.java,
        "androidx.compose.ui.Alignment\$Vertical" to TplPhaseAlignVertical::class.java,
        "androidx.compose.ui.draw.DrawModifierKt" to TplPhaseDrawModifierKt::class.java,
        "androidx.compose.ui.graphics.drawscope.DrawScope" to TplPhaseDrawScope::class.java,
        "androidx.compose.ui.graphics.drawscope.ContentDrawScope" to TplPhaseContentDrawScope::class.java,
        "androidx.compose.ui.graphics.drawscope.DrawContext" to TplPhaseDrawContext::class.java,
        "androidx.compose.ui.graphics.Canvas" to TplPhaseCanvas::class.java,
        "androidx.compose.ui.graphics.AndroidCanvas_androidKt" to TplPhaseAndroidCanvasKt::class.java,
        "androidx.compose.runtime.Composer" to TplPhaseComposer::class.java,
        "renamed.compose.PhaseComposer" to TplPhaseComposerImpl::class.java,
        "androidx.compose.runtime.CompositionLocal" to TplPhaseCompositionLocal::class.java,
        "androidx.compose.runtime.Updater" to TplPhaseUpdater::class.java,
        "androidx.compose.runtime.State" to TplPhaseState::class.java,
        "androidx.compose.runtime.MutableState" to TplPhaseMutableState::class.java,
        "androidx.compose.runtime.snapshots.SnapshotStateMap" to TplPhaseSnapshotStateMap::class.java,
        "androidx.compose.runtime.SnapshotIntStateKt" to TplPhaseSnapshotIntStateKt::class.java,
        "androidx.compose.runtime.IntState" to TplPhaseIntState::class.java,
        "androidx.compose.runtime.MutableIntState" to TplPhaseMutableIntState::class.java,
        "renamed.compose.PhaseMutableIntState" to TplPhaseMutableIntStateImpl::class.java,
        "androidx.compose.foundation.ScrollState" to TplPhaseScrollState::class.java,
        "androidx.compose.ui.platform.AndroidCompositionLocals_androidKt" to TplPhaseAndroidLocalsKt::class.java,
        "androidx.compose.ui.platform.AndroidComposeView" to TplPhaseAndroidComposeView::class.java,
        "androidx.compose.ui.node.ComposeUiNode" to TplPhaseComposeUiNode::class.java,
        "androidx.compose.ui.node.ComposeUiNode\$Companion" to TplPhaseComposeUiNode.Companion::class.java,
        "renamed.compose.PhaseLayoutNode" to TplPhaseLayoutNode::class.java,
        "renamed.compose.PhaseSetModifierFn" to TplPhaseSetModifierFn::class.java,
        "androidx.compose.ui.layout.OnGloballyPositionedModifierKt" to TplPhaseOnGloballyPositionedKt::class.java,
        "androidx.compose.ui.layout.LayoutCoordinates" to TplPhaseLayoutCoordinates::class.java,
        "androidx.compose.ui.layout.LayoutCoordinatesKt" to TplPhaseLayoutCoordinatesKt::class.java,
        "androidx.compose.ui.Alignment" to TplPhaseAlignment::class.java,
        "androidx.compose.ui.unit.LayoutDirection" to TplPhaseLayoutDirection::class.java,
        "androidx.compose.ui.layout.SubcomposeMeasureScope" to TplPhaseSubcomposeMeasureScope::class.java,
        "androidx.compose.ui.layout.SubcomposeLayoutKt" to TplPhaseSubcomposeLayoutKt::class.java,
        "androidx.compose.ui.semantics.SemanticsModifierKt" to TplPhaseSemanticsModifierKt::class.java,
        "androidx.compose.ui.semantics.SemanticsPropertyReceiver" to TplPhaseSemanticsReceiver::class.java,
        "renamed.compose.PhaseSemanticsReceiver" to TplPhaseSemanticsReceiverImpl::class.java,
        "androidx.compose.ui.semantics.SemanticsPropertiesKt" to TplPhaseSemanticsPropertiesKt::class.java,
        "androidx.compose.material3.TextKt" to TplPhaseTextKt::class.java,
        "kntr.base.imageloader.ImmutableImageRequest" to TplPhaseImageRequest::class.java,
        "kntr.base.imageloader.BiliImageKt" to TplPhaseBiliImageKt::class.java,
        "renamed.khome.TopModel" to TplPhaseTopModel::class.java,
        "renamed.khome.BottomModelA" to TplPhaseBottomModelA::class.java,
        "renamed.khome.BottomModelB" to TplPhaseBottomModelB::class.java,
        "renamed.khome.BottomItemModel" to TplPhaseBottomItemModel::class.java,
        "tv.danmaku.bili.khome.widget.bottomtab.ItemStyle" to TplPhaseItemStyle::class.java,
        "tv.danmaku.bili.khome.widget.topbar.HomeTopTabKt" to TplPhaseHomeTopTabKt::class.java,
        "tv.danmaku.bili.khome.widget.topbar.HomeTopBarKt" to TplPhaseHomeTopBarKt::class.java,
        "tv.danmaku.bili.khome.widget.topbar.CustomScrollableTabRowKt" to TplPhaseCustomScrollableTabRowKt::class.java,
        "tv.danmaku.bili.khome.widget.bottomtab.HomeBottomTabContainerKt" to TplPhaseHomeBottomTabContainerKt::class.java,
        "tv.danmaku.bili.khome.widget.bottomtab.HomeBottomTabItemViewKt" to TplPhaseHomeBottomTabItemViewKt::class.java
    ).apply { putAll(extraTemplates) }
    val replacements = templates.entries.associate { (targetName, srcCls) ->
        srcCls.name.replace('.', '/') to targetName.replace('.', '/')
    }
    return TestRenamingClassLoader(
        parent = baseLoader,
        templates = templates,
        replacements = replacements,
        hiddenNames = setOf("androidx.compose.ui.node.LayoutNode")
    )
}

private fun dynamicTwoPhaseComposeHostLoader(baseLoader: ClassLoader): ClassLoader = twoPhaseComposeHostLoader(
    baseLoader,
    mapOf(
        "androidx.compose.ui.layout.LayoutModifierKt" to TplPhaseLayoutModifierKt::class.java,
        "androidx.compose.ui.layout.MeasureScope" to TplPhaseMeasureScope::class.java,
        "androidx.compose.ui.layout.Measurable" to TplPhaseMeasurable::class.java,
        "androidx.compose.ui.layout.Placeable" to TplPhasePlaceable::class.java,
        "androidx.compose.ui.layout.Placeable\$PlacementScope" to TplPhasePlacementScope::class.java,
        "androidx.compose.ui.layout.MeasureResult" to TplPhaseMeasureResult::class.java,
        "androidx.compose.ui.unit.Constraints" to TplPhaseConstraints::class.java,
        "androidx.compose.ui.unit.Constraints\$Companion" to TplPhaseConstraints.Companion::class.java,
        "androidx.compose.ui.unit.ConstraintsKt" to TplPhaseConstraintsKt::class.java
    )
)

internal interface TplPhaseModifier {
    fun foldIn(initial: Any?, operation: Function2<Any?, Any?, Any?>): Any?
    fun then(other: TplPhaseModifier): TplPhaseModifier
    interface Element : TplPhaseModifier
    companion object : TplPhaseModifier {
        override fun foldIn(initial: Any?, operation: Function2<Any?, Any?, Any?>): Any? = initial
        override fun then(other: TplPhaseModifier): TplPhaseModifier = other
    }
}

internal interface TplPhaseModifierElement : TplPhaseModifier

internal class TplPhaseWrappedModifier(
    @JvmField val tags: List<String>,
    @JvmField val callbacks: List<Any>
) : TplPhaseModifier {
    constructor(tags: List<String>) : this(tags, emptyList())
    override fun foldIn(initial: Any?, operation: Function2<Any?, Any?, Any?>): Any? = operation.invoke(initial, this)
    override fun then(other: TplPhaseModifier): TplPhaseModifier = when (other) {
        is TplPhaseWrappedModifier -> TplPhaseWrappedModifier(tags + other.tags, callbacks + other.callbacks)
        else -> this
    }
}

internal class TplPhaseBrush
internal interface TplPhaseShape
internal class TplPhaseRectShape : TplPhaseShape
internal object TplPhaseRectangleShapeKt {
    private val rect = TplPhaseRectShape()
    @JvmStatic fun getRectangleShape(): TplPhaseShape = rect
}
internal class TplPhaseBgElement(
    @JvmField val color: Long,
    @JvmField val brush: TplPhaseBrush?,
    @JvmField val alpha: Float,
    @JvmField val shape: TplPhaseShape
) : TplPhaseModifierElement {
    override fun foldIn(initial: Any?, operation: Function2<Any?, Any?, Any?>): Any? = operation.invoke(initial, this)
    override fun then(other: TplPhaseModifier): TplPhaseModifier = other
}
internal object TplPhaseBackgroundKt {
    @JvmStatic fun `background-bw27NRU`(mod: TplPhaseModifier, color: Long, shape: TplPhaseShape): TplPhaseModifier =
        TplPhaseBgElement(color, null, 1f, shape)
}
internal object TplPhaseSizeKt {
    private val full = TplPhaseWrappedModifier(listOf("fillMaxSize"))
    @JvmStatic fun fillMaxSize(m: TplPhaseModifier, fraction: Float): TplPhaseModifier = full
    @JvmStatic fun `height-3ABfNKs`(m: TplPhaseModifier, h: Float): TplPhaseModifier = m.then(TplPhaseWrappedModifier(listOf("height")))
    @JvmStatic fun wrapContentSize(m: TplPhaseModifier, a: TplPhaseAlignment, u: Boolean): TplPhaseModifier = m.then(TplPhaseWrappedModifier(listOf("wrapContentSize")))
    @JvmStatic fun fillMaxWidth(m: TplPhaseModifier, f: Float): TplPhaseModifier = m.then(TplPhaseWrappedModifier(listOf("fillMaxWidth")))
}
internal object TplPhasePaddingKt {
    @JvmStatic fun `padding-qDBjuR0`(mod: TplPhaseModifier, a: Float, b: Float, c: Float, d: Float): TplPhaseModifier =
        mod.then(TplPhaseWrappedModifier(listOf("padding")))
}
internal object TplPhaseBoxKt {
    @JvmStatic fun Box(mod: TplPhaseModifier, c: TplPhaseComposer, changed: Int) = Unit
}
internal object TplPhaseSpacerKt {
    @JvmStatic fun Spacer(mod: TplPhaseModifier, c: TplPhaseComposer, changed: Int) = Unit
}
internal class TplPhaseMeasurePolicy
internal class TplPhaseArrHorizontal
internal class TplPhaseAlignVertical
internal object TplPhaseRowKt {
    @JvmField var onRowPolicy: Runnable? = null
    @JvmStatic fun rowMeasurePolicy(h: TplPhaseArrHorizontal?, v: TplPhaseAlignVertical?, c: TplPhaseComposer, changed: Int): TplPhaseMeasurePolicy {
        onRowPolicy?.run()
        return TplPhaseMeasurePolicy()
    }
}
internal object TplPhaseDrawModifierKt {
    @JvmStatic fun drawBehind(m: TplPhaseModifier, fn: Function1<Any?, Any?>): TplPhaseModifier =
        m.then(TplPhaseWrappedModifier(listOf("drawBehind"), listOf(fn)))
    @JvmStatic fun drawWithContent(m: TplPhaseModifier, fn: Function1<Any?, Any?>): TplPhaseModifier =
        m.then(TplPhaseWrappedModifier(listOf("drawWithContent"), listOf(fn)))
}
internal interface TplPhaseDrawScope {
    fun `getSize-NH-jbRc`(): Long
    fun getDrawContext(): TplPhaseDrawContext
}
internal interface TplPhaseContentDrawScope : TplPhaseDrawScope { fun drawContent() }
internal interface TplPhaseDrawContext { fun getCanvas(): TplPhaseCanvas }
internal class TplPhaseCanvas
internal object TplPhaseAndroidCanvasKt {
    @JvmStatic fun getNativeCanvas(c: TplPhaseCanvas): Canvas = throw UnsupportedOperationException()
}
internal interface TplPhaseComposer { fun consume(local: TplPhaseCompositionLocal): Any? }
internal class TplPhaseComposerImpl(private val view: View) : TplPhaseComposer {
    override fun consume(local: TplPhaseCompositionLocal): Any = view
}
internal open class TplPhaseCompositionLocal
internal object TplPhaseAndroidLocalsKt {
    private val local = TplPhaseCompositionLocal()
    @JvmStatic fun getLocalView(): TplPhaseCompositionLocal = local
}
internal object TplPhaseUpdater {
    @JvmStatic fun `set-impl`(composer: TplPhaseComposer, value: Int, block: Function2<Any?, Any?, Any?>) = Unit
    @JvmStatic fun `set-impl`(composer: TplPhaseComposer, value: Any?, block: Function2<Any?, Any?, Any?>) = Unit
}
internal interface TplPhaseState
internal interface TplPhaseMutableState : TplPhaseState
internal class TplPhaseSnapshotStateMap
internal interface TplPhaseIntState { fun getIntValue(): Int }
internal interface TplPhaseMutableIntState : TplPhaseIntState { fun setIntValue(v: Int) }
internal class TplPhaseMutableIntStateImpl(private var v: Int) : TplPhaseMutableIntState {
    override fun getIntValue(): Int = v
    override fun setIntValue(v: Int) { this.v = v }
}
internal object TplPhaseSnapshotIntStateKt {
    @JvmStatic fun mutableIntStateOf(init: Int): TplPhaseMutableIntState = TplPhaseMutableIntStateImpl(init)
}
internal class TplPhaseScrollState
internal class TplPhaseAndroidComposeView {
    fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean = false
    fun getRoot(): TplPhaseLayoutNode = TplPhaseLayoutNode()
}
internal class TplPhaseSetModifierFn : Function2<Any?, Any?, Any?> {
    override fun invoke(node: Any?, mod: Any?): Any {
        (node as TplPhaseComposeUiNode).setModifier(mod as TplPhaseModifier)
        return Unit
    }
}
internal interface TplPhaseComposeUiNode {
    fun setModifier(mod: TplPhaseModifier)
    fun getModifier(): TplPhaseModifier
    companion object {
        private val setModifierFn: Function2<Any?, Any?, Any?> = TplPhaseSetModifierFn()
        fun getSetModifier(): Function2<Any?, Any?, Any?> = setModifierFn
    }
}
internal class TplPhaseLayoutNode : TplPhaseComposeUiNode {
    private var m: TplPhaseModifier = TplPhaseModifier.Companion
    override fun setModifier(mod: TplPhaseModifier) { m = mod }
    override fun getModifier(): TplPhaseModifier = m
}
internal object TplPhaseOnGloballyPositionedKt {
    @JvmStatic fun onGloballyPositioned(m: TplPhaseModifier, fn: Function1<Any?, Any?>): TplPhaseModifier =
        m.then(TplPhaseWrappedModifier(listOf("onGloballyPositioned"), listOf(fn)))
}
internal interface TplPhaseLayoutCoordinates {
    fun isAttached(): Boolean
    fun getParentLayoutCoordinates(): TplPhaseLayoutCoordinates?
    fun `getSize-YbymL2g`(): Long
    fun `localPositionOf-R5De75A`(sourceCoordinates: TplPhaseLayoutCoordinates, relativeToSource: Long): Long
}
internal object TplPhaseLayoutCoordinatesKt {
    @JvmStatic fun positionInWindow(c: TplPhaseLayoutCoordinates): Long = 0L
    @JvmStatic fun positionInRoot(c: TplPhaseLayoutCoordinates): Long = 0L
}
internal interface TplPhaseAlignment {
    fun `align-KFBX0sM`(size: Long, space: Long, dir: TplPhaseLayoutDirection): Long
}
internal enum class TplPhaseLayoutDirection { Ltr }
internal interface TplPhaseSubcomposeMeasureScope {
    fun subcompose(slotId: Any?, content: Function2<Any?, Any?, Any?>): List<Any>
}
internal object TplPhaseSubcomposeLayoutKt {
    @JvmStatic fun SubcomposeLayout(m: TplPhaseModifier, policy: Function2<Any?, Any?, Any?>, c: TplPhaseComposer, changed: Int, def: Int) = Unit
}
internal interface TplPhaseSemanticsReceiver
internal class TplPhaseSemanticsReceiverImpl : TplPhaseSemanticsReceiver {
    @JvmField var description: String? = null
}
internal object TplPhaseSemanticsPropertiesKt {
    @JvmStatic fun setContentDescription(receiver: TplPhaseSemanticsReceiver, value: String) {
        (receiver as TplPhaseSemanticsReceiverImpl).description = value
    }
}
internal object TplPhaseSemanticsModifierKt {
    @JvmStatic fun semantics(mod: TplPhaseModifier, mergeDescendants: Boolean, properties: Function1<Any?, Any?>): TplPhaseModifier =
        mod.then(TplPhaseWrappedModifier(listOf("semantics"), listOf(properties)))
}
internal object TplPhaseTextKt {
    @JvmStatic fun `Text-Nvy7gAk`(text: String, mod: TplPhaseModifier, c: TplPhaseComposer, changed: Int, def: Int) = Unit
}
internal class TplPhaseImageRequest
internal object TplPhaseBiliImageKt {
    @JvmStatic fun BiliImage(req: TplPhaseImageRequest, mod: TplPhaseModifier, desc: String?, c: TplPhaseComposer, changed: Int) = Unit
}
internal class TplPhaseTopModel
internal class TplPhaseBottomModelA
internal class TplPhaseBottomModelB
internal class TplPhaseBottomItemModel
internal class TplPhaseItemStyle
internal object TplPhaseHomeTopTabKt {
    @JvmStatic fun HomeTopTabRow(
        model: TplPhaseTopModel, mod: TplPhaseModifier, h: Float, s: Float, p: Float, c1: Long, c2: Long,
        flag: Boolean, f1: Function1<Any?, Any?>, f2: Function1<Any?, Any?>, c: TplPhaseComposer, changed: Int
    ) = Unit
}
internal object TplPhaseHomeTopBarKt {
    @JvmStatic fun NormalScreenSecondRow(model: TplPhaseTopModel, f1: Function1<Any?, Any?>, c: TplPhaseComposer, changed: Int) = Unit
    @JvmStatic fun TopBarTabs(model: TplPhaseTopModel, off: Float, mod: TplPhaseModifier, wide: Boolean, end: Float, f1: Function1<Any?, Any?>, c: TplPhaseComposer, changed: Int) = Unit
    @JvmStatic fun RightActionButtons(model: TplPhaseTopModel, mod: TplPhaseModifier, f1: Function1<Any?, Any?>, c: TplPhaseComposer, changed: Int) = Unit
}
internal object TplPhaseCustomScrollableTabRowKt {
    @JvmStatic fun TopContentStatic(
        scroll: TplPhaseScrollState, edge: Float, divider: Function2<Any?, Any?, Any?>, min: Float,
        state: TplPhaseState, tabs: Function2<Any?, Any?, Any?>, indicator: Function3<Any?, Any?, Any?, Any?>,
        selected: Int, count: TplPhaseMutableIntState, c: TplPhaseComposer, changed: Int
    ) = Unit
}
internal object TplPhaseHomeBottomTabContainerKt {
    @JvmField var onBeforeRow: Runnable? = null
    @JvmField var onAfterRow: Runnable? = null
    @JvmStatic fun HomeBottomTabContainer(
        mod: TplPhaseModifier, items: List<Any?>, f1: Function1<Any?, Any?>, f2: Function1<Any?, Any?>,
        f4: Function4<Any?, Any?, Any?, Any?, Any?>, a: TplPhaseBottomModelA, flag: Boolean,
        f3: Function1<Any?, Any?>, b: TplPhaseBottomModelB, c: TplPhaseComposer, changed: Int
    ) = Unit
    @JvmStatic fun BottomContentStatic(
        items: List<Any?>, a: TplPhaseBottomModelA, b: TplPhaseBottomModelB, flag: Boolean,
        f1: Function1<Any?, Any?>, f2: Function1<Any?, Any?>, f3: Function1<Any?, Any?>,
        f4: Function4<Any?, Any?, Any?, Any?, Any?>, state: TplPhaseMutableState,
        map: TplPhaseSnapshotStateMap, c: TplPhaseComposer, changed: Int
    ) {
        onBeforeRow?.run()
        TplPhaseRowKt.rowMeasurePolicy(null, null, c, 0)
        onAfterRow?.run()
    }
}
internal object TplPhaseHomeBottomTabItemViewKt {
    @JvmStatic fun HomeBottomTabItemView(
        idx: Int, model: TplPhaseBottomItemModel, style: TplPhaseItemStyle, mod: TplPhaseModifier,
        selected: Boolean, badge: Function3<Any?, Any?, Any?, Any?>, c: TplPhaseComposer, changed: Int
    ) = Unit
}

internal object TplPhaseLayoutModifierKt {
    @JvmStatic fun layout(mod: TplPhaseModifier, measure: Function3<Any?, Any?, Any?, Any?>): TplPhaseModifier =
        mod.then(TplPhaseWrappedModifier(listOf("layout"), listOf(measure)))
}

internal class TplPhaseConstraints(private val value: Long) {
    fun `unbox-impl`(): Long = value

    companion object {
        @JvmStatic fun `box-impl`(v: Long): TplPhaseConstraints = TplPhaseConstraints(v)
        @JvmStatic fun `getMinWidth-impl`(v: Long): Int = ((v ushr 48) and 0xFFFFL).toInt()
        @JvmStatic fun `getMaxWidth-impl`(v: Long): Int = ((v ushr 32) and 0xFFFFL).toInt().let { if (it == 0xFFFF) Int.MAX_VALUE else it }
        @JvmStatic fun `getHasBoundedWidth-impl`(v: Long): Boolean = ((v ushr 32) and 0xFFFFL).toInt() != 0xFFFF
        @JvmStatic fun `getMinHeight-impl`(v: Long): Int = ((v ushr 16) and 0xFFFFL).toInt()
        @JvmStatic fun `getMaxHeight-impl`(v: Long): Int = (v and 0xFFFFL).toInt().let { if (it == 0xFFFF) Int.MAX_VALUE else it }
        @JvmStatic fun `getHasBoundedHeight-impl`(v: Long): Boolean = (v and 0xFFFFL).toInt() != 0xFFFF
    }
}

internal object TplPhaseConstraintsKt {
    @JvmStatic fun Constraints(minW: Int, maxW: Int, minH: Int, maxH: Int): Long {
        val ew = if (maxW == Int.MAX_VALUE) 0xFFFFL else maxW.toLong()
        val eh = if (maxH == Int.MAX_VALUE) 0xFFFFL else maxH.toLong()
        return ((minW.toLong() and 0xFFFFL) shl 48) or
            ((ew and 0xFFFFL) shl 32) or
            ((minH.toLong() and 0xFFFFL) shl 16) or
            (eh and 0xFFFFL)
    }
}

internal class TplPhasePlaceable(
    private val w: Int,
    private val h: Int
) {
    fun getWidth(): Int = w
    fun getHeight(): Int = h
}

internal class TplPhaseMeasurable {
    @JvmField var lastMinWidth: Int = -1
    @JvmField var lastMaxWidth: Int = -1
    @JvmField var lastMinHeight: Int = -1
    @JvmField var lastMaxHeight: Int = -1

    fun `measure-BRTryo0`(packed: Long): TplPhasePlaceable {
        lastMinWidth = TplPhaseConstraints.`getMinWidth-impl`(packed)
        lastMaxWidth = TplPhaseConstraints.`getMaxWidth-impl`(packed)
        lastMinHeight = TplPhaseConstraints.`getMinHeight-impl`(packed)
        lastMaxHeight = TplPhaseConstraints.`getMaxHeight-impl`(packed)
        val cw = if (lastMaxWidth == Int.MAX_VALUE) 1080 else lastMaxWidth
        val ch = if (lastMaxHeight == Int.MAX_VALUE) 144 else lastMaxHeight
        return TplPhasePlaceable(cw, ch)
    }
}

internal class TplPhasePlacementScope {
    @JvmField var placedX: Int = 0
    @JvmField var placedY: Int = 0
    @JvmField var throwOnPlace: Boolean = false
    fun placeRelative(placeable: TplPhasePlaceable, x: Int, y: Int, zIndex: Float) {
        if (throwOnPlace) error("simulated placement failure")
        placedX = x
        placedY = y
    }
}

internal class TplPhaseMeasureResult(
    @JvmField val outerWidth: Int,
    @JvmField val outerHeight: Int,
    @JvmField val placedX: Int,
    @JvmField val placedY: Int
)

internal class TplPhaseMeasureScope {
    @JvmField var deferPlacement: MutableList<Function1<Any?, Any?>>? = null
    fun layout(width: Int, height: Int, alignmentLines: Map<*, *>, placement: Function1<Any?, Any?>): TplPhaseMeasureResult {
        val deferred = deferPlacement
        if (deferred != null) {
            deferred += placement
            return TplPhaseMeasureResult(width, height, 0, 0)
        }
        val ps = TplPhasePlacementScope()
        placement.invoke(ps).let { }
        return TplPhaseMeasureResult(width, height, ps.placedX, ps.placedY)
    }
}
