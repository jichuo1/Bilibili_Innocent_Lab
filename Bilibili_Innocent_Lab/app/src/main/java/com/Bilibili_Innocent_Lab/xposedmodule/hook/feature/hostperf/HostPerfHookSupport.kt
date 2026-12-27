// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.hostperf

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstallResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureRuntimeStage
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.reportRuntimeEvidence
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernHookParam
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.makeAccessible
import io.github.jichuo1.meguviz.hook.api.ParameterAccess
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 宿主性能优化（`hook/feature/hostperf/`）跨模块共享基础设施。
 *
 * 统一收束以下硬边界，避免多份安装器重复造轮子或出现协议漂移：
 * 1. **主进程守卫**：[isMainProcess] 统一校验 `tv.danmaku.bili`；
 * 2. **热路径参数视图**：[registerExactGuarded]/[registerConstructorGuarded] 默认收敛到
 *    [ParameterAccess.READ_ARGS_VIEW] / [ParameterAccess.NO_ARGS]，消除无谓 `MUTABLE_ARGS` 拷贝；
 * 3. **失败自动熔断**：[CircuitBreaker] 连续异常达到阈值后单调熔断 fail-open 交还宿主原生；
 * 4. **按单位留分母覆盖统计**：[UnitCoverage] 严禁把失败子 Hook 吞出分母；
 * 5. **脱敏日志与宿主线程防波堤**：[logSanitizedError] 仅记录异常 `simpleName`（严禁输出异常原文或动态 query 键），
 *    并统一经 [HostThreadGuard] 保护日志、证据与延迟/异步入口；
 * 6. **结构化定位记账**：优先通过 `HookEnvironment.hookPoints` 记账缺失类型/字段/方法。
 */
internal object HostPerfHookSupport {
    const val TARGET_MAIN_PROCESS = "tv.danmaku.bili"
    const val DEFAULT_BREAKER_MAX_FAILURES = 5
    private const val EXTRA_BEFORE_FAILED = "host_perf.before_failed"

    fun isMainProcess(env: HookEnvironment): Boolean = env.processName == TARGET_MAIN_PROCESS

    /**
     * 单调失败熔断阀：连续异常次数达到 [maxFailures] 后永久进入熔断态，后续回调立即 fail-open 交还宿主。
     * 未达到阈值前若执行成功，连续失败计数清零。
     */
    internal class CircuitBreaker(
        val maxFailures: Int = DEFAULT_BREAKER_MAX_FAILURES
    ) {
        init {
            require(maxFailures > 0) { "maxFailures must be positive: $maxFailures" }
        }

        private val consecutiveFailures = AtomicInteger(0)

        val isTripped: Boolean
            get() = consecutiveFailures.get() >= maxFailures

        fun failures(): Int = consecutiveFailures.get()

        fun recordFailure(): Boolean {
            while (true) {
                val current = consecutiveFailures.get()
                if (current >= maxFailures) return true
                val next = current + 1
                if (consecutiveFailures.compareAndSet(current, next)) {
                    return next >= maxFailures
                }
            }
        }

        fun recordSuccess() {
            while (true) {
                val current = consecutiveFailures.get()
                if (current == 0 || current >= maxFailures) return
                if (consecutiveFailures.compareAndSet(current, 0)) return
            }
        }
    }

    /**
     * 按单位记账安装覆盖率，确保任何失败单位始终保留在分母中而不虚报 `complete = true`。
     */
    internal class UnitCoverage(totalUnits: Int = 0) {
        var expectedUnits: Int = totalUnits.coerceAtLeast(0)
            private set
        var installedUnits: Int = 0
            private set
        var failedUnits: Int = 0
            private set

        val totalUnits: Int
            get() = expectedUnits

        fun addExpected(count: Int = 1) {
            if (count > 0) expectedUnits += count
        }

        fun recordSuccess(count: Int = 1) {
            if (count > 0) installedUnits += count
        }

        fun recordFailure(count: Int = 1) {
            if (count > 0) failedUnits += count
        }

        fun record(succeeded: Boolean) {
            if (succeeded) recordSuccess(1) else recordFailure(1)
        }

        val isComplete: Boolean
            get() = expectedUnits > 0 && failedUnits == 0 && installedUnits >= expectedUnits

        fun toInstallResult(
            pendingAdaptation: Boolean = false,
            emptyReason: String = "not-applicable-host"
        ): FeatureInstallResult {
            if (installedUnits <= 0) {
                val reason = when {
                    pendingAdaptation -> "missing-adapter-point"
                    failedUnits > 0 -> "registration-failed"
                    else -> emptyReason
                }
                return FeatureInstallResult.Skipped(reason)
            }
            return FeatureInstallResult.Installed(
                hookCount = installedUnits,
                complete = isComplete && !pendingAdaptation
            )
        }
    }

    /** 仅提取异常类型简名，杜绝异常消息里的 URI、UID、正文或宿主内部敏感字段落盘/外泄。 */
    fun sanitizedErrorType(throwable: Throwable?): String {
        if (throwable == null) return "none"
        val simple = throwable.javaClass.simpleName
        if (simple.isNotBlank()) return simple
        return throwable.javaClass.name.substringAfterLast('.').ifBlank { "Throwable" }
    }

    fun logSanitizedError(
        env: HookEnvironment,
        featureId: String,
        key: String,
        summary: String,
        throwable: Throwable? = null,
        reportRuntimeError: Boolean = true
    ) {
        val message = if (throwable == null) {
            "[BIL] $summary"
        } else {
            "[BIL] $summary (${sanitizedErrorType(throwable)})"
        }
        HostThreadGuard.run("host_perf.error_sink") {
            if (reportRuntimeError) {
                env.reportRuntimeEvidence(featureId, FeatureRuntimeStage.ERROR)
            }
            env.logError(key, message)
        }
    }

    fun reportOnce(
        flag: AtomicBoolean,
        env: HookEnvironment,
        featureId: String,
        stage: FeatureRuntimeStage,
        logKey: String? = null,
        logMessage: String? = null
    ): Boolean {
        if (!flag.compareAndSet(false, true)) return false
        HostThreadGuard.run("host_perf.evidence_sink") {
            env.reportRuntimeEvidence(featureId, stage)
            if (logKey != null && logMessage != null) {
                env.logInfo(logKey, logMessage)
            }
        }
        return true
    }

    fun runGuarded(
        env: HookEnvironment,
        featureId: String,
        key: String,
        breaker: CircuitBreaker? = null,
        block: () -> Unit
    ): Boolean {
        if (breaker?.isTripped == true) return false
        return try {
            block()
            breaker?.recordSuccess()
            true
        } catch (throwable: Throwable) {
            if (throwable is VirtualMachineError) throw throwable
            breaker?.recordFailure()
            HostThreadGuard.report(key, throwable)
            logSanitizedError(
                env = env,
                featureId = featureId,
                key = key,
                summary = "guarded task failed: $key",
                throwable = throwable,
                reportRuntimeError = true
            )
            false
        }
    }

    fun guardedRunnable(
        env: HookEnvironment,
        featureId: String,
        key: String,
        breaker: CircuitBreaker? = null,
        block: () -> Unit
    ): Runnable = HostThreadGuard.runnable(key) {
        runGuarded(env, featureId, key, breaker, block)
    }

    fun resolveClassTracked(
        env: HookEnvironment,
        hookKey: String,
        className: String
    ): Class<*>? = env.hookPoints.resolveClass(hookKey, className)

    fun resolveFieldTracked(
        env: HookEnvironment,
        hookKey: String,
        owner: Class<*>,
        fieldName: String,
        includeSuperclasses: Boolean = false
    ): Field? = env.hookPoints.resolveField(hookKey, owner, fieldName, includeSuperclasses)
        ?.takeIf { it.makeAccessible() }

    fun methodSignatureTag(method: Method): String {
        val params = if (method.parameterCount == 0) {
            "void"
        } else {
            method.parameterTypes.joinToString("_") { it.simpleName.replace("[]", "Arr") }
        }
        return "${method.name}_${method.parameterCount}_$params"
    }

    fun registerExactGuarded(
        env: HookEnvironment,
        featureId: String,
        hookKey: String,
        method: Method,
        access: ParameterAccess = ParameterAccess.READ_ARGS_VIEW,
        breaker: CircuitBreaker? = null,
        before: (ModernHookParam.() -> Unit)? = null,
        after: (ModernHookParam.() -> Unit)? = null
    ): Boolean {
        val beforeBlock = before
        val afterBlock = after
        if (beforeBlock == null && afterBlock == null) return false
        val isAround = beforeBlock != null && afterBlock != null
        val beforeAccess = if (method.parameterCount == 0) ParameterAccess.NO_ARGS else access
        val afterAccess = if (method.parameterCount == 0 || access == ParameterAccess.NO_ARGS) {
            ParameterAccess.NO_ARGS
        } else {
            ParameterAccess.READ_ARGS_VIEW
        }
        return try {
            env.registrar.exact(
                hookKey,
                method.declaringClass,
                method.name,
                *method.parameterTypes
            ) {
                if (beforeBlock != null) {
                    this.before(beforeAccess) {
                        invokeHookPhase(
                            env = env,
                            featureId = featureId,
                            phaseKey = "${hookKey}_before",
                            breaker = breaker,
                            isAround = isAround,
                            isAfterPhase = false,
                            block = beforeBlock
                        )
                    }
                }
                if (afterBlock != null) {
                    this.after(afterAccess) {
                        invokeHookPhase(
                            env = env,
                            featureId = featureId,
                            phaseKey = "${hookKey}_after",
                            breaker = breaker,
                            isAround = isAround,
                            isAfterPhase = true,
                            block = afterBlock
                        )
                    }
                }
            }
            true
        } catch (throwable: Throwable) {
            if (throwable is VirtualMachineError) throw throwable
            logSanitizedError(
                env = env,
                featureId = featureId,
                key = "${hookKey}_reg_err",
                summary = "hook registration failed: $hookKey",
                throwable = throwable,
                reportRuntimeError = true
            )
            false
        }
    }

    fun registerConstructorGuarded(
        env: HookEnvironment,
        featureId: String,
        hookKey: String,
        constructor: Constructor<*>,
        access: ParameterAccess = ParameterAccess.READ_ARGS_VIEW,
        breaker: CircuitBreaker? = null,
        before: (ModernHookParam.() -> Unit)? = null,
        after: (ModernHookParam.() -> Unit)? = null
    ): Boolean {
        val beforeBlock = before
        val afterBlock = after
        if (beforeBlock == null && afterBlock == null) return false
        val isAround = beforeBlock != null && afterBlock != null
        val beforeAccess = if (constructor.parameterCount == 0) ParameterAccess.NO_ARGS else access
        val afterAccess = if (constructor.parameterCount == 0 || access == ParameterAccess.NO_ARGS) {
            ParameterAccess.NO_ARGS
        } else {
            ParameterAccess.READ_ARGS_VIEW
        }
        return try {
            env.registrar.constructor(hookKey, constructor) {
                if (beforeBlock != null) {
                    this.before(beforeAccess) {
                        invokeHookPhase(
                            env = env,
                            featureId = featureId,
                            phaseKey = "${hookKey}_before",
                            breaker = breaker,
                            isAround = isAround,
                            isAfterPhase = false,
                            block = beforeBlock
                        )
                    }
                }
                if (afterBlock != null) {
                    this.after(afterAccess) {
                        invokeHookPhase(
                            env = env,
                            featureId = featureId,
                            phaseKey = "${hookKey}_after",
                            breaker = breaker,
                            isAround = isAround,
                            isAfterPhase = true,
                            block = afterBlock
                        )
                    }
                }
            }
            true
        } catch (throwable: Throwable) {
            if (throwable is VirtualMachineError) throw throwable
            logSanitizedError(
                env = env,
                featureId = featureId,
                key = "${hookKey}_reg_err",
                summary = "constructor hook registration failed: $hookKey",
                throwable = throwable,
                reportRuntimeError = true
            )
            false
        }
    }

    /**
     * 按反射 `declaredClasses` 结构识别宿主类内实现 [superType] 的具体子类，
     * 严禁单字母混淆后缀盲猜。
     */
    fun resolveNestedSubtypes(
        loader: ClassLoader,
        ownerClassName: String,
        superType: Class<*>,
        includeOwner: Boolean = false
    ): List<Class<*>> {
        val ownerClass = KavaMemberLookup.classOrNull(loader, ownerClassName) ?: return emptyList()
        return resolveNestedSubtypes(ownerClass, superType, includeOwner)
    }

    fun resolveNestedSubtypes(
        ownerClass: Class<*>,
        superType: Class<*>,
        includeOwner: Boolean = false
    ): List<Class<*>> {
        val found = LinkedHashSet<Class<*>>()
        if (includeOwner && isConcreteSubtype(ownerClass, superType)) {
            found.add(ownerClass)
        }
        runCatching { ownerClass.declaredClasses }.getOrNull()?.forEach { nested ->
            if (isConcreteSubtype(nested, superType)) {
                found.add(nested)
            }
        }
        return found.toList()
    }

    private fun isConcreteSubtype(candidate: Class<*>, superType: Class<*>): Boolean =
        !candidate.isInterface &&
            !Modifier.isAbstract(candidate.modifiers) &&
            superType.isAssignableFrom(candidate)

    private fun ModernHookParam.invokeHookPhase(
        env: HookEnvironment,
        featureId: String,
        phaseKey: String,
        breaker: CircuitBreaker?,
        isAround: Boolean,
        isAfterPhase: Boolean,
        block: ModernHookParam.() -> Unit
    ) {
        if (isAround && isAfterPhase && getObjectExtra(EXTRA_BEFORE_FAILED) == true) {
            return
        }
        if (breaker?.isTripped == true) return
        try {
            block()
            if (!isAround || isAfterPhase) {
                breaker?.recordSuccess()
            }
        } catch (throwable: Throwable) {
            if (throwable is VirtualMachineError) throw throwable
            if (isAround && !isAfterPhase) {
                setObjectExtra(EXTRA_BEFORE_FAILED, java.lang.Boolean.TRUE)
            }
            breaker?.recordFailure()
            HostThreadGuard.report(phaseKey, throwable)
            logSanitizedError(
                env = env,
                featureId = featureId,
                key = "${phaseKey}_err",
                summary = "hook callback failed: $phaseKey",
                throwable = throwable,
                reportRuntimeError = true
            )
        }
    }
}
