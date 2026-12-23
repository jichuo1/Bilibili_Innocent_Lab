// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import java.lang.reflect.Method

/**
 * 打开宿主自带的「后台播放使用系统媒体控制」开关。
 *
 * 这个能力宿主已经实现，只是被设备决策位关着。所以这里不自己造通知，只在
 * `DeviceDecision#getBoolean(String, ...)` 这一个查询边界上，对
 * [DEVICE_DECISION_KEY] 这一个 key 返回 true。
 *
 * **为什么不挂 `ConfigManager$Companion#isHitFF`**（哔哩漫游的做法）：
 * 2026-09-06 对 8.84.0–9.11.0 共 26 个宿主版本逐个扫描 dex 字符串，
 * `ff_background_use_system_media_controls` **一次都没有出现过**，而
 * `dd_enable_system_media_control` 26 版全都在。`isHitFF` 又是启动期被 20 个 dex 调用的热
 * 路径，挂一个永远不可能命中的拦截器既白付开销，又会让覆盖分母虚高（"2/2 success"里有
 * 一半永远不干活）。将来某次宿主接入若在 dex 里扫到了那个 key，再按同样的
 * [installKeyOverride] 形状加回来即可。
 *
 * **版本覆盖（2026-09-06 离线核对 8.84.0–9.11.0 共 26 版）**：`getBoolean(String, boolean)`
 * 26 版齐全；`dd_enable_system_media_control` 字符串 26 版都在。
 *
 * **热路径提醒**：这个方法在启动期会被调用成百上千次。回调体因此只做一次字符串相等
 * 判断，命中才写返回值，未命中立刻回落到原实现；不要在这里加任何解析、日志或集合分配。
 */
internal class SystemMediaNotificationFeatureInstaller(
    private val enabled: Boolean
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
        val loader = environment.classLoader ?: return missing(environment, "missing-class-loader")
        val targets = collectTargets(loader)
        if (targets.isEmpty()) return missing(environment, "missing-config-boundary")

        var installed = 0
        targets.forEach { target ->
            if (installKeyOverride(environment, target.hookId, target.method, target.keyIndex)) {
                installed += 1
            }
        }
        if (installed == 0) return missing(environment, "registration-failed")

        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ADAPTED)
        val status = if (installed == targets.size) {
            "success"
        } else {
            "partial:$installed/${targets.size}"
        }
        environment.reportStatus(CHANNEL_STATUS, status)
        if (status == "success") {
            environment.logInfo(
                "system_media_ok",
                "[BIL] 系统媒体控制通知已安装，hooks=$installed"
            )
        } else {
            environment.logError(
                "system_media_partial",
                "[BIL] 系统媒体控制通知部分安装，status=$status"
            )
        }
        return FeatureInstallResult.Installed(installed, complete = installed == targets.size)
    }

    private data class Target(val hookId: String, val method: Method, val keyIndex: Int)

    private fun collectTargets(loader: ClassLoader): List<Target> {
        val targets = mutableListOf<Target>()
        val seen = HashSet<Method>()
        fun add(hookId: String, method: Method, keyIndex: Int) {
            if (seen.add(method)) targets += Target(hookId, method, keyIndex)
        }

        val facade = KavaMemberLookup.classOrNull(loader, DEVICE_DECISION_CLASS)
        if (facade != null) {
            // 同名多重载（当前版本有 (String, boolean) 与 (String, boolean, Function1) 两个），
            // 每个都是独立的查询入口，各算一个覆盖单位。
            KavaMemberLookup.declaredMethods(facade, makeAccessible = true) { method ->
                !method.isStatic && method.name == DEVICE_DECISION_METHOD &&
                    method.returnType == classOf<Boolean>() &&
                    method.parameterTypes.firstOrNull() == classOf<String>()
            }.forEachIndexed { index, method ->
                add("system.media.dd.$index", method, keyIndex = 0)
            }
        }
        // 8.99–9.22 实证 dd_enable_system_media_control 可经 GDeviceDecision 实现类 / IDeviceDecisionKt / KConfig 读取；
        // 按宿主实际存在的入口按需覆盖，热路径仍只做单次键名相等比较，零分配。
        discoverDeviceDecisionImplementations(loader, facade).forEachIndexed { ownerIdx, owner ->
            KavaMemberLookup.declaredMethods(owner, makeAccessible = true) { method ->
                !method.isStatic && method.name == DEVICE_DECISION_METHOD &&
                    method.returnType == classOf<Boolean>() &&
                    method.parameterCount in 2..3 &&
                    method.parameterTypes[0] == classOf<String>() &&
                    method.parameterTypes[1] == classOf<Boolean>()
            }.forEachIndexed { methodIdx, method ->
                add("system.media.dd_impl.$ownerIdx.$methodIdx", method, keyIndex = 0)
            }
        }
        KavaMemberLookup.classOrNull(loader, KOTLIN_DD_CLASS)?.let { owner ->
            KavaMemberLookup.declaredMethods(owner, makeAccessible = true) { method ->
                method.isStatic && method.name == KOTLIN_DD_METHOD &&
                    method.returnType == classOf<Boolean>() &&
                    method.parameterCount in 3..4 &&
                    method.parameterTypes[1] == classOf<String>() &&
                    method.parameterTypes[2] == classOf<Boolean>()
            }.forEachIndexed { index, method ->
                add("system.media.kotlin_dd.$index", method, keyIndex = 1)
            }
        }
        KavaMemberLookup.classOrNull(loader, KCONFIG_CLASS)?.let { owner ->
            KavaMemberLookup.declaredMethods(owner, makeAccessible = true) { method ->
                !method.isStatic && method.name == KCONFIG_METHOD &&
                    method.returnType == classOf<Boolean>() &&
                    method.parameterCount == 2 &&
                    method.parameterTypes[0] == classOf<String>() &&
                    method.parameterTypes[1] == classOf<Boolean>()
            }.forEachIndexed { index, method ->
                add("system.media.kconfig.$index", method, keyIndex = 0)
            }
        }
        return targets
    }

    private fun discoverDeviceDecisionImplementations(
        loader: ClassLoader,
        facade: Class<*>?
    ): List<Class<*>> {
        val contract = KavaMemberLookup.classOrNull(loader, GDEVICE_DECISION_CLASS) ?: return emptyList()
        val declared = facade?.let { owner ->
            KavaMemberLookup.declaredFields(owner, makeAccessible = true).mapNotNull { field ->
                field.type.takeIf { candidate ->
                    candidate != facade && !candidate.isInterface && !candidate.isPrimitive &&
                        contract.isAssignableFrom(candidate)
                }
            }
        }.orEmpty()
        val scanned = ('a'..'z').mapNotNull { leaf ->
            KavaMemberLookup.classOrNull(loader, "$DEVICE_DECISION_PACKAGE.$leaf")
        }
        return (declared + scanned).distinct().filter { candidate ->
            candidate != facade && !candidate.isInterface && contract.isAssignableFrom(candidate)
        }
    }

    private fun installKeyOverride(
        environment: HookEnvironment,
        id: String,
        method: Method,
        keyIndex: Int
    ): Boolean = runCatching {
        environment.registrar.exact(
            id,
            method.declaringClass,
            method.name,
            *method.parameterTypes
        ) {
            before {
                if (argOrNull(keyIndex) != DEVICE_DECISION_KEY) return@before
                result = true
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
            }
        }
        true
    }.getOrElse { throwable ->
        environment.logError(
            "system_media_register_${id.substringAfterLast('.')}",
            "[BIL] 系统媒体控制通知 Hook 注册失败($id): $throwable"
        )
        false
    }

    private fun missing(
        environment: HookEnvironment,
        reason: String
    ): FeatureInstallResult.Skipped {
        environment.reportStatus(CHANNEL_STATUS, reason)
        environment.logError(
            "system_media_missing",
            "[BIL] 系统媒体控制通知适配不完整: $reason"
        )
        return FeatureInstallResult.Skipped(reason)
    }

    companion object {
        const val ID = "system_media_notification"
        private const val TARGET_PACKAGE = "tv.danmaku.bili"
        private const val CHANNEL_STATUS = "system_media_notification_status"
        private const val DEVICE_DECISION_PACKAGE = "com.bilibili.lib.dd"
        private const val DEVICE_DECISION_CLASS = "$DEVICE_DECISION_PACKAGE.DeviceDecision"
        private const val GDEVICE_DECISION_CLASS = "$DEVICE_DECISION_PACKAGE.GDeviceDecision"
        private const val DEVICE_DECISION_METHOD = "getBoolean"
        private const val KOTLIN_DD_CLASS = "kntr.base.dd.IDeviceDecisionKt"
        private const val KOTLIN_DD_METHOD = "getBool"
        private const val KCONFIG_CLASS = "kntr.base.config.KConfig"
        private const val KCONFIG_METHOD = "ff"
        internal const val DEVICE_DECISION_KEY = "dd_enable_system_media_control"
    }
}
