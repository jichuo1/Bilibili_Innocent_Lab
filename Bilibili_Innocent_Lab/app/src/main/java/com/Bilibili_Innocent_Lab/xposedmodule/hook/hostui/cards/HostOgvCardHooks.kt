// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.cards

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import com.Bilibili_Innocent_Lab.xposedmodule.settings.appearance.HostCardMaterial
import android.view.View
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.CommentComposeViewAccess
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.reportRuntimeEvidence
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureRuntimeStage
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.chrome.matchesComposeName
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostViewResourceNames
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** 追番/影视共用的单卡入口；只替换内容卡片的 Modifier。 */
internal object HostOgvCardHooks {
    private val playerNames = setOf("video_container", "video_area", "control_container", "story_fragment_root")
    fun install(environment: HookEnvironment, host: HostVideoCardHostAccess, radiusDp: Int, material: HostCardMaterial = HostCardMaterial.ORIGINAL,
        cachedPoints: Map<String, HookPoint> = emptyMap(),
        onApplied: () -> Unit): HostCardHookCoverage = install(
        environment = environment,
        host = host,
        radiusDp = radiusDp,
        material = material,
        cachedPoints = cachedPoints,
        skipFamilies = emptySet(),
        onFamilyInstalled = null,
        onApplied = onApplied
    )

    fun install(environment: HookEnvironment, host: HostVideoCardHostAccess, radiusDp: Int, material: HostCardMaterial,
        cachedPoints: Map<String, HookPoint>,
        skipFamilies: Set<String>,
        onFamilyInstalled: ((String) -> Unit)?,
        onApplied: () -> Unit): HostCardHookCoverage = runCatching {
        val loader = environment.classLoader ?: return@runCatching HostCardHookCoverage.NONE
        val resolution = HostOgvCardAdapter.resolve(loader, cachedPoints)
        val missing = resolution.families.filter { it.applicable }.associate { it.id to it.reason }
        fun unavailable() = HostCardHookCoverage(0, resolution.expected, 0, missing)
        val access = CommentComposeViewAccess.resolve(loader) ?: return@runCatching unavailable()
        val failed = AtomicBoolean(false)
        val api = Api.resolve(loader, material, onApplied) {
            if (failed.compareAndSet(false, true)) environment.logError("host_video_cards_ogv_draw_error", "[BIL] 追番/影视卡片表面绘制失败: $it")
        } ?: return@runCatching unavailable()
        val registry = CardSurfaceRegistry(api, radiusDp)
        fun register(point: HostOgvCardAdapter.Point) {
            val method = point.method
            val modifierIndex = point.modifierIndex
            val composerIndex = point.composerIndex
            environment.registrar.exact("host_video_cards.ogv.${method.declaringClass.name}.${method.name}",
                method.declaringClass, method.name, *method.parameterTypes) {
                before {
                    if (!point.accepts(instance, ::argOrNull)) return@before
                    val composer = argOrNull(composerIndex) ?: return@before
                    val view = access.read(composer) ?: return@before
                    if (!isCardContent(view)) return@before
                    val supplied = argOrNull(modifierIndex) ?: api.empty
                    val night = host.isNight(view.context)
                    val cardIdentity = point.cardIdentity(instance, args)
                    val modifier = registry.acquire(view, method, cardIdentity, composer, supplied, night)
                    point.rewrite(args, modifier,
                        if (radiusDp == HostVideoCardStyleSpec.DEFAULT_RADIUS) 12f else radiusDp.toFloat())
                }
                after {
                    if (hasThrowable) return@after
                    val composer = argOrNull(composerIndex) ?: return@after
                    val view = access.read(composer) ?: return@after
                    if (isCardContent(view) && registry.isDecorated(argOrNull(modifierIndex))) {
                        environment.reportRuntimeEvidence("host_video_cards", FeatureRuntimeStage.OBSERVED)
                    }
                }
            }
        }
        var count = 0
        var ready = 0
        val states = linkedMapOf<String, String>()
        resolution.families.filter { it.applicable }.forEach { family ->
            if (family.id in skipFamilies) {
                ready++; states[family.id] = "installed"
            } else if (family.points.isEmpty()) {
                states[family.id] = family.reason
            } else {
                var installed = 0
                family.points.forEach { point ->
                    runCatching { register(point) }.onSuccess { count++; installed++ }.onFailure {
                        environment.logError("host_video_cards_ogv_${family.id}_register", "[BIL] OGV卡片入口注册失败: $it")
                    }
                }
                if (installed == family.points.size) {
                    ready++; states[family.id] = "installed"
                    onFamilyInstalled?.invoke(family.id)
                }
                else states[family.id] = "registration-failed"
            }
        }
        environment.logInfo("host_video_cards_ogv_installed", "[BIL] OGV卡片家族=$ready/${resolution.expected}: $states")
        HostCardHookCoverage(count, resolution.expected, ready, states)
    }.getOrElse {
        environment.logError("host_video_cards_ogv_error", "[BIL] 追番/影视卡片接入失败: $it")
        val expected = environment.classLoader?.let { HostOgvCardAdapter.resolve(it, cachedPoints).expected } ?: 0
        HostCardHookCoverage(0, expected, 0, mapOf("ogv" to "initialization-failed"))
    }

    private fun isCardContent(view: View): Boolean {
        var node: View? = view
        while (node != null) {
            val current = node
            val name = HostViewResourceNames.name(current)
            if (name in playerNames ||
                current.javaClass.name == "tv.danmaku.biliplayerimpl.controlcontainer.ControlContainer") return false
            node = current.parent as? View
        }
        // Hook 点本身已验证单张追番/影视卡片语义，详情/专题和独立页面也要复用材质。
        return true
    }

    private class CardSurfaceRegistry(private val api: Api, private val radiusDp: Int) {
        private data class StyledRecord(val night: Boolean, val original: WeakReference<Any>)
        private data class CardSlot(
            val method: Method,
            val keyHash: Int,
            val original: WeakReference<Any>,
            val night: Boolean,
            val modifier: WeakReference<Any>,
            val painter: WeakReference<Api.Painter>,
            val lease: PaintLease
        )

        private class PaintLease(
            modifier: Any,
            queue: ReferenceQueue<Any>,
            val view: WeakReference<View>,
            val painter: Api.Painter
        ) : WeakReference<Any>(modifier, queue)

        private val lock = Any()
        private val styled = WeakHashMap<Any, StyledRecord>()
        private val caches = WeakHashMap<View, WeakHashMap<Any, MutableList<CardSlot>>>()
        private val attachedViews = WeakHashMap<View, View.OnAttachStateChangeListener>()
        private val modifierQueue = ReferenceQueue<Any>()
        private val activeLeases = HashSet<PaintLease>()

        fun acquire(
            view: View,
            method: Method,
            cardIdentity: Any?,
            composer: Any,
            supplied: Any,
            night: Boolean
        ): Any = synchronized(lock) {
            drainRetiredLocked()
            ensureAttachCleanupLocked(view)
            val previous = styled[supplied]
            if (previous != null && previous.night == night) return@synchronized supplied
            val original = previous?.original?.get() ?: supplied
            val keyHash = api.readCompositeKeyHash(composer)
            if (cardIdentity != null) {
                val byCard = caches.getOrPut(view) { WeakHashMap() }
                val slots = byCard.getOrPut(cardIdentity) { ArrayList() }
                var reusable: Any? = null
                val iterator = slots.iterator()
                while (iterator.hasNext()) {
                    val slot = iterator.next()
                    val aliveModifier = slot.modifier.get()
                    val alivePainter = slot.painter.get()
                    if (aliveModifier == null || alivePainter == null) {
                        iterator.remove()
                        releaseLeaseLocked(slot.lease)
                        continue
                    }
                    if (slot.method === method && slot.keyHash == keyHash) {
                        if (slot.night == night && slot.original.get() === original) {
                            reusable = aliveModifier
                        } else {
                            iterator.remove()
                            releaseLeaseLocked(slot.lease)
                        }
                    }
                }
                reusable?.let { return@synchronized it }
                val created = api.decorate(original, view, radiusDp, night)
                val lease = registerLeaseLocked(view, created)
                slots.add(
                    CardSlot(
                        method = method,
                        keyHash = keyHash,
                        original = WeakReference(original),
                        night = night,
                        modifier = WeakReference(created.modifier),
                        painter = WeakReference(created.painter),
                        lease = lease
                    )
                )
                return@synchronized created.modifier
            }
            val created = api.decorate(original, view, radiusDp, night)
            registerLeaseLocked(view, created)
            created.modifier
        }

        fun isDecorated(modifier: Any?): Boolean = modifier != null && synchronized(lock) { styled[modifier] != null }

        fun releaseView(view: View) {
            synchronized(lock) {
                drainRetiredLocked()
                caches.remove(view)?.values?.forEach { slots ->
                    slots.forEach { releaseLeaseLocked(it.lease) }
                    slots.clear()
                }
                val iterator = activeLeases.iterator()
                while (iterator.hasNext()) {
                    val lease = iterator.next()
                    val owner = lease.view.get()
                    if (owner === view || owner == null) {
                        iterator.remove()
                        lease.painter.close()
                    }
                }
            }
        }

        private fun registerLeaseLocked(view: View, created: Api.Decorated): PaintLease {
            val lease = PaintLease(created.modifier, modifierQueue, WeakReference(view), created.painter)
            activeLeases.add(lease)
            styled[created.modifier] = StyledRecord(created.night, WeakReference(created.original))
            return lease
        }

        private fun releaseLeaseLocked(lease: PaintLease) {
            activeLeases.remove(lease)
            lease.painter.close()
        }

        private fun drainRetiredLocked() {
            while (true) {
                val retired = modifierQueue.poll() as? PaintLease ?: break
                activeLeases.remove(retired)
                retired.painter.close()
            }
        }

        private fun ensureAttachCleanupLocked(view: View) {
            if (attachedViews[view] != null) return
            val listener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) = HostThreadGuard.run("host.ogv.card.detach") {
                    releaseView(v)
                }
            }
            attachedViews[view] = listener
            view.addOnAttachStateChangeListener(listener)
        }
    }

    /** 全部使用宿主 ABI，不能把模块的 Compose Modifier 强转到宿主 ClassLoader。 */
    private class Api(
        val empty: Any, private val shape: Method, private val shadow: Method,
        private val clip: Method, private val behind: Method, private val padding: Method,
        private val function: Class<*>, private val unit: Any, private val size: Method,
        private val context: Method, private val canvas: Method, private val nativeCanvas: Method,
        private val onError: (Throwable) -> Unit, private val onApplied: () -> Unit,
        private val material: HostCardMaterial, private val position: HostComposeCardPositionAccess?,
        private val compositeKeyHash: Method?
    ) {
        data class Decorated(val modifier: Any, val painter: Painter, val original: Any, val night: Boolean)

        fun readCompositeKeyHash(composer: Any): Int =
            compositeKeyHash?.let { runCatching { it.invoke(composer) as? Int }.getOrNull() } ?: 0

        fun decorate(original: Any, view: View, radiusDp: Int, night: Boolean): Decorated {
            val radius = (if (radiusDp == HostVideoCardStyleSpec.DEFAULT_RADIUS) 16 else radiusDp).toFloat()
            val outline = shape.invoke(null, radius)!!
            var modifier = shadow.invoke(null, original, 2f, outline, false, 0x1670707000000000L, 0x1670707000000000L)!!
            modifier = clip.invoke(null, modifier, outline)!!
            val painter = Painter(view, radius, night)
            if (material.usesSharedField) modifier = requireNotNull(position).attach(modifier, painter::position)
            val draw = Proxy.newProxyInstance(function.classLoader, arrayOf(function)) { proxy, method, arguments ->
                when (method.name) {
                    "invoke" -> {
                        HostThreadGuard.run("host.ogv.card.draw") {
                            runCatching { arguments?.firstOrNull()?.let { painter.draw(it) } }.onFailure(onError)
                        }
                        unit
                    }
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === arguments?.firstOrNull()
                    "toString" -> "HostOgvCardSurface"
                    else -> null
                }
            }
            modifier = behind.invoke(null, modifier, draw)!!
            // 海报和标题在同一表面内，给文字保留横向留白，避免背景纹理干扰可读性。
            val wrapped = padding.invoke(null, modifier, 8f, 8f, 8f, 10f)!!
            return Decorated(wrapped, painter, original, night)
        }

        inner class Painter(view: View, private val radius: Float, private val night: Boolean) {
            private val view = WeakReference(view)
            private var surface: Drawable? = null
            private var surfaceColor: Int? = null
            private var materialPaint: HostCardMaterialScope.CardPaint? = null
            private var scope: WeakReference<HostCardMaterialScope>? = null
            private var x = 0f
            private var y = 0f
            private var positioned = false
            private val signal = this@Api.position?.signal()
            fun position(x: Float, y: Float) {
                if (positioned && this.x == x && this.y == y) return
                this.x = x; this.y = y; positioned = true
                signal?.invalidate()
            }
            fun close() {
                materialPaint?.close()
                materialPaint = null
                scope = null
                surface = null
                surfaceColor = null
            }
            fun draw(scope: Any) {
                val owner = view.get() ?: return
                signal?.read()
                val packed = size.invoke(scope) as Long
                val width = Float.fromBits((packed ushr 32).toInt()).toInt()
                val height = Float.fromBits(packed.toInt()).toInt()
                if (width <= 0 || height <= 0) return
                if (material.usesSharedField && positioned) {
                    val shared = HostCardMaterialRegistry.scope(owner, night, material) ?: return
                    if (shared.closed) {
                        materialPaint?.close()
                        materialPaint = null
                        this.scope = null
                        return
                    }
                    if (this.scope?.get() !== shared || materialPaint == null || materialPaint?.isClosed == true) {
                        materialPaint?.close()
                        materialPaint = shared.composePaint(owner, radius * owner.resources.displayMetrics.density)
                        this.scope = WeakReference(shared)
                    }
                    val paint = requireNotNull(materialPaint)
                    paint.position(x, y); paint.setBounds(0, 0, width, height)
                    val target = nativeCanvas.invoke(null, canvas.invoke(context.invoke(scope))) as Canvas
                    paint.draw(target); onApplied(); return
                }
                val color = HostVideoCardSurface.color(night, owner.context)
                if (surfaceColor != color) { surface = null; surfaceColor = color }
                val drawable = surface ?: HostVideoCardSurface.create(owner,
                    radius * owner.resources.displayMetrics.density, night)?.also { surface = it } ?: return
                val target = nativeCanvas.invoke(null, canvas.invoke(context.invoke(scope))) as Canvas
                drawable.setBounds(0, 0, width, height)
                drawable.draw(target)
                onApplied()
            }
        }

        companion object {
            fun resolve(loader: ClassLoader, material: HostCardMaterial, onApplied: () -> Unit, onError: (Throwable) -> Unit): Api? = runCatching {
                fun type(name: String) = requireNotNull(KavaMemberLookup.classOrNull(loader, name))
                fun method(ownerName: String, base: String, result: Class<*>, vararg params: Class<*>) =
                    KavaMemberLookup.declaredMethods(type(ownerName)) {
                        matchesComposeName(it.name, base) && it.returnType == result && it.parameterTypes.contentEquals(params)
                    }.single()
                val modifier = type("androidx.compose.ui.Modifier")
                val shape = type("androidx.compose.ui.graphics.Shape")
                val rounded = KavaMemberLookup.classOrNull(loader, "androidx.compose.foundation.shape.RoundedCornerShape")
                val canvas = type("androidx.compose.ui.graphics.Canvas")
                val drawScope = type("androidx.compose.ui.graphics.drawscope.DrawScope")
                val drawContext = type("androidx.compose.ui.graphics.drawscope.DrawContext")
                val f1 = type("kotlin.jvm.functions.Function1")
                val float = Float::class.javaPrimitiveType!!
                val long = Long::class.javaPrimitiveType!!
                val bool = Boolean::class.javaPrimitiveType!!
                val empty = requireNotNull(requireNotNull(KavaMemberLookup.fieldOrNull(modifier, "Companion")).get(null))
                val roundedShapeFactory = KavaMemberLookup.declaredMethods(
                    type("androidx.compose.foundation.shape.RoundedCornerShapeKt")
                ) {
                    matchesComposeName(it.name, "RoundedCornerShape") &&
                        (it.returnType == rounded || it.returnType == shape) &&
                        it.parameterTypes.contentEquals(arrayOf(float))
                }.single()
                val composerType = KavaMemberLookup.classOrNull(loader, "androidx.compose.runtime.Composer")
                val compositeKeyHash = composerType?.let {
                    KavaMemberLookup.methodOrNull(it, "getCurrentCompositeKeyHash")
                        ?: KavaMemberLookup.methodOrNull(it, "getCompoundKeyHash")
                }
                Api(empty,
                    roundedShapeFactory,
                    method("androidx.compose.ui.draw.ShadowKt", "shadow", modifier, modifier, float, shape, bool, long, long),
                    method("androidx.compose.ui.draw.ClipKt", "clip", modifier, modifier, shape),
                    method("androidx.compose.ui.draw.DrawModifierKt", "drawBehind", modifier, modifier, f1),
                    method("androidx.compose.foundation.layout.PaddingKt", "padding", modifier, modifier, float, float, float, float),
                    f1, requireNotNull(requireNotNull(KavaMemberLookup.fieldOrNull(type("kotlin.Unit"), "INSTANCE")).get(null)),
                    method("androidx.compose.ui.graphics.drawscope.DrawScope", "getSize", long),
                    method("androidx.compose.ui.graphics.drawscope.DrawScope", "getDrawContext", drawContext),
                    method("androidx.compose.ui.graphics.drawscope.DrawContext", "getCanvas", canvas),
                    method("androidx.compose.ui.graphics.AndroidCanvas_androidKt", "getNativeCanvas", Canvas::class.java, canvas),
                    onError, onApplied,
                    material, if (material.usesSharedField) requireNotNull(HostComposeCardPositionAccess.resolve(loader)) else null,
                    compositeKeyHash)
            }.onFailure(onError).getOrNull()
        }
    }
}
