// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.PgcAutoActivityPopupLocator
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/** 影视页运营半屏的独立安装单元；不接管播放器、支付或通用 Web 浮层。 */
internal class PgcAutoActivityPopupFeatureInstaller(
    private val enabled: Boolean,
    private val points: VersionAdapter.PgcAutoActivityPopupPoints?
) : FeatureInstaller {
    override val id = ID

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!enabled) {
            environment.reportStatus(CHANNEL_STATUS, "disabled")
            return FeatureInstallResult.Skipped("disabled")
        }
        if (environment.processName != "tv.danmaku.bili") {
            return FeatureInstallResult.Skipped("non-main-process")
        }
        val loader = environment.classLoader ?: return missing(environment, "missing-class-loader")
        val shapeFailure = AtomicBoolean(false)
        val typeFailure = AtomicBoolean(false)
        val resultFailure = AtomicBoolean(false)
        val observed = AtomicBoolean(false)
        val applied = AtomicBoolean(false)

        fun reportOnce(flag: AtomicBoolean, reason: String) {
            if (flag.compareAndSet(false, true)) {
                runCatching {
                    environment.logError("pgc_auto_activity_$reason", "[BIL] 影视活动半屏过滤: $reason")
                }
            }
        }
        fun evidenceOnce(flag: AtomicBoolean, stage: FeatureRuntimeStage) {
            if (flag.compareAndSet(false, true)) {
                runCatching { environment.reportRuntimeEvidence(ID, stage) }
            }
        }

        var legacyInstalled = false
        var legacyReason = "missing-adapter-point"
        val adapted = points
        if (adapted != null) {
            val runtime = PgcAutoActivityPopupLocator.resolveRuntime(loader, adapted)
            if (runtime == null) {
                legacyReason = "missing-verified-nullable-structure"
            } else {
                legacyInstalled = runCatching {
                    environment.registrar.adapted("pgc.auto_activity.construct", adapted.construct) {
                        before {
                            val decision = PgcAutoActivityPopupPolicy.filter(
                                args.singleOrNull(), runtime.parameterCount, runtime.popupIndex,
                                runtime.popupType
                            )
                            when (decision) {
                                PgcAutoActivityPopupPolicy.Decision.Absent -> Unit
                                PgcAutoActivityPopupPolicy.Decision.InvalidShape ->
                                    reportOnce(shapeFailure, "argument-shape")
                                PgcAutoActivityPopupPolicy.Decision.UnexpectedType ->
                                    reportOnce(typeFailure, "popup-type")
                                is PgcAutoActivityPopupPolicy.Decision.Filtered -> {
                                    args[0] = decision.values
                                    setObjectExtra(FILTERED_EXTRA, true)
                                    evidenceOnce(observed, FeatureRuntimeStage.OBSERVED)
                                }
                            }
                        }
                        after {
                            if (getObjectExtra(FILTERED_EXTRA) != true) return@after
                            // 原方法成功且实际模型已没有半屏才计入 APPLIED，不能拿改参数当效果证明。
                            val removed = !hasThrowable && runCatching {
                                runtime.modelType.isInstance(result) && runtime.popupField.get(result) == null
                            }.getOrDefault(false)
                            if (removed) evidenceOnce(applied, FeatureRuntimeStage.APPLIED)
                            else reportOnce(resultFailure, "construction-unconfirmed")
                        }
                    }
                    true
                }.getOrElse {
                    legacyReason = "registration-failed"
                    false
                }
            }
        }

        var theseus2Installed = false
        val theseus2Show = resolveTheseus2ImageDialogShow(loader)
        if (theseus2Show != null) {
            theseus2Installed = runCatching {
                environment.registrar.exact(
                    HOOK_THESEUS2_IMAGE_DIALOG,
                    theseus2Show.declaringClass,
                    theseus2Show.name,
                    *theseus2Show.parameterTypes
                ) {
                    before {
                        result = null
                        evidenceOnce(observed, FeatureRuntimeStage.OBSERVED)
                        evidenceOnce(applied, FeatureRuntimeStage.APPLIED)
                    }
                }
                true
            }.getOrElse {
                if (legacyReason == "missing-adapter-point") legacyReason = "registration-failed"
                false
            }
        }

        val installed = (if (legacyInstalled) 1 else 0) + (if (theseus2Installed) 1 else 0)
        if (installed == 0) {
            return missing(environment, legacyReason)
        }
        val complete = !(adapted != null && !legacyInstalled)
        environment.reportStatus(CHANNEL_STATUS, if (complete) "success" else "partial:$installed")
        environment.logInfo("pgc_auto_activity_ready", "[BIL] 影视页自动活动半屏过滤已注册")
        return FeatureInstallResult.Installed(installed, complete = complete)
    }

    private fun missing(environment: HookEnvironment, reason: String): FeatureInstallResult.Skipped {
        environment.reportStatus(CHANNEL_STATUS, reason)
        environment.logError("pgc_auto_activity_missing", "[BIL] 影视活动半屏适配未就绪: $reason")
        return FeatureInstallResult.Skipped(reason)
    }

    companion object {
        const val ID = "pgc_auto_activity_popup"
        const val HOOK_THESEUS2_IMAGE_DIALOG = "pgc.auto_activity.theseus2.image_dialog"
        private const val CHANNEL_STATUS = "pgc_auto_activity_popup_status"
        private const val FILTERED_EXTRA = "pgc_auto_activity_filtered"
        internal const val THESEUS2_IMAGE_DIALOG_SERVICE =
            "com.bilibili.ship.theseus2.ogv.activity.dialog.OgvActivityImageDialogService"
        private const val THESEUS2_OGV_ACTIVITY_PACKAGE = "com.bilibili.ship.theseus2.ogv.activity."
        private const val DEFERRED_CLASS = "kotlinx.coroutines.Deferred"
        private const val FUNCTION3_CLASS = "kotlin.jvm.functions.Function3"

        internal fun resolveTheseus2ImageDialogShow(loader: ClassLoader): Method? {
            val owner = KavaMemberLookup.classOrNull(loader, THESEUS2_IMAGE_DIALOG_SERVICE) ?: return null
            return KavaMemberLookup.declaredMethods(owner) { method ->
                !Modifier.isStatic(method.modifiers) &&
                    !Modifier.isAbstract(method.modifiers) &&
                    method.returnType == Void.TYPE &&
                    method.parameterCount == 4 &&
                    method.parameterTypes[0].name.startsWith(THESEUS2_OGV_ACTIVITY_PACKAGE) &&
                    method.parameterTypes[1].name == DEFERRED_CLASS &&
                    method.parameterTypes[2].name == FUNCTION3_CLASS &&
                    !method.parameterTypes[3].isPrimitive
            }.singleOrNull()
        }
    }
}
