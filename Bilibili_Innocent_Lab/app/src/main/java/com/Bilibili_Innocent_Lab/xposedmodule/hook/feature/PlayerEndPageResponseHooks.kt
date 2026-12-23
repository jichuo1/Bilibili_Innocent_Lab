// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.KmpGrpcWireAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import io.github.jichuo1.meguviz.hook.api.ParameterAccess
import java.util.concurrent.atomic.AtomicBoolean

internal data class PlayerEndPageCleanedReply(val reply: Any, val removed: Int)

/** 两种完播设置共用响应装配，渲染与数据筛选仍由各自的功能所有者负责。 */
internal class PlayerEndPageResponseHooks(private val mode: Mode) {
    enum class Mode(val id: String, val title: String, val logKey: String) {
        ALL(PlayerEndPageRecommendFeatureInstaller.ID, "结束页推荐", "player_end_page_kmoss"),
        ADS(PlayerEndPageAdFeatureInstaller.ID, "完播推荐广告", "player_end_page_ad_response");

        val hookPrefix: String get() = if (this == ADS) "$id.response" else id
    }

    data class Coverage(val javaInstalled: Int, val kotlinInstalled: Boolean, val kotlinExpected: Boolean, val needsRetry: Boolean)

    private var syncInstalled = false
    private var asyncInstalled = false
    private var wireInstalled = false
    private var kotlinInstalled = false
    private var wireDeferred = false
    private val wireActive = AtomicBoolean()
    private val errorLogged = AtomicBoolean()

    fun install(
        environment: HookEnvironment,
        access: PlayerEndPageRecommendLocator.Access,
        wireEngine: HookPoint?,
        cleanReply: ((Any) -> PlayerEndPageCleanedReply?)?
    ): Coverage {
        fun clean(original: Any): PlayerEndPageCleanedReply? {
            if (!access.reply.isInstance(original)) return null
            environment.reportRuntimeEvidence(mode.id, FeatureRuntimeStage.OBSERVED)
            return runCatching { cleanReply?.invoke(original) }.onFailure {
                environment.reportRuntimeEvidence(mode.id, FeatureRuntimeStage.ERROR)
                if (errorLogged.compareAndSet(false, true)) {
                    environment.logError("${mode.id}_copy", "[BIL] ${mode.title}清理失败，保留原响应")
                }
            }.getOrNull()
        }
        fun applied(count: Int) = environment.reportRuntimeEvidence(mode.id, FeatureRuntimeStage.APPLIED, count)
        fun transform(original: Any): Any =
            clean(original)?.let { applied(it.removed); it.reply } ?: original

        val sync = access.sync
        if (cleanReply != null && !syncInstalled && sync != null) {
            syncInstalled = runCatching {
                val id = if (mode == Mode.ALL) "${mode.hookPrefix}.sync" else "${mode.hookPrefix}.sync.${sync.name}"
                environment.registrar.exact(id, sync.declaringClass, sync.name, *sync.parameterTypes) {
                    after(ParameterAccess.NO_ARGS) {
                        if (!hasThrowable) result?.let { original ->
                            val updated = transform(original)
                            if (updated !== original) result = updated
                        }
                    }
                }
            }.onFailure { logInstallError(environment, "sync") }.isSuccess
        }
        // 同时覆盖 Java 异步回调路径（8.84–9.14 纯 Java 异步完播请求也会走 ViewMoss.viewEndPage）。
        val async = access.async
        val handler = access.handler
        if (cleanReply != null && !asyncInstalled && async != null && handler != null) {
            asyncInstalled = runCatching {
                environment.registrar.exact("${mode.hookPrefix}.async", async.declaringClass, async.name, *async.parameterTypes) {
                    before(ParameterAccess.MUTABLE_ARGS) {
                        val delegate = argOrNull(1) ?: return@before
                        val proxy = MossResponseHandlerProxy.wrapTransform(handler, delegate, ::transform) ?: return@before
                        setArg(1, proxy)
                    }
                }
            }.onFailure { logInstallError(environment, "async") }.isSuccess
        }
        val javaCount = (if (syncInstalled) 1 else 0) + if (asyncInstalled) 1 else 0
        val loader = environment.classLoader ?: return Coverage(javaCount, false, false, false)
        if (wireInstalled || wireActive.get()) return Coverage(javaCount, true, true, false)
        val kotlinMoss = KotlinMossBridgeMembers.kotlinMossClassName(PlayerEndPageRecommendLocator.MOSS)
        val kotlinExpected = kotlinMoss != null && Lookup.hasClass(loader, kotlinMoss)
        val wire = runCatching { MossRpcChannel.resolveWireSurface(loader, wireEngine) }
            .onFailure { logInstallError(environment, "wire") }.getOrNull()
        val wireExpected = wire != null || KmpGrpcWireAdapter.applicable(loader)
        if (cleanReply == null) return Coverage(javaCount, kotlinInstalled, wireExpected || kotlinExpected, false)
        val defer = !wireDeferred && wire == null && (mode == Mode.ALL || wireExpected)
        if (wire != null || defer || kotlinExpected && !kotlinInstalled) {
            if (defer) wireDeferred = true
            val mounted = runCatching { MossRpcChannel.mountKmpWireOrKotlin(
                environment = environment,
                loader = loader,
                javaMossClassName = PlayerEndPageRecommendLocator.MOSS,
                rpc = "viewEndPage",
                javaReplyClass = access.reply,
                what = mode.title,
                logKey = mode.logKey,
                kotlinHookId = "${mode.hookPrefix}.kmoss.viewEndPage",
                wireSurface = wire,
                deferWireIfUnavailable = defer,
                wireActive = wireActive,
                allowKotlinFallback = kotlinExpected && !kotlinInstalled,
                confirmedTransform = { original ->
                    val cleaned = clean(original)
                    KotlinMossResponseHandlerProxy.ConfirmedReply(cleaned?.reply ?: original) {
                        cleaned?.let { applied(it.removed) }
                    }
                },
                transformJava = ::transform
            ) }.onFailure { logInstallError(environment, "kmoss") }.getOrNull()
            if (mounted != null) {
                wireInstalled = mounted.kmpWireInstalled
                kotlinInstalled = kotlinInstalled || mounted.kotlinMossInstalled
            }
        }
        val wired = wireInstalled || wireActive.get()
        return Coverage(javaCount, wired || kotlinInstalled, wireExpected || kotlinExpected, wireExpected && !wired)
    }

    private fun logInstallError(environment: HookEnvironment, path: String) {
        environment.logError("${mode.id}_$path", "[BIL] ${mode.title}入口注册失败")
    }
}
