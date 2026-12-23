// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.live.LiveOfflineAutoRedirectPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import io.github.jichuo1.meguviz.hook.api.ParameterAccess
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 阻止进入已下播直播间时自动跳转/滑向其他推荐直播间（独立开关，默认关闭）。
 *
 * 按直播容器家族全版本覆盖（8.84–9.25+，零版本号分支、零硬编码混淆名）：
 * 1. **Classic RoomV3 主链路（`LiveFFKVUtil#getLiveRoomCloseScrollNext()`）**：
 *    在 `LiveGlobalFeedServiceImpl` 执行移除当前房间与派发 `LIVE_FEEDS_NOW_LIVE_CLOSE` 之前返回 `true` 早退，
 *    保护当前房间列表与游标状态，且不影响手动上下滑。
 * 2. **Classic RoomV3 行为兜底（`LiveGlobalFeedServiceImpl`）**：
 *    通过直接类或稳定内部类 `$loadRoomFeedList$6` 解析宿主服务类，校验 `BehaviorType.LIVE_FEEDS_NOW_LIVE_CLOSE`
 *    枚举常量存在后拦截下播行为，放行正常上下滑与重连行为。
 * 3. **New Compose FeedRoom / KMP 主链路（`KConfig#ff("dd.live_room_close_scroll_next", false)`）**：
 *    按精确开关名把云控标志覆写为 `true`，使 `LiveFeedRoomListStore` 自身在下播关闭回调入口直接早退，
 *    绝不盲目吞掉未锚定的业务方法。
 */
internal class LiveOfflineAutoRedirectFeatureInstaller(
    private val enabled: Boolean
) : FeatureInstaller {

    override val id: String = ID
    override val capabilityIds: List<String> = if (enabled) listOf(ID) else emptyList()

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!enabled) {
            environment.reportStatus(CHANNEL_STATUS, "disabled")
            return FeatureInstallResult.Skipped("disabled")
        }
        if (environment.processName != TARGET_PACKAGE) {
            return FeatureInstallResult.Skipped("non-main-process")
        }
        val loader = environment.classLoader ?: return missing(environment, "missing-class-loader")

        val loggedStages = ConcurrentHashMap.newKeySet<String>()
        val observedOnce = AtomicBoolean(false)
        val appliedOnce = AtomicBoolean(false)
        fun markObserved() {
            if (observedOnce.compareAndSet(false, true)) {
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
            }
        }
        fun markApplied() {
            markObserved()
            if (appliedOnce.compareAndSet(false, true)) {
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
            }
        }
        fun logFailure(stage: String, err: Throwable) {
            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ERROR)
            if (loggedStages.add(stage)) {
                environment.logError(
                    "${ID}_$stage",
                    "[BIL] 阻止下播直播间自动跳转异常($stage): ${err.javaClass.simpleName}"
                )
            }
        }

        var expected = 0
        var installed = 0

        // 1. Classic RoomV3 主开关（8.84–9.25+ 均存在，始终留在覆盖分母）
        expected++
        if (installLiveFfkvFlag(environment, loader, ::markObserved, ::markApplied, ::logFailure)) {
            installed++
        }

        // 2. Classic RoomV3 行为兜底（存在 LiveRoomFeedBehavior 家族时即计入分母，避免 R8 改名静默缩分母）
        val behaviorClass = KavaMemberLookup.classOrNull(loader, LIVE_ROOM_FEED_BEHAVIOR_CLASS)
        if (behaviorClass != null) {
            expected++
            val globalFeedClass = resolveGlobalFeedServiceClass(loader)
            if (globalFeedClass != null &&
                installClassicBehaviorGuard(environment, loader, globalFeedClass, behaviorClass, ::markObserved, ::markApplied, ::logFailure)
            ) {
                installed++
            }
        }

        // 3. New Compose FeedRoom & KMP 云控开关（存在 KConfig 时计入分母并安装）
        val kConfigClass = KavaMemberLookup.classOrNull(loader, KCONFIG_CLASS)
        if (kConfigClass != null) {
            expected++
            if (installKConfigFlag(environment, kConfigClass, ::markObserved, ::markApplied, ::logFailure)) {
                installed++
            }
        }

        val ready = installed > 0
        environment.reportCapabilityCoverage(ID, ready, installed, expected)
        if (installed == 0) {
            environment.reportStatus(CHANNEL_STATUS, "missing-targets")
            return FeatureInstallResult.Skipped("missing-live-offline-redirect-targets")
        }
        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ADAPTED)
        val complete = installed == expected
        environment.reportStatus(CHANNEL_STATUS, if (complete) "success" else "partial:$installed/$expected")
        return FeatureInstallResult.Installed(installed, complete = complete)
    }

    private fun installLiveFfkvFlag(
        environment: HookEnvironment,
        loader: ClassLoader,
        onObserved: () -> Unit,
        onApplied: () -> Unit,
        onError: (String, Throwable) -> Unit
    ): Boolean {
        val ffkvClass = KavaMemberLookup.classOrNull(loader, LIVE_FFKV_UTIL_CLASS) ?: return false
        val method = KavaMemberLookup.methodOrNull(ffkvClass, METHOD_CLOSE_SCROLL_NEXT)
            ?.takeIf { !it.isStatic && it.returnType == Boolean::class.javaPrimitiveType }
            ?: return false
        return runCatching {
            environment.registrar.exact(
                "$ID.classic_ffkv",
                ffkvClass,
                method.name
            ) {
                after(ParameterAccess.NO_ARGS) {
                    if (hasThrowable) return@after
                    onObserved()
                    if (result != true) {
                        result = true
                        onApplied()
                    }
                }
            }
            true
        }.getOrElse {
            onError("classic_ffkv", it)
            false
        }
    }

    private fun installClassicBehaviorGuard(
        environment: HookEnvironment,
        loader: ClassLoader,
        globalFeedClass: Class<*>,
        behaviorClass: Class<*>,
        onObserved: () -> Unit,
        onApplied: () -> Unit,
        onError: (String, Throwable) -> Unit
    ): Boolean {
        val behaviorTypeClass = KavaMemberLookup.classOrNull(loader, LIVE_ROOM_FEED_BEHAVIOR_TYPE_CLASS)
            ?: return false
        if (!hasNowLiveCloseConstant(behaviorTypeClass)) return false
        val typeField = resolveBehaviorTypeField(behaviorClass, behaviorTypeClass) ?: return false
        val emitMethod = resolveBehaviorSinkMethod(globalFeedClass, behaviorClass) ?: return false
        return runCatching {
            environment.registrar.exact(
                "$ID.classic_behavior_guard",
                globalFeedClass,
                emitMethod.name,
                behaviorClass
            ) {
                before(ParameterAccess.READ_ARGS_VIEW) {
                    val behavior = argOrNull(0) ?: return@before
                    val typeEnum = try {
                        typeField.get(behavior) as? Enum<*>
                    } catch (err: Throwable) {
                        onError("classic_behavior_read", err)
                        return@before
                    }
                    onObserved()
                    if (LiveOfflineAutoRedirectPolicy.shouldSuppressBehaviorTypeName(typeEnum?.name)) {
                        result = null
                        onApplied()
                    }
                }
            }
            true
        }.getOrElse {
            onError("classic_behavior_guard", it)
            false
        }
    }

    private fun installKConfigFlag(
        environment: HookEnvironment,
        kConfigClass: Class<*>,
        onObserved: () -> Unit,
        onApplied: () -> Unit,
        onError: (String, Throwable) -> Unit
    ): Boolean {
        val ffMethod = KavaMemberLookup.methodOrNull(
            kConfigClass,
            METHOD_KCONFIG_FF,
            classOf<String>(),
            classOf<Boolean>()
        )?.takeIf { !it.isStatic && it.returnType == Boolean::class.javaPrimitiveType }
            ?: return false
        return runCatching {
            environment.registrar.exact(
                "$ID.feedroom_kconfig",
                kConfigClass,
                ffMethod.name,
                classOf<String>(),
                classOf<Boolean>()
            ) {
                after(ParameterAccess.READ_ARGS_VIEW) {
                    if (hasThrowable || !LiveOfflineAutoRedirectPolicy.shouldOverrideKConfigFlag(argOrNull(0) as? String)) {
                        return@after
                    }
                    onObserved()
                    if (result != true) {
                        result = true
                        onApplied()
                    }
                }
            }
            true
        }.getOrElse {
            onError("feedroom_kconfig", it)
            false
        }
    }

    private fun missing(environment: HookEnvironment, reason: String): FeatureInstallResult {
        environment.reportCapabilityCoverage(ID, false, 0, 1)
        environment.reportStatus(CHANNEL_STATUS, reason)
        return FeatureInstallResult.Skipped(reason)
    }

    companion object {
        const val ID = "live_block_offline_auto_redirect"
        private const val CHANNEL_STATUS = "live_block_offline_auto_redirect_status"
        private const val TARGET_PACKAGE = "tv.danmaku.bili"

        internal const val LIVE_FFKV_UTIL_CLASS = "com.bilibili.bililive.infra.util.ff.LiveFFKVUtil"
        private const val METHOD_CLOSE_SCROLL_NEXT = "getLiveRoomCloseScrollNext"

        internal const val LIVE_GLOBAL_FEED_SERVICE_PACKAGE =
            "com.bilibili.bililive.room.biz.global.feed."
        internal const val LIVE_GLOBAL_FEED_SERVICE_CLASS =
            "com.bilibili.bililive.room.biz.global.feed.LiveGlobalFeedServiceImpl"
        private const val LIVE_GLOBAL_FEED_SERVICE_LAMBDA_CLASS =
            "com.bilibili.bililive.room.biz.global.feed.LiveGlobalFeedServiceImpl\$loadRoomFeedList\$6"
        internal const val LIVE_ROOM_FEED_BEHAVIOR_CLASS =
            "com.bilibili.bililive.room.ui.roomv3.vertical.roomfeed.LiveRoomFeedBehavior"
        internal const val LIVE_ROOM_FEED_BEHAVIOR_TYPE_CLASS =
            "com.bilibili.bililive.room.ui.roomv3.vertical.roomfeed.LiveRoomFeedBehavior\$BehaviorType"

        internal const val KCONFIG_CLASS = "kntr.base.config.KConfig"
        private const val METHOD_KCONFIG_FF = "ff"

        internal fun resolveGlobalFeedServiceClass(loader: ClassLoader): Class<*>? {
            KavaMemberLookup.classOrNull(loader, LIVE_GLOBAL_FEED_SERVICE_CLASS)?.let { return it }
            val lambdaClass = KavaMemberLookup.classOrNull(loader, LIVE_GLOBAL_FEED_SERVICE_LAMBDA_CLASS)
                ?: return null
            return resolveGlobalFeedOuterClass(lambdaClass)
        }

        internal fun resolveGlobalFeedOuterClass(lambdaClass: Class<*>): Class<*>? =
            KavaMemberLookup.declaredFields(lambdaClass, makeAccessible = true) { field ->
                !field.isStatic &&
                    field.type != lambdaClass &&
                    field.type.name.startsWith(LIVE_GLOBAL_FEED_SERVICE_PACKAGE)
            }.map { it.type }.distinct().singleOrNull()

        internal fun hasNowLiveCloseConstant(behaviorTypeClass: Class<*>): Boolean {
            if (!behaviorTypeClass.isEnum) return false
            val constants = behaviorTypeClass.enumConstants ?: return false
            return constants.any { (it as? Enum<*>)?.name == LiveOfflineAutoRedirectPolicy.BEHAVIOR_TYPE_NOW_LIVE_CLOSE }
        }

        internal fun resolveBehaviorTypeField(
            behaviorClass: Class<*>,
            behaviorTypeClass: Class<*>
        ): Field? = KavaMemberLookup.declaredFields(behaviorClass, makeAccessible = true) { field ->
            !field.isStatic && field.type == behaviorTypeClass
        }.singleOrNull()

        internal fun resolveBehaviorSinkMethod(
            globalFeedClass: Class<*>,
            behaviorClass: Class<*>
        ): Method? = KavaMemberLookup.declaredMethods(globalFeedClass, makeAccessible = true) { method ->
            !method.isStatic &&
                !method.isSynthetic &&
                !method.isBridge &&
                method.returnType == Void.TYPE &&
                method.parameterCount == 1 &&
                method.parameterTypes[0] == behaviorClass
        }.singleOrNull()
    }
}
