package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.chrome

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Canvas
import android.util.DisplayMetrics
import android.view.View
import android.view.WindowInsets
import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.PlayerPortTestRegistrar
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.bottom.HostBottomBarFxConfig
import com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.HostChromeAppearance
import com.Bilibili_Innocent_Lab.xposedmodule.testsupport.TestRenamingClassLoader
import java.lang.ref.WeakReference
import java.util.WeakHashMap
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
        override fun getResources(): Resources = fakeResources
        override fun getRootWindowInsets(): WindowInsets? = null
        override fun getLayoutDirection(): Int = 0
        override fun isAttachedToWindow(): Boolean = false
        override fun hasWindowFocus(): Boolean = false
        override fun addOnAttachStateChangeListener(listener: OnAttachStateChangeListener?) = Unit
    }

    private fun newFakeView(): FakeComposeView {
        val dm = alloc(DisplayMetrics::class.java).apply {
            density = 3f
            widthPixels = 1080
        }
        val cfg = alloc(Configuration::class.java).apply {
            fontScale = 1f
            uiMode = Configuration.UI_MODE_NIGHT_NO
        }
        val res = alloc(FakeResources::class.java).apply {
            this.dm = dm
            this.cfg = cfg
        }
        return alloc(FakeComposeView::class.java).apply {
            this.fakeResources = res
        }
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
        set("modifiers", mutableMapOf<HostChromeLayer, WeakHashMap<Any, WeakReference<Any>>>())
        set("originals", WeakHashMap<Any, Any>())
        set("nativeOwners", HostChromeModifierOwnership())
        set("backdropRecovery", HostChromeBackdropRecovery<android.view.ViewGroup>())
        set("tabCount", 4)
        set("layoutWidth", -1)
        set("layoutTabs", -1)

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
}

private fun twoPhaseComposeHostLoader(baseLoader: ClassLoader): ClassLoader {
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
    )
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
    override fun setIntValue(value: Int) { v = value }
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
