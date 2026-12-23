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
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 阻止进入已下播直播间时自动跳转至其他直播间（独立开关，默认关闭）。
 *
 * 按直播容器家族双链覆盖（零硬编码版本号、零混淆方法/字段名）：
 * 1. **Classic RoomV3 家族**（8.84–9.25+ 全覆盖）：
 *    - `LiveFFKVUtil#getLiveRoomCloseScrollNext() -> true`（宿主自身“关闭下播自动滑走”开关）；
 *    - 兜底拦截 `LiveGlobalFeedServiceImpl` 唯一接收 `LiveRoomFeedBehavior` 的派发方法，
 *      仅当其 `BehaviorType` 枚举名为 `LIVE_FEEDS_NOW_LIVE_CLOSE` 时跳过，不影响手动滑切与刷新。
 * 2. **New Compose FeedRoom 家族**（9.25+）：
 *    - `KConfig#ff("dd.live_room_close_scroll_next", default) -> true`（精确键名命中，零误伤）；
 *    - 兜底拦截 `LiveFeedRoomListStore` 唯一的 `(long) -> void` 下播自动切房方法，
 *      结构不唯一时放弃兜底，仅保留已精确命中的 `KConfig#ff`。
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

        val loggedError = AtomicBoolean(false)
        val observedOnce = AtomicBoolean(false)
        fun markObserved() {
            if (observedOnce.compareAndSet(false, true)) {
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
            }
        }
        fun markApplied() {
            markObserved()
            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
        }
        fun logFailure(stage: String, err: Throwable) {
            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ERROR)
            if (loggedError.compareAndSet(false, true)) {
                environment.logError(
                    "${ID}_$stage",
                    "[BIL] 阻止下播直播间自动跳转异常($stage): ${err.javaClass.simpleName}"
                )
            }
        }

        var expected = 0
        var installed = 0

        // 1. Classic RoomV3: LiveFFKVUtil#getLiveRoomCloseScrollNext() (8.84–9.25+ 均存在)
        expected++
        val ffkvOk = installLiveFfkvFlag(environment, loader, ::markApplied, ::logFailure)
        if (ffkvOk) installed++

        // 2. Classic RoomV3 兜底：LiveGlobalFeedServiceImpl(LiveRoomFeedBehavior) 过滤 LIVE_FEEDS_NOW_LIVE_CLOSE
        val globalFeedClass = KavaMemberLookup.classOrNull(loader, LIVE_GLOBAL_FEED_SERVICE_CLASS)
        if (globalFeedClass != null) {
            expected++
            if (installClassicBehaviorGuard(environment, loader, globalFeedClass, ::markApplied, ::logFailure)) {
                installed++
            }
        }

        // 3. New Compose FeedRoom & KMP 通用配置：KConfig#ff("dd.live_room_close_scroll_next", default)
        val kConfigClass = KavaMemberLookup.classOrNull(loader, KCONFIG_CLASS)
        if (kConfigClass != null) {
            expected++
            if (installKConfigFlag(environment, kConfigClass, ::markApplied, ::logFailure)) {
                installed++
            }
        }

        // 4. New Compose FeedRoom 兜底：LiveFeedRoomListStore 唯一 (long) -> void 下播自动切房方法
        val feedRoomStoreClass = KavaMemberLookup.classOrNull(loader, LIVE_FEED_ROOM_LIST_STORE_CLASS)
        if (feedRoomStoreClass != null) {
            expected++
            if (installFeedRoomStoreGuard(environment, feedRoomStoreClass, ::markApplied, ::logFailure)) {
                installed++
            }
        }

        environment.reportCapabilityCoverage(ID, true, installed, expected)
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
        onApplied: () -> Unit,
        onError: (String, Throwable) -> Unit
    ): Boolean {
        val ffkvClass = KavaMemberLookup.classOrNull(loader, LIVE_FFKV_UTIL_CLASS) ?: return false
        val method = KavaMemberLookup.declaredMethodOrNull(ffkvClass, METHOD_CLOSE_SCROLL_NEXT)
            ?.takeIf { !it.isStatic && it.returnType == Boolean::class.javaPrimitiveType }
            ?: return false
        return runCatching {
            environment.registrar.exact(
                "$ID.classic_ffkv",
                ffkvClass,
                method.name
            ) {
                before {
                    result = true
                    onApplied()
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
        onApplied: () -> Unit,
        onError: (String, Throwable) -> Unit
    ): Boolean {
        val behaviorClass = KavaMemberLookup.classOrNull(loader, LIVE_ROOM_FEED_BEHAVIOR_CLASS) ?: return false
        val behaviorTypeClass = KavaMemberLookup.classOrNull(loader, LIVE_ROOM_FEED_BEHAVIOR_TYPE_CLASS)
            ?: return false
        val typeField = resolveBehaviorTypeField(behaviorClass, behaviorTypeClass) ?: return false
        val emitMethod = resolveBehaviorSinkMethod(globalFeedClass, behaviorClass) ?: return false
        return runCatching {
            environment.registrar.exact(
                "$ID.classic_behavior_guard",
                globalFeedClass,
                emitMethod.name,
                behaviorClass
            ) {
                before {
                    val behavior = argOrNull(0) ?: return@before
                    val typeEnum = runCatching { typeField.get(behavior) as? Enum<*> }.getOrNull()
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
        onApplied: () -> Unit,
        onError: (String, Throwable) -> Unit
    ): Boolean {
        val ffMethod = KavaMemberLookup.declaredMethodOrNull(
            kConfigClass,
            METHOD_KCONFIG_FF,
            classOf<String>(),
            Boolean::class.javaPrimitiveType!!
        )?.takeIf { !it.isStatic && it.returnType == Boolean::class.javaPrimitiveType }
            ?: return false
        return runCatching {
            environment.registrar.exact(
                "$ID.feedroom_kconfig",
                kConfigClass,
                ffMethod.name,
                classOf<String>(),
                Boolean::class.javaPrimitiveType!!
            ) {
                before {
                    val key = argOrNull(0) as? String ?: return@before
                    if (LiveOfflineAutoRedirectPolicy.shouldOverrideKConfigFlag(key)) {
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

    private fun installFeedRoomStoreGuard(
        environment: HookEnvironment,
        feedRoomStoreClass: Class<*>,
        onApplied: () -> Unit,
        onError: (String, Throwable) -> Unit
    ): Boolean {
        val autoSlideMethod = resolveFeedRoomAutoSlideMethod(feedRoomStoreClass) ?: return false
        return runCatching {
            environment.registrar.exact(
                "$ID.feedroom_store_guard",
                feedRoomStoreClass,
                autoSlideMethod.name,
                Long::class.javaPrimitiveType!!
            ) {
                before {
                    result = null
                    onApplied()
                }
            }
            true
        }.getOrElse {
            onError("feedroom_store_guard", it)
            false
        }
    }

    private fun missing(environment: HookEnvironment, reason: String): FeatureInstallResult {
        environment.reportCapabilityCoverage(ID, true, 0, 1)
        environment.reportStatus(CHANNEL_STATUS, reason)
        return FeatureInstallResult.Skipped(reason)
    }

    companion object {
        const val ID = "live_block_offline_auto_redirect"
        private const val CHANNEL_STATUS = "live_block_offline_auto_redirect_status"
        private const val TARGET_PACKAGE = "tv.danmaku.bili"

        private const val LIVE_FFKV_UTIL_CLASS = "com.bilibili.bililive.infra.util.ff.LiveFFKVUtil"
        private const val METHOD_CLOSE_SCROLL_NEXT = "getLiveRoomCloseScrollNext"

        private const val LIVE_GLOBAL_FEED_SERVICE_CLASS =
            "com.bilibili.bililive.room.biz.global.feed.LiveGlobalFeedServiceImpl"
        private const val LIVE_ROOM_FEED_BEHAVIOR_CLASS =
            "com.bilibili.bililive.room.ui.roomv3.vertical.roomfeed.LiveRoomFeedBehavior"
        private const val LIVE_ROOM_FEED_BEHAVIOR_TYPE_CLASS =
            "com.bilibili.bililive.room.ui.roomv3.vertical.roomfeed.LiveRoomFeedBehavior\$BehaviorType"

        private const val KCONFIG_CLASS = "kntr.base.config.KConfig"
        private const val METHOD_KCONFIG_FF = "ff"

        private const val LIVE_FEED_ROOM_LIST_STORE_CLASS =
            "com.bilibili.live.feedroom.feed.store.LiveFeedRoomListStore"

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

        internal fun resolveFeedRoomAutoSlideMethod(feedRoomStoreClass: Class<*>): Method? =
            KavaMemberLookup.declaredMethods(feedRoomStoreClass, makeAccessible = true) { method ->
                !method.isStatic &&
                    !method.isSynthetic &&
                    !method.isBridge &&
                    method.returnType == Void.TYPE &&
                    method.parameterCount == 1 &&
                    method.parameterTypes[0] == Long::class.javaPrimitiveType
            }.singleOrNull()
    }
}
