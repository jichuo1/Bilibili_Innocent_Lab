package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common

import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import com.Bilibili_Innocent_Lab.xposedmodule.contract.after
import com.Bilibili_Innocent_Lab.xposedmodule.contract.before
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 悬浮栏安全区与顶栏渐隐跑在宿主进程的预绘制、布局和绘制回调里。
 * lint 的 `NewApi` 不管类型引用，JVM 单测也不做 ART 类解析，这里守住两条真机才会暴露的线：
 * API 31 类型不漏出隔离层，宿主栈上的入口不让模块异常逃逸。
 */
class HostDockChromeDisciplineContractTest {
    private val readerName = "com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostDockClearanceReader"

    class UnguardedFixture {
        fun leaksUnavailableType(value: android.view.RoundedCorner?): Boolean = value != null
    }

    private class Api30LinkageLoader(parent: ClassLoader, private val target: String) : ClassLoader(parent) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            if (name.startsWith("android.view.RoundedCorner")) throw ClassNotFoundException(name)
            if (!name.startsWith(target)) return super.loadClass(name, resolve)
            synchronized(this) {
                val loaded = findLoadedClass(name) ?: run {
                    val path = name.replace('.', '/') + ".class"
                    val bytes = parent.getResourceAsStream(path)?.use { it.readBytes() }
                        ?: throw ClassNotFoundException(name)
                    defineClass(name, bytes, 0, bytes.size)
                }
                if (resolve) resolveClass(loaded)
                return loaded
            }
        }
    }

    @Test
    fun `shared dock clearance reader links without api 31 rounded corner and isolates version checks`() {
        val parentLoader = checkNotNull(javaClass.classLoader)
        val name = UnguardedFixture::class.java.name
        val fixtureLoader = Api30LinkageLoader(parentLoader, name)
        assertThrows(LinkageError::class.java) { Class.forName(name, false, fixtureLoader).declaredMethods }

        val loader = Api30LinkageLoader(parentLoader, readerName)
        val readerClass = Class.forName(readerName, false, loader)
        assertSame(loader, readerClass.classLoader)
        assertTrue(readerClass.declaredMethods.isNotEmpty())
        val references = readerClass.declaredMethods.flatMap { it.parameterTypes.toList() + it.returnType } +
            readerClass.declaredFields.map { it.type }
        assertFalse(references.any { it.name.startsWith("android.view.RoundedCorner") })

        val reader = SourceContract.read("hook/hostui/common/HostDockClearance.kt")
        assertFalse(reader.contains("RoundedCorner"))
        assertTrue(reader.contains("AndroidVersion.isAtLeast(AndroidVersion.S)"))
        assertTrue(reader.contains("HostDockCornerApi31.bottomIntrusion"))
        val isolation = SourceContract.read("hook/hostui/common/HostDockCornerApi31.kt")
        assertTrue(isolation.contains("@RequiresApi(31)"))
        assertTrue(isolation.contains("@DoNotInline"))

        assertTrue(reader.contains("ViewCompat.getRootWindowInsets"))
        // 手写版本分支曾在 minSdk 27 上直接调用 API 28 的 DisplayCutout。
        for (legacy in listOf("Build.VERSION", "systemWindowInset", "displayCutout?.", "WindowInsets.Type", "android.view.WindowInsets")) {
            assertFalse("Legacy inset access came back: $legacy", reader.contains(legacy))
        }
    }

    @Test
    fun `host stack dock, fade, scroll tail, and value ledger keep guard and ownership discipline`() {
        val reader = SourceContract.read("hook/hostui/common/HostDockClearance.kt")
        assertTrue(reader.contains("HostThreadGuard.call(\"host.dock.clearance\""))
        assertTrue(reader.contains("HostThreadGuard.call(\"host.dock.side\""))
        val fade = SourceContract.read("hook/hostui/top/HostTopTabEdgeFade.kt")
        for (key in listOf("host.top.fade.draw", "host.top.fade.layout", "host.top.fade.attach", "host.top.fade.detach")) {
            assertTrue("Unguarded host entry: $key", fade.contains("HostThreadGuard.run(\"$key\""))
        }
        // 原生 fading edge 只能画竖直硬线；边界形状由共用的圆弧遮罩负责。
        assertFalse(fade.contains("FadingEdge"))
        val compose = SourceContract.read("hook/hostui/chrome/HostComposeTopTabFade.kt")
        assertTrue("Module failures must fall open to the host's plain draw", compose.contains("fail(failure, onError)"))
        assertTrue("Host exceptions must keep their identity", compose.contains("throw failure.targetException"))

        val entry = SourceContract.read("hook/HookEntry.kt")
        assertTrue(entry.contains("edgeFade = prefs.getBoolean(FeaturePreferences.HOST_TOP_BAR_LIQUID_GLASS, false)"))
        val centering = SourceContract.read("hook/hostui/chrome/HostComposeTopTabCentering.kt")
        assertTrue(centering.contains("if (edgeFade) HostComposeTopTabFade.resolve(loader, fadeError) else null"))
        // 可选的渐隐失败不能把居中报成错误，也不能丢掉居中的位置观察。
        assertTrue(centering.contains("runCatching { fade.decorate(sized, root.state::edges, fadeError) }.onFailure(fadeError).getOrDefault(sized)"))

        assertTrue(fade.contains("if (scroll.layerType != View.LAYER_TYPE_HARDWARE) return@run"))
        val island = SourceContract.read("hook/hostui/top/HostTopIslandBinding.kt")
        assertTrue(island.contains("tabsCanScrollRight = canScrollTabs(scroll, 1)"))
        assertTrue(island.contains("scroll.scrollX < scroll.tabScrollRange()"))

        assertTrue(fade.contains("HostChromeValueLedger<HorizontalScrollView, Int>"))
        assertFalse(fade.contains("class Ownership"))
        val bottom = SourceContract.read("hook/hostui/bottom/HostBottomBarFxController.kt")
        assertTrue(bottom.contains("HostChromeValueLedger<TextView, Float>"))
    }

    @Test
    fun `compose chrome modifier decoration stays in composition phase Updater and applyChanges only tracks LayoutNode`() {
        val hooks = SourceContract.read("hook/hostui/chrome/HostComposeChromeHooks.kt")
        val modifierHook = hooks
            .after("\"host_chrome.compose.modifier\"")
            .before("\"host_chrome.compose.native_modifier\"")
        assertTrue("Chrome Modifier decoration must hook Updater.set-impl during Composition", modifierHook.contains("api.updater.declaringClass"))
        assertTrue("Chrome Modifier decoration must filter by ComposeUiNode.SetModifier setter", modifierHook.contains("argOrNull(2) !== api.setter"))
        assertFalse("Chrome Modifier decoration must not run on LayoutNode.setModifier (scopes are already popped in applyChanges)", modifierHook.contains("api.applyModifier"))

        val nativeTrack = hooks
            .after("\"host_chrome.compose.native_modifier\"")
            .before("val touchReady =")
        assertTrue("Native LayoutNode tracking must stay on concrete LayoutNode.setModifier", nativeTrack.contains("api.applyModifier.declaringClass"))
        assertTrue("Native LayoutNode tracking must look up decorated modifier by identity instead of composition scope", nativeTrack.contains("painter(modifier)"))

        val labels = SourceContract.read("hook/hostui/chrome/HostComposeBottomLabels.kt")
        val labelHook = labels
            .after("\"host_chrome.compose.item_semantics\"")
            .before("for (text in texts)")
        assertTrue("Bottom label semantics must hook Updater.set-impl during Composition before child Text runs", labelHook.contains("api.updater.declaringClass"))
        assertTrue(labelHook.contains("argOrNull(2) !== api.setter"))
        assertFalse(labelHook.contains("api.applyModifier"))

        val centering = SourceContract.read("hook/hostui/chrome/HostComposeTopTabCentering.kt")
        val centeringHook = centering
            .after("\"home.top.centering.position\"")
            .before("if (fade != null)")
        assertTrue("Top tab centering must hook Updater.set-impl during Composition", centeringHook.contains("access.updater.declaringClass"))
        assertTrue(centeringHook.contains("argOrNull(2) !== access.setter"))
        assertFalse(centeringHook.contains("access.applyModifier"))

        // khome 底栏 View 层宿主托管经由 HostChromeValueLedger 记账，且冷启动/切后台恢复顺序不得退化。
        val bottomFloat = SourceContract.read("hook/hostui/chrome/HostKhomeBottomFloat.kt")
        assertTrue(bottomFloat.contains("HostChromeValueLedger<ViewGroup, MarginSpec>"))
        assertTrue(bottomFloat.contains("HostChromeValueLedger<ViewGroup, Boolean>"))
        assertTrue(bottomFloat.contains("HostDockClearanceReader"))

        val painter = SourceContract.read("hook/hostui/chrome/HostComposeChromePainter.kt")
        val buildBody = painter.after("private fun build(").before("private fun updateSessionGeometryInPlace(")
        val wakeAssign = buildBody.indexOf("target.wake = ::wake")
        val preDrawAdd = buildBody.indexOf("it.addOnPreDrawListener(preDraw)")
        val prismCreate = buildBody.indexOf("LumenPrismGlass(")
        val bindSource = buildBody.indexOf("active.bindSource(")
        assertTrue("target.wake must be installed before LumenPrismGlass/bindSource", wakeAssign in 0 until prismCreate && wakeAssign < bindSource)
        assertTrue("painter preDraw listener must register before LumenSurfaceSession Group", preDrawAdd in 0 until prismCreate && preDrawAdd < bindSource)
        assertTrue("build must trigger initial content refresh after binding", buildBody.contains("active.notifyContentChanged()"))

        val focusBody = painter.after("private val windowFocusChanged =").before("init {")
        assertTrue("Regaining focus must re-arm backdrop discovery", focusBody.contains("requestBackdropRefresh()"))
        assertTrue("Regaining focus must notify content refresh after background graphics release", focusBody.contains("session?.notifyContentChanged()"))
    }
}
