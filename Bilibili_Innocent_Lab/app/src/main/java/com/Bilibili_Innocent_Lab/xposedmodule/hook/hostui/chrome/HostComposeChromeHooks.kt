// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.chrome

import android.view.MotionEvent
import android.view.View
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.bottom.HostBottomBarFxConfig
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.CommentComposeViewAccess
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.HostChromeAppearance
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Semantic containers scope the otherwise global Updater hook to one real chrome LayoutNode. */
internal object HostComposeChromeHooks {
    private data class Invocation(val painter: HostComposeChromePainter, val layer: HostChromeLayer, val row: HostChromeRowSelection? = null)
    private data class Decorated(val modifier: WeakReference<Any>, val painter: WeakReference<HostComposeChromePainter>)
    private val decorated = HashMap<Int, MutableList<Decorated>>()
    @Volatile private var hasDecorated = false

    fun track(modifier: Any, painter: HostComposeChromePainter) {
        synchronized(decorated) {
            val entries = decorated.entries.iterator()
            while (entries.hasNext()) {
                val bucket = entries.next().value
                bucket.removeAll { it.modifier.get() == null || it.painter.get() == null }
                if (bucket.isEmpty()) entries.remove()
            }
            val key = System.identityHashCode(modifier)
            val bucket = decorated.getOrPut(key) { mutableListOf() }
            if (bucket.none { it.modifier.get() === modifier }) {
                bucket.add(Decorated(WeakReference(modifier), WeakReference(painter)))
            }
            hasDecorated = decorated.isNotEmpty()
        }
    }

    private fun painter(modifier: Any): HostComposeChromePainter? {
        if (!hasDecorated) return null
        return synchronized(decorated) {
            decorated[System.identityHashCode(modifier)]?.firstOrNull { it.modifier.get() === modifier }?.painter?.get()
        }
    }

    private val scopes = HostChromeCompositionScope<Invocation>()
    private data class BackdropInvocation(
        val painter: HostComposeChromePainter,
        val gate: HostChromeBackdropGate = HostChromeBackdropGate(),
        val bottomRow: HostChromeRowSelection? = null
    ) {
        val decorative: Boolean get() = gate.decorative && bottomRow?.selected != true
    }
    private val backdrops = HostChromeCompositionScope<BackdropInvocation>()
    private val painters = WeakHashMap<View, MutableMap<String, WeakReference<HostComposeChromePainter>>>()
    private val registeredBackdropLeaves = WeakHashMap<Any, MutableSet<String>>()

    fun install(environment: HookEnvironment, family: String, points: Map<String, HookPoint>,
        glass: Boolean, touchGlow: Boolean, appearance: HostChromeAppearance,
        bottom: HostBottomBarFxConfig? = null, onObserved: () -> Unit, onApplied: () -> Unit, onError: (Throwable) -> Unit,
        semanticsPoint: HomeChromeSemanticsPoint? = null): Boolean {
        val loader = environment.classLoader ?: return false
        val resolved = HomeChromeComposeLocator.resolve(loader, points)
        val point = resolved[family] ?: return false
        val method = HomeChromeComposeLocator.method(loader, point) ?: return false
        val topBackdrop = if (family == "top") resolved["top_backdrop"]?.let {
            HomeChromeComposeLocator.method(loader, it)
        } else null
        val foreground = topBackdrop?.let { HomeChromeComposeLocator.backdropForeground(loader, it) }
        val content = if (family == "bottom") {
            val candidate = resolved["bottom_content"] ?: return false
            HomeChromeComposeLocator.method(loader, candidate) ?: return false
        } else null
        val composerIndex = method.parameterTypes.indexOfFirst { it.name == "androidx.compose.runtime.Composer" }
        if (composerIndex < 0) return false
        val viewAccess = CommentComposeViewAccess.resolve(loader) ?: return false
        val api = HostComposeChromeApi.resolve(loader, onError) ?: return false
        val backdropReady = family != "top" || !glass || topBackdrop != null && foreground != null &&
            api.backdropLeaves.count { it.modifierIndex == 0 } == 2 && api.backdropImagesReady
        if (family == "top" && (topBackdrop == null || !backdropReady)) return false
        if (content != null && api.rowPolicy == null) return false
        // Partial registration must never hide native paint before the replacement is available.
        val armed = if (family == "top") HostChromeBackdropGate.installation(
            requireNotNull(topBackdrop).declaringClass, topBackdrop.name, topBackdrop.parameterTypes.map { it.name }
        ) else AtomicBoolean(true)
        return runCatching {
            // 阶段 1（Composition）：在 Updater.set-impl 处趁 Composable 作用域栈与 RecomposeScope 活跃时装饰 Modifier；
            // LayoutNode.setModifier 延后至 applyChanges 才执行，彼时 scopes 早已弹出，不能在那里判作用域。
            environment.registrar.exact("host_chrome.compose.modifier", api.updater.declaringClass,
                api.updater.name, *api.updater.parameterTypes) {
                before {
                    // Do not inspect or copy arguments on unrelated Compose updates.
                    if (scopes.current() == null) return@before
                    if (argOrNull(2) !== api.setter || !api.modifier.isInstance(argOrNull(1))) return@before
                    val current = scopes.current() ?: return@before
                    val invocation = if (current.layer == HostChromeLayer.BOTTOM_ROW && current.row?.selected != true) {
                        // Older content may execute synchronously inside its outer container.
                        // Background children never acquire the foreground surface scope.
                        scopes.claimWhere { it.layer == HostChromeLayer.BOTTOM_OUTER }
                    } else if (current.layer == HostChromeLayer.SURFACE) scopes.claimTogether {
                        it.layer == HostChromeLayer.SURFACE && it.painter === current.painter
                    } else scopes.claim()
                    invocation ?: return@before
                    val original = argOrNull(1) ?: return@before
                    runCatching { invocation.painter.modifier(original, invocation.layer) }
                        .onSuccess { args[1] = it }.onFailure(invocation.painter::failure)
                }
            }
            // 阶段 2（applyChanges）：在具体 LayoutNode.setModifier 落位后按对象身份回查已装饰 Modifier 完成记账，
            // 供失败降级时原地恢复，不依赖已弹出的 Composition 作用域栈，也不再 Hook 被 R8 合并的 setter lambda。
            environment.registrar.exact("host_chrome.compose.native_modifier", api.applyModifier.declaringClass,
                api.applyModifier.name, *api.applyModifier.parameterTypes) {
                after {
                    if (hasThrowable || !hasDecorated) return@after
                    val modifier = argOrNull(0) ?: return@after
                    val painter = painter(modifier) ?: return@after
                    instance?.let { painter.nativeApplied(it, modifier) }
                }
            }
            val touchReady = !touchGlow || runCatching { installTouch(environment) }.onFailure(onError).getOrDefault(false)
            fun painter(view: View): HostComposeChromePainter = synchronized(painters) {
                val familyMap = painters.getOrPut(view) { linkedMapOf() }
                familyMap[family]?.get()
                    ?: HostComposeChromePainter(view, glass, touchGlow, appearance, bottom, api, onApplied, onError).also {
                        familyMap[family] = WeakReference(it)
                    }
            }
            if (glass && topBackdrop != null && foreground != null && backdropReady) {
                val key = "host_chrome.compose.scope.top_backdrop"
                val index = topBackdrop.parameterTypes.indexOfFirst { it.name == "androidx.compose.runtime.Composer" }
                environment.registrar.exact(key, topBackdrop.declaringClass, topBackdrop.name, *topBackdrop.parameterTypes) {
                    before {
                        if (!armed.get()) return@before
                        runCatching {
                            val composer = argOrNull(index) ?: return@runCatching
                            val view = viewAccess.read(composer) ?: return@runCatching
                            val current = painter(view)
                            current.requestBackdropRefresh()
                            onObserved()
                            val entry = HostChromeCompositionScope.Entry(BackdropInvocation(current))
                            setObjectExtra(key, entry)
                            backdrops.push(entry)
                        }.onFailure(onError)
                    }
                    after {
                        @Suppress("UNCHECKED_CAST")
                        val entry = getObjectExtra(key) as? HostChromeCompositionScope.Entry<BackdropInvocation> ?: return@after
                        backdrops.exit(entry); setObjectExtra(key, null)
                    }
                }
                // The tab body also protects independently restarted/deferred foreground content.
                (foreground + method).forEach { native ->
                    val foregroundKey = "host_chrome.compose.foreground.${native.name}"
                    // Only the certified right-actions ABI admits pure Box/Spacer backplates.
                    // Tabs and their indicators remain protected regardless of locator order.
                    val actionBackplates = HomeChromeComposeLocator.accepts("top_right_actions",
                        native.declaringClass.name, native.parameterTypes.map { it.name })
                    environment.registrar.exact(foregroundKey, native.declaringClass, native.name, *native.parameterTypes) {
                        before {
                            val active = backdrops.current() ?: return@before
                            setObjectExtra(foregroundKey, active.gate to active.gate.enterForeground(actionBackplates))
                        }
                        after {
                            @Suppress("UNCHECKED_CAST")
                            val lease = getObjectExtra(foregroundKey) as? Pair<HostChromeBackdropGate, Any> ?: return@after
                            lease.first.exitForeground(lease.second); setObjectExtra(foregroundKey, null)
                        }
                    }
                }
                installBackdropLeaves(environment, api)
            }
            if (content != null) {
                val rowPolicy = api.rowPolicy ?: return@runCatching false
                if (glass && api.backdropLeaves.isNotEmpty()) {
                    installBackdropLeaves(environment, api)
                }
                environment.registrar.exact("host_chrome.compose.row", rowPolicy.declaringClass,
                    rowPolicy.name, *rowPolicy.parameterTypes) {
                    before {
                        val invocation = scopes.current() ?: return@before
                        if (invocation.layer != HostChromeLayer.BOTTOM_ROW) return@before
                        invocation.row?.select(rowPolicy.name) { Throwable().stackTrace }
                    }
                }
                val contentKey = "host_chrome.compose.scope.bottom_content"
                val index = HomeChromeComposeLocator.contentComposerIndex(content)
                val contentListIndex = content.parameterTypes.indexOfFirst { it == List::class.java }
                environment.registrar.exact(contentKey, content.declaringClass, content.name, *content.parameterTypes) {
                    before {
                        runCatching {
                            if (!HomeChromeComposeLocator.contentAccepts(content, instance)) return@runCatching
                            val composer = argOrNull(index) ?: return@runCatching
                            val view = viewAccess.read(composer) ?: return@runCatching
                            val painter = painter(view)
                            painter.requestBackdropRefresh()
                            if (java.lang.reflect.Modifier.isStatic(content.modifiers) && contentListIndex >= 0) {
                                painter.updateTabs((argOrNull(contentListIndex) as? List<*>)?.size ?: 1)
                            }
                            onObserved()
                            val row = HostChromeRowSelection(content.declaringClass.name, content.name)
                            val entry = HostChromeCompositionScope.Entry(Invocation(painter, HostChromeLayer.BOTTOM_ROW, row))
                            val backdropEntry = if (glass && api.backdropLeaves.isNotEmpty()) {
                                HostChromeCompositionScope.Entry(BackdropInvocation(painter, bottomRow = row))
                            } else null
                            setObjectExtra(contentKey, entry to backdropEntry)
                            scopes.push(entry)
                            if (backdropEntry != null) {
                                try {
                                    backdrops.push(backdropEntry)
                                } catch (failure: Throwable) {
                                    scopes.exit(entry)
                                    setObjectExtra(contentKey, null)
                                    throw failure
                                }
                            }
                        }.onFailure(onError)
                    }
                    after {
                        @Suppress("UNCHECKED_CAST")
                        val pair = getObjectExtra(contentKey) as? Pair<HostChromeCompositionScope.Entry<Invocation>, HostChromeCompositionScope.Entry<BackdropInvocation>?> ?: return@after
                        pair.second?.let(backdrops::exit)
                        scopes.exit(pair.first); setObjectExtra(contentKey, null)
                    }
                }
            }
            // A tab Surface excludes the right actions and is below native decorative siblings.
            // The verified outer row owns all three, including independent restarts of that row.
            val boundaries = if (family == "top") listOfNotNull(topBackdrop?.let { "top_root" to it })
                else listOf(family to method)
            boundaries.forEach { (boundary, native) ->
                val key = "host_chrome.compose.scope.$boundary"
                val index = native.parameterTypes.indexOfFirst { it.name == "androidx.compose.runtime.Composer" }
                val listIndex = native.parameterTypes.indexOfFirst { it == List::class.java }
                environment.registrar.exact(key, native.declaringClass, native.name, *native.parameterTypes) {
                    before {
                        if (!armed.get()) return@before
                        val composer = argOrNull(index) ?: return@before
                        runCatching {
                            val view = viewAccess.read(composer) ?: return@runCatching
                            val painter = painter(view)
                            painter.requestBackdropRefresh()
                            if (family == "bottom" && listIndex >= 0) {
                                painter.updateTabs((argOrNull(listIndex) as? List<*>)?.size ?: 1)
                            }
                            onObserved()
                            val layer = if (family == "bottom") HostChromeLayer.BOTTOM_OUTER else HostChromeLayer.SURFACE
                            val entry = HostChromeCompositionScope.Entry(Invocation(painter, layer))
                            setObjectExtra(key, entry)
                            // Last operation: after always releases even if the native method throws.
                            scopes.push(entry)
                        }.onFailure(onError)
                    }
                    after {
                        @Suppress("UNCHECKED_CAST")
                        val entry = getObjectExtra(key) as? HostChromeCompositionScope.Entry<Invocation> ?: return@after
                        scopes.exit(entry)
                        setObjectExtra(key, null)
                    }
                }
            }
            val labelsReady = bottom?.iconOnly != true || HostComposeBottomLabels.install(environment, points, onError, semanticsPoint)
            (touchReady && labelsReady && backdropReady && (family != "top" || topBackdrop != null))
                // Optional touch feedback can be unavailable while the whole paint chain is ready.
                .also { if (family == "top") armed.set(true) }
        }.onFailure(onError).getOrDefault(false)
    }

    private fun installBackdropLeaves(environment: HookEnvironment, api: HostComposeChromeApi) {
        val registrarKey: Any = environment.registrar
        api.backdropLeaves.forEach { leaf ->
            val native = leaf.method
            val leafKey = "host_chrome.compose.backdrop.${native.name}"
            val installed = synchronized(registeredBackdropLeaves) {
                registeredBackdropLeaves[registrarKey]?.contains(leafKey) == true
            }
            if (installed) return@forEach
            environment.registrar.exact(leafKey, native.declaringClass,
                native.name, *native.parameterTypes) {
                before {
                    val current = backdrops.current() ?: return@before
                    val original = argOrNull(leaf.modifierIndex)?.takeIf(api.modifier::isInstance)
                    if (current.bottomRow != null) {
                        // 底栏前景 Row 及全部 tab 项在 rowMeasurePolicy 选通之后发射，此处仅覆盖前景之前的纯装饰底板与装扮底图。
                        if (!current.decorative) return@before
                        original ?: return@before
                        runCatching {
                            if (leaf.modifierIndex == 1 && current.painter.omitBackdropImage) {
                                result = null
                            } else {
                                if (leaf.modifierIndex == 1) {
                                    setObjectExtra(leafKey, current.gate to current.gate.enterForeground())
                                }
                                args[leaf.modifierIndex] = current.painter.modifier(original, HostChromeLayer.TOP_BACKDROP)
                            }
                        }.onFailure(current.painter::failure)
                        return@before
                    }
                    if (leaf.modifierIndex == 1 && !current.gate.decorativeImage) {
                        val backgroundImage = current.gate.decorative && original != null &&
                            runCatching { api.fillsBackdrop(original) }.onFailure(current.painter::failure).getOrDefault(false)
                        if (!backgroundImage) {
                            // Native action icons can use BiliImage with nested Box placeholders.
                            // Protect the complete image invocation, including those descendants.
                            setObjectExtra(leafKey, current.gate to current.gate.enterForeground())
                            return@before
                        }
                    }
                    if (!current.gate.decorative) return@before
                    original ?: return@before
                    runCatching {
                        // The verified foreground invocations suspend this scope, including
                        // nested indicators, menus and their asynchronous image placeholders.
                        if (leaf.modifierIndex == 1 && current.painter.omitBackdropImage) {
                            // Like native label removal, omit the whole decorative composable.
                            // A cached image cannot bypass this boundary via unchanged-argument flags.
                            result = null
                        } else {
                            args[leaf.modifierIndex] = current.painter.modifier(original, HostChromeLayer.TOP_BACKDROP)
                        }
                    }.onFailure(current.painter::failure)
                }
                after {
                    @Suppress("UNCHECKED_CAST")
                    val lease = getObjectExtra(leafKey) as? Pair<HostChromeBackdropGate, Any> ?: return@after
                    lease.first.exitForeground(lease.second); setObjectExtra(leafKey, null)
                }
            }
            synchronized(registeredBackdropLeaves) {
                registeredBackdropLeaves.getOrPut(registrarKey) { hashSetOf() }.add(leafKey)
            }
        }
    }

    private fun installTouch(environment: HookEnvironment): Boolean {
        val owner = environment.classLoader?.let { Lookup.classOrNull(it, "androidx.compose.ui.platform.AndroidComposeView") } ?: return false
        val dispatch = Lookup.methodOrNull(owner, "dispatchTouchEvent", MotionEvent::class.java) ?: return false
        environment.registrar.exact("host_chrome.compose.touch", dispatch.declaringClass, dispatch.name, *dispatch.parameterTypes) {
            before {
                val view = instance as? View ?: return@before
                val snapshot = synchronized(painters) {
                    painters[view]?.values?.mapNotNull { it.get() }
                } ?: return@before
                val event = argOrNull(0) as? MotionEvent ?: return@before
                snapshot.forEach { it.touch(view, event) }
            }
        }
        return true
    }
}
