// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.app.Activity
import android.app.Instrumentation
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isSubclassOf
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

/**
 * 竖屏视频（Story）强制进入普通视频详情页的多层协同安装器（覆盖 8.84 – 9.23+）。
 *
 * 1. 前置路由边界（`BLRouter.newCall` + `BRouter.launch`）：在宿主路由匹配与拦截器链
 *    之前把明确带有视频身份的 Story 路由规范化为干净的 `bilibili://video/{id}`，并清除
 *    `router=story` / `type=story` 属性。这样宿主原生执行 `PreloadInterceptor`（真实预加载
 *    令牌）、`UnitedDetailInterceptor` 及 9.22+ `theseus2` KMP 详情页分发，同时彻底绕开
 *    9.22+ KMP Story 的 `experimental-bilibili://story` 重定向与 `VertexActivity` 缺 `data` 盲区。
 * 2. Activity 启动安全网（`Instrumentation.execStartActivity`）：兜底未经过 `BLRouter` /
 *    `BRouter` 入口（或被内部拦截器二次跳转）的启动，兼容 `experimental-bilibili://story*`、
 *    `VertexActivity` 的 `blrouter.pureurl`、BV-only 及无 `cid` 的 `United` 详情页契约。
 * 3. 自动 Story 抑制（`PlayConfig` + `KPlayConfig`）：屏蔽横屏/详情页自动升格为 Story，
 *    同时通过 `from_spmid == united.player-video-detail.0.0` 精确保留用户手动点详情页"竖屏"按钮。
 * 4. `IntentHandlerActivity` 入口清理：剥离外部深链中的 `-Arouter=story` / `-Atype=story`。
 */
internal class HomeVerticalDetailFeatureInstaller(
    private val enabled: Boolean,
    private val points: VersionAdapter.HomeRecommendFeedPoints?
) : FeatureInstaller {

    override val id: String = ID

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!enabled) {
            environment.reportStatus(CHANNEL_STATUS, "disabled")
            return FeatureInstallResult.Skipped("disabled")
        }
        if (environment.processName != TARGET_PACKAGE) {
            return FeatureInstallResult.Skipped("non-main-process")
        }
        val backends = resolveBackends(environment)
        val blRouter = installBLRouterEntry(environment)
        val bRouter = installBRouterEntry(environment)
        if (backends.isEmpty() && blRouter.installed == 0 && bRouter.installed == 0) {
            return missing(environment, "missing-detail-activity")
        }
        val instrumentationCount = if (backends.isNotEmpty()) {
            installActivityLaunchBoundary(environment, backends)
        } else {
            0
        }
        if (instrumentationCount == 0 && blRouter.installed == 0 && bRouter.installed == 0) {
            return missing(environment, "no-safe-activity-launch-hook-point")
        }
        val playConfig = installPlayConfigStorySuppression(environment)
        val intentSanitizer = installIntentHandlerSanitizer(environment)
        val layered = blRouter.installed + bRouter.installed +
            playConfig.installed + intentSanitizer.installed
        val installed = instrumentationCount + layered
        // 分母只算这个宿主上确实存在的落点：BLRouter/BRouter/PlayConfig/KPlayConfig/Intent 入口
        // 不存在的老宿主不算缺；存在却注册失败必须让 complete 掉成 false 并报 partial。
        val expected = blRouter.expected + bRouter.expected +
            playConfig.expected + intentSanitizer.expected
        val complete = layered == expected && (backends.isEmpty() || instrumentationCount > 0)
        val status = layerStatus(layered, expected)

        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ADAPTED)
        environment.reportStatus(CHANNEL_STATUS, status)
        environment.logInfo(
            "home_vertical_ok",
            "[BIL] 竖屏视频普通详情路由已安装，backend=" +
                backends.joinToString("+") { it.name.lowercase() }.ifEmpty { "router-only" } +
                ",blRouter=${blRouter.installed}/${blRouter.expected}" +
                ",bRouter=${bRouter.installed}/${bRouter.expected}" +
                ",instrumentation=$instrumentationCount" +
                ",playConfig=${playConfig.installed}/${playConfig.expected}" +
                ",intentSanitizer=${intentSanitizer.installed}/${intentSanitizer.expected}" +
                ",status=$status"
        )
        return FeatureInstallResult.Installed(installed, complete = complete)
    }

    /**
     * 按偏好顺序返回宿主实际存在的后端。
     *
     * 之前只取第一个匹配并固化到整个进程：United 的任一前置条件不满足就直接放行，即使宿主
     * 同时具备旧详情页也没有第二次机会。现在保留完整列表，由每个 Intent 自行降级。
     */
    private fun resolveBackends(environment: HookEnvironment): List<HomeVerticalDetailBackend> {
        val loader = environment.classLoader ?: return emptyList()
        return HomeVerticalDetailBackend.entries.filter { backend ->
            val activityClass = KavaMemberLookup.classOrNull(loader, backend.activityClassName)
            activityClass != null && activityClass isSubclassOf classOf<Activity>() &&
                (!backend.requiresOnCreate || declaresOnCreate(activityClass))
        }
    }

    /**
     * 禁止宿主把横屏普通播放自动提升为 Story，不改变用户主动进入 Story 页的其它开关。
     *
     * 宿主读这两个开关的类**随版本换了**：≤9.12 的消费端调 Java protobuf `PlayConfig`，9.13 起
     * 全部改调 Kotlin 序列化版 `KPlayConfig`（2026-09-30 用 dexq 对 8.84–9.14 六个宿主做调用点
     * 矩阵：Java getter 的非 Builder 调用点 9.10.0 还有 3 个、9.13.0 / 9.14.0 是 0，`KPlayConfig`
     * 反之）。只 Hook Java 版在 9.13+ 上会"注册成功、永不触发"，所以两套都装，各自按类名判存。
     */
    private fun installPlayConfigStorySuppression(environment: HookEnvironment): HookLayerCoverage {
        val loader = environment.classLoader ?: return HookLayerCoverage(0, 0)
        val java = installPlayConfigGetters(
            environment, loader, "play_config", PLAY_CONFIG_CLASS, BOOL_VALUE_CLASS
        ) { boolValueClass ->
            KavaMemberLookup.methodOrNull(boolValueClass, "getDefaultInstance")
                ?.takeIf { it.isStatic && it.returnType == boolValueClass }
                ?.let { runCatching { it.invoke(null) }.getOrNull() }
        }
        val kotlin = installPlayConfigGetters(
            environment, loader, "k_play_config", K_PLAY_CONFIG_CLASS, K_BOOL_VALUE_CLASS
        ) { boolValueClass ->
            // kotlinx.serialization 数据类：优先无参默认值构造，回退带显式 Boolean 默认构造，实测 value=false 才用。
            val instance = runCatching {
                KavaMemberLookup.declaredConstructors(boolValueClass, makeAccessible = true) {
                    it.parameterCount == 0
                }.singleOrNull()?.newInstance()
            }.getOrNull()
                ?: runCatching {
                    KavaMemberLookup.declaredConstructors(boolValueClass, makeAccessible = true) {
                        it.parameterTypes.contentEquals(arrayOf(Boolean::class.javaPrimitiveType))
                    }.singleOrNull()?.newInstance(false)
                }.getOrNull()
            instance?.takeIf { created ->
                KavaMemberLookup.methodOrNull(boolValueClass, "getValue")
                    ?.let { runCatching { it.invoke(created) }.getOrNull() } == false
            }
        }
        return HookLayerCoverage(java.installed + kotlin.installed, java.expected + kotlin.expected)
    }

    /** [defaultValueOf] 返回"开关关闭"的默认实例，返回 null 表示这套类在当前宿主上不可用。 */
    private fun installPlayConfigGetters(
        environment: HookEnvironment,
        loader: ClassLoader,
        tag: String,
        configClassName: String,
        boolValueClassName: String,
        defaultValueOf: (Class<*>) -> Any?
    ): HookLayerCoverage {
        val boolValueClass = KavaMemberLookup.classOrNull(loader, boolValueClassName) ?: return HookLayerCoverage(0, 0)
        val configClass = KavaMemberLookup.classOrNull(loader, configClassName) ?: return HookLayerCoverage(0, 0)
        val defaultValue = defaultValueOf(boolValueClass)
            ?.takeIf(boolValueClass::isInstance)
            ?: return HookLayerCoverage(0, 0)
        var installed = 0
        PLAY_CONFIG_STORY_GETTERS.forEach { methodName ->
            val method = KavaMemberLookup.methodOrNull(configClass, methodName)
                ?.takeIf {
                    !it.isStatic && it.parameterCount == 0 &&
                        it.returnType == boolValueClass
                } ?: return@forEach
            runCatching {
                environment.registrar.exact(
                    "home.vertical.$tag.$methodName",
                    method.declaringClass,
                    method.name
                ) {
                    before {
                        result = defaultValue
                        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
                        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                    }
                }
                installed += 1
            }.onFailure { throwable ->
                environment.logError(
                    "home_vertical_${tag}_$methodName",
                    "[BIL] ${configClass.simpleName} 自动 Story 抑制注册失败($methodName): $throwable"
                )
            }
        }
        return HookLayerCoverage(installed, PLAY_CONFIG_STORY_GETTERS.size)
    }

    /** 该层的"已装上"与"本宿主确实存在的落点数"；后者为 0 表示这一层在此宿主不适用。 */
    private data class HookLayerCoverage(val installed: Int, val expected: Int)

    /**
     * 前置 `BLRouter.newCall` 改写层（8.90 / 9.14 / 9.23 公开签名完全一致）。
     *
     * `BLRouter.routeTo(req, ctx/frag)` 与 `findRouteWithInterceptors(req)` 均直接委托给
     * `newCall(RouteRequest, Context, Fragment, RequestMode, boolean)`。在此处改写发生在
     * 路由匹配与任何拦截器之前，因此不会触碰已匹配的 `RouteInfo` 或引发业务域递归崩溃。
     */
    private fun installBLRouterEntry(environment: HookEnvironment): HookLayerCoverage {
        val loader = environment.classLoader ?: return HookLayerCoverage(0, 0)
        if (KavaMemberLookup.classOrNull(loader, HomeVerticalBLRouterBridge.BLROUTER_CLASS) == null) {
            return HookLayerCoverage(0, 0)
        }
        val bridge = HomeVerticalBLRouterBridge.resolve(loader) ?: run {
            environment.logError(
                "home_vertical_blrouter_unresolved",
                "[BIL] 检测到宿主存在 BLRouter，但前置路由入口签名解析失败"
            )
            return HookLayerCoverage(0, 1)
        }
        return runCatching {
            environment.registrar.exact(
                "home.vertical.blrouter.newCall",
                bridge.newCallMethod.declaringClass,
                bridge.newCallMethod.name,
                *bridge.newCallMethod.parameterTypes
            ) {
                before {
                    val request = args.getOrNull(0) ?: return@before
                    if (!bridge.routeRequestClass.isInstance(request)) return@before
                    val rawUri = bridge.targetUriString(request) ?: return@before
                    val isPotentialStoryUri =
                        HomeVerticalDetailRoutePolicy.isPotentialStoryRouterUri(rawUri)
                    val isVideoRoute = !isPotentialStoryUri &&
                        HomeVerticalDetailRoutePolicy.isVideoDetailRoute(rawUri)
                    if (!isPotentialStoryUri && !isVideoRoute) return@before
                    val (routerAttr, typeAttr) = bridge.readStoryAttributes(request)
                    if (!isPotentialStoryUri &&
                        !routerAttr.equals(HomeVerticalBLRouterBridge.STORY_ATTR_VALUE, ignoreCase = true) &&
                        !typeAttr.equals(HomeVerticalBLRouterBridge.STORY_ATTR_VALUE, ignoreCase = true)
                    ) {
                        return@before
                    }
                    val extras = bridge.readRoutingExtras(request)
                    val outcome = HomeVerticalDetailRoutePolicy.planRouterRewrite(
                        HomeVerticalRouterRequestSnapshot(
                            targetUri = rawUri,
                            routerAttribute = routerAttr,
                            typeAttribute = typeAttr,
                            aid = extras.aid,
                            avid = extras.avid,
                            bvid = extras.bvid,
                            fromSpmid = extras.fromSpmid
                        )
                    )
                    when (outcome) {
                        is HomeVerticalRouterRewriteOutcome.Skipped -> {
                            when (outcome.reason) {
                                HomeVerticalLaunchSkip.NOT_STORY_ROUTE -> return@before
                                HomeVerticalLaunchSkip.DETAIL_PAGE_VERTICAL_SWITCH -> {
                                    logRouterSkipOnce(environment, "blrouter", rawUri, outcome.reason)
                                    return@before
                                }

                                else -> {
                                    environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
                                    logRouterSkipOnce(environment, "blrouter", rawUri, outcome.reason)
                                    return@before
                                }
                            }
                        }

                        is HomeVerticalRouterRewriteOutcome.Planned -> {
                            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
                            val rebuilt = bridge.rebuildRequest(request, outcome.plan.detailUri)
                            if (rebuilt == null) {
                                logRouterSkipOnce(environment, "blrouter", rawUri, null)
                                return@before
                            }
                            args[0] = rebuilt
                            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                            environment.logInfo(
                                "home_vertical_blrouter_rewrite",
                                "[BIL] Story 路由已在 BLRouter 入口改写为普通视频详情路由"
                            )
                        }
                    }
                }
            }
            HookLayerCoverage(1, 1)
        }.getOrElse { throwable ->
            environment.logError(
                "home_vertical_blrouter_failed",
                "[BIL] BLRouter 前置路由入口注册失败: $throwable"
            )
            HookLayerCoverage(0, 1)
        }
    }

    /**
     * 前置 `BRouter`（`kntr.base.router.Router.launch(Uri)`）改写层。
     *
     * 覆盖 9.14–9.23+ KMP 页面（如首页新架构、KMP 推荐与 `theseus2` 导航）直接经 `BRouter`
     * 发起的 `bilibili://story/...` / `experimental-bilibili://story/...` 跳转。仅 Hook
     * `launch(Uri)` 而绝不 Hook `find(Uri)`，避免干扰 `VertexActivity` 内部查找 Compose 入口。
     */
    private fun installBRouterEntry(environment: HookEnvironment): HookLayerCoverage {
        val loader = environment.classLoader ?: return HookLayerCoverage(0, 0)
        val routerClass = KavaMemberLookup.classOrNull(loader, HomeVerticalBRouterBridge.BROUTER_CLASS)
            ?: return HookLayerCoverage(0, 0)
        val uriClass = KavaMemberLookup.classOrNull(loader, HomeVerticalBRouterBridge.BROUTER_URI_CLASS)
            ?: return HookLayerCoverage(0, 0)
        val launchMethod = KavaMemberLookup.declaredMethods(routerClass, makeAccessible = true) {
            it.name == "launch" && !it.isStatic &&
                it.parameterCount == 1 && it.parameterTypes[0] == uriClass
        }.singleOrNull() ?: return HookLayerCoverage(0, 0)
        val bridge = HomeVerticalBRouterBridge.resolve(loader, uriClass, launchMethod) ?: run {
            environment.logError(
                "home_vertical_brouter_unresolved",
                "[BIL] 检测到宿主存在 BRouter.launch，但 Uri 构造器解析失败"
            )
            return HookLayerCoverage(0, 1)
        }
        return runCatching {
            environment.registrar.exact(
                "home.vertical.brouter.launch",
                bridge.launchMethod.declaringClass,
                bridge.launchMethod.name,
                *bridge.launchMethod.parameterTypes
            ) {
                before {
                    val uri = args.getOrNull(0) ?: return@before
                    if (!bridge.uriClass.isInstance(uri)) return@before
                    val rawUri = runCatching { uri.toString() }.getOrNull() ?: return@before
                    if (!HomeVerticalDetailRoutePolicy.isPotentialStoryRouterUri(rawUri)) {
                        return@before
                    }
                    val outcome = HomeVerticalDetailRoutePolicy.planRouterRewrite(
                        HomeVerticalRouterRequestSnapshot(targetUri = rawUri)
                    )
                    when (outcome) {
                        is HomeVerticalRouterRewriteOutcome.Skipped -> {
                            when (outcome.reason) {
                                HomeVerticalLaunchSkip.NOT_STORY_ROUTE -> return@before
                                HomeVerticalLaunchSkip.DETAIL_PAGE_VERTICAL_SWITCH -> {
                                    logRouterSkipOnce(environment, "brouter", rawUri, outcome.reason)
                                    return@before
                                }

                                else -> {
                                    environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
                                    logRouterSkipOnce(environment, "brouter", rawUri, outcome.reason)
                                    return@before
                                }
                            }
                        }

                        is HomeVerticalRouterRewriteOutcome.Planned -> {
                            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
                            val rebuilt = bridge.rewriteUri(uri, outcome.plan.detailUri)
                            if (rebuilt == null) {
                                logRouterSkipOnce(environment, "brouter", rawUri, null)
                                return@before
                            }
                            args[0] = rebuilt
                            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                            environment.logInfo(
                                "home_vertical_brouter_rewrite",
                                "[BIL] Story 路由已在 BRouter 入口改写为普通视频详情路由"
                            )
                        }
                    }
                }
            }
            HookLayerCoverage(1, 1)
        }.getOrElse { throwable ->
            environment.logError(
                "home_vertical_brouter_failed",
                "[BIL] BRouter 前置路由入口注册失败: $throwable"
            )
            HookLayerCoverage(0, 1)
        }
    }

    /**
     * Activity 启动安全网。动态查找 Intent 参数，先复制再构造并校验契约，任何异常均保留
     * 宿主原 Intent。同时识别 9.22+ `VertexActivity` 在 `intent.data == null` 时携带于
     * `blrouter.pureurl` 的 KMP Story 路由。
     */
    private fun installActivityLaunchBoundary(
        environment: HookEnvironment,
        backends: List<HomeVerticalDetailBackend>
    ): Int {
        val candidates = KavaMemberLookup.declaredMethods(
            classOf<Instrumentation>(),
            makeAccessible = true
        ) { method ->
            method.name == "execStartActivity" && !method.isStatic &&
                method.parameterTypes.count { it == classOf<Intent>() } == 1
        }.distinctBy(Method::toGenericString)
        var installed = 0
        candidates.forEachIndexed { index, method ->
            val intentIndex = method.parameterTypes.indexOf(classOf<Intent>())
            if (intentIndex < 0) return@forEachIndexed
            runCatching {
                environment.registrar.exact(
                    "home.vertical.instrumentation.$index",
                    method.declaringClass,
                    method.name,
                    *method.parameterTypes
                ) {
                    before {
                        val intent = args.getOrNull(intentIndex) as? Intent ?: return@before
                        val routeUri = resolveCandidateRouteUri(intent) ?: return@before
                        if (!HomeVerticalDetailRoutePolicy.isStrictStoryVideoRoute(routeUri)) {
                            return@before
                        }
                        val outcome = rewriteIntentSafely(intent, routeUri, backends, environment)
                        // 用户在普通详情页里主动点了播放器右下角"竖屏"（issue #9）：策略层已判定放行，
                        // 让宿主进 Story。这是预期行为而不是"该改没改"，所以不计 OBSERVED，避免诊断里
                        // 出现"观察到却从未应用"；仍走 logSkipOnce 留一条脱敏的 Intent 结构日志。
                        if (outcome is LaunchRewrite.Skipped &&
                            outcome.reason == HomeVerticalLaunchSkip.DETAIL_PAGE_VERTICAL_SWITCH
                        ) {
                            logSkipOnce(environment, intent, routeUri, outcome.reason)
                            return@before
                        }
                        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
                        val applied = when (outcome) {
                            is LaunchRewrite.Applied -> outcome
                            is LaunchRewrite.Skipped -> {
                                logSkipOnce(environment, intent, routeUri, outcome.reason)
                                return@before
                            }
                        }
                        args[intentIndex] = applied.intent
                        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                        environment.logInfo(
                            "home_vertical_activity_launch",
                            "[BIL] Story 视频已在 Activity 启动边界按 " +
                                "${applied.backend.name} 契约改为普通详情页"
                        )
                    }
                }
                installed += 1
            }.onFailure { throwable ->
                environment.logError(
                    "home_vertical_instrumentation_$index",
                    "[BIL] Activity 启动边界注册失败(${method.parameterCount} 参数): $throwable"
                )
            }
        }
        return installed
    }

    /** IntentHandler 只清理强制 Story 参数，不再承担目标页面改写。 */
    private fun installIntentHandlerSanitizer(environment: HookEnvironment): HookLayerCoverage {
        val point = points?.intentHandlerOnCreate ?: return HookLayerCoverage(0, 0)
        return runCatching {
            environment.registrar.adapted("home.vertical.intent_handler_sanitizer", point) {
                before {
                    val activity = instance as? Activity ?: return@before
                    val original = activity.intent ?: return@before
                    val sanitizedUri = original.data?.toString()
                        ?.let(HomeVerticalDetailRoutePolicy::sanitizeIntentHandlerUri)
                        ?: return@before
                    val sanitized = Intent(original).apply { data = Uri.parse(sanitizedUri) }
                    activity.intent = sanitized
                    environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
                    environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                    environment.logInfo(
                        "home_vertical_intent_handler_sanitized",
                        "[BIL] 已清理宿主 Intent 入口的强制 Story 参数"
                    )
                }
            }
            HookLayerCoverage(1, 1)
        }.getOrElse { throwable ->
            environment.logError(
                "home_vertical_intent_handler_failed",
                "[BIL] 宿主 Intent 入口参数清理注册失败: $throwable"
            )
            HookLayerCoverage(0, 1)
        }
    }

    private fun resolveCandidateRouteUri(intent: Intent): String? {
        intent.data?.toString()?.let { return it }
        val className = intent.component?.className
        if (!HomeVerticalDetailRoutePolicy.isVertexActivityClassName(className) &&
            className?.substringAfterLast('.')?.startsWith("StoryVideoActivity") != true
        ) {
            return null
        }
        return intent.extraToken(BLROUTER_PURE_URL_EXTRA)
    }

    private fun rewriteIntentSafely(
        intent: Intent,
        routeUri: String,
        backends: List<HomeVerticalDetailBackend>,
        environment: HookEnvironment
    ): LaunchRewrite = runCatching {
        val component = intent.component
        // 先用不含 player_preload 解析的快照判定，跨包/详情页主动切竖屏/超长/冲突完全不碰 JSON。
        val snapshot = HomeVerticalActivityLaunchSnapshot(
            dataUri = routeUri,
            componentPackage = component?.packageName,
            targetPackage = intent.`package`,
            aid = intent.extraToken(AID_EXTRA),
            avid = intent.extraToken(AVID_EXTRA),
            bvid = intent.extraToken(BVID_EXTRA),
            preloadCid = null,
            fromSpmid = launchOriginSpmid(intent, routeUri)
        )
        var cidResolved = false
        var cachedCid: Long? = null
        var firstReason: HomeVerticalLaunchSkip? = null
        backends.forEach { backend ->
            when (val outcome = HomeVerticalDetailRoutePolicy.planActivityLaunch(snapshot, backend)) {
                is HomeVerticalActivityLaunchOutcome.Skipped -> {
                    if (firstReason == null) firstReason = outcome.reason
                }

                is HomeVerticalActivityLaunchOutcome.Planned -> {
                    val effectivePlan = when (val plan = outcome.plan) {
                        is HomeVerticalActivityLaunchPlan.United -> {
                            if (plan.cid != null) {
                                plan
                            } else {
                                if (!cidResolved) {
                                    cidResolved = true
                                    cachedCid = resolveOptionalCid(intent, routeUri)
                                }
                                if (cachedCid != null) plan.copy(cid = cachedCid) else plan
                            }
                        }

                        is HomeVerticalActivityLaunchPlan.Legacy -> plan
                    }
                    // 构造或契约校验失败时不记原因，交由 null 表示"非策略层主动放行"。
                    val built = buildIntent(intent, effectivePlan, backend)
                    if (built != null) return@runCatching LaunchRewrite.Applied(built, backend)
                }
            }
        }
        LaunchRewrite.Skipped(firstReason)
    }.getOrElse { throwable ->
        environment.logError(
            "home_vertical_intent_rewrite_failed",
            "[BIL] Story 启动 Intent 构造异常，已保留宿主原 Intent: $throwable"
        )
        LaunchRewrite.Skipped(null)
    }

    /**
     * 尽最大努力从多来源解析可选 `cid`（廉价来源优先，跳过已令牌化的 `player_preload`）。
     */
    private fun resolveOptionalCid(intent: Intent, routeUri: String): Long? {
        intent.extraToken(CID_EXTRA)?.toLongOrNull()?.takeIf { it > 0L }?.let { return it }
        HomeVerticalDetailRoutePolicy.extractCidQuery(routeUri)?.let { return it }
        HomeVerticalDetailRoutePolicy.parsePlayerPreloadCid(
            intent.extraToken(PLAYER_PRELOAD_EXTRA)
        )?.let { return it }
        return HomeVerticalDetailRoutePolicy.extractPlayerPreloadCidFromUri(routeUri)
    }

    private fun buildIntent(
        intent: Intent,
        plan: HomeVerticalActivityLaunchPlan,
        backend: HomeVerticalDetailBackend
    ): Intent? {
        val rewritten = Intent(intent)
        STORY_AND_VERTEX_STRIPPED_EXTRAS.forEach(rewritten::removeExtra)
        return when (plan) {
            is HomeVerticalActivityLaunchPlan.Legacy -> {
                rewritten.data = Uri.parse(plan.detailUri)
                rewritten.component = ComponentName(TARGET_PACKAGE, backend.activityClassName)
                rewritten.takeIf { validateLegacyIntent(it, plan, backend) }
            }

            is HomeVerticalActivityLaunchPlan.United -> {
                // 移除旧路由元信息与未注册/已失效的 Story player_preload，避免伪造令牌污染宿主缓存。
                UNITED_REPLACED_EXTRAS.forEach(rewritten::removeExtra)
                rewritten.data = Uri.parse(plan.detailUri)
                rewritten.component = ComponentName(TARGET_PACKAGE, backend.activityClassName)
                rewritten.putExtra(BLROUTER_TARGET_URL_EXTRA, plan.targetUrl)
                rewritten.putExtra(BLROUTER_PAGE_NAME_EXTRA, UNITED_VIDEO_PAGE)
                rewritten.putExtra(BLROUTER_MATCH_RULE_EXTRA, UNITED_VIDEO_PAGE)
                rewritten.putExtra(JUMP_FROM_EXTRA, DETAIL_SOURCE_VALUE)
                rewritten.putExtra(FROM_EXTRA, DETAIL_SOURCE_VALUE)
                if (plan.aid != null) {
                    rewritten.putExtra(AID_EXTRA, plan.aid)
                }
                if (plan.cid != null) {
                    rewritten.putExtra(CID_EXTRA, plan.cid)
                }
                rewritten.putExtra(BVID_EXTRA, plan.bvid)
                rewritten.takeIf {
                    validateUnitedIntent(it, plan, backend)
                }
            }
        }
    }

    /**
     * 每个放行原因在本进程只记一条，附带脱敏的 Intent 结构。
     *
     * 只输出路由根、是否有路径身份、extra 的 key/类型；不输出任何取值、标题、完整 URI 或跟踪参数。
     */
    private fun logSkipOnce(
        environment: HookEnvironment,
        intent: Intent,
        routeUri: String,
        reason: HomeVerticalLaunchSkip?
    ) {
        val label = reason?.name?.lowercase() ?: "build-or-validate-failed"
        if (!loggedSkipReasons.add("launch:$label")) return
        val shape = runCatching { describeIntentShape(intent, routeUri) }
            .getOrElse { "shape-unavailable" }
        environment.logInfo(
            "home_vertical_skip_$label",
            "[BIL] Story 视频未改写，reason=$label $shape"
        )
    }

    private fun logRouterSkipOnce(
        environment: HookEnvironment,
        layer: String,
        rawUri: String,
        reason: HomeVerticalLaunchSkip?
    ) {
        val label = reason?.name?.lowercase() ?: "rebuild-failed"
        if (!loggedSkipReasons.add("$layer:$label")) return
        val shape = runCatching { describeUriShape(rawUri) }.getOrElse { "shape-unavailable" }
        environment.logInfo(
            "home_vertical_${layer}_skip_$label",
            "[BIL] Story 路由未在 $layer 层改写，reason=$label $shape"
        )
    }

    /**
     * 启动来源埋点：先看 Intent extra（BLRouter 会把 `RouteRequest.extras` 原样 `putExtras` 成顶层
     * extra），缺失再从 [routeUri]（可能是 `intent.data` 或 `blrouter.pureurl`）查询串提取。
     */
    private fun launchOriginSpmid(intent: Intent, routeUri: String): String? =
        intent.extraToken(FROM_SPMID_EXTRA)
            ?: HomeVerticalDetailRoutePolicy.extractFromSpmid(routeUri)

    private fun describeUriShape(rawUri: String): String {
        val schemeEnd = rawUri.indexOf("://")
        val authorityStart = if (schemeEnd >= 0) schemeEnd + 3 else 0
        val pathStart = rawUri.indexOfAny(charArrayOf('/', '?', '#'), authorityStart)
            .takeIf { it >= 0 } ?: rawUri.length
        val root = if (schemeEnd >= 0) rawUri.substring(0, pathStart) else "none"
        val queryStart = rawUri.indexOf('?', pathStart).takeIf { it >= 0 }
        val fragmentStart = rawUri.indexOf('#', queryStart ?: pathStart)
            .takeIf { it >= 0 } ?: rawUri.length
        val pathEnd = queryStart ?: fragmentStart
        val hasPath = rawUri.substring(pathStart, pathEnd).trim('/').isNotEmpty()
        return "root=$root hasPath=$hasPath len=${rawUri.length}"
    }

    private fun describeIntentShape(intent: Intent, routeUri: String): String {
        val viaPureUrl = intent.data == null
        val uriSummary = describeUriShape(routeUri)
        val extraKeys = runCatching {
            intent.extras?.keySet().orEmpty()
                .take(MAX_LOGGED_KEYS)
                .joinToString(",") { key ->
                    @Suppress("DEPRECATION")
                    val type = runCatching { intent.extras?.get(key) }
                        .getOrNull()
                        ?.javaClass
                        ?.simpleName
                        ?: "null"
                    "${key.take(MAX_LOGGED_KEY_LENGTH)}:$type"
                }
        }.getOrDefault("")
        return "$uriSummary viaPureUrl=$viaPureUrl extraKeys=[$extraKeys]"
    }

    private fun validateLegacyIntent(
        intent: Intent,
        plan: HomeVerticalActivityLaunchPlan.Legacy,
        backend: HomeVerticalDetailBackend
    ): Boolean = intent.data?.toString() == plan.detailUri &&
        intent.component?.packageName == TARGET_PACKAGE &&
        intent.component?.className == backend.activityClassName

    private fun validateUnitedIntent(
        intent: Intent,
        plan: HomeVerticalActivityLaunchPlan.United,
        backend: HomeVerticalDetailBackend
    ): Boolean = intent.data?.toString() == plan.detailUri &&
        intent.component?.packageName == TARGET_PACKAGE &&
        intent.component?.className == backend.activityClassName &&
        !intent.hasExtra(PLAYER_PRELOAD_EXTRA) &&
        intent.getStringExtra(BLROUTER_TARGET_URL_EXTRA) == plan.targetUrl &&
        intent.getStringExtra(BLROUTER_PAGE_NAME_EXTRA) == UNITED_VIDEO_PAGE &&
        intent.getStringExtra(BLROUTER_MATCH_RULE_EXTRA) == UNITED_VIDEO_PAGE &&
        (if (plan.aid != null) intent.getLongExtra(AID_EXTRA, -1L) == plan.aid else !intent.hasExtra(AID_EXTRA)) &&
        (if (plan.cid != null) intent.getLongExtra(CID_EXTRA, -1L) == plan.cid else !intent.hasExtra(CID_EXTRA)) &&
        intent.getStringExtra(BVID_EXTRA) == plan.bvid &&
        intent.getStringExtra(JUMP_FROM_EXTRA) == DETAIL_SOURCE_VALUE &&
        intent.getStringExtra(FROM_EXTRA) == DETAIL_SOURCE_VALUE

    @Suppress("DEPRECATION")
    private fun Intent.extraToken(key: String): String? = runCatching {
        when (val value = extras?.get(key)) {
            is Number -> value.toLong().takeIf { it > 0L }?.toString()
            is String -> value.trim().takeIf(String::isNotEmpty)
            else -> null
        }
    }.getOrNull()

    private fun missing(
        environment: HookEnvironment,
        reason: String
    ): FeatureInstallResult.Skipped {
        environment.reportStatus(CHANNEL_STATUS, reason)
        environment.logError(
            "home_vertical_missing",
            "[BIL] 首页竖屏视频详情路由适配不完整: $reason"
        )
        return FeatureInstallResult.Skipped(reason)
    }

    private sealed interface LaunchRewrite {
        data class Applied(
            val intent: Intent,
            val backend: HomeVerticalDetailBackend
        ) : LaunchRewrite

        /** [reason] 为 null 表示 Intent 构造或契约校验失败，而非策略层主动放行。 */
        data class Skipped(val reason: HomeVerticalLaunchSkip?) : LaunchRewrite
    }

    companion object {
        const val ID = "home_vertical_detail"

        internal fun layerStatus(installed: Int, expected: Int): String =
            if (installed == expected) "success" else "partial:$installed/$expected"

        private const val TARGET_PACKAGE = "tv.danmaku.bili"
        private const val CHANNEL_STATUS = "home_vertical_detail_status"
        private const val BOOL_VALUE_CLASS = "com.bapis.bilibili.app.distribution.BoolValue"
        private const val PLAY_CONFIG_CLASS =
            "com.bapis.bilibili.app.distribution.setting.play.PlayConfig"
        private const val K_BOOL_VALUE_CLASS = "com.bapis.bilibili.app.distribution.KBoolValue"
        private const val K_PLAY_CONFIG_CLASS =
            "com.bapis.bilibili.app.distribution.setting.play.KPlayConfig"
        private const val PLAYER_PRELOAD_EXTRA = "player_preload"
        private const val BLROUTER_PURE_URL_EXTRA = "blrouter.pureurl"
        private const val BLROUTER_TARGET_URL_EXTRA = "blrouter.targeturl"
        private const val BLROUTER_PAGE_NAME_EXTRA = "blrouter.pagename"
        private const val BLROUTER_MATCH_RULE_EXTRA = "blrouter.matchrule"
        private const val BLROUTER_NATIVE_START_EXTRA = "blrouter.native.start"
        private const val VERTEX_SOURCE_EXTRA = "kntr:vertex_source"
        private const val VERTEX_DISABLE_OPEN_ANIM_EXTRA =
            "kntr.common.compose.launcher.DISABLE_OPEN_NAVIGATION_TRANSITION"
        private const val VERTEX_DISABLE_CLOSE_ANIM_EXTRA =
            "kntr.common.compose.launcher.DISABLE_CLOSE_NAVIGATION_TRANSITION"
        private const val JUMP_FROM_EXTRA = "jumpFrom"
        private const val AID_EXTRA = "aid"
        private const val AVID_EXTRA = "avid"
        private const val CID_EXTRA = "cid"
        private const val BVID_EXTRA = "bvid"
        private const val FROM_EXTRA = "from"
        private const val FROM_SPMID_EXTRA = "from_spmid"
        private const val UNITED_VIDEO_PAGE = "bilibili://united_video/"
        private const val DETAIL_SOURCE_VALUE = "7"
        private const val MAX_LOGGED_KEYS = 24
        private const val MAX_LOGGED_KEY_LENGTH = 40

        /** 有界：各层原因组合不超过固定常数（< 32 条）。 */
        private val loggedSkipReasons = ConcurrentHashMap.newKeySet<String>()
        private val PLAY_CONFIG_STORY_GETTERS = listOf(
            "getLandscapeAutoStory",
            "getShouldAutoStory"
        )
        private val STORY_AND_VERTEX_STRIPPED_EXTRAS = listOf(
            VERTEX_SOURCE_EXTRA,
            BLROUTER_PURE_URL_EXTRA,
            BLROUTER_NATIVE_START_EXTRA,
            VERTEX_DISABLE_OPEN_ANIM_EXTRA,
            VERTEX_DISABLE_CLOSE_ANIM_EXTRA,
            "from_story_bottom_drag",
            "back_story_avid_key",
            "capture_bitmap_key",
            "detail_shared_player_id",
            "return_transition_key",
            "forward_capture_key"
        )
        private val UNITED_REPLACED_EXTRAS = listOf(
            PLAYER_PRELOAD_EXTRA,
            BLROUTER_TARGET_URL_EXTRA,
            BLROUTER_PAGE_NAME_EXTRA,
            BLROUTER_MATCH_RULE_EXTRA,
            JUMP_FROM_EXTRA,
            AID_EXTRA,
            AVID_EXTRA,
            CID_EXTRA,
            BVID_EXTRA,
            FROM_EXTRA
        )

        internal fun normalizeVideoRouteUri(uri: String): String? =
            HomeVerticalDetailRoutePolicy.normalizeVideoDetailUri(uri)

        /** 只看类自己声明的 `onCreate(Bundle)`；反射失败一律视为没有，宁可少用一个后端。 */
        internal fun declaresOnCreate(activityClass: Class<*>): Boolean =
            runCatching {
                KavaMemberLookup.declaredMethods(activityClass) { method ->
                    method.name == "onCreate" && !method.isStatic &&
                        method.parameterCount == 1 && method.parameterTypes[0] == classOf<Bundle>()
                }.isNotEmpty()
            }.getOrDefault(false)
    }
}
