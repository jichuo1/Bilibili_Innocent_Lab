// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.graphics.Bitmap
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.BrandSplashKntrAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import java.lang.ref.WeakReference
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Replace only the brand page's first painter; logos and every other resource consumer stay native. */
internal class BrandSplashKntrRenderer(
    private val runtime: BrandSplashSelectionRuntime,
    private val environment: HookEnvironment,
    private val cachedDrawClass: String? = null,
    private val cachedExitClass: String? = null,
    private val cachedPageMethod: VersionAdapter.HookPoint? = null
) {
    private class PaintFrame(val photo: BrandSplashImageCache.Photo?, var mainConsumed: Boolean = false)
    private class CachedPage(val photo: BrandSplashImageCache.Photo, val model: Any)
    private class ModelBinding(val model: WeakReference<Any>, val photo: WeakReference<BrandSplashImageCache.Photo>)
    private val paints = BrandSplashScopes<PaintFrame>()
    private val bindings = WeakHashMap<Any, CachedPage>()
    private val modelBindings = ArrayList<ModelBinding>()
    private val loader = requireNotNull(environment.classLoader)
    private val active = AtomicBoolean(false)
    private val stateLock = Any()
    private var painterBitmap: Bitmap? = null
    private var painter: Any? = null
    private val painterFactories = HashMap<Class<*>, Constructor<*>>()
    private val nativeDrawPhotos = WeakHashMap<Any, WeakReference<BrandSplashImageCache.Photo>>()
    private var wrappedBitmap: Bitmap? = null
    private var wrappedImage: Any? = null

    fun install(): Boolean {
        val composer = KavaMemberLookup.classOrNull(loader, "androidx.compose.runtime.Composer") ?: return false
        val modifier = KavaMemberLookup.classOrNull(loader, "androidx.compose.ui.Modifier") ?: return false
        val function0 = KavaMemberLookup.classOrNull(loader, "kotlin.jvm.functions.Function0") ?: return false
        val scopeGetter = KavaMemberLookup.methodOrNull(composer, "getRecomposeScope") ?: return false
        val invalidate = KavaMemberLookup.inheritedMethodOrNull(scopeGetter.returnType, "invalidate")
            ?.takeIf { it.returnType == Void.TYPE } ?: return false
        val page = BrandSplashKntrAdapter.resolvePage(loader, cachedPageMethod)
            ?: BrandSplashKntrAdapter.directPage(loader)
            ?: return false
        val abi = requireNotNull(brandSplashPageAbi(page.parameterTypes.map { it.name }))
        val composerIndex = abi.composerIndex
        val flagsIndex = abi.flagsIndex
        val constructor = brandSplashKntrModelConstructor(page.parameterTypes[0]) ?: return false
        val exitPoint = BrandSplashKntrAccess.exit(loader, cachedExitClass) ?: return false
        val exitOwner = exitPoint.owner
        val exitMethod = exitPoint.resume
        // 9.19+ 的紧凑版开屏将 draw lambda 扁平到根包，优先验证缓存或紧凑 draw 类；未命中时再扫描 legacy。
        val legacyOwners = lazy(LazyThreadSafetyMode.NONE) {
            (('a'..'z').map { PACKAGE + it } + PACKAGE + "BrandSplashPageKt")
                .mapNotNull { KavaMemberLookup.classOrNull(loader, it) }
        }
        fun matchesDrawOwner(owner: Class<*>): Boolean =
            KavaMemberLookup.declaredFields(owner).count { it.type == page.parameterTypes[0] } == 1 &&
                KavaMemberLookup.declaredMethods(owner).count { it.name == "invoke" && it.parameterCount == 3 } == 1
        val cachedDrawOwner = cachedDrawClass?.let { KavaMemberLookup.classOrNull(loader, it) }
            ?.takeIf(::matchesDrawOwner)
        val draw = cachedDrawOwner ?: run {
            val fallbackOwners = if (page.parameterTypes[3] == function0) {
                listOfNotNull(KavaMemberLookup.classOrNull(loader, COMPACT_DRAW))
            } else {
                legacyOwners.value
            }
            fallbackOwners.distinct().singleOrNull(::matchesDrawOwner)
        } ?: return false
        val invokeDraw = KavaMemberLookup.declaredMethods(draw).single { it.name == "invoke" && it.parameterCount == 3 }
        val drawModel = KavaMemberLookup.declaredFields(draw, makeAccessible = true).single { it.type == page.parameterTypes[0] }
        val resourceClass = KavaMemberLookup.classOrNull(loader, "org.jetbrains.compose.resources.DrawableResource") ?: return false
        val resources = KavaMemberLookup.classOrNull(loader, "org.jetbrains.compose.resources.ImageResourcesKt") ?: return false
        val resource = KavaMemberLookup.methodOrNull(resources, "painterResource", resourceClass, composer,
            Int::class.javaPrimitiveType!!) ?: return false
        val nativeImages = KavaMemberLookup.classOrNull(loader, "androidx.compose.ui.graphics.AndroidImageBitmap_androidKt") ?: return false
        val wrapImage = KavaMemberLookup.methodOrNull(nativeImages, "asImageBitmap", classOf<Bitmap>()) ?: return false
        val imageBitmap = wrapImage.returnType
        val bitmapFields = KavaMemberLookup.declaredFields(draw, makeAccessible = true).filter { it.type == imageBitmap }
        if (bitmapFields.size > 1) return false
        val bitmapField = bitmapFields.singleOrNull()
        val bitmapConstructor = if (bitmapField != null) KavaMemberLookup.declaredConstructors(draw, true).singleOrNull {
            brandSplashDrawConstructorAbi(it.parameterTypes.map(Class<*>::getName),
                imageBitmap.name, page.parameterTypes[0].name, resourceClass.name)
        } ?: return false else null
        if (bitmapConstructor != null) {
            // This page owns the constructor; pass a bitmap without changing its immutable
            // captures after construction or intercepting app-wide image rendering functions.
            environment.registrar.constructor("brand.custom.kntr.bitmap", bitmapConstructor) {
                before {
                    if (!active.get()) return@before
                    val model = argOrNull(1) ?: return@before
                    val (photo, cachedWrapped) = synchronized(stateLock) {
                        val p = modelBindings.firstOrNull { it.model.get() === model }?.photo?.get()
                            ?.takeIf { runtime.isSelectionCurrent(it.signature) }
                        val w = if (p != null && wrappedBitmap === p.bitmap) wrappedImage else null
                        p to w
                    }
                    if (photo == null) return@before
                    val value = cachedWrapped ?: requireNotNull(wrapImage.invoke(null, photo.bitmap)).also { created ->
                        synchronized(stateLock) {
                            wrappedBitmap = photo.bitmap
                            wrappedImage = created
                        }
                    }
                    args[0] = value
                    setObjectExtra("brand.custom.bitmap.photo", photo)
                    setObjectExtra("brand.custom.bitmap.value", value)
                }
                after {
                    if (hasThrowable) return@after
                    val photo = getObjectExtra("brand.custom.bitmap.photo") as? BrandSplashImageCache.Photo ?: return@after
                    val target = instance ?: return@after
                    if (bitmapField?.get(target) !== getObjectExtra("brand.custom.bitmap.value")) return@after
                    synchronized(stateLock) {
                        if (nativeDrawPhotos.size >= 16) nativeDrawPhotos.keys.firstOrNull()?.let(nativeDrawPhotos::remove)
                        nativeDrawPhotos[target] = WeakReference(photo)
                    }
                }
            }
        }
        environment.registrar.exact("brand.custom.kntr.painter", resources, resource.name, *resource.parameterTypes) {
            after {
                if (!active.get() || hasThrowable) return@after
                val frame = paints.current() ?: return@after
                if (frame.mainConsumed) return@after
                frame.mainConsumed = true
                val photo = frame.photo ?: return@after
                val original = result ?: return@after
                runCatching {
                    val replacement = nativePainter(photo.bitmap, original.javaClass, wrapImage, imageBitmap)
                    result = replacement
                    runtime.shown(photo)
                    environment.reportRuntimeEvidence(BrandSplashCustomFeatureInstaller.ID, FeatureRuntimeStage.APPLIED)
                }.onFailure {
                    environment.logError("brand_custom_painter", "[BIL] 自选开屏绘制结构发生变化，保留原画面")
                }
            }
        }
        environment.registrar.exact("brand.custom.kntr.draw", draw, invokeDraw.name, *invokeDraw.parameterTypes) {
            before {
                // BoxWithConstraints can subcompose during measurement, after the outer page returned.
                // Resolve its captured immutable model rather than relying on an outer thread-local lifetime.
                val photo = if (active.get()) runCatching {
                    val value = instance?.let(drawModel::get)
                    val stored = synchronized(stateLock) {
                        modelBindings.removeAll { it.model.get() == null || it.photo.get() == null }
                        modelBindings.firstOrNull { it.model.get() === value }?.photo?.get()
                    }
                    val composition = argOrNull(1)?.takeIf(composer::isInstance)
                    composition?.let(scopeGetter::invoke)?.let { runtime.observeScope(it, invalidate) }
                    stored?.takeIf { runtime.isSelectionCurrent(it.signature) } ?: runtime.photo()
                }.getOrNull() else null
                // The modern page draws its background bitmap first and its Logo later.
                // Resource painters in that branch must always stay native.
                paints.enter(PaintFrame(photo, mainConsumed = bitmapConstructor != null))
                val owned = instance?.let { target -> synchronized(stateLock) { nativeDrawPhotos[target]?.get() } }
                if (owned != null && photo === owned && runtime.isSelectionCurrent(owned.signature)) {
                    setObjectExtra("brand.custom.draw.photo", owned)
                }
            }
            after {
                try {
                    val photo = getObjectExtra("brand.custom.draw.photo") as? BrandSplashImageCache.Photo
                    if (!hasThrowable && photo != null && runtime.isSelectionCurrent(photo.signature)) {
                        runtime.shown(photo)
                        environment.reportRuntimeEvidence(BrandSplashCustomFeatureInstaller.ID, FeatureRuntimeStage.APPLIED)
                    }
                } finally { paints.leave() }
            }
        }
        environment.registrar.exact("brand.custom.kntr.page", page.declaringClass, page.name, *page.parameterTypes) {
            before {
                if (active.get()) runCatching {
                    val composition = argOrNull(composerIndex)?.takeIf(composer::isInstance) ?: return@runCatching
                    val scope = scopeGetter.invoke(composition)
                    if (scope != null) runtime.observeScope(scope, invalidate)
                    val key = scope ?: composition
                    val existing = synchronized(stateLock) {
                        bindings[key]?.takeIf { runtime.isSelectionCurrent(it.photo.signature) }
                    }
                    val cached = existing ?: runtime.photo()?.let { bind(key, it, constructor) } ?: return@runCatching
                    args[0] = cached.model
                    // The callee uses 4 for a changed model (2 means unchanged). Keep the callback's bits intact.
                    args[flagsIndex] = brandSplashChangedModelFlags(argOrNull(flagsIndex) as Int)
                }.onFailure {
                    environment.logError("brand_custom_page", "[BIL] 自选开屏页面绑定不可用，保留原画面")
                }
            }
        }
        environment.registrar.exact("brand.custom.kntr.completed", exitOwner, exitMethod.name, classOf<Any>()) {
            after {
                if (!active.get()) return@after
                if (hasThrowable || exitPoint.failure?.isInstance(result) == true) {
                    // 协程被取消（例如与开屏跳过叠加）或异常退出时同样回收全屏暂存 Bitmap，避免滞留内存。
                    releaseTransientBitmaps()
                    return@after
                }
                if (!exitPoint.exited(instance, result)) return@after
                runtime.photo()?.let(runtime::exited)
                releaseTransientBitmaps()
            }
        }
        active.set(true)
        return true
    }

    private fun releaseTransientBitmaps() {
        synchronized(stateLock) {
            painterBitmap = null
            painter = null
            wrappedBitmap = null
            wrappedImage = null
            bindings.clear()
            modelBindings.clear()
            nativeDrawPhotos.clear()
        }
    }

    private fun bind(key: Any, photo: BrandSplashImageCache.Photo, constructor: Constructor<*>): CachedPage {
        val image = photo.image
        val offset = brandSplashSerializationOffset(constructor.parameterCount)
        val source = enumValue(constructor.parameterTypes[offset], image.source ?: "brand")
        val mode = enumValue(constructor.parameterTypes[8 + offset], if (image.mode == "full") "full" else "half")
        val values = arrayOf<Any?>(source, image.id, image.url, image.hash, null, null, null, image.showLogo, mode)
        // R8 retains the serialization constructor with a leading presence mask on these APKs.
        val arguments = if (offset == 1) arrayOf<Any?>(0x1ff, *values) else values
        val model = constructor.newInstance(*arguments)
        return synchronized(stateLock) {
            if (bindings.size >= 4) bindings.keys.firstOrNull()?.let(bindings::remove)
            modelBindings.removeAll { it.model.get() == null || it.photo.get() == null }
            if (modelBindings.size >= 16) modelBindings.removeAt(0)
            modelBindings.add(ModelBinding(WeakReference(model), WeakReference(photo)))
            CachedPage(photo, model).also { bindings[key] = it }
        }
    }

    private fun enumValue(type: Class<*>, value: String): Any = type.enumConstants?.singleOrNull {
        (it as? Enum<*>)?.name?.equals(value, ignoreCase = true) == true
    } ?: error("unknown-brand-enum")

    private fun nativePainter(bitmap: Bitmap, owner: Class<*>, wrapImage: Method, imageBitmap: Class<*>): Any {
        val constructor = synchronized(stateLock) {
            if (painterBitmap === bitmap && painter != null && owner.isInstance(painter)) {
                return requireNotNull(painter)
            }
            painterFactories[owner] ?: KavaMemberLookup.declaredConstructors(owner).filter { c ->
                val p = c.parameterTypes
                p.isNotEmpty() && p[0] == imageBitmap && (p.size == 1 ||
                    (p.size in 3..5 && p[1] == Long::class.javaPrimitiveType && p[2] == Long::class.javaPrimitiveType &&
                        (p.size == 3 || (p.size == 4 && p[3].name == "kotlin.jvm.internal.DefaultConstructorMarker") ||
                            (p.size == 5 && p[3] == Int::class.javaPrimitiveType && p[4].name == "kotlin.jvm.internal.DefaultConstructorMarker"))))
            }.minByOrNull { it.parameterCount }?.also { painterFactories[owner] = it }
                ?: error("missing-host-bitmap-painter")
        }
        val nativeBitmap = wrapImage.invoke(null, bitmap)
        val size = (bitmap.width.toLong() shl 32) or (bitmap.height.toLong() and 0xffffffffL)
        val args: Array<Any?> = when (constructor.parameterCount) {
            1 -> arrayOf(nativeBitmap)
            3 -> arrayOf(nativeBitmap, 0L, size)
            4 -> arrayOf(nativeBitmap, 0L, size, null)
            5 -> arrayOf(nativeBitmap, 0L, size, 6, null)
            else -> error("unsupported-painter-constructor")
        }
        return constructor.newInstance(*args).also { created ->
            synchronized(stateLock) {
                painterBitmap = bitmap
                painter = created
            }
        }
    }

    companion object {
        const val PAGE = "kntr.srcs.app.splash.brand.startup.c"
        private const val PACKAGE = "kntr.srcs.app.splash.brand.startup."
        const val COMPACT_DRAW = "ckk"
    }
}

internal fun brandSplashDrawConstructorAbi(parameters: List<String>, image: String, model: String, resource: String): Boolean {
    val state = "androidx.compose.runtime.MutableState"
    val intState = "androidx.compose.runtime.MutableIntState"
    val prefix = listOf(image, model, "androidx.compose.ui.unit.Density", resource, state)
    if (parameters.take(prefix.size) != prefix) return false
    val afterPrefix = parameters.drop(prefix.size)
    // 仅允许 slot 5 为可选 MutableIntState 过渡捕获，其后至少保留 2 个 MutableState 参数。
    val trailingStates = if (afterPrefix.firstOrNull() == intState) afterPrefix.drop(1) else afterPrefix
    return trailingStates.size >= 2 && trailingStates.all { it == state }
}

internal fun brandSplashChangedModelFlags(flags: Int): Int = (flags and 0b1110.inv()) or 0b0100

internal fun brandSplashSerializationOffset(parameterCount: Int): Int = when (parameterCount) {
    9 -> 0
    10 -> 1
    else -> error("unsupported-brand-model-constructor")
}

internal fun brandSplashKntrModelConstructor(type: Class<*>): Constructor<*>? =
    KavaMemberLookup.declaredConstructors(type).filter { candidate ->
        val p = candidate.parameterTypes
        val offset = if (p.size == 10 && p[0] == Int::class.javaPrimitiveType) 1 else 0
        p.size == 9 + offset && p[offset].name == "kntr.srcs.app.splash.brand.model.BrandSplashSource" &&
            p[1 + offset] == Long::class.javaPrimitiveType && (2..6).all { p[it + offset] == classOf<String>() } &&
            p[7 + offset] == Boolean::class.javaPrimitiveType &&
            p[8 + offset].name == "kntr.srcs.app.splash.brand.model.BrandSplashMode"
    }.minByOrNull { it.parameterCount }
