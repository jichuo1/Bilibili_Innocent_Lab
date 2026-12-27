// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.runtime

import com.Bilibili_Innocent_Lab.xposedmodule.BuildConfig
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.sandbox.PluginApiBridgeClassLoader
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isPublic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.loadClassOrNull
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.makeAccessible
import io.github.jichuo1.meguviz.ref.api.descriptor.MemberKind
import io.github.jichuo1.meguviz.ref.api.query.AccessPolicy
import io.github.jichuo1.meguviz.ref.api.query.Hierarchy
import io.github.jichuo1.meguviz.ref.api.query.QuerySpec
import io.github.jichuo1.meguviz.ref.api.query.Selection
import io.github.jichuo1.meguviz.ref.api.result.ResolutionStatus
import io.github.jichuo1.meguviz.ref.scope.CodeScope
import java.lang.ref.WeakReference
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.net.URLClassLoader
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * MeguvizRef 成员定位边界；对象名称保留以缩小调用方迁移。
 *
 * 只缓存进程生命周期内稳定的 Class/Member 与负查询结果，绝不缓存宿主实例。
 * 调用方在热路径仍应保留就地 Member 引用并直接 invoke/get/newInstance。
 */
internal object KavaMemberLookup {

    data class Diagnostics(
        val cacheHits: Long,
        val cacheMisses: Long,
        val lookupFailures: Long,
        val cachedClasses: Int,
        val cachedMethods: Int,
        val cachedFields: Int,
        val cachedConstructors: Int,
        val cachedMemberCollections: Int
    )

    private data class ZeroArgMethodKey(
        val declaringClass: Class<*>,
        val name: String,
        val hierarchy: Hierarchy
    )
    private data class MethodKey(
        val declaringClass: Class<*>,
        val name: String,
        val parameterTypes: List<Class<*>>,
        val hierarchy: Hierarchy
    )
    private data class FieldKey(
        val declaringClass: Class<*>,
        val name: String,
        val hierarchy: Hierarchy
    )
    private data class ConstructorKey(
        val declaringClass: Class<*>,
        val parameterTypes: List<Class<*>>
    )
    private data class MethodCollectionKey(
        val declaringClass: Class<*>,
        val includeSuperclasses: Boolean
    )
    private data class FieldCollectionKey(
        val declaringClass: Class<*>,
        val includeSuperclasses: Boolean
    )

    private class LoaderCache {
        val classes = ConcurrentHashMap<String, Class<*>>()
        val methods = ConcurrentHashMap<MethodKey, Method>()
        val zeroArgMethods = ConcurrentHashMap<ZeroArgMethodKey, Method>()
        val fields = ConcurrentHashMap<FieldKey, Field>()
        val constructors = ConcurrentHashMap<ConstructorKey, Constructor<*>>()
        val zeroArgConstructors = ConcurrentHashMap<Class<*>, Constructor<*>>()

        val negativeClasses: MutableSet<String> = ConcurrentHashMap.newKeySet()
        val negativeMethods: MutableSet<MethodKey> = ConcurrentHashMap.newKeySet()
        val negativeZeroArgMethods: MutableSet<ZeroArgMethodKey> = ConcurrentHashMap.newKeySet()
        val negativeFields: MutableSet<FieldKey> = ConcurrentHashMap.newKeySet()
        val negativeConstructors: MutableSet<ConstructorKey> = ConcurrentHashMap.newKeySet()
        val negativeZeroArgConstructors: MutableSet<Class<*>> = ConcurrentHashMap.newKeySet()

        val methodCollections = ConcurrentHashMap<MethodCollectionKey, List<Method>>()
        val fieldCollections = ConcurrentHashMap<FieldCollectionKey, List<Field>>()
        val constructorCollections = ConcurrentHashMap<Class<*>, List<Constructor<*>>>()

        fun clearNegative() {
            negativeClasses.clear()
            negativeMethods.clear()
            negativeZeroArgMethods.clear()
            negativeFields.clear()
            negativeConstructors.clear()
            negativeZeroArgConstructors.clear()
        }

        fun clear() {
            classes.clear()
            methods.clear()
            zeroArgMethods.clear()
            fields.clear()
            constructors.clear()
            zeroArgConstructors.clear()
            clearNegative()
            methodCollections.clear()
            fieldCollections.clear()
            constructorCollections.clear()
        }
    }

    private const val MAX_CACHED_CLASSES = 4096
    private const val MAX_CACHED_MEMBERS = 8192
    private const val MAX_CACHED_COLLECTIONS = 2048

    private val EMPTY_CLASS_ARRAY: Array<Class<*>> = emptyArray()
    private val bootCache = LoaderCache()
    private val loaderCaches = WeakHashMap<ClassLoader, LoaderCache>()
    private class LoaderSlot(val loaderRef: WeakReference<ClassLoader>, val cache: LoaderCache)
    @Volatile private var hostLoaderRef: WeakReference<ClassLoader>? = null
    @Volatile private var lastLoaderSlot: LoaderSlot? = null
    private val moduleLoader: ClassLoader? = KavaMemberLookup::class.java.classLoader
    private val platformLoader: ClassLoader? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        runCatching {
            ClassLoader::class.java.getMethod("getPlatformClassLoader").invoke(null) as? ClassLoader
        }.getOrNull()
    }

    internal fun registerHostClassLoader(loader: ClassLoader?) {
        hostLoaderRef = loader?.let(::WeakReference)
    }

    internal fun isCacheableLoader(loader: ClassLoader): Boolean {
        val host = hostLoaderRef?.get()
        val system = runCatching { ClassLoader.getSystemClassLoader() }.getOrNull()
        val platform = platformLoader
        if (loader === moduleLoader || loader === system || (platform != null && loader === platform)) {
            return true
        }
        if (host != null) {
            return loader === host || isAncestorLoader(loader, host)
        }
        if (isAncestorLoader(loader, moduleLoader)) {
            return true
        }
        if (isIsolatedOrDynamicLoader(loader, system, platform)) {
            return false
        }
        // 宿主 ClassLoader 尚未登记前采用严格白名单：不缓存未知自定义/第三方加载器，防止 WeakHashMap Value -> Key 强引用环。
        return false
    }

    private fun isAncestorLoader(candidate: ClassLoader, descendant: ClassLoader?): Boolean {
        var cur = descendant
        var hops = 0
        while (cur != null && hops < 16) {
            if (cur === candidate) return true
            cur = cur.parent
            hops++
        }
        return false
    }

    private fun isIsolatedOrDynamicLoader(
        loader: ClassLoader,
        system: ClassLoader?,
        platform: ClassLoader?
    ): Boolean {
        var cur: ClassLoader? = loader
        var hops = 0
        while (cur != null && hops < 16) {
            if (cur is PluginApiBridgeClassLoader ||
                cur::class.java.name.startsWith("com.Bilibili_Innocent_Lab.xposedmodule.plugin.")
            ) {
                return true
            }
            cur = cur.parent
            hops++
        }
        if (loader is URLClassLoader) return true
        if (loader.parent == null && loader !== system && loader !== platform) return true
        var cls: Class<*>? = loader::class.java
        while (cls != null && cls != ClassLoader::class.java && cls != Any::class.java) {
            val name = cls.name
            if (name == "dalvik.system.DexClassLoader" ||
                name == "dalvik.system.InMemoryDexClassLoader" ||
                name == "dalvik.system.DelegateLastClassLoader"
            ) {
                return true
            }
            val simple = cls.simpleName
            if (simple.contains("Plugin", ignoreCase = true) ||
                simple.contains("Dynamic", ignoreCase = true) ||
                simple.contains("Isolated", ignoreCase = true)
            ) {
                return true
            }
            cls = cls.superclass
        }
        return false
    }

    private fun cacheableBucketOrNull(loader: ClassLoader?): LoaderCache? {
        if (loader == null) return bootCache
        val slot = lastLoaderSlot
        if (slot != null && slot.loaderRef.get() === loader) {
            return slot.cache
        }
        if (!isCacheableLoader(loader)) return null
        return loaderCache(loader)
    }

    private fun loaderCache(loader: ClassLoader?): LoaderCache {
        if (loader == null) return bootCache
        val slot = lastLoaderSlot
        if (slot != null && slot.loaderRef.get() === loader) {
            return slot.cache
        }
        if (!isCacheableLoader(loader)) {
            // 第三方/动态/隔离 ClassLoader 不写入全局弱引用表与单槽快路径，防止 Value -> Class -> ClassLoader 强引用环阻碍回收。
            return LoaderCache()
        }
        val resolved = synchronized(loaderCaches) {
            loaderCaches[loader] ?: LoaderCache().also { loaderCaches[loader] = it }
        }
        val host = hostLoaderRef?.get()
        if (host != null && loader === host) {
            lastLoaderSlot = LoaderSlot(WeakReference(loader), resolved)
        }
        return resolved
    }

    /** One resolver schema index per synchronous adaptation pass; warm BIL cache hits never open it. */
    private class Batch(val loader: ClassLoader) {
        var scope: CodeScope? = null
        var bootScope: CodeScope? = null

        fun close() {
            try {
                scope?.close()
            } finally {
                bootScope?.close()
            }
        }
    }
    private val batch = ThreadLocal<Batch>()

    internal fun <T> withLookupBatch(loader: ClassLoader, work: () -> T): T {
        if (BuildConfig.MEGUVIZ_LEGACY_LOOKUP) return work()
        val previous = batch.get()
        if (previous?.loader === loader) return work()
        val current = Batch(loader)
        batch.set(current)
        return try {
            work()
        } finally {
            if (previous == null) batch.remove() else batch.set(previous)
            current.close()
        }
    }

    internal fun <T> withMemberScope(loader: ClassLoader?, work: (CodeScope) -> T): T {
        val current = batch.get()
        if (current != null) {
            if (loader == null) {
                val scope = current.bootScope ?: openScope(null).also { current.bootScope = it }
                return work(scope)
            }
            if (current.loader === loader) {
                val scope = current.scope ?: openScope(loader).also { current.scope = it }
                return work(scope)
            }
        }
        return openScope(loader).use(work)
    }

    private fun openScope(loader: ClassLoader?) = CodeScope.open(loader, AccessPolicy.PRESERVE_JAVA_ACCESS, 16384)

    private val cacheHits = AtomicLong()
    private val cacheMisses = AtomicLong()
    private val lookupFailures = AtomicLong()

    private fun <V : Any> uncachedValue(resolver: () -> V?): V? = StartupTrace.measure("lookup.value") {
        cacheMisses.incrementAndGet()
        try {
            resolver()
        } catch (failure: Throwable) {
            if (failure is VirtualMachineError) throw failure
            lookupFailures.incrementAndGet()
            null
        }
    }

    private fun <V> uncachedListOrNull(resolver: () -> List<V>): List<V>? = StartupTrace.measure("lookup.list") {
        cacheMisses.incrementAndGet()
        try {
            resolver()
        } catch (failure: Throwable) {
            if (failure is VirtualMachineError) throw failure
            lookupFailures.incrementAndGet()
            null
        }
    }

    private fun <K : Any, V : Any> cachedValue(
        cache: ConcurrentHashMap<K, V>,
        negativeCache: MutableSet<K>,
        key: K,
        maxEntries: Int,
        resolver: () -> V?
    ): V? = StartupTrace.measure("lookup.value") {
        cache[key]?.let {
            cacheHits.incrementAndGet()
            return@measure it
        }
        if (negativeCache.contains(key)) {
            cacheHits.incrementAndGet()
            return@measure null
        }
        cacheMisses.incrementAndGet()
        val resolved = try {
            resolver()
        } catch (failure: Throwable) {
            if (failure is VirtualMachineError) throw failure
            lookupFailures.incrementAndGet()
            return@measure null
        }
        if (resolved == null) {
            if (negativeCache.size < maxEntries) {
                negativeCache.add(key)
            }
            return@measure null
        }
        if (cache.size < maxEntries) {
            cache.putIfAbsent(key, resolved) ?: resolved
        } else {
            resolved
        }
    }

    private fun <K, V> cachedListOrNull(
        cache: ConcurrentHashMap<K, List<V>>,
        key: K,
        maxEntries: Int,
        resolver: () -> List<V>
    ): List<V>? = StartupTrace.measure("lookup.list") {
        cache[key]?.let {
            cacheHits.incrementAndGet()
            return@measure it
        }
        cacheMisses.incrementAndGet()
        val resolved = try {
            resolver()
        } catch (failure: Throwable) {
            if (failure is VirtualMachineError) throw failure
            lookupFailures.incrementAndGet()
            return@measure null
        }
        if (cache.size < maxEntries) {
            cache.putIfAbsent(key, resolved) ?: resolved
        } else {
            resolved
        }
    }

    private fun <K, V> cachedList(
        cache: ConcurrentHashMap<K, List<V>>,
        key: K,
        maxEntries: Int,
        resolver: () -> List<V>
    ): List<V> = cachedListOrNull(cache, key, maxEntries, resolver) ?: emptyList()

    /** 通过指定宿主 ClassLoader 加载类，不触发类初始化；版本漂移时返回 null。 */
    fun classOrNull(classLoader: ClassLoader?, name: String): Class<*>? {
        if (classLoader == null) return null
        val bucket = cacheableBucketOrNull(classLoader)
            ?: return uncachedValue { classLoader.loadClassOrNull(name) }
        return cachedValue(bucket.classes, bucket.negativeClasses, name, MAX_CACHED_CLASSES) {
            classLoader.loadClassOrNull(name)
        }
    }

    /** 解析宿主 ClassLoader 下的 `kotlin.Unit.INSTANCE`；缺失或访问失败返回 null，不吞 `LinkageError` 写负缓存。 */
    internal fun kotlinUnitOrNull(loader: ClassLoader): Any? {
        val unitClass = classOrNull(loader, "kotlin.Unit") ?: return null
        val instanceField = fieldOrNull(unitClass, "INSTANCE")
            ?.takeIf { it.isStatic }
            ?: return null
        return try {
            instanceField.get(null)
        } catch (failure: Throwable) {
            if (failure is VirtualMachineError) throw failure
            lookupFailures.incrementAndGet()
            null
        }
    }

    /** 判断类是否存在，供版本适配和 Hook 分流的一次性探测使用。 */
    fun hasClass(classLoader: ClassLoader, name: String): Boolean =
        classOrNull(classLoader, name) != null

    /** 精确定位当前类声明的指定方法；缺失或不可访问时返回 null。 */
    fun methodOrNull(
        declaringClass: Class<*>,
        name: String,
        vararg parameterTypes: Class<*>
    ): Method? = resolveMethod(declaringClass, name, parameterTypes, Hierarchy.DECLARED)

    /** 精确定位类或其父类声明的指定方法。 */
    fun inheritedMethodOrNull(
        declaringClass: Class<*>,
        name: String,
        vararg parameterTypes: Class<*>
    ): Method? = resolveMethod(declaringClass, name, parameterTypes, Hierarchy.SUPERCLASSES)

    /** 精确定位类、父类及接口上的公开方法（语义对齐 [Class.getMethod]，走 MeguvizRef JAVA_PUBLIC 与正负缓存）。 */
    fun publicMethodOrNull(
        declaringClass: Class<*>,
        name: String,
        vararg parameterTypes: Class<*>
    ): Method? = resolveMethod(declaringClass, name, parameterTypes, Hierarchy.JAVA_PUBLIC)

    private fun resolveMethod(
        declaringClass: Class<*>,
        name: String,
        parameterTypes: Array<out Class<*>>,
        hierarchy: Hierarchy
    ): Method? {
        val allowPublicFallback = hierarchy == Hierarchy.JAVA_PUBLIC
        val bucket = cacheableBucketOrNull(declaringClass.classLoader)
            ?: return uncachedValue {
                firstMember(
                    declaringClass,
                    MemberKind.METHOD,
                    name,
                    if (parameterTypes.isEmpty()) EMPTY_CLASS_ARRAY else parameterTypes,
                    hierarchy
                )?.let { it as Method }?.takeIf { it.ensureAccessible(allowPublicFallback) }
            }
        if (parameterTypes.isEmpty()) {
            return cachedValue(
                bucket.zeroArgMethods,
                bucket.negativeZeroArgMethods,
                ZeroArgMethodKey(declaringClass, name, hierarchy),
                MAX_CACHED_MEMBERS
            ) {
                firstMember(declaringClass, MemberKind.METHOD, name, EMPTY_CLASS_ARRAY, hierarchy)
                    ?.let { it as Method }
                    ?.takeIf { it.ensureAccessible(allowPublicFallback) }
            }
        }
        return cachedValue(
            bucket.methods,
            bucket.negativeMethods,
            MethodKey(declaringClass, name, parameterTypes.toList(), hierarchy),
            MAX_CACHED_MEMBERS
        ) {
            firstMember(declaringClass, MemberKind.METHOD, name, parameterTypes, hierarchy)
                ?.let { it as Method }
                ?.takeIf { it.ensureAccessible(allowPublicFallback) }
        }
    }

    /**
     * 解析当前类声明的方法集合。结构特征筛选仍由调用方表达，MeguvizRef 只承担统一枚举边界；
     * 返回原始 [Method]，便于 XposedBridge 注册和调用方现有缓存继续复用。
     */
    fun declaredMethods(
        declaringClass: Class<*>,
        makeAccessible: Boolean = false,
        predicate: (Method) -> Boolean = { true }
    ): List<Method> = methods(
        declaringClass = declaringClass,
        includeSuperclasses = false,
        makeAccessible = makeAccessible,
        predicate = predicate
    )

    /** 解析方法集合；[includeSuperclasses] 为 true 时由 MeguvizRef 统一遍历父类。 */
    fun methods(
        declaringClass: Class<*>,
        includeSuperclasses: Boolean,
        makeAccessible: Boolean = false,
        predicate: (Method) -> Boolean = { true }
    ): List<Method> = methodCollection(declaringClass, includeSuperclasses).asSequence()
        .filter(predicate)
        .filter { !makeAccessible || it.makeAccessible() }
        .toList()

    /**
     * 只要第一个满足条件的方法：在已缓存的成员集合上短路，不为只用 firstOrNull 的调用方物化整份过滤结果。
     * 返回的就是 [methods] 结果的第一项（顺序、可访问性跳过规则一致）；只对找到之前的候选调用 makeAccessible。
     */
    fun firstMethodOrNull(
        declaringClass: Class<*>,
        includeSuperclasses: Boolean,
        makeAccessible: Boolean = false,
        predicate: (Method) -> Boolean = { true }
    ): Method? {
        val all = methodCollection(declaringClass, includeSuperclasses)
        for (index in all.indices) {
            val candidate = all[index]
            if (predicate(candidate) && (!makeAccessible || candidate.makeAccessible())) return candidate
        }
        return null
    }

    /** 解析当前类声明的方法集合；失败（如 LinkageError 或覆盖不完整）时返回 null，供 fail-closed 策略使用。 */
    fun declaredMethodsOrNull(declaringClass: Class<*>): List<Method>? {
        val bucket = cacheableBucketOrNull(declaringClass.classLoader)
            ?: return uncachedListOrNull { rawMembers(declaringClass, MemberKind.METHOD).map { it as Method } }
        return cachedListOrNull(
            bucket.methodCollections,
            MethodCollectionKey(declaringClass, includeSuperclasses = false),
            MAX_CACHED_COLLECTIONS
        ) {
            rawMembers(declaringClass, MemberKind.METHOD).map { it as Method }
        }
    }

    fun firstDeclaredMethodOrNull(
        declaringClass: Class<*>,
        makeAccessible: Boolean = false,
        predicate: (Method) -> Boolean = { true }
    ): Method? = firstMethodOrNull(declaringClass, includeSuperclasses = false, makeAccessible = makeAccessible, predicate = predicate)

    private fun declaredMethodsCachedOrThrow(owner: Class<*>): List<Method> {
        val bucket = cacheableBucketOrNull(owner.classLoader)
            ?: return rawMembers(owner, MemberKind.METHOD).map { it as Method }
        val cache = bucket.methodCollections
        val key = MethodCollectionKey(owner, includeSuperclasses = false)
        cache[key]?.let { return it }
        val resolved = rawMembers(owner, MemberKind.METHOD).map { it as Method }
        return if (cache.size < MAX_CACHED_COLLECTIONS) cache.putIfAbsent(key, resolved) ?: resolved else resolved
    }

    private fun methodCollection(declaringClass: Class<*>, includeSuperclasses: Boolean): List<Method> {
        val bucket = cacheableBucketOrNull(declaringClass.classLoader)
        if (bucket == null) {
            return uncachedListOrNull {
                if (!includeSuperclasses) {
                    rawMembers(declaringClass, MemberKind.METHOD).map { it as Method }
                } else {
                    val collected = ArrayList<Method>()
                    var current: Class<*>? = declaringClass
                    while (current != null) {
                        collected.addAll(declaredMethodsCachedOrThrow(current))
                        current = current.superclass
                    }
                    collected
                }
            } ?: emptyList()
        }
        val cache = bucket.methodCollections
        if (!includeSuperclasses) {
            return cachedList(cache, MethodCollectionKey(declaringClass, includeSuperclasses = false), MAX_CACHED_COLLECTIONS) {
                rawMembers(declaringClass, MemberKind.METHOD).map { it as Method }
            }
        }
        return cachedList(cache, MethodCollectionKey(declaringClass, includeSuperclasses = true), MAX_CACHED_COLLECTIONS) {
            val superType = declaringClass.superclass ?: return@cachedList declaredMethodsCachedOrThrow(declaringClass)
            val inherited = cacheableBucketOrNull(superType.classLoader)?.methodCollections?.get(
                MethodCollectionKey(superType, includeSuperclasses = true)
            )
            if (inherited != null) {
                val declared = declaredMethodsCachedOrThrow(declaringClass)
                return@cachedList ArrayList<Method>(declared.size + inherited.size).apply {
                    addAll(declared)
                    addAll(inherited)
                }
            }
            val collected = ArrayList<Method>()
            var current: Class<*>? = declaringClass
            while (current != null) {
                collected.addAll(declaredMethodsCachedOrThrow(current))
                current = current.superclass
            }
            collected
        }
    }

    /** 精确定位字段；可选择向父类查找，缺失或不可访问时返回 null。 */
    fun fieldOrNull(
        declaringClass: Class<*>,
        name: String,
        includeSuperclasses: Boolean = false
    ): Field? = resolveField(
        declaringClass,
        name,
        if (includeSuperclasses) Hierarchy.SUPERCLASSES else Hierarchy.DECLARED
    )

    /** 精确定位类、父类及接口上的公开字段（语义对齐 [Class.getField]，走 MeguvizRef JAVA_PUBLIC 与正负缓存）。 */
    fun publicFieldOrNull(
        declaringClass: Class<*>,
        name: String
    ): Field? = resolveField(declaringClass, name, Hierarchy.JAVA_PUBLIC)

    private fun resolveField(
        declaringClass: Class<*>,
        name: String,
        hierarchy: Hierarchy
    ): Field? {
        val allowPublicFallback = hierarchy == Hierarchy.JAVA_PUBLIC
        val bucket = cacheableBucketOrNull(declaringClass.classLoader)
            ?: return uncachedValue {
                firstMember(declaringClass, MemberKind.FIELD, name, hierarchy = hierarchy)
                    ?.let { it as Field }
                    ?.takeIf { it.ensureAccessible(allowPublicFallback) }
            }
        return cachedValue(
            bucket.fields,
            bucket.negativeFields,
            FieldKey(declaringClass, name, hierarchy),
            MAX_CACHED_MEMBERS
        ) {
            firstMember(declaringClass, MemberKind.FIELD, name, hierarchy = hierarchy)
                ?.let { it as Field }
                ?.takeIf { it.ensureAccessible(allowPublicFallback) }
        }
    }

    /** 解析当前类声明的字段集合；读取型调用方可要求统一开放访问权限。 */
    fun declaredFields(
        declaringClass: Class<*>,
        makeAccessible: Boolean = false,
        predicate: (Field) -> Boolean = { true }
    ): List<Field> = fields(
        declaringClass = declaringClass,
        includeSuperclasses = false,
        makeAccessible = makeAccessible,
        predicate = predicate
    )

    /** 解析字段集合；[includeSuperclasses] 为 true 时由 MeguvizRef 统一遍历父类。 */
    fun fields(
        declaringClass: Class<*>,
        includeSuperclasses: Boolean,
        makeAccessible: Boolean = false,
        predicate: (Field) -> Boolean = { true }
    ): List<Field> = fieldCollection(declaringClass, includeSuperclasses).asSequence()
        .filter(predicate)
        .filter { !makeAccessible || it.makeAccessible() }
        .toList()

    /** 字段版 [firstMethodOrNull]：在已缓存的集合上短路，只对找到之前的候选调用 makeAccessible。 */
    fun firstFieldOrNull(
        declaringClass: Class<*>,
        includeSuperclasses: Boolean,
        makeAccessible: Boolean = false,
        predicate: (Field) -> Boolean = { true }
    ): Field? {
        val all = fieldCollection(declaringClass, includeSuperclasses)
        for (index in all.indices) {
            val candidate = all[index]
            if (predicate(candidate) && (!makeAccessible || candidate.makeAccessible())) return candidate
        }
        return null
    }

    /** 解析当前类声明的字段集合；失败（如 LinkageError 或覆盖不完整）时返回 null，供 fail-closed 策略使用。 */
    fun declaredFieldsOrNull(declaringClass: Class<*>): List<Field>? {
        val bucket = cacheableBucketOrNull(declaringClass.classLoader)
            ?: return uncachedListOrNull { rawMembers(declaringClass, MemberKind.FIELD).map { it as Field } }
        return cachedListOrNull(
            bucket.fieldCollections,
            FieldCollectionKey(declaringClass, includeSuperclasses = false),
            MAX_CACHED_COLLECTIONS
        ) {
            rawMembers(declaringClass, MemberKind.FIELD).map { it as Field }
        }
    }

    fun firstDeclaredFieldOrNull(
        declaringClass: Class<*>,
        makeAccessible: Boolean = false,
        predicate: (Field) -> Boolean = { true }
    ): Field? = firstFieldOrNull(declaringClass, includeSuperclasses = false, makeAccessible = makeAccessible, predicate = predicate)

    private fun declaredFieldsCachedOrThrow(owner: Class<*>): List<Field> {
        val bucket = cacheableBucketOrNull(owner.classLoader)
            ?: return rawMembers(owner, MemberKind.FIELD).map { it as Field }
        val cache = bucket.fieldCollections
        val key = FieldCollectionKey(owner, includeSuperclasses = false)
        cache[key]?.let { return it }
        val resolved = rawMembers(owner, MemberKind.FIELD).map { it as Field }
        return if (cache.size < MAX_CACHED_COLLECTIONS) cache.putIfAbsent(key, resolved) ?: resolved else resolved
    }

    private fun fieldCollection(declaringClass: Class<*>, includeSuperclasses: Boolean): List<Field> {
        val bucket = cacheableBucketOrNull(declaringClass.classLoader)
        if (bucket == null) {
            return uncachedListOrNull {
                if (!includeSuperclasses) {
                    rawMembers(declaringClass, MemberKind.FIELD).map { it as Field }
                } else {
                    val collected = ArrayList<Field>()
                    var current: Class<*>? = declaringClass
                    while (current != null) {
                        collected.addAll(declaredFieldsCachedOrThrow(current))
                        current = current.superclass
                    }
                    collected
                }
            } ?: emptyList()
        }
        val cache = bucket.fieldCollections
        if (!includeSuperclasses) {
            return cachedList(cache, FieldCollectionKey(declaringClass, includeSuperclasses = false), MAX_CACHED_COLLECTIONS) {
                rawMembers(declaringClass, MemberKind.FIELD).map { it as Field }
            }
        }
        return cachedList(cache, FieldCollectionKey(declaringClass, includeSuperclasses = true), MAX_CACHED_COLLECTIONS) {
            val superType = declaringClass.superclass ?: return@cachedList declaredFieldsCachedOrThrow(declaringClass)
            val inherited = cacheableBucketOrNull(superType.classLoader)?.fieldCollections?.get(
                FieldCollectionKey(superType, includeSuperclasses = true)
            )
            if (inherited != null) {
                val declared = declaredFieldsCachedOrThrow(declaringClass)
                return@cachedList ArrayList<Field>(declared.size + inherited.size).apply {
                    addAll(declared)
                    addAll(inherited)
                }
            }
            val collected = ArrayList<Field>()
            var current: Class<*>? = declaringClass
            while (current != null) {
                collected.addAll(declaredFieldsCachedOrThrow(current))
                current = current.superclass
            }
            collected
        }
    }

    /** 精确定位当前类声明的构造器；调用方继续缓存并直接 newInstance。 */
    fun constructorOrNull(
        declaringClass: Class<*>,
        vararg parameterTypes: Class<*>
    ): Constructor<*>? {
        val bucket = cacheableBucketOrNull(declaringClass.classLoader)
            ?: return uncachedValue {
                firstMember(
                    declaringClass,
                    MemberKind.CONSTRUCTOR,
                    parameterTypes = if (parameterTypes.isEmpty()) EMPTY_CLASS_ARRAY else parameterTypes
                )?.let { it as Constructor<*> }?.takeIf { it.makeAccessible() }
            }
        if (parameterTypes.isEmpty()) {
            return cachedValue(
                bucket.zeroArgConstructors,
                bucket.negativeZeroArgConstructors,
                declaringClass,
                MAX_CACHED_MEMBERS
            ) {
                firstMember(declaringClass, MemberKind.CONSTRUCTOR, parameterTypes = EMPTY_CLASS_ARRAY)
                    ?.let { it as Constructor<*> }?.takeIf { it.makeAccessible() }
            }
        }
        return cachedValue(
            bucket.constructors,
            bucket.negativeConstructors,
            ConstructorKey(declaringClass, parameterTypes.toList()),
            MAX_CACHED_MEMBERS
        ) {
            firstMember(declaringClass, MemberKind.CONSTRUCTOR, parameterTypes = parameterTypes)
                ?.let { it as Constructor<*> }?.takeIf { it.makeAccessible() }
        }
    }

    /** 解析当前类声明的构造器集合，供参数结构会随宿主版本漂移的 Hook 点使用。 */
    fun declaredConstructors(
        declaringClass: Class<*>,
        makeAccessible: Boolean = false,
        predicate: (Constructor<*>) -> Boolean = { true }
    ): List<Constructor<*>> {
        val bucket = cacheableBucketOrNull(declaringClass.classLoader)
        val all = if (bucket == null) {
            uncachedListOrNull { rawMembers(declaringClass, MemberKind.CONSTRUCTOR).map { it as Constructor<*> } } ?: emptyList()
        } else {
            cachedList(bucket.constructorCollections, declaringClass, MAX_CACHED_COLLECTIONS) {
                rawMembers(declaringClass, MemberKind.CONSTRUCTOR).map { it as Constructor<*> }
            }
        }
        return all.asSequence()
            .filter(predicate)
            .filter { !makeAccessible || it.makeAccessible() }
            .toList()
    }

    private class IncompleteMemberLookup(status: ResolutionStatus) : IllegalStateException("Incomplete member lookup: $status")

    private fun Member.ensureAccessible(allowPublicFallback: Boolean): Boolean =
        makeAccessible() || (allowPublicFallback && isPublic && declaringClass.isPublic)

    private fun selectMostSpecificMethod(members: List<Member>): Method? {
        if (members.isEmpty()) return null
        if (members.size == 1) return members[0] as Method
        var best = members[0] as Method
        for (index in 1 until members.size) {
            val candidate = members[index] as Method
            if (best.isBridge && !candidate.isBridge) {
                best = candidate
            } else if (best.isBridge == candidate.isBridge &&
                best.returnType != candidate.returnType &&
                best.returnType.isAssignableFrom(candidate.returnType)
            ) {
                best = candidate
            }
        }
        return best
    }

    private fun firstMember(
        owner: Class<*>,
        kind: MemberKind,
        name: String? = null,
        parameterTypes: Array<out Class<*>>? = null,
        hierarchy: Hierarchy = Hierarchy.DECLARED
    ): Member? {
        if (Thread.currentThread().isInterrupted) throw IncompleteMemberLookup(ResolutionStatus.CANCELLED)
        // 已实测性能约束：对已知精确签名（方法名+精确参数 / 字段名 / 构造器精确参数）的定位，
        // 经 MeguvizRef CodeScope 会调用 Class.getDeclaredMethods() 全量枚举并触发 ART 解析
        // 类内数百个无关方法的参数类型与缺页中断；在统一 KavaMemberLookup 边界内直走 JVM/ART
        // O(log N) 精确查询（仅 SecurityException 时回退 CodeScope），保持完全等价的语义与正负缓存。
        val exact = resolveExactDirectMember(owner, kind, name, parameterTypes, hierarchy)
        if (exact !== EXACT_LOOKUP_UNHANDLED) return exact as Member?
        if (BuildConfig.MEGUVIZ_LEGACY_LOOKUP) {
            if (hierarchy == Hierarchy.JAVA_PUBLIC) {
                return when (kind) {
                    MemberKind.METHOD -> {
                        val methodName = name ?: return null
                        val params = parameterTypes ?: EMPTY_CLASS_ARRAY
                        val matches = owner.methods.filter { it.name == methodName && it.parameterTypes.contentEquals(params) }
                        selectMostSpecificMethod(matches)
                    }
                    MemberKind.FIELD -> try {
                        owner.getField(name ?: return null)
                    } catch (_: NoSuchFieldException) {
                        null
                    }
                    MemberKind.CONSTRUCTOR -> null
                }
            }
            val owners = if (hierarchy == Hierarchy.SUPERCLASSES) generateSequence(owner) { it.superclass } else sequenceOf(owner)
            for (type in owners) {
                val found = platformMembers(type, kind).firstOrNull { member ->
                    (name == null || member.name == name) && (parameterTypes == null || when (member) {
                        is Method -> member.parameterTypes.contentEquals(parameterTypes)
                        is Constructor<*> -> member.parameterTypes.contentEquals(parameterTypes)
                        else -> false
                    })
                }
                if (found != null) return found
            }
            return null
        }
        return withMemberScope(owner.classLoader) { scope ->
            if (hierarchy == Hierarchy.JAVA_PUBLIC && kind == MemberKind.METHOD) {
                val query = QuerySpec.builder(owner, kind)
                    .hierarchy(Hierarchy.JAVA_PUBLIC)
                    .selection(Selection.ALL)
                    .resultLimit(16384)
                name?.let(query::name)
                parameterTypes?.let { query.parameters(*it) }
                val result = scope.resolveRaw(query.build())
                return@withMemberScope when (result.status()) {
                    ResolutionStatus.ALL_MATCHES, ResolutionStatus.RESOLVED -> selectMostSpecificMethod(result.members())
                    ResolutionStatus.NOT_FOUND_IN_VISIBLE_UNIVERSE, ResolutionStatus.UNAVAILABLE -> null
                    else -> throw IncompleteMemberLookup(result.status())
                }
            }
            val query = QuerySpec.builder(owner, kind).selection(Selection.FIRST)
            name?.let(query::name)
            parameterTypes?.let { query.parameters(*it) }
            if (hierarchy != Hierarchy.DECLARED) query.hierarchy(hierarchy)
            val result = scope.resolveRaw(query.build())
            when (result.status()) {
                ResolutionStatus.RESOLVED -> result.members().single()
                ResolutionStatus.NOT_FOUND_IN_VISIBLE_UNIVERSE, ResolutionStatus.UNAVAILABLE -> null
                else -> throw IncompleteMemberLookup(result.status())
            }
        }
    }

    private val EXACT_LOOKUP_UNHANDLED = Any()

    private fun resolveDeclaredMethodDisambiguated(
        owner: Class<*>,
        name: String,
        parameterTypes: Array<out Class<*>>
    ): Method? = selectMostSpecificMethod(
        owner.declaredMethods.filter { it.name == name && it.parameterTypes.contentEquals(parameterTypes) }
    )

    private fun resolveSuperclassMethodDirect(
        owner: Class<*>,
        name: String,
        parameterTypes: Array<out Class<*>>
    ): Method? {
        var current: Class<*>? = owner
        var bridgeFallback: Method? = null
        while (current != null) {
            if (Thread.currentThread().isInterrupted) throw IncompleteMemberLookup(ResolutionStatus.CANCELLED)
            val found = try {
                val direct = current.getDeclaredMethod(name, *parameterTypes)
                if (direct.isBridge) resolveDeclaredMethodDisambiguated(current, name, parameterTypes) ?: direct else direct
            } catch (_: NoSuchMethodException) {
                null
            }
            if (found != null) {
                if (!found.isBridge) return found
                if (bridgeFallback == null) bridgeFallback = found
            }
            current = current.superclass
        }
        return bridgeFallback
    }

    private fun resolveExactDirectMember(
        owner: Class<*>,
        kind: MemberKind,
        name: String?,
        parameterTypes: Array<out Class<*>>?,
        hierarchy: Hierarchy
    ): Any? = try {
        when (hierarchy) {
            Hierarchy.DECLARED -> when (kind) {
                MemberKind.METHOD -> if (name != null && parameterTypes != null) {
                    try {
                        val direct = owner.getDeclaredMethod(name, *parameterTypes)
                        if (direct.isBridge) resolveDeclaredMethodDisambiguated(owner, name, parameterTypes) ?: direct else direct
                    } catch (_: NoSuchMethodException) {
                        null
                    }
                } else {
                    EXACT_LOOKUP_UNHANDLED
                }
                MemberKind.FIELD -> if (name != null) {
                    try {
                        owner.getDeclaredField(name)
                    } catch (_: NoSuchFieldException) {
                        null
                    }
                } else {
                    EXACT_LOOKUP_UNHANDLED
                }
                MemberKind.CONSTRUCTOR -> if (parameterTypes != null) {
                    try {
                        owner.getDeclaredConstructor(*parameterTypes)
                    } catch (_: NoSuchMethodException) {
                        null
                    }
                } else {
                    EXACT_LOOKUP_UNHANDLED
                }
            }
            Hierarchy.SUPERCLASSES -> when (kind) {
                MemberKind.METHOD -> if (name != null && parameterTypes != null) {
                    resolveSuperclassMethodDirect(owner, name, parameterTypes)
                } else {
                    EXACT_LOOKUP_UNHANDLED
                }
                MemberKind.FIELD -> if (name != null) {
                    var current: Class<*>? = owner
                    var found: Field? = null
                    while (current != null && found == null) {
                        if (Thread.currentThread().isInterrupted) throw IncompleteMemberLookup(ResolutionStatus.CANCELLED)
                        found = try {
                            current.getDeclaredField(name)
                        } catch (_: NoSuchFieldException) {
                            null
                        }
                        current = current.superclass
                    }
                    found
                } else {
                    EXACT_LOOKUP_UNHANDLED
                }
                MemberKind.CONSTRUCTOR -> EXACT_LOOKUP_UNHANDLED
            }
            Hierarchy.JAVA_PUBLIC -> when (kind) {
                MemberKind.METHOD -> if (name != null && parameterTypes != null) {
                    try {
                        val direct = owner.getMethod(name, *parameterTypes)
                        // 同返回类型合成桥接方法（如 package-private 父类公共方法在 public 子类生成的 bridge）
                        // 回退到完整消歧路径（CodeScope / selectMostSpecificMethod），确保优先返回非 bridge 真实方法。
                        if (direct.isBridge) EXACT_LOOKUP_UNHANDLED else direct
                    } catch (_: NoSuchMethodException) {
                        null
                    }
                } else {
                    EXACT_LOOKUP_UNHANDLED
                }
                MemberKind.FIELD -> if (name != null) {
                    try {
                        owner.getField(name)
                    } catch (_: NoSuchFieldException) {
                        null
                    }
                } else {
                    EXACT_LOOKUP_UNHANDLED
                }
                MemberKind.CONSTRUCTOR -> EXACT_LOOKUP_UNHANDLED
            }
        }
    } catch (_: SecurityException) {
        EXACT_LOOKUP_UNHANDLED
    }

    /** Exported members are intentionally owned by the existing BIL caches after the short scope closes. */
    private fun rawMembers(
        owner: Class<*>,
        kind: MemberKind,
        name: String? = null,
        parameterTypes: Array<out Class<*>>? = null,
        includeSuperclasses: Boolean = false
    ): List<Member> {
        if (Thread.currentThread().isInterrupted) throw IncompleteMemberLookup(ResolutionStatus.CANCELLED)
        if (BuildConfig.MEGUVIZ_LEGACY_LOOKUP) return platformMembers(owner, kind)
        return withMemberScope(owner.classLoader) { scope ->
            val query = QuerySpec.builder(owner, kind).selection(Selection.ALL).resultLimit(16384)
            name?.let(query::name)
            parameterTypes?.let { query.parameters(*it) }
            if (includeSuperclasses) query.hierarchy(Hierarchy.SUPERCLASSES)
            val result = scope.resolveRaw(query.build())
            if (!result.receipt().coverage().complete()) throw IncompleteMemberLookup(result.status())
            result.members()
        }
    }

    private fun platformMembers(owner: Class<*>, kind: MemberKind): List<Member> = when (kind) {
        MemberKind.METHOD -> owner.declaredMethods.toList()
        MemberKind.FIELD -> owner.declaredFields.toList()
        MemberKind.CONSTRUCTOR -> owner.declaredConstructors.toList()
    }

    fun diagnostics(): Diagnostics {
        var cachedClasses = 0
        var cachedMethods = 0
        var cachedFields = 0
        var cachedConstructors = 0
        var cachedMemberCollections = 0
        fun accumulate(bucket: LoaderCache) {
            cachedClasses += bucket.classes.size + bucket.negativeClasses.size
            cachedMethods += bucket.methods.size + bucket.zeroArgMethods.size +
                bucket.negativeMethods.size + bucket.negativeZeroArgMethods.size
            cachedFields += bucket.fields.size + bucket.negativeFields.size
            cachedConstructors += bucket.constructors.size + bucket.zeroArgConstructors.size +
                bucket.negativeConstructors.size + bucket.negativeZeroArgConstructors.size
            cachedMemberCollections += bucket.methodCollections.size +
                bucket.fieldCollections.size + bucket.constructorCollections.size
        }
        accumulate(bootCache)
        val buckets = synchronized(loaderCaches) { loaderCaches.values.toList() }
        for (bucket in buckets) accumulate(bucket)
        return Diagnostics(
            cacheHits = cacheHits.get(),
            cacheMisses = cacheMisses.get(),
            lookupFailures = lookupFailures.get(),
            cachedClasses = cachedClasses,
            cachedMethods = cachedMethods,
            cachedFields = cachedFields,
            cachedConstructors = cachedConstructors,
            cachedMemberCollections = cachedMemberCollections
        )
    }

    /** 清空全部已缓存的负查询结果（如 Tinker/热更新追加 dexElements 后），保留正缓存命中结果。 */
    internal fun clearNegativeCaches() {
        bootCache.clearNegative()
        lastLoaderSlot?.cache?.clearNegative()
        val buckets = synchronized(loaderCaches) { loaderCaches.values.toList() }
        for (bucket in buckets) {
            bucket.clearNegative()
        }
    }

    /** 仅供单元测试隔离状态；生产进程不清空稳定的 Class/Member 缓存。 */
    internal fun resetForTests() {
        lastLoaderSlot = null
        hostLoaderRef = null
        bootCache.clear()
        synchronized(loaderCaches) {
            loaderCaches.values.forEach(LoaderCache::clear)
            loaderCaches.clear()
        }
        cacheHits.set(0)
        cacheMisses.set(0)
        lookupFailures.set(0)
    }
}
