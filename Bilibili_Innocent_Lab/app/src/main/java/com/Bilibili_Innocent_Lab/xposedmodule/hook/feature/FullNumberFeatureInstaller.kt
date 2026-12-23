// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import java.util.concurrent.atomic.AtomicBoolean

/** 完整数字显示：在宿主统一数字格式化边界返回原始非负整数，避免“万/亿”缩写。 */
internal class FullNumberFeatureInstaller(
    private val enabled: Boolean,
    private val points: VersionAdapter.FullNumberPoints?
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
        val adapted = points?.formatterMethods?.takeIf { it.isNotEmpty() }
            ?: return missing(environment, "missing-adapter-point")

        val observed = AtomicBoolean(false)
        val applied = AtomicBoolean(false)
        var installedCount = 0
        adapted.forEachIndexed { index, point ->
            runCatching {
                val expectedParamCount = point.paramClassNames?.size
                environment.registrar.adapted("number.full.format.$index", point) {
                    before {
                        if (!observed.get() && observed.compareAndSet(false, true)) {
                            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
                        }
                        formatOverrideText(args, expectedParamCount ?: args.size)?.let { formatted ->
                            result = formatted
                            if (!applied.get() && applied.compareAndSet(false, true)) {
                                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                            }
                        }
                    }
                }
                installedCount += 1
            }.onFailure { throwable ->
                environment.logError(
                    "full_number_method_$index",
                    "[BIL] 完整数字格式化 Hook 注册失败(" +
                        "${point.className}#${point.methodName}): $throwable"
                )
            }
        }

        if (installedCount == 0) return missing(environment, "registration-failed")
        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ADAPTED)
        val status = if (installedCount == adapted.size) {
            "success"
        } else {
            "partial:$installedCount/${adapted.size}"
        }
        environment.reportStatus(CHANNEL_STATUS, status)
        if (installedCount != adapted.size) {
            environment.logError(
                "full_number_partial",
                "[BIL] 完整数字显示部分安装，hooks=$installedCount/${adapted.size}"
            )
        } else {
            environment.logInfo(
                "full_number_ok",
                "[BIL] 完整数字显示已安装，hooks=$installedCount"
            )
        }
        return FeatureInstallResult.Installed(installedCount, complete = installedCount == adapted.size)
    }

    private fun missing(
        environment: HookEnvironment,
        reason: String
    ): FeatureInstallResult.Skipped {
        environment.reportStatus(CHANNEL_STATUS, reason)
        environment.logError("full_number_missing", "[BIL] 完整数字显示适配不完整: $reason")
        return FeatureInstallResult.Skipped(reason)
    }

    companion object {
        const val ID = "full_number_display"
        private const val TARGET_PACKAGE = "tv.danmaku.bili"
        private const val CHANNEL_STATUS = "full_number_status"

        /**
         * 计算覆盖文本：保留多参重载（如 `format(0, "评论")` / `format(0L, "赞")`）中的 0 值默认占位文案，
         * 避免将“评论/赞/转发”等按钮文本强行覆盖为 `"0"`。
         */
        internal fun formatOverrideText(args: Array<Any?>, parameterCount: Int = args.size): String? {
            val first = args.firstOrNull()
            val text = rawNumberText(first) ?: return null
            if (parameterCount > 1 && isZeroValue(first)) {
                for (i in 1 until args.size) {
                    val fallback = args[i] as? CharSequence
                    if (fallback != null && fallback.isNotBlank()) return null
                }
            }
            return text
        }

        private fun isZeroValue(value: Any?): Boolean = when (value) {
            is Byte -> value.toInt() == 0
            is Short -> value.toInt() == 0
            is Int -> value == 0
            is Long -> value == 0L
            is String -> value.isNotEmpty() && value.all { it == '0' }
            else -> false
        }

        /** 只接管非负整数；负数、空值和非纯数字字符串故障开放给宿主。 */
        internal fun rawNumberText(value: Any?): String? = when (value) {
            is Byte -> value.toLong().takeIf { it >= 0L }?.toString()
            is Short -> value.toLong().takeIf { it >= 0L }?.toString()
            is Int -> value.takeIf { it >= 0 }?.toString()
            is Long -> value.takeIf { it >= 0L }?.toString()
            is String -> value.takeIf { text ->
                text.isNotEmpty() && text.all { it in '0'..'9' }
            }
            else -> null
        }
    }
}
