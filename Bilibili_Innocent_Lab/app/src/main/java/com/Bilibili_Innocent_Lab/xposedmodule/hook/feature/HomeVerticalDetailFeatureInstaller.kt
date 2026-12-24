// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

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
 * 竖屏视频（Story）强制进入普通视频详情页的多层洁净白名单协同安装器（覆盖 8.84 – 9.25+）。
 *
 * 1. **前置路由边界（`BLRouter.newCall` + `BRouter.launch`）**：
 *    - 仅 Hook 真实跳转入口（绝不 Hook `BLRouter.findRoutes` 与 `BRouter.find`，避免污染只读探测与白名单）；
 *    - 普通 `bilibili://video/{id}` 热路径零 `getPureUri()` 懒序列化、零 23 键白名单扫描；
 *    - `BRouter.launch` 通过只读 `Router.find` 能力探测优先匹配 `kntr-base-router` 已注册的
 *      `experimental-bilibili://video/{id}`，未注册时 fail-open 交由 `Instrumentation` 兜底；
 *    - 按严格洁净白名单重建，彻底阻断 Story 污染引发的 9.9/9.13 `BusinessScopeDriverImpl` DI 递归崩溃与“视频不见了”。
 * 2. **Activity 启动安全网（`Instrumentation.execStartActivity` + `execStartActivities` / `AsUser`）**：
 *    - 普通 Activity 启动零 `Intent.getExtras()` 拷贝与反序列化；
 *    - 命中 Story 启动（含 `StoryVideoActivity` / `StoryTransparentActivity` / `VertexActivity` 的 `blrouter.pureurl`）
 *      时按洁净白名单新建 `Intent(Intent.ACTION_VIEW)`，防空串占位与污染透传。
 * 3. **自动 Story 抑制（`PlayConfig` + `KPlayConfig`）**：
 *    - 按宿主 `theseus2` `StoryEntranceService` 能力分流：存在 `theseus2` 时 `KPlayConfig` 仅抑制
 *      `getLandscapeAutoStory`，保留 `getShouldAutoStory` 使详情页手动“竖屏”按钮正常可见（守住 Issue #9）；
 *    - 绝不上报误导性 `OBSERVED`/`APPLIED`。
 * 4. **`IntentHandlerActivity` 深链清理**：
 *    - 脱离 Pegasus 强依赖（`points` 为空时直连回退）；
 *    - 先判 Issue #9 豁免且限定仅作用于 Story/Video 路由，按洁净白名单剥离强制 Story 提示与污染态。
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
        val expected = blRouter.expected + bRouter.expected +
            playConfig.expected + intentSanitizer.expected
        val activityBoundaryExpected = if (backends.isNotEmpty()) 1 else 0
        val activityBoundaryInstalled = if (instrumentationCount > 0) 1 else 0
        val complete = layered == expected && activityBoundaryInstalled == activityBoundaryExpected
        val status = layerStatus(
            layered + activityBoundaryInstalled,
            expected + activityBoundaryExpected
        )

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
                "(${intentSanitizer.mode})" +
                ",status=$status"
        )
        return FeatureInstallResult.Installed(installed, complete = complete)
    }

    private fun resolveBackends(environment: HookEnvironment): List<HomeVerticalDetailBackend> {
        val loader = environment.classLoader ?: return emptyList()
        return HomeVerticalDetailBackend.entries.filter { backend ->
            val activityClass = KavaMemberLookup.classOrNull(loader, backend.activityClassName)
            activityClass != null && activityClass isSubclassOf classOf<Activity>() &&
                (!backend.requiresOnCreate || declaresOnCreate(activityClass))
        }
    }

    /**
     * 禁止宿主把横屏普通播放自动提升为 Story，同时守住 Issue #9（绝不隐藏手动“竖屏”按钮）。
     *
     * 9.19.4 字节码实证：`theseus2` 的 `StoryEntranceService$verticalStoryVisibleBaseFlow$1` 复用
     * `KPlayConfig.getShouldAutoStory()` 控制详情页手动“竖屏”按钮可见性；因此检测到 `theseus2`
     * `StoryEntranceService` 能力时，`KPlayConfig` 仅抑制 `getLandscapeAutoStory`，保留 `getShouldAutoStory`。
     * 且此层绝不上报 `OBSERVED`/`APPLIED`，避免诊断假阳性。
     */
    private fun installPlayConfigStorySuppression(environment: HookEnvironment): HookLayerCoverage {
        val loader = environment.classLoader ?: return HookLayerCoverage(0, 0)
        val hasTheseus2StoryEntrance =
            KavaMemberLookup.classOrNull(loader, THESEUS2_STORY_ENTRANCE_CLASS) != null
        val kPlayGetters = if (hasTheseus2StoryEntrance) {
            PLAY_CONFIG_LANDSCAPE_ONLY_GETTERS
        } else {
            PLAY_CONFIG_ALL_STORY_GETTERS
        }
        val java = installPlayConfigGetters(
            environment, loader, "play_config", PLAY_CONFIG_CLASS, BOOL_VALUE_CLASS, PLAY_CONFIG_ALL_STORY_GETTERS
        ) { boolValueClass ->
            KavaMemberLookup.methodOrNull(boolValueClass, "getDefaultInstance")
                ?.takeIf { it.isStatic && it.returnType == boolValueClass }
                ?.let { runCatching { it.invoke(null) }.getOrNull() }
        }
        val kotlin = installPlayConfigGetters(
            environment, loader, "k_play_config", K_PLAY_CONFIG_CLASS, K_BOOL_VALUE_CLASS, kPlayGetters
        ) { boolValueClass ->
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

    private fun installPlayConfigGetters(
        environment: HookEnvironment,
        loader: ClassLoader,
        tag: String,
        configClassName: String,
        boolValueClassName: String,
        getters: List<String>,
        defaultValueOf: (Class<*>) -> Any?
    ): HookLayerCoverage {
        val boolValueClass = KavaMemberLookup.classOrNull(loader, boolValueClassName) ?: return HookLayerCoverage(0, 0)
        val configClass = KavaMemberLookup.classOrNull(loader, configClassName) ?: return HookLayerCoverage(0, 0)
        val defaultValue = defaultValueOf(boolValueClass)
            ?.takeIf(boolValueClass::isInstance)
            ?: return HookLayerCoverage(0, 0)
        var installed = 0
        getters.forEach { methodName ->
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
        return HookLayerCoverage(installed, getters.size)
    }

    private data class HookLayerCoverage(
        val installed: Int,
        val expected: Int,
        val mode: String = "exact"
    )

    /**
     * 前置 `BLRouter.newCall` 洁净改写层（绝不 Hook 只读探测入口 `BLRouter.findRoutes`）。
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
                    rewriteBLRouterArg(args, bridge, environment)
                }
            }
            HookLayerCoverage(1, 1)
        }.getOrElse { throwable ->
            environment.logError(
                "home_vertical_blrouter_failed",
                "[BIL] BLRouter.newCall 前置路由入口注册失败: $throwable"
            )
            HookLayerCoverage(0, 1)
        }
    }

    /**
     * 热路径短路顺序：
     * 1. 单遍 `classifyRouterUri(rawTargetUri)`：`NONE` 直接 O(1) 返回；
     * 2. `VIDEO` 路由仅做 `readStoryAttributes` + 单键 `readH5AwakenExtra`（以及 `rawTargetUri` 自身含 `?` 时的零分配扫描）；
     *    三者皆无直接返回，对 99.9% 普通视频实现**零 `getPureUri()`、零 23 键反射、零 Map 分配**；
     * 3. 确认命中 Story 或 Story-flagged Video 后，才按需读 `pureUriString` 与 `readRoutingExtras` 执行洁净重建。
     */
    private fun rewriteBLRouterArg(
        args: Array<Any?>,
        bridge: HomeVerticalBLRouterBridge,
        environment: HookEnvironment
    ) {
        val request = args.getOrNull(0) ?: return
        if (!bridge.routeRequestClass.isInstance(request)) return
        val rawTargetUri = bridge.targetUriString(request) ?: return
        val uriKind = HomeVerticalDetailRoutePolicy.classifyRouterUri(rawTargetUri)
        if (uriKind == HomeVerticalRouterUriKind.NONE) return

        val (routerAttr, typeAttr) = bridge.readStoryAttributes(request)
        val hasStoryAttr = HomeVerticalDetailRoutePolicy.isStoryAttributeValue(routerAttr) ||
            HomeVerticalDetailRoutePolicy.isStoryAttributeValue(typeAttr)
        var cachedH5Awaken: String? = null
        var pureUri: String? = null

        if (uriKind == HomeVerticalRouterUriKind.VIDEO && !hasStoryAttr) {
            val targetHasHint = HomeVerticalDetailRoutePolicy.isPotentialStoryRouterUri(rawTargetUri)
            cachedH5Awaken = bridge.readH5AwakenExtra(request)
            val awakenInExtra = HomeVerticalDetailRoutePolicy.hasStoryH5AwakenHint(cachedH5Awaken)
            if (!targetHasHint && !awakenInExtra) {
                // 仅当 extras 里确实出现 h5awaken 键（如多值 ?h5awaken=benign&h5awaken=story）时才查 pureUri。
                if (cachedH5Awaken == null) return
                pureUri = bridge.pureUriString(request)
                if (pureUri == null || !HomeVerticalDetailRoutePolicy.hasAnyStoryH5AwakenInQuery(pureUri)) {
                    return
                }
            }
        }

        if (pureUri == null) {
            pureUri = bridge.pureUriString(request)
        }
        val extras = bridge.readRoutingExtras(request, cachedH5Awaken = cachedH5Awaken)
        val outcome = HomeVerticalDetailRoutePolicy.planRouterRewrite(
            HomeVerticalRouterRequestSnapshot(
                targetUri = rawTargetUri,
                pureUri = pureUri,
                routerAttribute = routerAttr,
                typeAttribute = typeAttr,
                aid = extras.aid,
                avid = extras.avid,
                bvid = extras.bvid,
                fromSpmid = extras.fromSpmid,
                h5awaken = extras.h5awaken,
                safeExtras = extras.safeExtras
            )
        )
        when (outcome) {
            is HomeVerticalRouterRewriteOutcome.Skipped -> {
                when (outcome.reason) {
                    HomeVerticalLaunchSkip.NOT_STORY_ROUTE -> return
                    HomeVerticalLaunchSkip.DETAIL_PAGE_VERTICAL_SWITCH -> {
                        logRouterSkipOnce(environment, "blrouter", pureUri ?: rawTargetUri, outcome.reason)
                        return
                    }

                    else -> {
                        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
                        logRouterSkipOnce(environment, "blrouter", pureUri ?: rawTargetUri, outcome.reason)
                        return
                    }
                }
            }

            is HomeVerticalRouterRewriteOutcome.Planned -> {
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
                val rebuilt = bridge.rebuildRequest(request, outcome.plan)
                if (rebuilt == null) {
                    logRouterSkipOnce(environment, "blrouter", pureUri ?: rawTargetUri, null)
                    return
                }
                args[0] = rebuilt
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                environment.logInfo(
                    "home_vertical_blrouter_rewrite",
                    "[BIL] Story 路由已在 blrouter 入口按洁净白名单改写为普通视频详情路由"
                )
            }
        }
    }

    /**
     * 前置 `BRouter`（`kntr.base.router.Router.launch(Uri)`）洁净改写层。
     *
     * 仅 Hook `launch(Uri)` 而绝不 Hook `find(Uri)`，在重写时按宿主 `kntr-base-router` 注册表探测可用目标
     * （9.17+ `theseus2` 优先 `experimental-bilibili://video/{id}`），绝不输出未注册死链。
     */
    private fun installBRouterEntry(environment: HookEnvironment): HookLayerCoverage {
        val loader = environment.classLoader ?: return HookLayerCoverage(0, 0)
        val routerClass = KavaMemberLookup.classOrNull(loader, HomeVerticalBRouterBridge.BROUTER_CLASS)
            ?: return HookLayerCoverage(0, 0)
        val uriClass = KavaMemberLookup.classOrNull(loader, HomeVerticalBRouterBridge.BROUTER_URI_CLASS)
            ?: return HookLayerCoverage(0, 0)
        val launchMethod = KavaMemberLookup.declaredMethods(routerClass, makeAccessible = true) {
            it.name == "launch" && !it.isStatic && !it.isSynthetic && !it.isBridge &&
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
                        HomeVerticalRouterRequestSnapshot(targetUri = rawUri, pureUri = rawUri)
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
                            val rebuilt = bridge.rewriteUriForRouter(instance, uri, outcome.plan)
                            if (rebuilt == null) {
                                logRouterSkipOnce(environment, "brouter", rawUri, null)
                                return@before
                            }
                            args[0] = rebuilt
                            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                            environment.logInfo(
                                "home_vertical_brouter_rewrite",
                                "[BIL] Story 路由已在 BRouter 入口按洁净白名单改写为普通视频详情路由"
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
     * Activity 启动安全网：覆盖 `execStartActivity`、`execStartActivities` 与 `execStartActivitiesAsUser`。
     */
    private fun installActivityLaunchBoundary(
        environment: HookEnvironment,
        backends: List<HomeVerticalDetailBackend>
    ): Int {
        val singleCandidates = KavaMemberLookup.declaredMethods(
            classOf<Instrumentation>(),
            makeAccessible = true
        ) { method ->
            method.name == "execStartActivity" && !method.isStatic &&
                !method.isSynthetic && !method.isBridge &&
                method.parameterTypes.count { it == classOf<Intent>() } == 1
        }.distinctBy(Method::toGenericString)

        val multiCandidates = KavaMemberLookup.declaredMethods(
            classOf<Instrumentation>(),
            makeAccessible = true
        ) { method ->
            (method.name == "execStartActivities" || method.name == "execStartActivitiesAsUser") &&
                !method.isStatic && !method.isSynthetic && !method.isBridge &&
                method.parameterTypes.count { it == Array<Intent>::class.java } == 1
        }.distinctBy(Method::toGenericString)

        var installed = 0
        singleCandidates.forEachIndexed { index, method ->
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
                        val rewritten = processLaunchIntent(intent, backends, environment) ?: return@before
                        args[intentIndex] = rewritten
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
        multiCandidates.forEachIndexed { index, method ->
            val intentsIndex = method.parameterTypes.indexOf(Array<Intent>::class.java)
            if (intentsIndex < 0) return@forEachIndexed
            runCatching {
                environment.registrar.exact(
                    "home.vertical.instrumentation.multi.$index",
                    method.declaringClass,
                    method.name,
                    *method.parameterTypes
                ) {
                    before {
                        @Suppress("UNCHECKED_CAST")
                        val intents = args.getOrNull(intentsIndex) as? Array<Intent?> ?: return@before
                        if (intents.isEmpty()) return@before
                        var copy: Array<Intent?>? = null
                        for (i in intents.indices) {
                            val item = intents[i] ?: continue
                            val rewritten = processLaunchIntent(item, backends, environment) ?: continue
                            val target = copy ?: intents.copyOf().also { copy = it }
                            target[i] = rewritten
                        }
                        copy?.let { args[intentsIndex] = it }
                    }
                }
                installed += 1
            }.onFailure { throwable ->
                environment.logError(
                    "home_vertical_instrumentation_multi_$index",
                    "[BIL] Activity 批量启动边界注册失败(${method.parameterCount} 参数): $throwable"
                )
            }
        }
        return installed
    }

    private fun processLaunchIntent(
        intent: Intent,
        backends: List<HomeVerticalDetailBackend>,
        environment: HookEnvironment
    ): Intent? {
        val className = intent.component?.className
        val isStoryTarget = HomeVerticalDetailRoutePolicy.isStoryActivityClassName(className)
        val isVertexTarget = !isStoryTarget && HomeVerticalDetailRoutePolicy.isVertexActivityClassName(className)
        val dataUri = intent.data?.toString()
        val dataIsStrictStory = HomeVerticalDetailRoutePolicy.isStrictStoryVideoRoute(dataUri)
        val routeUri = if (dataIsStrictStory) {
            dataUri!!
        } else if (isStoryTarget || isVertexTarget) {
            // 仅在目标确实是 Story / Vertex Activity 时才按需读单键 String extra（避免全宿主 Intent.getExtras() 浅拷贝反序列化）。
            val pureUrl = runCatching { intent.getStringExtra(BLROUTER_PURE_URL_EXTRA) }
                .getOrNull()?.trim()?.takeIf(String::isNotEmpty)
            when {
                HomeVerticalDetailRoutePolicy.isStrictStoryVideoRoute(pureUrl) -> pureUrl!!
                isStoryTarget && HomeVerticalDetailRoutePolicy.isPotentialStoryRouterUri(dataUri) -> dataUri!!
                isStoryTarget && HomeVerticalDetailRoutePolicy.isPotentialStoryRouterUri(pureUrl) -> pureUrl!!
                else -> return null
            }
        } else {
            return null
        }

        val outcome = rewriteIntentSafely(
            intent = intent,
            routeUri = routeUri,
            allowStoryHintVideoRoute = isStoryTarget,
            backends = backends,
            environment = environment
        )
        if (outcome is LaunchRewrite.Skipped &&
            outcome.reason == HomeVerticalLaunchSkip.DETAIL_PAGE_VERTICAL_SWITCH
        ) {
            logSkipOnce(environment, intent, routeUri, outcome.reason)
            return null
        }
        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
        val applied = when (outcome) {
            is LaunchRewrite.Applied -> outcome
            is LaunchRewrite.Skipped -> {
                logSkipOnce(environment, intent, routeUri, outcome.reason)
                return null
            }
        }
        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
        environment.logInfo(
            "home_vertical_activity_launch",
            "[BIL] Story 视频已在 Activity 启动边界按 ${applied.backend.name} 洁净契约改为普通详情页"
        )
        return applied.intent
    }

    /**
     * IntentHandler 深链入口清理：脱离 Pegasus 强依赖，严守 Issue #9 与仅限 Story/Video 路由边界。
     */
    private fun installIntentHandlerSanitizer(environment: HookEnvironment): HookLayerCoverage {
        val point = points?.intentHandlerOnCreate
        if (point != null) {
            return runCatching {
                environment.registrar.adapted("home.vertical.intent_handler_sanitizer", point) {
                    before { sanitizeIntentHandlerActivity(instance as? Activity, environment) }
                }
                HookLayerCoverage(1, 1, mode = "adapted")
            }.getOrElse { throwable ->
                environment.logError(
                    "home_vertical_intent_handler_failed",
                    "[BIL] 宿主 Intent 入口参数清理注册失败: $throwable"
                )
                HookLayerCoverage(0, 1, mode = "adapted")
            }
        }
        val loader = environment.classLoader ?: return HookLayerCoverage(0, 0, mode = "none")
        val owner = KavaMemberLookup.classOrNull(loader, INTENT_HANDLER_ACTIVITY_CLASS)
            ?.takeIf { it isSubclassOf classOf<Activity>() }
            ?: return HookLayerCoverage(0, 0, mode = "none")
        val onCreate = KavaMemberLookup.methodOrNull(owner, "onCreate", classOf<Bundle>())
            ?.takeIf { it.declaringClass == owner && it.returnType == Void.TYPE && !it.isStatic }
            ?: return HookLayerCoverage(0, 1, mode = "fallback")
        return runCatching {
            environment.registrar.exact(
                "home.vertical.intent_handler_sanitizer",
                onCreate.declaringClass,
                onCreate.name,
                *onCreate.parameterTypes
            ) {
                before { sanitizeIntentHandlerActivity(instance as? Activity, environment) }
            }
            HookLayerCoverage(1, 1, mode = "fallback")
        }.getOrElse { throwable ->
            environment.logError(
                "home_vertical_intent_handler_failed",
                "[BIL] 宿主 Intent 入口参数清理注册失败(直连回退): $throwable"
            )
            HookLayerCoverage(0, 1, mode = "fallback")
        }
    }

    private fun sanitizeIntentHandlerActivity(activity: Activity?, environment: HookEnvironment) {
        val original = activity?.intent ?: return
        val dataUri = original.data?.toString()
        val extraUri = if (dataUri == null) {
            runCatching { original.getStringExtra(INTENT_URI_EXTRA) }.getOrNull()
        } else {
            null
        }
        val candidateUri = dataUri ?: extraUri ?: return
        // 严格限定仅作用于 Story 或 Video 路由，绝不误伤无关深链的 `type=story` 等业务参数。
        if (!HomeVerticalDetailRoutePolicy.isStoryOrVideoRoute(candidateUri)) return
        // Issue #9：详情页主动切竖屏精确放行。
        val extraFromSpmid = runCatching { original.getStringExtra(FROM_SPMID_EXTRA) }.getOrNull()
        if (HomeVerticalDetailRoutePolicy.isDetailPageVerticalSwitch(extraFromSpmid) ||
            HomeVerticalDetailRoutePolicy.hasDetailPageVerticalSwitchInQuery(candidateUri)
        ) {
            return
        }

        val sanitizedUri = HomeVerticalDetailRoutePolicy.sanitizeIntentHandlerUri(candidateUri)
        val extras = runCatching { original.extras }.getOrNull()
        val shouldStripExtras = extras != null && hasStoryExtrasToSanitize(extras)
        if (sanitizedUri == null && !shouldStripExtras) return

        val sanitized = Intent(original)
        if (sanitizedUri != null) {
            if (dataUri != null) {
                sanitized.data = Uri.parse(sanitizedUri)
            } else {
                sanitized.putExtra(INTENT_URI_EXTRA, sanitizedUri)
            }
        }
        // 同步按大小写无关剥离全部 Story 路由提示与污染态，防止“删掉提示但保留污染态解除下游武装”。
        if (extras != null) {
            stripStoryAndPollutionExtras(sanitized, extras)
        }
        activity.intent = sanitized
        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
        environment.logInfo(
            "home_vertical_intent_handler_sanitized",
            "[BIL] 已清理宿主 Intent 入口的强制 Story 参数与污染态"
        )
    }

    private fun hasStoryExtrasToSanitize(extras: Bundle): Boolean {
        val keys = runCatching { extras.keySet() }.getOrNull().orEmpty()
        for (rawKey in keys) {
            val lower = rawKey.lowercase()
            if (lower in STORY_HINT_EXTRA_KEYS_LOWER) {
                val value = runCatching { extras.getString(rawKey) }.getOrNull()
                if (HomeVerticalDetailRoutePolicy.isStoryAttributeValue(value)) return true
            } else if (lower == H5AWAKEN_EXTRA) {
                val value = runCatching { extras.getString(rawKey) }.getOrNull()
                if (HomeVerticalDetailRoutePolicy.hasStoryH5AwakenHint(value)) return true
            }
        }
        return false
    }

    private fun stripStoryAndPollutionExtras(target: Intent, sourceExtras: Bundle) {
        val keys = runCatching { sourceExtras.keySet() }.getOrNull().orEmpty()
        for (rawKey in keys) {
            val lower = rawKey.lowercase()
            when {
                lower in FORBIDDEN_POLLUTION_EXTRAS_LOWER -> target.removeExtra(rawKey)
                lower in STORY_HINT_EXTRA_KEYS_LOWER -> {
                    val value = runCatching { sourceExtras.getString(rawKey) }.getOrNull()
                    if (HomeVerticalDetailRoutePolicy.isStoryAttributeValue(value)) {
                        target.removeExtra(rawKey)
                    }
                }
            }
        }
    }

    private fun rewriteIntentSafely(
        intent: Intent,
        routeUri: String,
        allowStoryHintVideoRoute: Boolean,
        backends: List<HomeVerticalDetailBackend>,
        environment: HookEnvironment
    ): LaunchRewrite = runCatching {
        val component = intent.component
        val cachedExtras = runCatching { intent.extras }.getOrNull()
        val pureUrlFallback = cachedExtras.extraToken(BLROUTER_PURE_URL_EXTRA, rejectNonPositive = false)
            ?.takeUnless { it == routeUri }
        val safeExtras = collectSafeIntentExtras(cachedExtras)
        val effectiveOriginSpmid = launchOriginSpmid(cachedExtras, routeUri, pureUrlFallback)
        val snapshot = HomeVerticalActivityLaunchSnapshot(
            dataUri = routeUri,
            componentPackage = component?.packageName,
            targetPackage = intent.`package`,
            aid = cachedExtras.extraToken(AID_EXTRA, rejectNonPositive = true),
            avid = cachedExtras.extraToken(AVID_EXTRA, rejectNonPositive = true),
            bvid = cachedExtras.extraToken(BVID_EXTRA, rejectNonPositive = false),
            preloadCid = null,
            fromSpmid = effectiveOriginSpmid,
            safeExtras = safeExtras,
            allowStoryHintVideoRoute = allowStoryHintVideoRoute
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
                                    cachedCid = resolveOptionalCid(cachedExtras, routeUri, pureUrlFallback)
                                }
                                val resolvedCid = cachedCid
                                if (resolvedCid != null) {
                                    plan.copy(
                                        cid = resolvedCid,
                                        detailUri = HomeVerticalDetailRoutePolicy.buildUnitedDetailUri(
                                            targetUrl = plan.targetUrl,
                                            fromSpmid = plan.safeExtras[FROM_SPMID_EXTRA] ?: effectiveOriginSpmid,
                                            aid = plan.aid,
                                            bvid = plan.bvid,
                                            cid = resolvedCid
                                        )
                                    )
                                } else {
                                    plan
                                }
                            }
                        }

                        is HomeVerticalActivityLaunchPlan.Legacy -> {
                            if (plan.safeExtras[CID_EXTRA] != null) {
                                plan
                            } else {
                                if (!cidResolved) {
                                    cidResolved = true
                                    cachedCid = resolveOptionalCid(cachedExtras, routeUri, pureUrlFallback)
                                }
                                val resolvedCid = cachedCid
                                if (resolvedCid != null) {
                                    val updated = LinkedHashMap(plan.safeExtras).apply {
                                        put(CID_EXTRA, resolvedCid.toString())
                                    }
                                    val separator = if ('?' in plan.detailUri) '&' else '?'
                                    plan.copy(
                                        detailUri = "${plan.detailUri}${separator}cid=$resolvedCid",
                                        safeExtras = updated
                                    )
                                } else {
                                    plan
                                }
                            }
                        }
                    }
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

    private fun collectSafeIntentExtras(extras: Bundle?): Map<String, String> {
        val keys = runCatching { extras?.keySet() }.getOrNull().orEmpty()
        if (keys.isEmpty()) return emptyMap()
        val result = linkedMapOf<String, String>()
        keys.forEach { rawKey ->
            val normalized = rawKey.lowercase()
            if (normalized !in HomeVerticalDetailRoutePolicy.SAFE_PASSTHROUGH_KEYS ||
                normalized in result
            ) {
                return@forEach
            }
            val rejectNonPositive = normalized == CID_EXTRA || normalized == "p" || normalized == "page"
            val raw = extras.extraToken(rawKey, rejectNonPositive = rejectNonPositive) ?: return@forEach
            HomeVerticalDetailRoutePolicy.sanitizeNormalizedSafeExtra(normalized, raw)?.let {
                result[normalized] = it
            }
        }
        return result
    }

    private fun resolveOptionalCid(
        extras: Bundle?,
        routeUri: String,
        pureUrlFallback: String?
    ): Long? {
        extras.extraToken(CID_EXTRA, rejectNonPositive = true)?.toLongOrNull()?.takeIf { it > 0L }?.let { return it }
        HomeVerticalDetailRoutePolicy.extractCidQuery(routeUri)?.let { return it }
        if (pureUrlFallback != null) {
            HomeVerticalDetailRoutePolicy.extractCidQuery(pureUrlFallback)?.let { return it }
        }
        HomeVerticalDetailRoutePolicy.parsePlayerPreloadCid(
            extras.extraToken(PLAYER_PRELOAD_EXTRA, rejectNonPositive = false)
        )?.let { return it }
        HomeVerticalDetailRoutePolicy.extractPlayerPreloadCidFromUri(routeUri)?.let { return it }
        return pureUrlFallback?.let(HomeVerticalDetailRoutePolicy::extractPlayerPreloadCidFromUri)
    }

    /** 洁净白名单新建目标详情页 `Intent(Intent.ACTION_VIEW)`，彻底阻断 Story 污染态继承。 */
    internal fun buildIntent(
        intent: Intent,
        plan: HomeVerticalActivityLaunchPlan,
        backend: HomeVerticalDetailBackend
    ): Intent? {
        val rewritten = Intent(Intent.ACTION_VIEW)
        val safeFlags = filterSafeNavigationFlags(intent.flags)
        if (safeFlags != 0) {
            rewritten.flags = safeFlags
        }
        plan.safeExtras.forEach { (key, value) ->
            val sanitized = HomeVerticalDetailRoutePolicy.sanitizeNormalizedSafeExtra(key, value)
                ?: return@forEach
            if (key != CID_EXTRA) {
                rewritten.putExtra(key, sanitized)
            }
        }
        return when (plan) {
            is HomeVerticalActivityLaunchPlan.Legacy -> {
                rewritten.data = Uri.parse(plan.detailUri)
                rewritten.component = ComponentName(TARGET_PACKAGE, backend.activityClassName)
                plan.safeExtras[CID_EXTRA]?.toLongOrNull()?.takeIf { it > 0L }?.let {
                    rewritten.putExtra(CID_EXTRA, it)
                }
                rewritten.takeIf { validateLegacyIntent(it, plan, backend) }
            }

            is HomeVerticalActivityLaunchPlan.United -> {
                rewritten.data = Uri.parse(plan.detailUri)
                rewritten.component = ComponentName(TARGET_PACKAGE, backend.activityClassName)
                rewritten.putExtra(BLROUTER_TARGET_URL_EXTRA, plan.targetUrl)
                rewritten.putExtra(BLROUTER_PAGE_NAME_EXTRA, UNITED_VIDEO_PAGE)
                rewritten.putExtra(BLROUTER_MATCH_RULE_EXTRA, UNITED_VIDEO_PAGE)
                rewritten.putExtra(JUMP_FROM_EXTRA, DETAIL_SOURCE_VALUE)
                rewritten.putExtra(FROM_EXTRA, DETAIL_SOURCE_VALUE)
                if (plan.aid != null && plan.aid > 0L) {
                    rewritten.putExtra(AID_EXTRA, plan.aid)
                }
                if (plan.cid != null && plan.cid > 0L) {
                    rewritten.putExtra(CID_EXTRA, plan.cid)
                }
                if (plan.bvid.isNotEmpty()) {
                    rewritten.putExtra(BVID_EXTRA, plan.bvid)
                }
                rewritten.takeIf { validateUnitedIntent(it, plan, backend) }
            }
        }
    }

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

    private fun launchOriginSpmid(
        extras: Bundle?,
        routeUri: String,
        pureUrlFallback: String?
    ): String? {
        val extraSpmid = extras.extraToken(FROM_SPMID_EXTRA, rejectNonPositive = false)
        if (HomeVerticalDetailRoutePolicy.isDetailPageVerticalSwitch(extraSpmid)) {
            return extraSpmid
        }
        val querySpmid = HomeVerticalDetailRoutePolicy.extractFromSpmid(routeUri)
        if (HomeVerticalDetailRoutePolicy.isDetailPageVerticalSwitch(querySpmid)) {
            return querySpmid
        }
        val pureSpmid = pureUrlFallback?.let(HomeVerticalDetailRoutePolicy::extractFromSpmid)
        if (HomeVerticalDetailRoutePolicy.isDetailPageVerticalSwitch(pureSpmid)) {
            return pureSpmid
        }
        return extraSpmid ?: querySpmid ?: pureSpmid
    }

    private fun describeUriShape(rawUri: String): String {
        val schemeEnd = rawUri.indexOf("://")
        val authorityStart = if (schemeEnd >= 0) schemeEnd + 3 else 0
        val pathStart = rawUri.indexOfAny(charArrayOf('/', '?', '#'), authorityStart)
            .takeIf { it >= 0 } ?: rawUri.length
        val root = if (schemeEnd >= 0) rawUri.substring(0, pathStart) else "none"
        val fragmentStart = rawUri.indexOf('#', pathStart).takeIf { it >= 0 } ?: rawUri.length
        val queryStart = rawUri.indexOf('?', pathStart).takeIf { it in pathStart until fragmentStart }
        val pathEnd = queryStart ?: fragmentStart
        val hasPath = rawUri.substring(pathStart, pathEnd).trim('/').isNotEmpty()
        return "root=$root hasPath=$hasPath len=${rawUri.length}"
    }

    private fun describeIntentShape(intent: Intent, routeUri: String): String {
        val viaPureUrl = intent.data == null
        val uriSummary = describeUriShape(routeUri)
        val cachedExtras = runCatching { intent.extras }.getOrNull()
        val extraKeys = runCatching {
            cachedExtras?.keySet().orEmpty()
                .take(MAX_LOGGED_KEYS)
                .joinToString(",") { key ->
                    @Suppress("DEPRECATION")
                    val type = runCatching { cachedExtras?.get(key) }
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
        intent.component?.className == backend.activityClassName &&
        FORBIDDEN_POLLUTION_EXTRAS.none(intent::hasExtra)

    internal fun validateUnitedIntent(
        intent: Intent,
        plan: HomeVerticalActivityLaunchPlan.United,
        backend: HomeVerticalDetailBackend
    ): Boolean = intent.data?.toString() == plan.detailUri &&
        intent.component?.packageName == TARGET_PACKAGE &&
        intent.component?.className == backend.activityClassName &&
        ((plan.aid != null && plan.aid > 0L) || plan.bvid.isNotEmpty()) &&
        FORBIDDEN_POLLUTION_EXTRAS.none(intent::hasExtra) &&
        intent.getStringExtra(BLROUTER_TARGET_URL_EXTRA) == plan.targetUrl &&
        intent.getStringExtra(BLROUTER_PAGE_NAME_EXTRA) == UNITED_VIDEO_PAGE &&
        intent.getStringExtra(BLROUTER_MATCH_RULE_EXTRA) == UNITED_VIDEO_PAGE &&
        (if (plan.aid != null && plan.aid > 0L) intent.getLongExtra(AID_EXTRA, -1L) == plan.aid else !intent.hasExtra(AID_EXTRA)) &&
        (if (plan.cid != null && plan.cid > 0L) intent.getLongExtra(CID_EXTRA, -1L) == plan.cid else !intent.hasExtra(CID_EXTRA)) &&
        (if (plan.bvid.isNotEmpty()) intent.getStringExtra(BVID_EXTRA) == plan.bvid else !intent.hasExtra(BVID_EXTRA)) &&
        intent.getStringExtra(JUMP_FROM_EXTRA) == DETAIL_SOURCE_VALUE &&
        intent.getStringExtra(FROM_EXTRA) == DETAIL_SOURCE_VALUE

    @Suppress("DEPRECATION")
    private fun Bundle?.extraToken(key: String, rejectNonPositive: Boolean): String? = runCatching {
        when (val value = this?.get(key)) {
            is Int, is Long, is Short, is Byte -> {
                val longVal = (value as Number).toLong()
                if (rejectNonPositive && longVal <= 0L) null else longVal.toString()
            }
            is Boolean -> value.toString()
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

        data class Skipped(val reason: HomeVerticalLaunchSkip?) : LaunchRewrite
    }

    companion object {
        const val ID = "home_vertical_detail"

        internal fun layerStatus(installed: Int, expected: Int): String =
            if (installed == expected) "success" else "partial:$installed/$expected"

        private const val TARGET_PACKAGE = "tv.danmaku.bili"
        private const val CHANNEL_STATUS = "home_vertical_detail_status"
        private const val INTENT_HANDLER_ACTIVITY_CLASS = "tv.danmaku.bili.ui.intent.IntentHandlerActivity"
        private const val THESEUS2_STORY_ENTRANCE_CLASS =
            "com.bilibili.ship.theseus2.united.page.story.StoryEntranceService"
        private const val BOOL_VALUE_CLASS = "com.bapis.bilibili.app.distribution.BoolValue"
        private const val PLAY_CONFIG_CLASS =
            "com.bapis.bilibili.app.distribution.setting.play.PlayConfig"
        private const val K_BOOL_VALUE_CLASS = "com.bapis.bilibili.app.distribution.KBoolValue"
        private const val K_PLAY_CONFIG_CLASS =
            "com.bapis.bilibili.app.distribution.setting.play.KPlayConfig"
        private const val PLAYER_PRELOAD_EXTRA = "player_preload"
        private const val PRELOAD_INFO_EXTRA = "preload_info"
        private const val PLAYER_SHARED_ID_EXTRA = "player_shared_id"
        private const val BUNDLE_KEY_PLAYER_SHARED_ID_EXTRA = "bundle_key_player_shared_id"
        private const val STORY_ITEM_EXTRA = "story_item"
        private const val H5AWAKEN_EXTRA = "h5awaken"
        private const val INTENT_URI_EXTRA = "uri"
        private const val BLROUTER_PURE_URL_EXTRA = "blrouter.pureurl"
        private const val BLROUTER_TARGET_URL_EXTRA = "blrouter.targeturl"
        private const val BLROUTER_PAGE_NAME_EXTRA = "blrouter.pagename"
        private const val BLROUTER_MATCH_RULE_EXTRA = "blrouter.matchrule"
        private const val BLROUTER_PROPS_EXTRA = "blrouter.props"
        private const val BLROUTER_FORWARD_EXTRA = "blrouter.forward"
        private const val COMPAT_PROP_EXTRA = "__compat_prop_in_extras_"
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

        /** 有界：各层原因组合不超过固定常数（< 40 条）。 */
        private val loggedSkipReasons = ConcurrentHashMap.newKeySet<String>()
        private val PLAY_CONFIG_ALL_STORY_GETTERS = listOf(
            "getLandscapeAutoStory",
            "getShouldAutoStory"
        )
        private val PLAY_CONFIG_LANDSCAPE_ONLY_GETTERS = listOf(
            "getLandscapeAutoStory"
        )
        private val STORY_HINT_EXTRA_KEYS_LOWER = setOf(
            "-arouter",
            "-atype",
            "router",
            "type"
        )
        private val FORBIDDEN_POLLUTION_EXTRAS = listOf(
            PLAYER_PRELOAD_EXTRA,
            PRELOAD_INFO_EXTRA,
            PLAYER_SHARED_ID_EXTRA,
            BUNDLE_KEY_PLAYER_SHARED_ID_EXTRA,
            "detail_shared_player_id",
            STORY_ITEM_EXTRA,
            H5AWAKEN_EXTRA,
            BLROUTER_PURE_URL_EXTRA,
            BLROUTER_PROPS_EXTRA,
            BLROUTER_FORWARD_EXTRA,
            COMPAT_PROP_EXTRA,
            "kntr:vertex_source",
            "from_story_bottom_drag",
            "back_story_avid_key",
            "fullscreen_mode",
            "window_fullscreen",
            "content_mode",
            "business_mode",
            "play_mode",
            "capture_bitmap_key",
            "return_transition_key",
            "forward_capture_key"
        )
        private val FORBIDDEN_POLLUTION_EXTRAS_LOWER = FORBIDDEN_POLLUTION_EXTRAS.mapTo(hashSetOf()) { it.lowercase() }

        internal fun normalizeVideoRouteUri(uri: String): String? =
            HomeVerticalDetailRoutePolicy.normalizeVideoDetailUri(uri)

        internal fun resolveCandidateRouteUri(
            dataUri: String?,
            componentClassName: String?,
            pureUrlExtra: String?
        ): String? {
            if (HomeVerticalDetailRoutePolicy.isStrictStoryVideoRoute(dataUri)) {
                return dataUri
            }
            if (HomeVerticalDetailRoutePolicy.isVertexActivityClassName(componentClassName) ||
                HomeVerticalDetailRoutePolicy.isStoryActivityClassName(componentClassName)
            ) {
                pureUrlExtra?.trim()?.takeIf(String::isNotEmpty)?.let { return it }
            }
            return dataUri
        }

        internal fun shouldSanitizeIntentHandlerExtras(
            routeUri: String?,
            fromSpmidExtra: String?,
            extraReader: (String) -> String?
        ): Boolean {
            if (!HomeVerticalDetailRoutePolicy.isStoryOrVideoRoute(routeUri)) return false
            if (HomeVerticalDetailRoutePolicy.isDetailPageVerticalSwitch(fromSpmidExtra) ||
                (routeUri != null && HomeVerticalDetailRoutePolicy.hasDetailPageVerticalSwitchInQuery(routeUri))
            ) {
                return false
            }
            for (key in STORY_HINT_EXTRA_KEYS_LOWER) {
                if (HomeVerticalDetailRoutePolicy.isStoryAttributeValue(extraReader(key))) {
                    return true
                }
            }
            return HomeVerticalDetailRoutePolicy.hasStoryH5AwakenHint(extraReader(H5AWAKEN_EXTRA))
        }

        internal fun filterSafeNavigationFlags(rawFlags: Int): Int =
            rawFlags and HomeVerticalBLRouterBridge.SAFE_NAVIGATION_FLAGS_MASK

        internal fun declaresOnCreate(activityClass: Class<*>): Boolean =
            runCatching {
                KavaMemberLookup.declaredMethods(activityClass) { method ->
                    method.name == "onCreate" && !method.isStatic &&
                        method.parameterCount == 1 && method.parameterTypes[0] == classOf<Bundle>()
                }.isNotEmpty()
            }.getOrDefault(false)
    }
}
