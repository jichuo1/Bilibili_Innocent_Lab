package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.freecopy

import android.content.Context
import android.database.ContentObserver
import android.provider.Settings
import android.view.View
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.CommentComposeViewAccess
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstallResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 9.11+ KMP/Compose 评论二级回复抽屉进场动画恢复桥。
 *
 * 宿主自 9.11 起在 KMP/Compose 评论区（`kntr.common.comment.page.ui.SubPageRoute` ->
 * `CommentSectionSubPage` -> `SubPageSwipeDismissContainer`）内以 `SubPageDismissState(d=0f, f=null)`
 * 直接挂载二级回复/对话子页，未配置进场 `AnimatedVisibility` 或初始位移，导致点击「共 N 条回复 >」
 * 时直接闪现到展开样式（区别于旧原生 `comment3` `CommentDetailLayer` 的底部滑入动画）。
 *
 * 本桥在安装期纯反射预解析宿主未混淆协程锚点
 * `kntr.common.comment.page.ui.SubPageSwipeDismissContainerKt$SubPageSwipeDismissContainer$3$1$1`
 * 及其关联的 `SubPageDismissState`、`SubPageReleaseTarget(float, boolean)` 与 7/8 参容器 Composable。
 * 仅在全新子页实例首次进入组合前（`WeakHashMap` 一次性标记，且仅当无外部 `swipeReporter`、
 * 宿主初始位移为 `0f`、无已有目标动画且系统动画缩放 `> 0` 时）预置 `d = 容器高度` 并写入
 * `f = SubPageReleaseTarget(0f, false)`，直接复用宿主自身的 `graphicsLayer.translationY`
 * 与 `LaunchedEffect(target)`（`tween(250ms)`）完成顺滑底部滑入，结束后由宿主自动清零回位。
 */
internal object CommentComposeSubPageAnimBridge {
    private const val TARGET_PACKAGE = "tv.danmaku.bili"
    private const val PAGE_UI_PACKAGE = "kntr.common.comment.page.ui"
    private const val FALLBACK_HEIGHT_FRACTION = 0.65f
    internal const val HOOK_ID = "comment.compose.subpage.enter_anim"
    internal const val ANCHOR_COROUTINE =
        "$PAGE_UI_PACKAGE.SubPageSwipeDismissContainerKt\$SubPageSwipeDismissContainer\$3\$1\$1"

    internal data class AbiNames(
        val anchorCoroutine: String = ANCHOR_COROUTINE,
        val mutableFloatState: String = "androidx.compose.runtime.MutableFloatState",
        val mutableState: String = "androidx.compose.runtime.MutableState",
        val modifier: String = "androidx.compose.ui.Modifier",
        val composer: String = "androidx.compose.runtime.Composer",
        val function0: String = "kotlin.jvm.functions.Function0",
        val function3: String = "kotlin.jvm.functions.Function3",
        val composableLambda: String = "androidx.compose.runtime.internal.ComposableLambda",
        val composeRuntimePrefix: String = "androidx.compose.runtime."
    )

    internal class ResolvedAbi(
        val containerMethod: Method,
        val dismissStateIndex: Int,
        val composerIndex: Int,
        val offsetField: Field,
        val targetField: Field,
        val swipeReporterField: Field?,
        val getFloatValue: Method,
        val setFloatValue: Method,
        val getStateValue: Method,
        val setStateValue: Method,
        val releaseTargetCtor: Constructor<*>,
        val viewReader: (Any) -> View?
    )

    private val installed = AtomicBoolean(false)
    private val animatorScaleObserverRegistered = AtomicBoolean(false)
    @Volatile
    private var cachedAnimatorScale: Float = Float.NaN
    private val seenStates: MutableMap<Any, Boolean> =
        Collections.synchronizedMap(WeakHashMap())

    /**
     * 在后台线程预热系统动画缩放并注册 ContentObserver，避免在 Compose 组合热路径中执行同步 Binder IPC。
     */
    fun warmAnimatorScaleCache(context: Context?) {
        val appContext = context?.applicationContext ?: context ?: return
        if (!animatorScaleObserverRegistered.compareAndSet(false, true)) return
        Thread(
            HostThreadGuard.runnable("comment.compose.subpage.anim_scale_warm") {
                val resolver = runCatching { appContext.contentResolver }.getOrNull() ?: return@runnable
                cachedAnimatorScale = readAnimatorDurationScale(resolver)
                runCatching {
                    val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE) ?: return@runCatching
                    resolver.registerContentObserver(uri, false, object : ContentObserver(null) {
                        override fun onChange(selfChange: Boolean) {
                            HostThreadGuard.run("comment.compose.subpage.anim_scale_change") {
                                cachedAnimatorScale = readAnimatorDurationScale(resolver)
                            }
                        }
                    })
                }
            },
            "bil-subpage-anim-scale"
        ).apply { isDaemon = true }.start()
    }

    internal fun resetAnimatorScaleCacheForTest() {
        cachedAnimatorScale = Float.NaN
        animatorScaleObserverRegistered.set(false)
    }

    private fun readAnimatorDurationScale(resolver: android.content.ContentResolver): Float =
        runCatching {
            Settings.Global.getFloat(
                resolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1.0f
            )
        }.getOrDefault(1.0f)

    fun install(environment: HookEnvironment): FeatureInstallResult {
        if (environment.processName != TARGET_PACKAGE) {
            return FeatureInstallResult.Skipped("non-main-process")
        }
        val loader = environment.classLoader
            ?: return FeatureInstallResult.Skipped("missing-class-loader")
        if (KavaMemberLookup.classOrNull(loader, ANCHOR_COROUTINE) == null) {
            return FeatureInstallResult.Skipped("not-applicable-host")
        }
        if (!installed.compareAndSet(false, true)) {
            return FeatureInstallResult.Skipped("already-installed")
        }
        val viewAccess = CommentComposeViewAccess.resolve(loader) ?: run {
            installed.set(false)
            return FeatureInstallResult.Skipped("missing-local-view")
        }
        val abi = resolveAbi(loader, viewReader = viewAccess::read) ?: run {
            installed.set(false)
            return FeatureInstallResult.Skipped("missing-subpage-abi")
        }
        return runCatching {
            environment.registrar.exact(
                HOOK_ID,
                abi.containerMethod.declaringClass,
                abi.containerMethod.name,
                *abi.containerMethod.parameterTypes
            ) {
                before {
                    runCatching {
                        val dismissState = argOrNull(abi.dismissStateIndex) ?: return@runCatching
                        val composer = argOrNull(abi.composerIndex) ?: return@runCatching
                        prepareEnterAnimation(
                            abi = abi,
                            dismissState = dismissState,
                            composer = composer,
                            seen = seenStates
                        )
                    }.onFailure {
                        environment.logError(
                            "comment_compose_subpage_anim_runtime",
                            "[BIL] 二级回复抽屉进场动画预置失败，已安全回退宿主默认行为"
                        )
                    }
                }
            }
            FeatureInstallResult.Installed(1, complete = true)
        }.onFailure {
            installed.set(false)
            environment.logError(
                "comment_compose_subpage_anim_register",
                "[BIL] 二级回复抽屉进场动画桥注册失败"
            )
        }.getOrElse {
            FeatureInstallResult.Skipped("registration-failed")
        }
    }

    internal fun resolveAbi(
        loader: ClassLoader,
        names: AbiNames = AbiNames(),
        candidateOwners: List<String>? = null,
        viewReader: (Any) -> View?
    ): ResolvedAbi? = runCatching {
        val anchorClass = KavaMemberLookup.classOrNull(loader, names.anchorCoroutine)
            ?: return@runCatching null
        val anchorFields = KavaMemberLookup.declaredFields(anchorClass).filterNot { it.isStatic }

        val dismissStateClass = resolveDismissStateClass(anchorFields, names)
            ?: return@runCatching null
        val releaseTargetClass = resolveReleaseTargetClass(anchorFields, dismissStateClass)
            ?: return@runCatching null
        val releaseTargetCtor = KavaMemberLookup.constructorOrNull(
            releaseTargetClass,
            Float::class.javaPrimitiveType!!,
            Boolean::class.javaPrimitiveType!!
        ) ?: return@runCatching null

        val stateFields = KavaMemberLookup.declaredFields(dismissStateClass, makeAccessible = true)
            .filterNot { it.isStatic }
        val offsetField = stateFields.singleOrNull { it.type.name == names.mutableFloatState }
            ?: return@runCatching null
        val targetField = stateFields.singleOrNull { it.type.name == names.mutableState }
            ?: return@runCatching null
        val extraObjectFields = stateFields.filter { field ->
            field != offsetField &&
                field != targetField &&
                !field.type.isPrimitive &&
                !field.type.name.startsWith(names.composeRuntimePrefix)
        }
        if (extraObjectFields.size > 1) return@runCatching null
        val swipeReporterField = extraObjectFields.singleOrNull()

        val getFloatValue = resolveHierarchyMethod(offsetField.type, "getFloatValue")
            ?.takeIf { it.returnType == Float::class.javaPrimitiveType }
            ?: return@runCatching null
        val setFloatValue = resolveHierarchyMethod(
            offsetField.type,
            "setFloatValue",
            Float::class.javaPrimitiveType!!
        ) ?: return@runCatching null
        val getStateValue = resolveHierarchyMethod(targetField.type, "getValue")
            ?: return@runCatching null
        val setStateValue = resolveHierarchyMethod(
            targetField.type,
            "setValue",
            Any::class.java
        ) ?: return@runCatching null

        val containerMethod = findContainerMethod(
            loader = loader,
            anchorClass = anchorClass,
            dismissStateClass = dismissStateClass,
            names = names,
            explicitOwners = candidateOwners
        ) ?: return@runCatching null

        ResolvedAbi(
            containerMethod = containerMethod,
            dismissStateIndex = 2,
            composerIndex = 5,
            offsetField = offsetField,
            targetField = targetField,
            swipeReporterField = swipeReporterField,
            getFloatValue = getFloatValue,
            setFloatValue = setFloatValue,
            getStateValue = getStateValue,
            setStateValue = setStateValue,
            releaseTargetCtor = releaseTargetCtor,
            viewReader = viewReader
        )
    }.getOrNull()

    internal fun prepareEnterAnimation(
        abi: ResolvedAbi,
        dismissState: Any,
        composer: Any,
        seen: MutableMap<Any, Boolean>,
        animationEnabledProvider: (View) -> Boolean = ::isSystemAnimationEnabled,
        startOffsetProvider: (View) -> Float? = ::resolveViewStartOffsetPx
    ): Boolean {
        if (seen.putIfAbsent(dismissState, true) != null) return false
        if (abi.swipeReporterField != null && abi.swipeReporterField.get(dismissState) != null) {
            return false
        }
        val offsetState = abi.offsetField.get(dismissState) ?: return false
        val targetState = abi.targetField.get(dismissState) ?: return false
        val currentOffset = (abi.getFloatValue.invoke(offsetState) as? Float) ?: return false
        val currentTarget = abi.getStateValue.invoke(targetState)
        if (currentOffset != 0f || currentTarget != null) return false

        val anchorView = abi.viewReader(composer) ?: return false
        if (!animationEnabledProvider(anchorView)) return false
        val startOffsetPx = startOffsetProvider(anchorView) ?: return false
        if (!startOffsetPx.isFinite() || startOffsetPx <= 0f) return false

        val enterTarget = abi.releaseTargetCtor.newInstance(0f, false)
        abi.setFloatValue.invoke(offsetState, startOffsetPx)
        abi.setStateValue.invoke(targetState, enterTarget)
        return true
    }

    internal fun resolveStartOffsetPx(viewHeightPx: Int, displayHeightPx: Int): Float? {
        val raw = when {
            viewHeightPx > 0 -> viewHeightPx.toFloat()
            displayHeightPx > 0 -> displayHeightPx * FALLBACK_HEIGHT_FRACTION
            else -> return null
        }
        val clamped = if (displayHeightPx > 0) raw.coerceAtMost(displayHeightPx.toFloat()) else raw
        return clamped.takeIf { it.isFinite() && it > 0f }
    }

    internal fun isSystemAnimationEnabled(view: View): Boolean {
        val cached = cachedAnimatorScale
        if (cached.isFinite()) return cached > 0f
        val resolver = runCatching { view.context?.contentResolver }.getOrNull() ?: return true
        val scale = readAnimatorDurationScale(resolver)
        cachedAnimatorScale = scale
        return scale.isFinite() && scale > 0f
    }

    private fun resolveViewStartOffsetPx(view: View): Float? {
        val displayHeight = runCatching {
            view.resources?.displayMetrics?.heightPixels ?: 0
        }.getOrDefault(0)
        return resolveStartOffsetPx(view.height, displayHeight)
    }

    private fun resolveHierarchyMethod(
        root: Class<*>,
        name: String,
        vararg params: Class<*>
    ): Method? {
        val queue = ArrayDeque<Class<*>>()
        val visited = HashSet<Class<*>>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (!visited.add(current)) continue
            KavaMemberLookup.methodOrNull(current, name, *params)?.let { return it }
            current.superclass?.let(queue::add)
            current.interfaces.forEach(queue::add)
        }
        return null
    }

    private fun resolveDismissStateClass(anchorFields: List<Field>, names: AbiNames): Class<*>? {
        val named = anchorFields.singleOrNull { it.name == "\$dismissState" }?.type
        if (named != null && hasDismissStateShape(named, names)) return named
        return anchorFields
            .map { it.type }
            .distinct()
            .singleOrNull { hasDismissStateShape(it, names) }
    }

    private fun hasDismissStateShape(type: Class<*>, names: AbiNames): Boolean {
        if (type.isPrimitive || type.isInterface || type.isArray) return false
        val fields = KavaMemberLookup.declaredFields(type).filterNot { it.isStatic }
        return fields.count { it.type.name == names.mutableFloatState } == 1 &&
            fields.count { it.type.name == names.mutableState } == 1
    }

    private fun resolveReleaseTargetClass(
        anchorFields: List<Field>,
        dismissStateClass: Class<*>
    ): Class<*>? {
        val named = anchorFields.singleOrNull { it.name == "\$target" }?.type
        if (named != null && hasReleaseTargetShape(named)) return named
        return anchorFields
            .map { it.type }
            .distinct()
            .filter { it != dismissStateClass }
            .singleOrNull { hasReleaseTargetShape(it) }
    }

    private fun hasReleaseTargetShape(type: Class<*>): Boolean {
        if (type.isPrimitive || type.isInterface || type.isArray) return false
        return KavaMemberLookup.constructorOrNull(
            type,
            Float::class.javaPrimitiveType!!,
            Boolean::class.javaPrimitiveType!!
        ) != null
    }

    private fun findContainerMethod(
        loader: ClassLoader,
        anchorClass: Class<*>,
        dismissStateClass: Class<*>,
        names: AbiNames,
        explicitOwners: List<String>?
    ): Method? {
        if (explicitOwners != null) {
            return findUniqueContainerMethod(loader, explicitOwners, dismissStateClass, names)
        }
        val directOwners = buildList {
            anchorClass.enclosingClass?.name?.let(::add)
            add("$PAGE_UI_PACKAGE.SubPageSwipeDismissContainerKt")
        }.distinct()
        findUniqueContainerMethod(loader, directOwners, dismissStateClass, names)?.let { return it }

        val lowerSingle = ('a'..'z').map { "$PAGE_UI_PACKAGE.$it" }
        findUniqueContainerMethod(loader, lowerSingle, dismissStateClass, names)?.let { return it }

        val extended = buildList {
            for (c in 'A'..'Z') add("$PAGE_UI_PACKAGE.${c}1")
            for (c in 'A'..'Z') add("$PAGE_UI_PACKAGE.${c}2")
            for (c in 'A'..'Z') add("$PAGE_UI_PACKAGE.$c")
            for (c in 'a'..'z') add("$PAGE_UI_PACKAGE.${c}1")
            for (c in 'a'..'z') add("$PAGE_UI_PACKAGE.${c}2")
        }
        return findUniqueContainerMethod(loader, extended, dismissStateClass, names)
    }

    private fun findUniqueContainerMethod(
        loader: ClassLoader,
        ownerClassNames: List<String>,
        dismissStateClass: Class<*>,
        names: AbiNames
    ): Method? {
        val matches = ownerClassNames.flatMap { className ->
            val owner = KavaMemberLookup.classOrNull(loader, className) ?: return@flatMap emptyList()
            KavaMemberLookup.declaredMethods(owner).filter { method ->
                matchesContainerMethod(method, dismissStateClass, names)
            }
        }
        return matches.singleOrNull()
    }

    private fun matchesContainerMethod(
        method: Method,
        dismissStateClass: Class<*>,
        names: AbiNames
    ): Boolean {
        if (!method.isStatic || method.isBridge || method.isSynthetic) return false
        if (method.returnType != Void.TYPE) return false
        val params = method.parameterTypes
        if (params.size !in 7..8) return false
        return params[0].name == names.function0 &&
            params[1] == Long::class.javaPrimitiveType &&
            params[2] == dismissStateClass &&
            params[3].name == names.modifier &&
            (params[4].name == names.function3 || params[4].name == names.composableLambda) &&
            params[5].name == names.composer &&
            params[6] == Int::class.javaPrimitiveType &&
            (params.size == 7 || params[7] == Int::class.javaPrimitiveType)
    }
}
