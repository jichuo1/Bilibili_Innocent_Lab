// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf.chronos

import android.content.res.Configuration
import android.view.View
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf.HostPerfHookSupport
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.makeAccessible
import io.github.jichuo1.meguviz.hook.api.ParameterAccess
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * 封装 Chronos 播放器控制面信号绑定（`RemoteServiceHandler` / `InteractLayerService` /
 * `EnhancedChronosPackageRunner` / `ViewProgressInspector`）：
 *
 * - 严格贯彻 **fail-closed** 原则：仅当全部 5 项深休眠保护支柱（弹幕开关、场景/业务、字幕服务、
 *   完整 `ViewProgress` 非弹幕覆盖层检查、Runner 消息总线）全部就绪并注册成功时，才允许开启 `DEEP_SLEEP`；
 * - 补齐 `DanmakuConfigChange$Request.hasSubtitleConfig()` 校验，根除 proto3 默认空串 `""` 误清字幕标志；
 * - 补齐 `ViewProgress` 的 `commandDms` / `cards` / `operationCard*` / `contractCard` / `attention` 全量覆盖层检测；
 * - 补齐本模块 `PlayerSubtitleStyleFeatureInstaller` 触发的 `dispatchSubtitleLargeChanged()` 即时唤醒；
 * - 全量通过 `environment.hookPoints` 记账与 [HostPerfHookSupport.registerExactGuarded] 守卫（`READ_ARGS_VIEW`/`NO_ARGS`）。
 */
internal object HostChronosSignalBinder {

    internal data class BindResult(
        val coreBound: Boolean,
        val deepSleepProtectionComplete: Boolean
    )

    internal class ViewProgressInspector(
        private val getVideoGuide: Method?,
        private val getVideoPoint: Method?,
        private val getVideoPointList: Method?,
        private val guideListGetters: List<Method>,
        private val hasContractCard: Method?,
        private val getContractCard: Method?,
        private val hasRightMaterial: Method? = null,
        private val getRightMaterial: Method? = null,
        private val getDmResource: Method?,
        private val getAttentionCard: Method?,
        private val getShowTimeList: Method?,
        private val dmResourceListGetters: List<Method>
    ) {
        /** 仅当主结构（`VideoGuide` 与 `DmResource` 至少含核心检出点）完整解析时方允许信任 `false` 结论。 */
        val isComplete: Boolean
            get() = getVideoGuide != null &&
                getDmResource != null &&
                (getVideoPointList != null || guideListGetters.isNotEmpty()) &&
                (getShowTimeList != null || dmResourceListGetters.isNotEmpty())

        /**
         * 检测 `ViewProgressDetail` 是否包含任意非弹幕覆盖层（章节点、互动指令弹幕、运营卡、关注卡、契约卡）。
         * 遵循 fail-closed：反射结构不完整或读取抛出任何异常时均返回 `true`（保守阻断深休眠）。
         */
        fun hasNonDanmakuOverlay(detail: Any?): Boolean {
            if (!isComplete) return true
            if (detail == null) return false
            return try {
                if (hasVideoGuideOverlay(detail)) return true
                hasDmResourceOverlay(detail)
            } catch (_: Throwable) {
                true
            }
        }

        private fun hasVideoGuideOverlay(detail: Any): Boolean {
            val guide = getVideoGuide?.invoke(detail) ?: return false
            val point = getVideoPoint?.invoke(guide)
            val pointList = point?.let { getVideoPointList?.invoke(it) as? Collection<*> }
            if (pointList?.isNotEmpty() == true) return true

            for (index in 0 until guideListGetters.size) {
                val list = guideListGetters[index].invoke(guide) as? Collection<*>
                if (list?.isNotEmpty() == true) return true
            }
            if (hasOptionalProtobufOverlay(guide, hasContractCard, getContractCard)) return true
            if (hasOptionalProtobufOverlay(guide, hasRightMaterial, getRightMaterial)) return true
            return false
        }

        private fun hasOptionalProtobufOverlay(target: Any, hasMethod: Method?, getMethod: Method?): Boolean {
            if (hasMethod != null) {
                return hasMethod.invoke(target) == true
            }
            if (getMethod != null) {
                val value = getMethod.invoke(target)
                return value != null && !isDefaultProtobufLike(value)
            }
            return false
        }

        private fun hasDmResourceOverlay(detail: Any): Boolean {
            val dmRes = getDmResource?.invoke(detail) ?: return false
            val attention = getAttentionCard?.invoke(dmRes)
            val showTimes = attention?.let { getShowTimeList?.invoke(it) as? Collection<*> }
            if (showTimes?.isNotEmpty() == true) return true

            for (index in 0 until dmResourceListGetters.size) {
                val list = dmResourceListGetters[index].invoke(dmRes) as? Collection<*>
                if (list?.isNotEmpty() == true) return true
            }
            return false
        }

        private fun isDefaultProtobufLike(message: Any): Boolean {
            val getSerializedSize = KavaMemberLookup.methodOrNull(message.javaClass, "getSerializedSize")
                ?.takeIf { !it.isStatic && it.returnType == classOf<Int>() && it.makeAccessible() }
                ?: return false
            return (getSerializedSize.invoke(message) as? Int) == 0
        }

        companion object {
            private val GUIDE_LIST_METHOD_NAMES = listOf(
                "getCommandDmsList",
                "getOperationCardList",
                "getOperationCardNewList",
                "getCardsSecondList",
                "getAttentionList",
                "getMaterialList"
            )

            private val DM_RESOURCE_LIST_METHOD_NAMES = listOf(
                "getCommandDmsList",
                "getCardsList",
                "getAttentionList"
            )

            fun create(environment: HookEnvironment, featureId: String): ViewProgressInspector {
                val detailClass = HostPerfHookSupport.resolveClassTracked(
                    environment,
                    "$featureId.view_progress_detail",
                    VIEW_PROGRESS_DETAIL_CLASS
                )
                val getVideoGuide = detailClass?.let { noArgMethod(it, "getVideoGuide") }
                val guideClass = getVideoGuide?.returnType
                val getVideoPoint = guideClass?.let { noArgMethod(it, "getVideoPoint") }
                val getVideoPointList = getVideoPoint?.returnType?.let { noArgMethod(it, "getVideoPointList") }
                val guideListGetters = if (guideClass != null) {
                    GUIDE_LIST_METHOD_NAMES.mapNotNull { name -> noArgMethod(guideClass, name) }
                } else {
                    emptyList()
                }
                val hasContractCard = guideClass?.let {
                    noArgMethod(it, "hasContractCard")?.takeIf { m -> m.returnType == classOf<Boolean>() }
                }
                val getContractCard = guideClass?.let { noArgMethod(it, "getContractCard") }
                val hasRightMaterial = guideClass?.let {
                    noArgMethod(it, "hasRightMaterial")?.takeIf { m -> m.returnType == classOf<Boolean>() }
                }
                val getRightMaterial = guideClass?.let { noArgMethod(it, "getRightMaterial") }

                val getDmResource = detailClass?.let { noArgMethod(it, "getDmResource") }
                val dmResClass = getDmResource?.returnType
                val getAttentionCard = dmResClass?.let { noArgMethod(it, "getAttentionCard") }
                val getShowTimeList = getAttentionCard?.returnType?.let { noArgMethod(it, "getShowTimeList") }
                val dmResourceListGetters = if (dmResClass != null) {
                    DM_RESOURCE_LIST_METHOD_NAMES.mapNotNull { name -> noArgMethod(dmResClass, name) }
                } else {
                    emptyList()
                }
                return ViewProgressInspector(
                    getVideoGuide = getVideoGuide,
                    getVideoPoint = getVideoPoint,
                    getVideoPointList = getVideoPointList,
                    guideListGetters = guideListGetters,
                    hasContractCard = hasContractCard,
                    getContractCard = getContractCard,
                    hasRightMaterial = hasRightMaterial,
                    getRightMaterial = getRightMaterial,
                    getDmResource = getDmResource,
                    getAttentionCard = getAttentionCard,
                    getShowTimeList = getShowTimeList,
                    dmResourceListGetters = dmResourceListGetters
                )
            }

            private fun noArgMethod(owner: Class<*>, name: String): Method? =
                KavaMemberLookup.methodOrNull(owner, name)
                    ?.takeIf { !it.isStatic && it.parameterCount == 0 && it.makeAccessible() }
        }
    }

    fun bind(
        environment: HookEnvironment,
        featureId: String,
        chronosViewClass: Class<*>,
        coordinatorField: Field,
        guard: HostChronosIdleGuard,
        breaker: HostPerfHookSupport.CircuitBreaker
    ): BindResult {
        val remoteHandlerClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$featureId.remote_handler",
            CHRONOS_REMOTE_HANDLER_CLASS
        ) ?: return BindResult(coreBound = false, deepSleepProtectionComplete = false)
        val enhancedRunnerClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$featureId.enhanced_runner",
            ENHANCED_CHRONOS_RUNNER_CLASS
        ) ?: return BindResult(coreBound = false, deepSleepProtectionComplete = false)
        val cronRunnerInterface = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$featureId.package_runner",
            CHRONOS_PACKAGE_RUNNER_CLASS
        ) ?: return BindResult(coreBound = false, deepSleepProtectionComplete = false)

        val runnerUnderlyingField = KavaMemberLookup.fields(
            enhancedRunnerClass,
            includeSuperclasses = true,
            makeAccessible = true
        ) {
            !it.isStatic && cronRunnerInterface.isAssignableFrom(it.type)
        }.singleOrNull() ?: return BindResult(coreBound = false, deepSleepProtectionComplete = false)

        val floatType = classOf<Float>()
        val longType = classOf<Long>()

        val initChronosViewMethod = KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
            !it.isStatic && it.name == "initChronosView" &&
                it.parameterCount == 1 && enhancedRunnerClass.isAssignableFrom(it.parameterTypes[0])
        }.singleOrNull() ?: return BindResult(coreBound = false, deepSleepProtectionComplete = false)

        val onPlayerClockChangedMethod = KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
            !it.isStatic && it.name == "onPlayerClockChanged" &&
                it.parameterCount == 3 && it.parameterTypes[0] == floatType && it.parameterTypes[1] == longType
        }.singleOrNull() ?: return BindResult(coreBound = false, deepSleepProtectionComplete = false)

        fun bindRunnerIfPresent(handler: Any, runner: Any) {
            val underlying = runCatching { runnerUnderlyingField.get(runner) }.getOrNull() ?: return
            if (!chronosViewClass.isInstance(underlying)) return
            val coord = runCatching { coordinatorField.get(underlying) }.getOrNull()
            val isLandscape = (underlying as? View)?.resources?.configuration?.orientation ==
                Configuration.ORIENTATION_LANDSCAPE
            guard.onRemoteHandlerBindChronosView(handler, underlying, coord, initialFullScreen = isLandscape)
        }

        val initOk = HostPerfHookSupport.registerExactGuarded(
            env = environment,
            featureId = featureId,
            hookKey = "$featureId.chronos_remote_init",
            method = initChronosViewMethod,
            access = ParameterAccess.READ_ARGS_VIEW,
            breaker = breaker,
            before = before@{
                val handler = instance ?: return@before
                val runner = argOrNull(0) ?: return@before
                bindRunnerIfPresent(handler, runner)
            },
            after = after@{
                if (hasThrowable) return@after
                val handler = instance ?: return@after
                val runner = argOrNull(0) ?: return@after
                bindRunnerIfPresent(handler, runner)
            }
        )
        val clockOk = HostPerfHookSupport.registerExactGuarded(
            env = environment,
            featureId = featureId,
            hookKey = "$featureId.chronos_remote_clock",
            method = onPlayerClockChangedMethod,
            access = ParameterAccess.READ_ARGS_VIEW,
            breaker = breaker,
            before = before@{
                val handler = instance ?: return@before
                val rate = argOrNull(0) as? Float ?: return@before
                guard.onPlayerClockChanged(handler, rate)
            }
        )
        if (!initOk || !clockOk) {
            return BindResult(coreBound = false, deepSleepProtectionComplete = false)
        }

        val viewProgressInspector = ViewProgressInspector.create(environment, featureId)
        val remoteProtection = bindRemoteOptionalHooks(
            environment = environment,
            featureId = featureId,
            remoteHandlerClass = remoteHandlerClass,
            enhancedRunnerClass = enhancedRunnerClass,
            chronosViewClass = chronosViewClass,
            runnerUnderlyingField = runnerUnderlyingField,
            viewProgressInspector = viewProgressInspector,
            guard = guard,
            breaker = breaker
        )
        val interactProtection = bindInteractLayerHooks(
            environment = environment,
            featureId = featureId,
            viewProgressInspector = viewProgressInspector,
            guard = guard,
            breaker = breaker
        )

        val deepSleepProtectionComplete = remoteProtection.danmakuStateHooked &&
            (remoteProtection.sceneBizHooked || interactProtection.sceneBizHooked) &&
            remoteProtection.viewProgressHooked &&
            viewProgressInspector.isComplete &&
            remoteProtection.runnerSendMsgHooked &&
            interactProtection.subtitleProtectionComplete

        return BindResult(
            coreBound = true,
            deepSleepProtectionComplete = deepSleepProtectionComplete
        )
    }

    private data class RemoteProtectionState(
        val danmakuStateHooked: Boolean,
        val sceneBizHooked: Boolean,
        val viewProgressHooked: Boolean,
        val runnerSendMsgHooked: Boolean
    )

    private data class InteractProtectionState(
        val subtitleProtectionComplete: Boolean,
        val sceneBizHooked: Boolean
    )

    private fun bindRemoteOptionalHooks(
        environment: HookEnvironment,
        featureId: String,
        remoteHandlerClass: Class<*>,
        enhancedRunnerClass: Class<*>,
        chronosViewClass: Class<*>,
        runnerUnderlyingField: Field,
        viewProgressInspector: ViewProgressInspector,
        guard: HostChronosIdleGuard,
        breaker: HostPerfHookSupport.CircuitBreaker
    ): RemoteProtectionState {
        val booleanType = classOf<Boolean>()
        val safeSceneValues = resolveSafeEnumIntValues(
            environment,
            "$featureId.scene_enum",
            CHRONOS_SCENE_ENUM_CLASS,
            HostChronosIdleGuard.SAFE_DEEP_SLEEP_SCENES
        )
        val safeBizValues = resolveSafeEnumIntValues(
            environment,
            "$featureId.biz_enum",
            CHRONOS_BIZ_ENUM_CLASS,
            HostChronosIdleGuard.SAFE_DEEP_SLEEP_BIZES
        )

        // 1. 弹幕开关状态变更：跨代并存 onDanmakuStateChanged(DanmakuState) 与旧版 onDanmakuVisibleChanged(Boolean)
        val danmakuStateMethod = KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
            !it.isStatic && it.name == "onDanmakuStateChanged" && it.parameterCount == 1
        }.singleOrNull()
        val danmakuStateHooked = danmakuStateMethod?.let { m ->
            val danmakuStateClass = HostPerfHookSupport.resolveClassTracked(
                environment,
                "$featureId.danmaku_state",
                DANMAKU_STATE_CLASS
            )
            val danmakuIsVisibleMethod = danmakuStateClass?.let { cls ->
                KavaMemberLookup.declaredMethods(cls, makeAccessible = true) {
                    !it.isStatic && it.name == "isVisible" && it.parameterCount == 0 && it.returnType == booleanType
                }.singleOrNull()
            }
            HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = featureId,
                hookKey = "$featureId.chronos_remote_dm_state",
                method = m,
                access = ParameterAccess.READ_ARGS_VIEW,
                breaker = breaker,
                before = before@{
                    val handler = instance ?: return@before
                    val state = argOrNull(0) ?: return@before
                    val visible = if (danmakuIsVisibleMethod != null) {
                        runCatching { danmakuIsVisibleMethod.invoke(state) as? Boolean }.getOrNull()
                    } else {
                        (state as? Enum<*>)?.name != "OFF"
                    } ?: return@before
                    guard.onDanmakuVisibilityChanged(handler, visible)
                }
            )
        } == true

        val danmakuVisibleHooked = KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
            !it.isStatic && it.name == "onDanmakuVisibleChanged" &&
                it.parameterCount == 1 && it.parameterTypes[0] == booleanType
        }.singleOrNull()?.let { m ->
            HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = featureId,
                hookKey = "$featureId.chronos_remote_dm_visible",
                method = m,
                access = ParameterAccess.READ_ARGS_VIEW,
                breaker = breaker,
                before = before@{
                    val handler = instance ?: return@before
                    val visible = argOrNull(0) as? Boolean ?: return@before
                    guard.onDanmakuVisibilityChanged(handler, visible)
                }
            )
        } == true
        val danmakuToggleHooked = danmakuStateHooked || danmakuVisibleHooked

        // 2. 场景/业务类型变更
        val sceneBizHooked = KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
            !it.isStatic && it.name == "onSceneAndBizChanged" && it.parameterCount == 1
        }.singleOrNull()?.let { m ->
            val reqClass = m.parameterTypes[0]
            val getScene = KavaMemberLookup.methodOrNull(reqClass, "getScene")?.takeIf { it.makeAccessible() }
            val getBiz = KavaMemberLookup.methodOrNull(reqClass, "getBiz")?.takeIf { it.makeAccessible() }
            if (getScene != null && getBiz != null && safeSceneValues.isNotEmpty() && safeBizValues.isNotEmpty()) {
                HostPerfHookSupport.registerExactGuarded(
                    env = environment,
                    featureId = featureId,
                    hookKey = "$featureId.chronos_remote_scene_biz",
                    method = m,
                    access = ParameterAccess.READ_ARGS_VIEW,
                    breaker = breaker,
                    before = before@{
                        val handler = instance ?: return@before
                        val req = argOrNull(0) ?: return@before
                        val scene = runCatching { getScene.invoke(req) as? Int }.getOrNull()
                        val biz = runCatching { getBiz.invoke(req) as? Int }.getOrNull()
                        val allowed = scene != null && biz != null &&
                            scene in safeSceneValues && biz in safeBizValues
                        guard.onSceneAndBizChanged(handler, allowed)
                    }
                )
            } else {
                false
            }
        } == true

        // 3. 非弹幕覆盖层防误伤信号：护眼、章节引导、在线人数、PUGV、ViewProgress
        KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
            !it.isStatic && it.name == "onEyesProtectionModeChanged" &&
                it.parameterCount == 1 && it.parameterTypes[0] == booleanType
        }.singleOrNull()?.let { m ->
            HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = featureId,
                hookKey = "$featureId.chronos_remote_eyes",
                method = m,
                access = ParameterAccess.READ_ARGS_VIEW,
                breaker = breaker,
                before = before@{
                    val handler = instance ?: return@before
                    val enabled = argOrNull(0) as? Boolean ?: return@before
                    guard.onEyesProtectionChanged(handler, enabled)
                }
            )
        }
        KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
            !it.isStatic && it.name == "onForcedChapterGuide" &&
                it.parameterCount == 1 && it.parameterTypes[0] == booleanType
        }.singleOrNull()?.let { m ->
            HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = featureId,
                hookKey = "$featureId.chronos_remote_chapter_guide",
                method = m,
                access = ParameterAccess.READ_ARGS_VIEW,
                breaker = breaker,
                before = before@{
                    val handler = instance ?: return@before
                    val enabled = argOrNull(0) as? Boolean ?: return@before
                    guard.onForcedChapterGuideChanged(handler, enabled)
                }
            )
        }
        KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
            !it.isStatic && it.name == "onOnlineInfoChanged" && it.parameterCount == 1
        }.singleOrNull()?.let { m ->
            val getEnabled = KavaMemberLookup.methodOrNull(m.parameterTypes[0], "getEnabled")
                ?.takeIf { it.makeAccessible() }
            HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = featureId,
                hookKey = "$featureId.chronos_remote_online",
                method = m,
                access = ParameterAccess.READ_ARGS_VIEW,
                breaker = breaker,
                before = before@{
                    val handler = instance ?: return@before
                    val req = argOrNull(0)
                    val enabled = if (req != null && getEnabled != null) {
                        runCatching { getEnabled.invoke(req) as? Boolean }.getOrNull() != false
                    } else {
                        req != null
                    }
                    guard.onOnlineInfoChanged(handler, enabled)
                }
            )
        }
        KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
            !it.isStatic && it.name == "onPUGVInfoChanged" && it.parameterCount == 1
        }.singleOrNull()?.let { m ->
            val getWaterMark = KavaMemberLookup.methodOrNull(m.parameterTypes[0], "getWaterMark")
                ?.takeIf { it.makeAccessible() }
            val getShowWatermark = getWaterMark?.returnType?.let { wmCls ->
                KavaMemberLookup.methodOrNull(wmCls, "getShowWatermark")?.takeIf { it.makeAccessible() }
            }
            HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = featureId,
                hookKey = "$featureId.chronos_remote_pugv",
                method = m,
                access = ParameterAccess.READ_ARGS_VIEW,
                breaker = breaker,
                before = before@{
                    val handler = instance ?: return@before
                    val req = argOrNull(0)
                    val active = if (req != null && getWaterMark != null && getShowWatermark != null) {
                        val wm = runCatching { getWaterMark.invoke(req) }.getOrNull()
                        wm != null && runCatching { getShowWatermark.invoke(wm) as? Boolean }.getOrNull() != false
                    } else {
                        req != null
                    }
                    guard.onPugvInfoChanged(handler, active)
                }
            )
        }
        val viewProgressHooked = KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
            !it.isStatic && it.name == "configChronos" && it.parameterCount == 3
        }.singleOrNull()?.let { m ->
            HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = featureId,
                hookKey = "$featureId.chronos_remote_view_progress",
                method = m,
                access = ParameterAccess.READ_ARGS_VIEW,
                breaker = breaker,
                before = before@{
                    val handler = instance ?: return@before
                    val detail = argOrNull(0)
                    guard.onViewProgressChanged(handler, viewProgressInspector.hasNonDanmakuOverlay(detail))
                }
            )
        } == true

        // 4. 切集、停止与瞬态交互唤醒（单点监听避免切集双回调误清下一集状态）
        val workChangeMethods = KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
            !it.isStatic && it.name == "updateCurrentWorkChanged"
        }.ifEmpty {
            KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
                !it.isStatic && it.name == "notifyWorkInfoChanged"
            }
        }
        workChangeMethods.forEach { m ->
            HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = featureId,
                hookKey = "$featureId.chronos_remote_work_${HostPerfHookSupport.methodSignatureTag(m)}",
                method = m,
                access = ParameterAccess.NO_ARGS,
                breaker = breaker,
                before = before@{
                    val handler = instance ?: return@before
                    guard.onWorkChanged(handler)
                }
            )
        }
        for (methodName in listOf("onStop", "toBackground")) {
            KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
                !it.isStatic && it.name == methodName && it.parameterCount == 0
            }.singleOrNull()?.let { m ->
                HostPerfHookSupport.registerExactGuarded(
                    env = environment,
                    featureId = featureId,
                    hookKey = "$featureId.chronos_remote_stop_$methodName",
                    method = m,
                    access = ParameterAccess.NO_ARGS,
                    breaker = breaker,
                    before = before@{
                        val handler = instance ?: return@before
                        guard.onRemoteHandlerStopped(handler)
                    }
                )
            }
        }
        // 弹幕交互 RPC 手势：绕过 ChronosView.onTouchEvent；before 仅唤醒暂停态，
        // 若手势被弹幕弹窗/按钮消费（handled == true），将唤醒窗延长至覆盖 5s 弹窗生命周期。
        KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
            !it.isStatic && it.name == "dispatchRpcGesture"
        }.forEach { m ->
            HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = featureId,
                hookKey = "$featureId.chronos_remote_rpc_gesture_${HostPerfHookSupport.methodSignatureTag(m)}",
                method = m,
                access = ParameterAccess.NO_ARGS,
                breaker = breaker,
                before = before@{
                    val handler = instance ?: return@before
                    guard.onTransientActivity(
                        handler,
                        durationMs = HostChronosIdleGuard.INTERACTION_WAKE_MS,
                        wakeDeepSleep = false
                    )
                },
                after = after@{
                    if (hasThrowable) return@after
                    val handler = instance ?: return@after
                    if (result as? Boolean == true) {
                        guard.onTransientActivity(
                            handler,
                            durationMs = HostChronosIdleGuard.GESTURE_HANDLED_WAKE_MS,
                            wakeDeepSleep = true
                        )
                    }
                }
            )
        }
        // 指令/互动弹幕（投票、评分、关联视频、一键三连引导卡）即使在关弹幕场景也可能出现，直接阻断 DEEP_SLEEP
        KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
            !it.isStatic && it.name == "appendCommandDanmaku"
        }.forEach { m ->
            HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = featureId,
                hookKey = "$featureId.chronos_remote_cmd_dm_${HostPerfHookSupport.methodSignatureTag(m)}",
                method = m,
                access = ParameterAccess.NO_ARGS,
                breaker = breaker,
                before = before@{
                    val handler = instance ?: return@before
                    guard.onInteractiveOverlayDetected(handler)
                }
            )
        }
        for (methodName in PASSIVE_WAKE_METHODS) {
            KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
                !it.isStatic && it.name == methodName
            }.forEach { m ->
                HostPerfHookSupport.registerExactGuarded(
                    env = environment,
                    featureId = featureId,
                    hookKey = "$featureId.chronos_remote_wake_${HostPerfHookSupport.methodSignatureTag(m)}",
                    method = m,
                    access = ParameterAccess.NO_ARGS,
                    breaker = breaker,
                    before = before@{
                        val handler = instance ?: return@before
                        guard.onTransientActivity(
                            handler,
                            durationMs = HostChronosIdleGuard.INTERACTION_WAKE_MS,
                            wakeDeepSleep = false
                        )
                    }
                )
            }
        }
        for (methodName in USER_ACTION_WAKE_METHODS) {
            KavaMemberLookup.declaredMethods(remoteHandlerClass, makeAccessible = true) {
                !it.isStatic && it.name == methodName
            }.forEach { m ->
                HostPerfHookSupport.registerExactGuarded(
                    env = environment,
                    featureId = featureId,
                    hookKey = "$featureId.chronos_remote_user_wake_${HostPerfHookSupport.methodSignatureTag(m)}",
                    method = m,
                    access = ParameterAccess.NO_ARGS,
                    breaker = breaker,
                    before = before@{
                        val handler = instance ?: return@before
                        guard.onTransientActivity(
                            handler,
                            durationMs = HostChronosIdleGuard.GESTURE_HANDLED_WAKE_MS,
                            wakeDeepSleep = true
                        )
                    }
                )
            }
        }

        // 5. Runner sendMessageAsync / sendMessageSync 统一捕获配置/全屏/字幕/时钟/互动消息
        val runnerSendMsgHooked = bindRunnerMessages(
            environment = environment,
            featureId = featureId,
            enhancedRunnerClass = enhancedRunnerClass,
            chronosViewClass = chronosViewClass,
            runnerUnderlyingField = runnerUnderlyingField,
            guard = guard,
            breaker = breaker
        )

        return RemoteProtectionState(
            danmakuStateHooked = danmakuToggleHooked,
            sceneBizHooked = sceneBizHooked,
            viewProgressHooked = viewProgressHooked,
            runnerSendMsgHooked = runnerSendMsgHooked
        )
    }

    private fun bindRunnerMessages(
        environment: HookEnvironment,
        featureId: String,
        enhancedRunnerClass: Class<*>,
        chronosViewClass: Class<*>,
        runnerUnderlyingField: Field,
        guard: HostChronosIdleGuard,
        breaker: HostPerfHookSupport.CircuitBreaker
    ): Boolean {
        val screenStateReqClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$featureId.req_screen_state",
            SCREEN_STATE_CHANGE_REQUEST_CLASS
        )
        val screenStateFullGetter = screenStateReqClass?.let { cls ->
            KavaMemberLookup.methodOrNull(cls, "getFullScreen")?.takeIf { it.makeAccessible() }
        }
        val dmConfigReqClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$featureId.req_dm_config",
            DANMAKU_CONFIG_CHANGE_REQUEST_CLASS
        )
        val dmConfigHasSubGetter = dmConfigReqClass?.let { cls ->
            KavaMemberLookup.methodOrNull(cls, "hasSubtitleConfig")
                ?.takeIf { !it.isStatic && it.returnType == classOf<Boolean>() && it.makeAccessible() }
        }
        val dmConfigSubGetter = dmConfigReqClass?.let { cls ->
            KavaMemberLookup.methodOrNull(cls, "getSubtitleConfig")?.takeIf { it.makeAccessible() }
        }
        val subCfgLangGetter = dmConfigSubGetter?.returnType?.let { cls ->
            KavaMemberLookup.methodOrNull(cls, "getLanguage")?.takeIf { it.makeAccessible() }
        }
        val subCfgSecLangGetter = dmConfigSubGetter?.returnType?.let { cls ->
            KavaMemberLookup.methodOrNull(cls, "getSecondaryLanguage")?.takeIf { it.makeAccessible() }
        }
        val dmVisibleReqClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$featureId.req_dm_visible",
            DANMAKU_VISIBLE_CHANGE_REQUEST_CLASS
        )
        val dmVisibleEnabledGetter = dmVisibleReqClass?.let { cls ->
            KavaMemberLookup.methodOrNull(cls, "getEnabled")?.takeIf { it.makeAccessible() }
        }
        val dmVisibleSwitchStateGetter = dmVisibleReqClass?.let { cls ->
            KavaMemberLookup.methodOrNull(cls, "getSwitchState")?.takeIf { it.makeAccessible() }
        }
        val playbackStatusReqClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$featureId.req_playback_status",
            PLAYBACK_STATUS_CHANGE_REQUEST_CLASS
        )
        val playbackRateGetter = playbackStatusReqClass?.let { cls ->
            KavaMemberLookup.methodOrNull(cls, "getPlaybackRate")?.takeIf { it.makeAccessible() }
        }
        val featureListReqClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$featureId.req_feature_list",
            FEATURE_LIST_CHANGE_REQUEST_CLASS
        )
        val featureEyesGetter = featureListReqClass?.let { cls ->
            KavaMemberLookup.methodOrNull(cls, "getEyesProtectionMode")?.takeIf { it.makeAccessible() }
        }
        val featureForcedChapterGetter = featureListReqClass?.let { cls ->
            KavaMemberLookup.methodOrNull(cls, "getForcedChapterGuide")?.takeIf { it.makeAccessible() }
        }
        val audioOnlyReqClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$featureId.req_audio_only",
            AUDIO_ONLY_CHANGE_REQUEST_CLASS
        )
        val audioOnlyGetter = audioOnlyReqClass?.let { cls ->
            KavaMemberLookup.methodOrNull(cls, "getAudioOnly")?.takeIf { it.makeAccessible() }
        }
        val gestureRespClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$featureId.resp_gesture_event",
            GESTURE_EVENT_RECEIVED_RESPONSE_CLASS
        )
        val gestureRespHandledGetter = gestureRespClass?.let { cls ->
            KavaMemberLookup.methodOrNull(cls, "getHandled")?.takeIf { it.makeAccessible() }
        }
        val liveGestureRespClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$featureId.resp_live_gesture_event",
            LIVE_GESTURE_EVENT_RECEIVED_RESPONSE_CLASS
        )
        val liveGestureRespHandledGetter = liveGestureRespClass?.let { cls ->
            KavaMemberLookup.methodOrNull(cls, "getHandled")?.takeIf { it.makeAccessible() }
        }
        val kotlinPairClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$featureId.host_kotlin_pair",
            KOTLIN_PAIR_CLASS
        )
        val pairFirstGetter = kotlinPairClass?.let { cls ->
            KavaMemberLookup.methodOrNull(cls, "getFirst")?.takeIf { it.makeAccessible() }
        }

        fun handleRunnerMessage(runner: Any, msg: Any) {
            val underlying = runCatching { runnerUnderlyingField.get(runner) }.getOrNull() ?: return
            if (!chronosViewClass.isInstance(underlying)) return
            if (screenStateReqClass != null && screenStateReqClass.isInstance(msg)) {
                val full = screenStateFullGetter?.let { runCatching { it.invoke(msg) as? Boolean }.getOrNull() }
                if (full != null) {
                    guard.onFullScreenChangedForView(underlying, full)
                }
                return
            }
            if (dmConfigReqClass != null && dmConfigReqClass.isInstance(msg)) {
                // 关键防误杀：先核对 hasSubtitleConfig()，防止 proto3 默认空串 "" 将已开启字幕错置为 false
                val explicitSubConfig = if (dmConfigHasSubGetter != null) {
                    runCatching { dmConfigHasSubGetter.invoke(msg) as? Boolean }.getOrNull() == true
                } else {
                    false
                }
                if (dmConfigHasSubGetter == null || explicitSubConfig) {
                    val subCfg = dmConfigSubGetter?.let { runCatching { it.invoke(msg) }.getOrNull() }
                    if (subCfg != null) {
                        val lang = subCfgLangGetter?.let { runCatching { it.invoke(subCfg) as? String }.getOrNull() }
                        val secLang = subCfgSecLangGetter?.let { runCatching { it.invoke(subCfg) as? String }.getOrNull() }
                        val active = HostChronosIdleGuard.isActiveSubtitleLanguage(lang) ||
                            HostChronosIdleGuard.isActiveSubtitleLanguage(secLang)
                        if (active) {
                            guard.onSubtitleStateChangedForView(underlying, true)
                        } else if (explicitSubConfig && isExplicitSubtitleDisabled(lang, secLang)) {
                            guard.onSubtitleStateChangedForView(underlying, false)
                        }
                    }
                }
                // 弹幕字号/透明度/区域/防挡等配置变更在暂停态需立即重绘，且不打断关弹幕 DEEP_SLEEP
                guard.onTransientActivityForView(
                    underlying,
                    durationMs = HostChronosIdleGuard.STATE_CHANGE_WAKE_MS,
                    wakeDeepSleep = false
                )
                return
            }
            if (dmVisibleReqClass != null && dmVisibleReqClass.isInstance(msg)) {
                val enabled = dmVisibleEnabledGetter?.let { runCatching { it.invoke(msg) as? Boolean }.getOrNull() }
                val switchState = dmVisibleSwitchStateGetter?.let { runCatching { it.invoke(msg) as? Int }.getOrNull() }
                val visible = HostChronosIdleGuard.resolveDanmakuVisibleFromSwitch(enabled, switchState)
                if (visible != null) {
                    guard.onDanmakuVisibilityChangedForView(underlying, visible)
                }
                return
            }
            if (playbackStatusReqClass != null && playbackStatusReqClass.isInstance(msg)) {
                val rate = playbackRateGetter?.let { runCatching { it.invoke(msg) as? Float }.getOrNull() }
                if (rate != null) {
                    guard.onPlayerClockChangedForView(underlying, rate)
                }
                return
            }
            if (featureListReqClass != null && featureListReqClass.isInstance(msg)) {
                featureEyesGetter?.let { getter ->
                    val eyes = runCatching { getter.invoke(msg) as? Boolean }.getOrNull()
                    if (eyes != null) guard.onEyesProtectionChangedForView(underlying, eyes)
                }
                featureForcedChapterGetter?.let { getter ->
                    val forced = runCatching { getter.invoke(msg) as? Boolean }.getOrNull()
                    if (forced != null) guard.onForcedChapterGuideChangedForView(underlying, forced)
                }
                return
            }
            if (audioOnlyReqClass != null && audioOnlyReqClass.isInstance(msg)) {
                val audioOnly = if (audioOnlyGetter != null) {
                    runCatching { audioOnlyGetter.invoke(msg) as? Boolean }.getOrNull() != false
                } else {
                    true
                }
                guard.onAudioOnlyModeChangedForView(underlying, audioOnly)
                return
            }
            val msgClassName = msg.javaClass.name
            if (HostChronosIdleGuard.isInteractiveOverlayMessageClassName(msgClassName)) {
                guard.onInteractiveOverlayDetectedForView(underlying)
                return
            }
            if (HostChronosIdleGuard.isUserInteractionMessageClassName(msgClassName)) {
                guard.onTransientActivityForView(
                    underlying,
                    durationMs = HostChronosIdleGuard.INTERACTION_WAKE_MS,
                    wakeDeepSleep = false
                )
            }
        }

        fun isHandledGestureSyncResult(syncResult: Any?): Boolean {
            if (syncResult == null || kotlinPairClass == null || pairFirstGetter == null) return false
            if (!kotlinPairClass.isInstance(syncResult)) return false
            val response = runCatching { pairFirstGetter.invoke(syncResult) }.getOrNull() ?: return false
            if (gestureRespClass != null && gestureRespHandledGetter != null && gestureRespClass.isInstance(response)) {
                return runCatching { gestureRespHandledGetter.invoke(response) as? Boolean }.getOrNull() == true
            }
            if (liveGestureRespClass != null && liveGestureRespHandledGetter != null && liveGestureRespClass.isInstance(response)) {
                return runCatching { liveGestureRespHandledGetter.invoke(response) as? Boolean }.getOrNull() == true
            }
            return false
        }

        val methods = KavaMemberLookup.declaredMethods(enhancedRunnerClass, makeAccessible = true) {
            !it.isStatic && it.name == "sendMessageAsync" &&
                (it.parameterCount == 2 || it.parameterCount == 5) &&
                it.parameterTypes[0] == Any::class.java
        }
        if (methods.isEmpty()) return false
        var allHooked = true
        methods.forEach { m ->
            val ok = HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = featureId,
                hookKey = "$featureId.chronos_runner_send_${HostPerfHookSupport.methodSignatureTag(m)}",
                method = m,
                access = ParameterAccess.READ_ARGS_VIEW,
                breaker = breaker,
                before = before@{
                    val runner = instance ?: return@before
                    val msg = argOrNull(0) ?: return@before
                    handleRunnerMessage(runner, msg)
                }
            )
            if (!ok) allHooked = false
        }

        // 同步消息（如同步点选手势 RPC）：before 按消息类别过滤避免非交互 RPC 打断降频，
        // after 检出 handled == true 后延长至 GESTURE_HANDLED_WAKE_MS；作为可选增强不阻断 runnerSendMsgHooked。
        KavaMemberLookup.declaredMethods(enhancedRunnerClass, makeAccessible = true) {
            !it.isStatic && it.name == "sendMessageSync" &&
                (it.parameterCount == 3 || it.parameterCount == 4) &&
                it.parameterTypes[0] == Any::class.java
        }.forEach { m ->
            HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = featureId,
                hookKey = "$featureId.chronos_runner_send_sync_${HostPerfHookSupport.methodSignatureTag(m)}",
                method = m,
                access = ParameterAccess.READ_ARGS_VIEW,
                breaker = breaker,
                before = before@{
                    val runner = instance ?: return@before
                    val msg = argOrNull(0) ?: return@before
                    handleRunnerMessage(runner, msg)
                },
                after = after@{
                    if (hasThrowable) return@after
                    val runner = instance ?: return@after
                    if (!isHandledGestureSyncResult(result)) return@after
                    val underlying = runCatching { runnerUnderlyingField.get(runner) }.getOrNull() ?: return@after
                    if (chronosViewClass.isInstance(underlying)) {
                        guard.onTransientActivityForView(
                            underlying,
                            durationMs = HostChronosIdleGuard.GESTURE_HANDLED_WAKE_MS,
                            wakeDeepSleep = true
                        )
                    }
                }
            )
        }
        return allHooked
    }

    private fun bindInteractLayerHooks(
        environment: HookEnvironment,
        featureId: String,
        viewProgressInspector: ViewProgressInspector,
        guard: HostChronosIdleGuard,
        breaker: HostPerfHookSupport.CircuitBreaker
    ): InteractProtectionState {
        val interactClass = HostPerfHookSupport.resolveClassTracked(
            environment,
            "$featureId.interact_layer",
            INTERACT_LAYER_SERVICE_CLASS
        ) ?: return InteractProtectionState(subtitleProtectionComplete = false, sceneBizHooked = false)

        val getRemoteHandler = KavaMemberLookup.declaredMethods(interactClass, makeAccessible = true) {
            !it.isStatic && it.name == "getRemoteHandler" && it.parameterCount == 0
        }.singleOrNull() ?: return InteractProtectionState(subtitleProtectionComplete = false, sceneBizHooked = false)

        val getDanmakuParams = KavaMemberLookup.declaredMethods(interactClass, makeAccessible = true) {
            !it.isStatic && it.name == "getDanmakuParams" && it.parameterCount == 0
        }.singleOrNull()
        val isDanmakuClosed = getDanmakuParams?.returnType?.let { paramsClass ->
            KavaMemberLookup.declaredMethods(paramsClass, makeAccessible = true) {
                !it.isStatic && it.name == "isDanmakuClosed" && it.parameterCount == 0 && it.returnType == classOf<Boolean>()
            }.singleOrNull()
        }
        val getMainSubtitle = KavaMemberLookup.declaredMethods(interactClass, makeAccessible = true) {
            !it.isStatic && it.name == "getMainSubtitle" && it.parameterCount == 0
        }.singleOrNull()
        val getViceSubtitle = KavaMemberLookup.declaredMethods(interactClass, makeAccessible = true) {
            !it.isStatic && it.name == "getViceSubtitle" && it.parameterCount == 0
        }.singleOrNull()
        val hasAssSubtitle = KavaMemberLookup.declaredMethods(interactClass, makeAccessible = true) {
            !it.isStatic && it.name == "hasAssSubtitle" && it.parameterCount == 0 && it.returnType == classOf<Boolean>()
        }.singleOrNull()
        val getViewProgressDetail = KavaMemberLookup.declaredMethods(interactClass, makeAccessible = true) {
            !it.isStatic && it.name == "getViewProgressDetail" && it.parameterCount == 0
        }.singleOrNull()

        fun resolveHandler(service: Any): Any? = runCatching { getRemoteHandler.invoke(service) }.getOrNull()

        fun readSubtitleActive(service: Any): Boolean {
            if (getMainSubtitle == null && getViceSubtitle == null && hasAssSubtitle == null) {
                // fail-closed：无法读字幕状态时保守视为有字幕
                return true
            }
            return try {
                val main = getMainSubtitle?.invoke(service)
                val vice = getViceSubtitle?.invoke(service)
                val ass = (hasAssSubtitle?.invoke(service) as? Boolean) == true
                main != null || vice != null || ass
            } catch (_: Throwable) {
                true
            }
        }

        val loadSubtitleHooked = KavaMemberLookup.declaredMethods(interactClass, makeAccessible = true) {
            !it.isStatic && it.name == "loadSubtitle" && it.parameterCount == 2
        }.singleOrNull()?.let { m ->
            HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = featureId,
                hookKey = "$featureId.chronos_interact_load_subtitle",
                method = m,
                access = ParameterAccess.READ_ARGS_VIEW,
                breaker = breaker,
                before = before@{
                    val service = instance ?: return@before
                    val handler = resolveHandler(service) ?: return@before
                    val ass = hasAssSubtitle?.let { runCatching { it.invoke(service) as? Boolean }.getOrNull() } == true
                    val active = argOrNull(0) != null || argOrNull(1) != null || ass
                    guard.onSubtitleStateChanged(handler, active)
                }
            )
        } == true

        val subtitleReplyMethods = KavaMemberLookup.declaredMethods(interactClass, makeAccessible = true) {
            !it.isStatic && it.name == "setSubtitleReply" && it.parameterCount in 1..2
        }
        var subtitleReplyHooked = subtitleReplyMethods.isNotEmpty()
        subtitleReplyMethods.forEach { m ->
            val ok = HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = featureId,
                hookKey = "$featureId.chronos_interact_sub_reply_${HostPerfHookSupport.methodSignatureTag(m)}",
                method = m,
                access = ParameterAccess.NO_ARGS,
                breaker = breaker,
                after = after@{
                    val service = instance ?: return@after
                    val handler = resolveHandler(service) ?: return@after
                    guard.onSubtitleStateChanged(handler, readSubtitleActive(service))
                }
            )
            if (!ok) subtitleReplyHooked = false
        }

        val sceneBizHooked = KavaMemberLookup.declaredMethods(interactClass, makeAccessible = true) {
            !it.isStatic && it.name == "setSceneAndBizParams" && it.parameterCount == 2
        }.singleOrNull()?.let { m ->
            HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = featureId,
                hookKey = "$featureId.chronos_interact_scene_biz",
                method = m,
                access = ParameterAccess.READ_ARGS_VIEW,
                breaker = breaker,
                before = before@{
                    val service = instance ?: return@before
                    val handler = resolveHandler(service) ?: return@before
                    val sceneName = (argOrNull(0) as? Enum<*>)?.name
                    val bizName = (argOrNull(1) as? Enum<*>)?.name
                    guard.onSceneAndBizChanged(handler, HostChronosIdleGuard.isSafeSceneAndBizName(sceneName, bizName))
                }
            )
        } == true

        val onStartHooked = KavaMemberLookup.declaredMethods(interactClass, makeAccessible = true) {
            !it.isStatic && it.name == "onStart" && it.parameterCount == 1
        }.singleOrNull()?.let { m ->
            HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = featureId,
                hookKey = "$featureId.chronos_interact_start",
                method = m,
                access = ParameterAccess.NO_ARGS,
                breaker = breaker,
                after = after@{
                    val service = instance ?: return@after
                    val handler = resolveHandler(service) ?: return@after
                    if (getDanmakuParams != null && isDanmakuClosed != null) {
                        val params = runCatching { getDanmakuParams.invoke(service) }.getOrNull()
                        val closed = params?.let { runCatching { isDanmakuClosed.invoke(it) as? Boolean }.getOrNull() }
                        if (closed != null) {
                            guard.onDanmakuVisibilityChanged(handler, !closed)
                        }
                    }
                    guard.onSubtitleStateChanged(handler, readSubtitleActive(service))
                    getViewProgressDetail?.let { vpGetter ->
                        val detail = runCatching { vpGetter.invoke(service) }.getOrNull()
                        if (detail != null) {
                            guard.onViewProgressChanged(handler, viewProgressInspector.hasNonDanmakuOverlay(detail))
                        }
                    }
                }
            )
        } == true

        KavaMemberLookup.declaredMethods(interactClass, makeAccessible = true) {
            !it.isStatic && it.name == "onStop" && it.parameterCount == 0
        }.singleOrNull()?.let { m ->
            HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = featureId,
                hookKey = "$featureId.chronos_interact_stop",
                method = m,
                access = ParameterAccess.NO_ARGS,
                breaker = breaker,
                before = before@{
                    val service = instance ?: return@before
                    val handler = resolveHandler(service) ?: return@before
                    guard.onRemoteHandlerStopped(handler)
                }
            )
        }

        // 联动本模块「自定义字幕样式」（PlayerSubtitleStyleFeatureInstaller.refresh -> dispatchSubtitleLargeChanged）
        KavaMemberLookup.declaredMethods(interactClass, makeAccessible = true) {
            !it.isStatic && it.name == "dispatchSubtitleLargeChanged" && it.parameterCount == 0
        }.singleOrNull()?.let { m ->
            HostPerfHookSupport.registerExactGuarded(
                env = environment,
                featureId = featureId,
                hookKey = "$featureId.chronos_interact_sub_style_refresh",
                method = m,
                access = ParameterAccess.NO_ARGS,
                breaker = breaker,
                before = before@{
                    val service = instance ?: return@before
                    val handler = resolveHandler(service) ?: return@before
                    guard.onSubtitleStyleRefreshed(handler)
                }
            )
        }

        val subtitleReadersReady = getMainSubtitle != null || getViceSubtitle != null
        return InteractProtectionState(
            subtitleProtectionComplete = loadSubtitleHooked && subtitleReplyHooked && onStartHooked && subtitleReadersReady,
            sceneBizHooked = sceneBizHooked
        )
    }

    private fun resolveSafeEnumIntValues(
        environment: HookEnvironment,
        hookKey: String,
        enumClassName: String,
        allowedNames: Set<String>
    ): Set<Int> {
        val enumClass = HostPerfHookSupport.resolveClassTracked(environment, hookKey, enumClassName)
            ?: return emptySet()
        val constants = enumClass.enumConstants ?: return emptySet()
        val getValue = KavaMemberLookup.declaredMethods(enumClass, makeAccessible = true) {
            !it.isStatic && it.name == "getValue" && it.parameterCount == 0 && it.returnType == classOf<Int>()
        }.singleOrNull() ?: return emptySet()
        val result = HashSet<Int>(allowedNames.size)
        for (constant in constants) {
            val enumConst = constant as? Enum<*> ?: continue
            if (enumConst.name in allowedNames) {
                val value = runCatching { getValue.invoke(enumConst) as? Int }.getOrNull()
                if (value != null) result.add(value)
            }
        }
        return result
    }

    internal fun isExplicitSubtitleDisabled(lang: String?, secLang: String?): Boolean {
        val primaryExplicitOff = lang != null && lang.equals("NULL", ignoreCase = true)
        val secondaryOffOrEmpty = secLang.isNullOrBlank() || secLang.equals("NULL", ignoreCase = true)
        return primaryExplicitOff && secondaryOffOrEmpty
    }

    internal fun shouldWakeOnSyncMessage(className: String?): Boolean =
        HostChronosIdleGuard.isInteractiveOverlayMessageClassName(className) ||
            HostChronosIdleGuard.isUserInteractionMessageClassName(className)

    private val PASSIVE_WAKE_METHODS = listOf(
        "dispatchRpcTouch",
        "onReceiveChronosGestureAction",
        "onPlayerControlBarChanged",
        "onVideoSeeking",
        "onVideoSpeeding",
        "onVideoSizeChanged",
        "onViewPortUpdate",
        "onPlayerComponentsHeightChanged",
        "onWindowInsetChanged",
        "setVisibleRect",
        "onPreferenceChanged",
        "filtersChanged",
        "updateDanmakuParam",
        "onCommandDanmakuDeleted"
    )

    private val USER_ACTION_WAKE_METHODS = listOf(
        "addDanmaku",
        "likeDanmaku",
        "deleteDanmaku",
        "reCallDanmaku",
        "sendOnlineDanmaku"
    )

    private const val CHRONOS_PACKAGE_RUNNER_CLASS = "com.bilibili.cron.ChronosPackageRunner"
    private const val ENHANCED_CHRONOS_RUNNER_CLASS = "com.bilibili.common.chronoscommon.EnhancedChronosPackageRunner"
    private const val CHRONOS_REMOTE_HANDLER_CLASS =
        "tv.danmaku.biliplayerv2.service.interact.biz.chronos.chronosrpc.remote.RemoteServiceHandler"
    private const val INTERACT_LAYER_SERVICE_CLASS =
        "tv.danmaku.biliplayerv2.service.interact.biz.InteractLayerService"
    private const val DANMAKU_STATE_CLASS = "tv.danmaku.biliplayerv2.service.interact.core.DanmakuState"
    private const val CHRONOS_SCENE_ENUM_CLASS = "tv.danmaku.biliplayerv2.service.interact.biz.chronos.ChronosScene"
    private const val CHRONOS_BIZ_ENUM_CLASS = "tv.danmaku.biliplayerv2.service.interact.biz.chronos.ChronosBiz"
    private const val VIEW_PROGRESS_DETAIL_CLASS =
        "tv.danmaku.biliplayerv2.service.interact.biz.model.viewprogress.uniteviewprogress.ViewProgressDetail"
    private const val SCREEN_STATE_CHANGE_REQUEST_CLASS =
        "tv.danmaku.biliplayerv2.service.interact.biz.chronos.chronosrpc.methods.send.ScreenStateChange\$Request"
    private const val DANMAKU_CONFIG_CHANGE_REQUEST_CLASS =
        "tv.danmaku.biliplayerv2.service.interact.biz.chronos.chronosrpc.methods.send.DanmakuConfigChange\$Request"
    private const val DANMAKU_VISIBLE_CHANGE_REQUEST_CLASS =
        "tv.danmaku.biliplayerv2.service.interact.biz.chronos.chronosrpc.methods.send.DanmakuVisibleChange\$Request"
    private const val PLAYBACK_STATUS_CHANGE_REQUEST_CLASS =
        "tv.danmaku.biliplayerv2.service.interact.biz.chronos.chronosrpc.methods.send.PlaybackStatusChange\$Request"
    private const val GESTURE_EVENT_RECEIVED_RESPONSE_CLASS =
        "tv.danmaku.biliplayerv2.service.interact.biz.chronos.chronosrpc.methods.send.GestureEventReceived\$Response"
    private const val LIVE_GESTURE_EVENT_RECEIVED_RESPONSE_CLASS =
        "com.bilibili.bilibili.chronos.methods.send.LiveGestureEventReceived\$Response"
    private const val FEATURE_LIST_CHANGE_REQUEST_CLASS =
        "tv.danmaku.biliplayerv2.service.interact.biz.chronos.chronosrpc.methods.send.FeatureListChange\$Request"
    private const val AUDIO_ONLY_CHANGE_REQUEST_CLASS =
        "tv.danmaku.biliplayerv2.service.interact.biz.chronos.chronosrpc.methods.send.AudioOnlyModeChange\$Request"
    private const val KOTLIN_PAIR_CLASS = "kotlin.Pair"
}
