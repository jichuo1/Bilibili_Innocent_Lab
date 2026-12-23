// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import android.view.MotionEvent
import android.view.View
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.MAX_CANDIDATES
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.DexTargetSupport.boundedOwners
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.BOOL
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.FLOAT
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.INT
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.cls
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.exactMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.isConcrete
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.isInstanceMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.uniqueDeclaredCtor
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.uniqueDeclaredField
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.uniqueDeclaredMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistSession
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isSubclassOf
import org.json.JSONObject
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.ParameterizedType

/** 精确构建表外的长按计算器落点：只存类名，恢复时以完整 ABI 复验。 */
data class LongPressCalculatorPoint(val owner: String, val method: String, val playable: String) {
    fun toJson() = JSONObject().put("owner", owner).put("method", method).put("playable", playable)

    companion object {
        fun fromJson(value: JSONObject): LongPressCalculatorPoint? {
            fun name(k: String) = value.optString(k).takeIf { it.length in 1..512 && it.all { c -> c.isLetterOrDigit() || c in "._$" } }
            return LongPressCalculatorPoint(name("owner") ?: return null, name("method") ?: return null, name("playable") ?: return null)
        }
    }
}

/** theseus2 长按倍速启动口（launch 协程体 + start 端口类/方法）；恢复时复核完整 ABI。 */
data class Theseus2LongPressPoint(val launchClass: String, val portClass: String, val portMethod: String) {
    fun toJson(): JSONObject = JSONObject().put("launch", launchClass).put("port", portClass).put("method", portMethod)

    companion object {
        fun fromJson(value: JSONObject): Theseus2LongPressPoint? {
            fun readOwner(k: String) = if (value.isNull(k)) null else (value.opt(k) as? String)?.takeIf(PlayerSpeedLocator::allowedTheseus2Owner)
            val launch = readOwner("launch") ?: return null
            val port = readOwner("port") ?: return null
            val method = (if (value.isNull("method")) null else value.opt("method") as? String)?.takeIf {
                it.length in 1..128 && it.all { c -> c.isLetterOrDigit() || c in "_$" } && it != "<init>" && it != "<clinit>"
            } ?: return null
            return Theseus2LongPressPoint(launch, port, method)
        }
    }
}

/** 安装期只解析稳定业务类及其结构；混淆的服务 owner、字段名不进入候选常量。 */
internal object PlayerSpeedLocator {
    const val LONG_PRESS_LISTENER = "com.bilibili.ship.theseus.united.player.TripleSpeedService\$runOldTripleSpeed\$1\$listener\$1"
    const val LONG_PRESS_COROUTINE = "com.bilibili.ship.theseus.united.player.TripleSpeedService\$runOldTripleSpeed\$1\$listener\$1\$onLongPress\$1"
    const val THESEUS2_SPEED_SERVICE = "com.bilibili.ship.theseus2.united.player.TripleSpeedService"
    private const val THESEUS2_PLAYER_PACKAGE = "com.bilibili.ship.theseus2.united.player."
    const val THESEUS2_LONG_PRESS_DIAGNOSTIC = "dex.assist.player_speed_theseus2_long_press"
    val theseus2LongPressQueries = setOf(DexAssistQuery.PLAYER_SPEED_THESEUS2_LONG_PRESS)
    const val SPEED_MANAGER = "com.bilibili.player.tangram.basic.PlaySpeedManagerImpl"
    const val MUTABLE_FLOW = "kotlinx.coroutines.flow.MutableStateFlow"
    const val STATE_FLOW = "kotlinx.coroutines.flow.StateFlow"
    const val THESEUS_SPEED_WIDGET = "com.bilibili.ship.theseus.united.page.speed.TheseusSpeedFunctionWidget"
    const val MEDIA_RESOURCE = "com.bilibili.lib.media.resource.MediaResource"
    const val RECYCLER_ADAPTER = "androidx.recyclerview.widget.RecyclerView\$Adapter"
    const val SPEED_WIDGET_PKG = "com.bilibili.playerbizcommonv2.widget.speed"
    const val SPEED_UTILS_PKG = "com.bilibili.playerbizcommonv2.utils"
    const val THESEUS_SPEED_PKG = "com.bilibili.ship.theseus.united.page.speed"
    const val CALCULATOR_DIAGNOSTIC = "dex.assist.player_speed_calculator"
    val calculatorQueries = setOf(DexAssistQuery.PLAYER_SPEED_LONG_PRESS_CALCULATOR)
    private const val CONTINUATION = "kotlin.coroutines.Continuation"

    data class LongPressSpeedPoint(val constructor: Constructor<*>, val speedIndex: Int, val speedField: Field)
    data class DefaultSpeedPoint(val constructor: Constructor<*>, val flows: List<Field>, val readValue: Method, val writeValue: Method, val speedGetters: List<Method>)
    data class SpeedMenuFactoryPoint(val factoryMethod: Method, val optionConstructor: Constructor<*>, val optionSpeedField: Field, val optionAvailableField: Field)
    data class SpeedMenuAdapterPoint(
        val adapterClass: Class<*>, val populateMethod: Method, val itemsField: Field,
        val itemSpeedField: Field, val itemSelectedField: Field, val itemAvailableField: Field? = null,
        val speedsArrayField: Field? = null, val optionConstructor: Constructor<*>? = null,
        val optionSpeedField: Field? = null, val optionAvailableField: Field? = null
    )
    data class SpeedMenuPoint(val factory: SpeedMenuFactoryPoint?, val adapter: SpeedMenuAdapterPoint?, val compactRoute: SpeedMenuCompactRoutePoint? = null)
    data class SpeedMenuCompactRoutePoint(val openMethod: Method, val windowDelegateGetter: Method)
    private data class AdapterItemModelSpec(val speedField: Field, val selectedField: Field, val availableField: Field?)
    internal data class OptionModelSpec(val constructor: Constructor<*>, val speedField: Field, val availableField: Field)

    fun calculatorApplicable(loader: ClassLoader): Boolean = Lookup.hasClass(loader, THESEUS2_SPEED_SERVICE)
    fun calculatorNeedsQuery(enabled: Boolean, applicable: Boolean, directFound: Boolean) = enabled && applicable && !directFound
    fun calculatorRefreshCache(enabled: Boolean, applicable: Boolean, directFound: Boolean, cachedFound: Boolean, attempted: Boolean) =
        calculatorNeedsQuery(enabled, applicable, directFound) && !cachedFound && !attempted
    fun calculatorRefreshCache(
        enabled: Boolean, applicable: () -> Boolean, directFound: () -> Boolean, cachedFound: () -> Boolean, attempted: () -> Boolean
    ): Boolean = enabled && !attempted() && applicable() && !cachedFound() && !directFound()

    fun resolveCalculator(loader: ClassLoader, point: LongPressCalculatorPoint): Method? =
        theseus2LongPressCalculator(loader, point.owner, point.method, point.playable)

    fun assistedCalculator(loader: ClassLoader, session: DexAssistSession?): LongPressCalculatorPoint? =
        (session?.result(DexAssistQuery.PLAYER_SPEED_LONG_PRESS_CALCULATOR) as? DexAssistResult.Candidates)?.let { selectCalculator(loader, it) }

    fun selectCalculator(loader: ClassLoader, candidates: DexAssistResult.Candidates): LongPressCalculatorPoint? {
        if (candidates.methods.size > MAX_CANDIDATES) return null
        return candidates.methods.mapNotNull { m ->
            val playable = m.parameterTypes.getOrNull(0) ?: return@mapNotNull null
            LongPressCalculatorPoint(m.declaringClass.name, m.name, playable.name).takeIf { resolveCalculator(loader, it) == m }
        }.distinct().singleOrNull()
    }

    fun longPress(loader: ClassLoader): Method? =
        loader.cls(LONG_PRESS_LISTENER)?.exactMethod("onLongPress", BOOL, MotionEvent::class.java, allowAbstract = true)

    fun allowedTheseus2Owner(name: String): Boolean =
        name.length in 1..512 && (name.startsWith(THESEUS2_PLAYER_PACKAGE) || PlayerSpeedMenuAdapter.flattenedOwner(name))

    fun theseus2LongPressNeedsQuery(loader: ClassLoader, cached: Theseus2LongPressPoint?, enabled: Boolean, attempted: Boolean): Boolean {
        if (!enabled || attempted) return false
        val service = theseus2LongPressService(loader) ?: return false
        val cont = loader.cls(CONTINUATION) ?: return false
        return theseus2LongPress(loader, service, cached = null) == null &&
            (cached == null || resolveTheseus2LongPress(loader, service, cached, cont) == null)
    }

    internal fun resolveTheseus2LongPress(
        loader: ClassLoader, service: Class<*>, point: Theseus2LongPressPoint, continuation: Class<*>? = loader.cls(CONTINUATION)
    ): Method? {
        val cont = continuation ?: return null
        if (!allowedTheseus2Owner(point.launchClass) || !allowedTheseus2Owner(point.portClass)) return null
        val launch = loader.cls(point.launchClass) ?: return null
        val port = loader.cls(point.portClass) ?: return null
        return theseus2LongPress(service, launch, cont, listOf(port))?.takeIf { it.name == point.portMethod }
    }

    fun locateTheseus2LongPress(
        loader: ClassLoader, session: DexAssistSession?, enabled: Boolean, cached: Theseus2LongPressPoint?, planned: Boolean
    ): Theseus2LongPressPoint? {
        if (!enabled) return cached
        val service = theseus2LongPressService(loader) ?: return if (planned) null else cached
        val cont = loader.cls(CONTINUATION) ?: return cached
        val resolvedCached = cached?.takeIf { resolveTheseus2LongPress(loader, service, it, cont) != null }
        if (theseus2LongPress(loader, service, cached = null) != null) return resolvedCached
        if (resolvedCached != null) return resolvedCached
        if (!planned) return null
        val pool = session.boundedOwners(DexAssistQuery.PLAYER_SPEED_THESEUS2_LONG_PRESS)?.filter { allowedTheseus2Owner(it.name) } ?: return null
        val launch = pool.filter { c ->
            Lookup.declaredConstructors(c) { it.parameterTypes.contentEquals(arrayOf(service, FLOAT, Any::class.java, cont)) }.size == 1
        }.singleOrNull() ?: return null
        val portMethod = theseus2LongPress(service, launch, cont, pool.filter { it !== launch }) ?: return null
        return Theseus2LongPressPoint(launch.name, portMethod.declaringClass.name, portMethod.name)
    }

    fun theseus2LongPressService(loader: ClassLoader): Class<*>? = loader.cls(THESEUS2_SPEED_SERVICE)

    fun theseus2LongPress(loader: ClassLoader, service: Class<*>, cached: Theseus2LongPressPoint? = null): Method? {
        val cont = loader.cls(CONTINUATION) ?: return null
        loader.cls("${service.name}\$beginTemporarySpeed\$1")?.let { launch ->
            val candidates = (service.declaredClasses.asList() + listOfNotNull(loader.cls("${service.name}\$a")))
                .distinct().filter { it.name.startsWith("${service.name}\$") }
            theseus2LongPress(service, launch, cont, candidates)?.let { return it }
        }
        return cached?.let { resolveTheseus2LongPress(loader, service, it, cont) }
    }

    internal fun theseus2LongPress(service: Class<*>, launch: Class<*>, continuation: Class<*>, candidates: List<Class<*>>): Method? {
        if (Lookup.declaredConstructors(launch) { it.parameterTypes.contentEquals(arrayOf(service, FLOAT, Any::class.java, continuation)) }.size != 1) return null
        return candidates.mapNotNull { port ->
            if (port === launch || !Modifier.isFinal(port.modifiers) ||
                Lookup.declaredConstructors(port) { it.parameterTypes.contentEquals(arrayOf(service)) }.size != 1 ||
                Lookup.declaredFields(port) { !it.isStatic && it.type === service }.size != 1) return@mapNotNull null
            port.uniqueDeclaredMethod { it.isInstanceMethod() && it.parameterCount == 0 && it.returnType == Float::class.javaObjectType }
        }.singleOrNull()
    }

    private val VERIFIED_CALCULATORS = mapOf(
        9170300 to Triple("SC0.a", "a", "com.bilibili.ship.theseus2.keel.player.m"),
        9180100 to Triple("UC0.a", "a", "com.bilibili.ship.theseus2.keel.player.m"),
        9180200 to Triple("UC0.a", "a", "com.bilibili.ship.theseus2.keel.player.n"),
        9180300 to Triple("UC0.a", "a", "com.bilibili.ship.theseus2.keel.player.m"),
        9190200 to Triple("rv71", "a", "gcg2"), 9190400 to Triple("rv71", "a", "gcg2"),
        9200100 to Triple("tyg1", "i", "mmq2"), 9200200 to Triple("h7h1", "h", "apq2"), 9200300 to Triple("jy0", "e", "rpq2"),
        9210100 to Triple("n9h", "a", "rbq2"), 9210200 to Triple("jpj", "d", "q7q2"), 9210300 to Triple("jpj", "d", "q7q2"),
        9220200 to Triple("fwj0", "j", "y1s2"), 9220300 to Triple("i3i1", "a", "t2s2")
    )

    fun theseus2LongPressCalculator(loader: ClassLoader, hostVersionCode: Int): Method? {
        val (ownerName, methodName, playableName) = VERIFIED_CALCULATORS[hostVersionCode] ?: return null
        return theseus2LongPressCalculator(loader, ownerName, methodName, playableName, allowSingleArg = hostVersionCode == 9170300)
    }

    internal fun theseus2LongPressCalculator(
        loader: ClassLoader, ownerName: String, methodName: String, playableName: String, allowSingleArg: Boolean = false
    ): Method? {
        val owner = loader.cls(ownerName) ?: return null
        val playable = loader.cls(playableName)?.takeIf { it.isInterface } ?: return null
        val candidate = Lookup.methodOrNull(owner, methodName, playable, Float::class.javaObjectType)
            ?: if (allowSingleArg) Lookup.methodOrNull(owner, methodName, playable) else null
        return candidate?.takeIf {
            it.declaringClass === owner && it.isStatic && Modifier.isFinal(it.modifiers) &&
                !it.isSynthetic && !it.isBridge && it.returnType == FLOAT
        }
    }

    fun longPressSpeed(loader: ClassLoader): LongPressSpeedPoint? {
        val owner = loader.cls(LONG_PRESS_COROUTINE) ?: return null
        val cont = loader.cls(CONTINUATION) ?: return null
        val speed = owner.uniqueDeclaredField { !it.isStatic && Modifier.isFinal(it.modifiers) && it.type == FLOAT } ?: return null
        val ctor = owner.uniqueDeclaredCtor { it.parameterTypes.count { t -> t == FLOAT } == 1 && it.parameterTypes.lastOrNull() == cont } ?: return null
        return LongPressSpeedPoint(ctor, ctor.parameterTypes.indexOf(FLOAT), speed)
    }

    fun defaultSpeed(loader: ClassLoader): DefaultSpeedPoint? =
        defaultSpeed(loader.cls(SPEED_MANAGER) ?: return null, loader.cls(MUTABLE_FLOW) ?: return null, loader.cls(STATE_FLOW) ?: return null)

    internal fun defaultSpeed(owner: Class<*>, mutableFlow: Class<*>, stateFlow: Class<*>): DefaultSpeedPoint? {
        if (!mutableFlow.isInterface || !stateFlow.isInterface || !(mutableFlow isSubclassOf stateFlow)) return null
        val ctor = owner.uniqueDeclaredCtor { it.parameterCount == 0 } ?: return null
        val flows = Lookup.declaredFields(owner, true) { !it.isStatic && it.type isSubclassOf mutableFlow }
        if (flows.size != 2) return null
        val reader = stateFlow.exactMethod("getValue", Any::class.java, allowAbstract = true) ?: return null
        val writer = mutableFlow.exactMethod("setValue", Void.TYPE, Any::class.java, allowAbstract = true) ?: return null
        val getters = Lookup.declaredMethods(owner, true) { !it.isStatic && it.parameterCount == 0 && it.returnType == FLOAT }
        return if (getters.size in 1..2) DefaultSpeedPoint(ctor, flows, reader, writer, getters) else null
    }

    internal fun widgetAdapterClass(theseusWidget: Class<*>?, recyclerAdapter: Class<*>?): Class<*>? =
        theseusWidget?.uniqueDeclaredField { f ->
            !f.isStatic && View.OnClickListener::class.java.isAssignableFrom(f.type) &&
                (f.type.name.startsWith("$SPEED_WIDGET_PKG.") && (recyclerAdapter == null || recyclerAdapter.isAssignableFrom(f.type)) ||
                    PlayerSpeedMenuAdapter.flattenedOwner(f.type.name) && recyclerAdapter?.isAssignableFrom(f.type) == true)
        }?.type

    fun speedMenu(loader: ClassLoader, cached: PlayerSpeedMenuPoints? = null): SpeedMenuPoint? {
        val hints = cached?.takeIf(PlayerSpeedMenuPoints::isStructurallyValid)
        val theseusWidget = loader.cls(THESEUS_SPEED_WIDGET)
        val recyclerAdapter = loader.cls(RECYCLER_ADAPTER)
        val widgetAdapter = widgetAdapterClass(theseusWidget, recyclerAdapter)
        val adapterCandidates = lazy(LazyThreadSafetyMode.NONE) {
            (listOfNotNull(widgetAdapter) + listOf("f", "g", "e", "h", "d").mapNotNull { loader.cls("$SPEED_WIDGET_PKG.$it") }).distinct()
        }
        val optionCandidates = lazy(LazyThreadSafetyMode.NONE) { (('a'..'z') + ('A'..'Z')).mapNotNull { loader.cls("$SPEED_UTILS_PKG.$it") } }
        val mediaResource = loader.cls(MEDIA_RESOURCE)
        val cachedFactory = if (mediaResource != null && hints?.factory != null && hints.optionClass != null) {
            listOfNotNull(loader.cls(hints.factory.className), loader.cls(hints.optionClass)).distinct()
                .let { speedMenuFactory(it, mediaResource) }?.takeIf { hints.factory.matches(it.factoryMethod) }
        } else null
        val factory = cachedFactory ?: mediaResource?.let { speedMenuFactory(optionCandidates.value, it) }
        val cachedAdapter = hints?.adapter?.takeIf {
            !PlayerSpeedMenuAdapter.flattenedOwner(it.className) || widgetAdapter == null || it.className == widgetAdapter.name
        }?.let { pt ->
            loader.cls(pt.className)?.let { owner ->
                val cachedOpts = listOfNotNull(hints.optionClass?.let { loader.cls(it) })
                val fromCached = if (factory == null && cachedOpts.isNotEmpty()) speedMenuAdapter(owner, recyclerAdapter, null) { cachedOpts } else null
                (fromCached ?: speedMenuAdapter(owner, recyclerAdapter, factory) { optionCandidates.value })?.takeIf { pt.matches(it.populateMethod) }
            }
        }
        val adapter = cachedAdapter ?: adapterCandidates.value.mapNotNull { speedMenuAdapter(it, recyclerAdapter, factory) { optionCandidates.value } }.singleOrNull()
        val resolvedFactory = factory ?: adapter?.let { p ->
            if (p.optionConstructor != null && p.optionSpeedField != null && p.optionAvailableField != null && mediaResource != null) {
                val fromHint = hints?.optionClass?.let { loader.cls(it) }?.let { speedMenuFactoryWithModel(listOf(it), mediaResource, p.optionConstructor, p.optionSpeedField, p.optionAvailableField) }
                fromHint ?: speedMenuFactoryWithModel(optionCandidates.value, mediaResource, p.optionConstructor, p.optionSpeedField, p.optionAvailableField)
            } else null
        }
        if (resolvedFactory == null && adapter == null) return null
        val compactRoute = if (theseusWidget != null && adapter != null) {
            val fnSvc = loader.cls("tv.danmaku.biliplayerv2.service.AbsFunctionWidgetService")
            val mgr = loader.cls(SPEED_MANAGER)
            val keel = if (mgr != null) theseusWidget.uniqueDeclaredField(false) { f ->
                !f.isStatic && (f.type.name.startsWith("com.bilibili.ship.theseus.keel.player.") ||
                    f.type.name.startsWith("com.bilibili.ship.theseus2.keel.player.") || PlayerSpeedMenuAdapter.flattenedOwner(f.type.name)) &&
                    Lookup.declaredFields(f.type) { !it.isStatic && it.type == mgr }.size == 1
            }?.type else null
            if (fnSvc != null && keel != null) {
                hints?.compactOwner?.let { loader.cls(it) }?.let { speedMenuCompactRoute(it, fnSvc, keel) }
                    ?: ('a'..'z').mapNotNull { loader.cls("$THESEUS_SPEED_PKG.$it") }.distinct()
                        .mapNotNull { speedMenuCompactRoute(it, fnSvc, keel) }.singleOrNull()
            } else null
        } else null
        return SpeedMenuPoint(resolvedFactory, adapter, compactRoute)
    }

    internal fun speedMenuCompactRoute(owner: Class<*>, functionService: Class<*>, keelPlayer: Class<*>): SpeedMenuCompactRoutePoint? {
        val methods = Lookup.declaredMethods(owner, true) { true }
        if (methods.count { !it.isStatic && it.name == "getFunctionWidgetService" && it.parameterCount == 0 && it.returnType == functionService } != 1) return null
        if (methods.count { !it.isStatic && it.name == "getKeelPlayer" && it.parameterCount == 0 && it.returnType == keelPlayer } != 1) return null
        val win = methods.singleOrNull { !it.isStatic && it.name == "getWindowSizeDelegate" && it.parameterCount == 0 && !it.returnType.isPrimitive && it.returnType != Any::class.java } ?: return null
        val open = methods.singleOrNull { it.isStatic && it.returnType == Void.TYPE && it.parameterTypes.contentEquals(arrayOf(owner)) } ?: return null
        return SpeedMenuCompactRoutePoint(open, win)
    }

    internal fun speedMenuAdapter(
        adapterClass: Class<*>, recyclerAdapter: Class<*>? = null,
        knownFactory: SpeedMenuFactoryPoint? = null, optionCandidates: () -> List<Class<*>> = { emptyList() }
    ): SpeedMenuAdapterPoint? {
        if (!adapterClass.isConcrete() || !View.OnClickListener::class.java.isAssignableFrom(adapterClass)) return null
        if (recyclerAdapter != null && !recyclerAdapter.isAssignableFrom(adapterClass)) return null
        adapterClass.uniqueDeclaredCtor { it.parameterCount == 1 && it.parameterTypes[0] == INT } ?: return null
        val itemsField = adapterClass.uniqueDeclaredField { !it.isStatic && it.type == List::class.java } ?: return null
        val itemModel = resolveAdapterItemModel(adapterClass, itemsField) ?: return null
        val listPopulate = adapterClass.uniqueDeclaredMethod {
            !it.isStatic && it.returnType == Void.TYPE && it.parameterTypes.contentEquals(arrayOf(FLOAT, List::class.java))
        }
        if (listPopulate != null) {
            val genericOpt = (listPopulate.genericParameterTypes.getOrNull(1) as? ParameterizedType)?.actualTypeArguments?.singleOrNull() as? Class<*>
            val opt = genericOpt?.let(::verifyOptionModel)
                ?: knownFactory?.let { OptionModelSpec(it.optionConstructor, it.optionSpeedField, it.optionAvailableField) }
                ?: optionCandidates().mapNotNull(::verifyOptionModel).singleOrNull() ?: return null
            return SpeedMenuAdapterPoint(adapterClass, listPopulate, itemsField, itemModel.speedField, itemModel.selectedField,
                itemModel.availableField, null, opt.constructor, opt.speedField, opt.availableField)
        }
        val speedsArray = adapterClass.uniqueDeclaredField { !it.isStatic && it.type == FloatArray::class.java } ?: return null
        val floatPopulate = adapterClass.uniqueDeclaredMethod { !it.isStatic && it.returnType == Void.TYPE && it.parameterTypes.contentEquals(arrayOf(FLOAT)) } ?: return null
        return SpeedMenuAdapterPoint(adapterClass, floatPopulate, itemsField, itemModel.speedField, itemModel.selectedField, itemModel.availableField, speedsArray)
    }

    internal fun speedMenuFactory(candidates: List<Class<*>>, mediaResourceClass: Class<*>): SpeedMenuFactoryPoint? {
        val opt = candidates.mapNotNull(::verifyOptionModel).singleOrNull() ?: return null
        return speedMenuFactoryWithModel(candidates, mediaResourceClass, opt.constructor, opt.speedField, opt.availableField)
    }

    private fun speedMenuFactoryWithModel(
        candidates: List<Class<*>>, mediaResourceClass: Class<*>,
        optionConstructor: Constructor<*>, optionSpeedField: Field, optionAvailableField: Field
    ): SpeedMenuFactoryPoint? {
        val factoryMethod = candidates.mapNotNull { c ->
            val m = c.uniqueDeclaredMethod {
                val p = it.parameterTypes
                it.isStatic && it.returnType == List::class.java && p.getOrNull(0) == mediaResourceClass && p.getOrNull(1) == Int::class.javaObjectType &&
                    (p.size == 4 && p[2] == BOOL && p[3] == INT || p.size == 3 && p[2] == INT && PlayerSpeedMenuAdapter.flattenedOwner(c.name))
            } ?: return@mapNotNull null
            val defList = c.uniqueDeclaredField { it.isStatic && it.type == List::class.java }
                ?.let { runCatching { it.get(null) as? List<*> }.getOrNull() } ?: return@mapNotNull null
            m.takeIf { defList.size >= 4 && defList.all { v -> v is Float } && 1.0f in defList && 2.0f in defList }
        }.singleOrNull() ?: return null
        return SpeedMenuFactoryPoint(factoryMethod, optionConstructor, optionSpeedField, optionAvailableField)
    }

    private fun resolveAdapterItemModel(adapterClass: Class<*>, itemsField: Field): AdapterItemModelSpec? {
        val generic = (itemsField.genericType as? ParameterizedType)?.actualTypeArguments?.singleOrNull() as? Class<*>
        return (generic?.let(::listOf) ?: adapterClass.declaredClasses.toList()).mapNotNull(::verifyAdapterItemModel).singleOrNull()
    }

    private fun verifyAdapterItemModel(itemClass: Class<*>): AdapterItemModelSpec? {
        if (!Modifier.isStatic(itemClass.modifiers) || !itemClass.isConcrete()) return null
        val ctor = itemClass.uniqueDeclaredCtor { it.parameterCount == 0 } ?: return null
        val fields = Lookup.declaredFields(itemClass, true) { !it.isStatic }
        val floats = fields.filter { it.type == FLOAT }
        val bools = fields.filter { it.type == BOOL }
        if (floats.size != 1 || bools.size !in 1..2 || fields.size != 1 + bools.size) return null
        val speedField = floats.single()
        val sample = runCatching { ctor.newInstance() }.getOrNull() ?: return null
        if (runCatching { speedField.getFloat(sample) }.getOrNull() != 1.0f) return null
        val selected = bools.filter { runCatching { !it.getBoolean(sample) }.getOrDefault(false) }.singleOrNull() ?: return null
        val avail = if (bools.size == 2) bools.filter { runCatching { it.getBoolean(sample) }.getOrDefault(false) }.singleOrNull() ?: return null else null
        return AdapterItemModelSpec(speedField, selected, avail)
    }

    internal fun verifyOptionModel(modelClass: Class<*>): OptionModelSpec? {
        if (!modelClass.isConcrete()) return null
        val ctors = Lookup.declaredConstructors(modelClass, true) { true }
        val ctor = ctors.singleOrNull()?.takeIf { it.parameterTypes.contentEquals(arrayOf(FLOAT, BOOL)) } ?: return null
        val fields = Lookup.declaredFields(modelClass, true) { !it.isStatic }
        if (fields.size != 2) return null
        val speed = fields.singleOrNull { it.type == FLOAT } ?: return null
        val avail = fields.singleOrNull { it.type == BOOL } ?: return null
        val sample = runCatching { ctor.newInstance(1.5f, true) }.getOrNull() ?: return null
        val ok = runCatching { speed.getFloat(sample) == 1.5f && avail.getBoolean(sample) }.getOrDefault(false)
        return if (ok) OptionModelSpec(ctor, speed, avail) else null
    }
}
