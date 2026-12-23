// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import io.github.jichuo1.meguviz.android.extensions.childOrNull
import io.github.jichuo1.meguviz.android.extensions.textToString
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 动态页标签净化与默认视频标签：
 * 1. 主路径在 `DynTabReply` 协议边界（Java `DynamicMoss.dynTab`/`executeDynTab`、
 *    KMP/Compose `KDynamicMoss.dynTab` 线格式与 Kotlin 桥、以及冷启磁盘缓存 `DynTabReply.parseFrom([B)`）
 *    copy-on-change 改写 `screenTab` / `dynTab` 的 `defaultTab` 与同城/校园项，统一覆盖竖屏、宽屏/平板与
 *    9.15+ Compose 动态页，彻底规避 9.x `MediatorFragment` 先 `addTab` 后 `setText` 的双循环失效。
 * 2. 经典 `MediatorFragment` / `MediatorTabLayout` Hook 保留为兜底防线，修复未附着窗口即放弃及
 *    `videoAvailable` 依赖 `listGetter` 先行的竞态。
 */
internal class DynamicTabsFeatureInstaller(
    private val hideCity: Boolean,
    private val hideSchool: Boolean,
    private val preferVideo: Boolean,
    private val point: VersionAdapter.DynamicTabsPoint?,
    private val kmpGrpcWireEngine: VersionAdapter.HookPoint? = null
) : FeatureInstaller {

    override val id: String = ID
    override val capabilityIds: List<String> get() = buildList {
        if (hideCity) add("dynamic_city_tab_hidden")
        if (hideSchool) add("dynamic_school_tab_hidden")
        if (preferVideo) add("dynamic_video_tab_preferred")
    }

    private class ProtocolMountOutcome(
        val installed: Int,
        val expected: Int,
        val missingParts: List<String>
    )

    private class UiFallbackOutcome(
        val installed: Int,
        val expected: Int,
        val missingParts: List<String>
    )

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!hideCity && !hideSchool && !preferVideo) {
            environment.reportStatus(CHANNEL_STATUS, "disabled")
            return FeatureInstallResult.Skipped("disabled")
        }
        if (environment.processName != TARGET_PACKAGE) {
            return FeatureInstallResult.Skipped("non-main-process")
        }
        val loader = environment.classLoader ?: return missing(environment, "missing-class-loader")

        val cityLogged = AtomicBoolean(false)
        val schoolLogged = AtomicBoolean(false)
        val videoPreferredLogged = AtomicBoolean(false)
        val rewriteErrorLogged = AtomicBoolean(false)

        val protocol = installProtocolLayer(
            environment = environment,
            loader = loader,
            cityLogged = cityLogged,
            schoolLogged = schoolLogged,
            videoPreferredLogged = videoPreferredLogged,
            rewriteErrorLogged = rewriteErrorLogged
        )
        val uiFallback = installUiFallbackLayer(
            environment = environment,
            cityLogged = cityLogged,
            schoolLogged = schoolLogged,
            videoPreferredLogged = videoPreferredLogged
        )

        val installedCount = protocol.installed + uiFallback.installed
        val expectedCount = protocol.expected + uiFallback.expected
        if (expectedCount == 0) {
            return missing(environment, "missing-adapter-point")
        }

        capabilityIds.forEach {
            environment.reportCapabilityCoverage(it, true, installedCount, expectedCount)
        }
        if (installedCount > 0) {
            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ADAPTED)
            capabilityIds.forEach { environment.reportRuntimeEvidence(it, FeatureRuntimeStage.ADAPTED) }
        }

        val missingParts = protocol.missingParts + uiFallback.missingParts
        if (installedCount < expectedCount) {
            val reason = "partial:${missingParts.joinToString(",")}"
            environment.reportStatus(CHANNEL_STATUS, reason)
            environment.logError(
                "dynamic_tabs_partial",
                "[BIL] 动态页标签净化 Hook 未完整命中: $reason ($installedCount/$expectedCount)"
            )
            return if (installedCount > 0) {
                FeatureInstallResult.Installed(installedCount, complete = false)
            } else {
                FeatureInstallResult.Skipped(reason)
            }
        }
        environment.reportStatus(CHANNEL_STATUS, "success")
        environment.logInfo(
            "dynamic_tabs_ok",
            "[BIL] 动态页标签净化已安装，hooks=$installedCount/$expectedCount"
        )
        return FeatureInstallResult.Installed(installedCount, complete = true)
    }

    private fun installProtocolLayer(
        environment: HookEnvironment,
        loader: ClassLoader,
        cityLogged: AtomicBoolean,
        schoolLogged: AtomicBoolean,
        videoPreferredLogged: AtomicBoolean,
        rewriteErrorLogged: AtomicBoolean
    ): ProtocolMountOutcome {
        val rewriter = DynamicTabReplyRewriter.resolve(loader)
            ?: return ProtocolMountOutcome(0, 0, emptyList())
        val javaMossClass = KavaMemberLookup.classOrNull(loader, DynamicTabReplyRewriter.DYNAMIC_MOSS_CLASS)
        val requestClass = KavaMemberLookup.classOrNull(loader, DynamicTabReplyRewriter.DYN_TAB_REQ_CLASS)
        val wireSurface = MossRpcChannel.resolveWireSurface(loader, kmpGrpcWireEngine)
        val hasKotlinMoss = KavaMemberLookup.classOrNull(loader, DynamicTabReplyRewriter.K_DYNAMIC_MOSS_CLASS) != null

        val expectSync = javaMossClass != null && requestClass != null &&
            KavaMemberLookup.methodOrNull(javaMossClass, SYNC_DYN_TAB_METHOD, requestClass) != null
        val handlerClass = if (javaMossClass != null && requestClass != null) {
            KavaMemberLookup.classOrNull(loader, MOSS_HANDLER_CLASS)
        } else {
            null
        }
        val expectAsync = javaMossClass != null && requestClass != null && handlerClass != null &&
            KavaMemberLookup.methodOrNull(javaMossClass, RPC_DYN_TAB, requestClass, handlerClass) != null
        val expectKmp = wireSurface != null || hasKotlinMoss
        val expectCache = rewriter.parseFromBytes != null

        val mount = MossRpcChannel.mountAll(
            environment = environment,
            loader = loader,
            hookIdPrefix = "dynamic.tabs.moss",
            javaMossClassName = DynamicTabReplyRewriter.DYNAMIC_MOSS_CLASS,
            rpc = RPC_DYN_TAB,
            javaReplyClass = rewriter.replyClass,
            what = "动态页标签",
            logKey = "dynamic_tabs_moss",
            syncMethod = if (expectSync) SYNC_DYN_TAB_METHOD else null,
            javaMossClass = javaMossClass,
            javaRequestClass = requestClass,
            handlerClass = handlerClass,
            wireSurface = wireSurface,
            deferWireIfUnavailable = true,
            allowKotlinFallback = true,
            confirmedTransform = { reply ->
                val outcome = evaluateReplyRewrite(
                    environment = environment,
                    rewriter = rewriter,
                    reply = reply,
                    sourceTag = "kmp",
                    rewriteErrorLogged = rewriteErrorLogged
                )
                KotlinMossResponseHandlerProxy.ConfirmedReply(outcome.reply) {
                    recordReplyApplied(
                        environment = environment,
                        outcome = outcome,
                        sourceTag = "kmp",
                        cityLogged = cityLogged,
                        schoolLogged = schoolLogged,
                        videoPreferredLogged = videoPreferredLogged
                    )
                }
            }
        ) { _, reply ->
            applyReplyRewrite(
                environment = environment,
                rewriter = rewriter,
                reply = reply,
                sourceTag = "moss",
                cityLogged = cityLogged,
                schoolLogged = schoolLogged,
                videoPreferredLogged = videoPreferredLogged,
                rewriteErrorLogged = rewriteErrorLogged
            )
        }

        val cacheInstalled = if (expectCache) {
            runCatching {
                environment.registrar.exact(
                    "dynamic.tabs.cache.parse",
                    rewriter.replyClass,
                    "parseFrom",
                    classOf<ByteArray>()
                ) {
                    after {
                        if (hasThrowable || KotlinMossChannel.isRaw()) return@after
                        val parsed = result ?: return@after
                        val updated = applyReplyRewrite(
                            environment = environment,
                            rewriter = rewriter,
                            reply = parsed,
                            sourceTag = "cache",
                            cityLogged = cityLogged,
                            schoolLogged = schoolLogged,
                            videoPreferredLogged = videoPreferredLogged,
                            rewriteErrorLogged = rewriteErrorLogged
                        )
                        if (updated !== parsed) result = updated
                    }
                }
                true
            }.onFailure { throwable ->
                environment.logError(
                    "dynamic_tabs_cache_register_failed",
                    "[BIL] 动态页标签缓存解析 Hook 注册失败: $throwable"
                )
            }.getOrDefault(false)
        } else {
            false
        }

        var expected = 0
        var installed = 0
        val missing = mutableListOf<String>()
        if (expectAsync) {
            expected += 1
            if (mount.javaAsyncInstalled) installed += 1 else missing += "moss_async"
        }
        if (expectSync) {
            expected += 1
            if (mount.javaSyncInstalled) installed += 1 else missing += "moss_sync"
        }
        if (expectKmp) {
            expected += 1
            if (mount.kotlinChannelInstalled) installed += 1 else missing += "moss_kmp"
        }
        if (expectCache) {
            expected += 1
            if (cacheInstalled) installed += 1 else missing += "cache_parse"
        }
        return ProtocolMountOutcome(installed, expected, missing)
    }

    private fun applyReplyRewrite(
        environment: HookEnvironment,
        rewriter: DynamicTabReplyRewriter,
        reply: Any,
        sourceTag: String,
        cityLogged: AtomicBoolean,
        schoolLogged: AtomicBoolean,
        videoPreferredLogged: AtomicBoolean,
        rewriteErrorLogged: AtomicBoolean
    ): Any {
        val outcome = evaluateReplyRewrite(
            environment = environment,
            rewriter = rewriter,
            reply = reply,
            sourceTag = sourceTag,
            rewriteErrorLogged = rewriteErrorLogged
        )
        if (outcome.changed) {
            recordReplyApplied(
                environment = environment,
                outcome = outcome,
                sourceTag = sourceTag,
                cityLogged = cityLogged,
                schoolLogged = schoolLogged,
                videoPreferredLogged = videoPreferredLogged
            )
        }
        return outcome.reply
    }

    private fun evaluateReplyRewrite(
        environment: HookEnvironment,
        rewriter: DynamicTabReplyRewriter,
        reply: Any,
        sourceTag: String,
        rewriteErrorLogged: AtomicBoolean
    ): DynamicTabReplyRewriter.RewriteResult {
        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
        capabilityIds.forEach { environment.reportRuntimeEvidence(it, FeatureRuntimeStage.OBSERVED) }

        val outcome = rewriter.rewrite(reply, hideCity, hideSchool, preferVideo)
        val failure = outcome.error
        if (failure != null) {
            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ERROR)
            capabilityIds.forEach { environment.reportRuntimeEvidence(it, FeatureRuntimeStage.ERROR) }
            if (rewriteErrorLogged.compareAndSet(false, true)) {
                environment.logError(
                    "dynamic_tabs_reply_rewrite_failed",
                    "[BIL] 动态页标签协议改写失败($sourceTag)，已放行原响应: $failure"
                )
            }
            return DynamicTabReplyRewriter.RewriteResult(reply, changed = false)
        }
        return outcome
    }

    private fun recordReplyApplied(
        environment: HookEnvironment,
        outcome: DynamicTabReplyRewriter.RewriteResult,
        sourceTag: String,
        cityLogged: AtomicBoolean,
        schoolLogged: AtomicBoolean,
        videoPreferredLogged: AtomicBoolean
    ) {
        if (!outcome.changed) return
        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
        if (outcome.removedCity && hideCity) {
            environment.reportRuntimeEvidence("dynamic_city_tab_hidden", FeatureRuntimeStage.APPLIED)
            if (cityLogged.compareAndSet(false, true)) {
                environment.logInfo(
                    "dynamic_tab_hidden_city",
                    "[BIL] 已在协议边界隐藏动态页“同城”标签($sourceTag)"
                )
            }
        }
        if (outcome.removedSchool && hideSchool) {
            environment.reportRuntimeEvidence("dynamic_school_tab_hidden", FeatureRuntimeStage.APPLIED)
            if (schoolLogged.compareAndSet(false, true)) {
                environment.logInfo(
                    "dynamic_tab_hidden_school",
                    "[BIL] 已在协议边界隐藏动态页“校园”标签($sourceTag)"
                )
            }
        }
        if (outcome.videoPreferred && preferVideo) {
            environment.reportRuntimeEvidence("dynamic_video_tab_preferred", FeatureRuntimeStage.APPLIED)
            if (videoPreferredLogged.compareAndSet(false, true)) {
                environment.logInfo(
                    "dynamic_tab_preferred_video",
                    "[BIL] 已在协议边界将动态页默认标签设为“视频”($sourceTag)"
                )
            }
        }
    }

    private fun installUiFallbackLayer(
        environment: HookEnvironment,
        cityLogged: AtomicBoolean,
        schoolLogged: AtomicBoolean,
        videoPreferredLogged: AtomicBoolean
    ): UiFallbackOutcome {
        val adapted = point ?: return UiFallbackOutcome(0, 0, emptyList())
        val titleField = environment.hookPoints.resolveField(
            "dynamic.tabs.item_title",
            adapted.itemClassName,
            adapted.itemTitleField
        ) ?: return UiFallbackOutcome(0, 2, listOf("ui_title"))
        val nameField = environment.hookPoints.resolveField(
            "dynamic.tabs.item_name",
            adapted.itemClassName,
            adapted.itemNameField
        ) ?: return UiFallbackOutcome(0, 2, listOf("ui_name"))
        val customViewGetter = environment.hookPoints.resolveAdapted(
            "dynamic.tabs.custom_view",
            adapted.tabCustomViewGetter.className,
            adapted.tabCustomViewGetter.methodName,
            adapted.tabCustomViewGetter.paramClassNames
        ) ?: return UiFallbackOutcome(0, 2, listOf("ui_custom_view"))

        val forcedVisibleKinds = ConcurrentHashMap.newKeySet<HiddenKind>()
        val videoPreference = DynamicVideoTabPreference()
        var installedCount = 0

        val listInstalled = runCatching {
            environment.registrar.adapted("dynamic.tabs.list", adapted.listGetter) {
                after {
                    val source = result as? List<*> ?: return@after
                    val filtered = CopyOnFilter.list(source) { item ->
                        val title = runCatching { titleField.get(item) as? String }.getOrNull()
                        val name = runCatching { nameField.get(item) as? String }.getOrNull()
                        val hidden = hiddenKind(title, name, hideCity, hideSchool)
                        hidden != null && hidden !in forcedVisibleKinds
                    }
                    if (filtered !== source && filtered.isNotEmpty()) {
                        result = filtered
                    }
                }
            }
            installedCount += 1
        }.isSuccess

        val addInstalled = runCatching {
            environment.registrar.adapted("dynamic.tabs.add", adapted.addTab) {
                before {
                    if (instance?.javaClass?.name != adapted.mediatorTabClassName) return@before
                    val tab = args.firstOrNull() ?: return@before
                    val customView = runCatching {
                        customViewGetter.invoke(tab) as? View
                    }.getOrNull() ?: return@before
                    val label = findTabLabel(customView) ?: return@before
                    val hidden = hiddenKind(label, null, hideCity, hideSchool) ?: return@before
                    val selected = args.getOrNull(1) as? Boolean ?: false
                    if (selected) {
                        // 服务端若把待隐藏标签设为默认项则故障开放，避免无选中页或映射错位。
                        forcedVisibleKinds += hidden
                        environment.logError(
                            "dynamic_tabs_default_visible",
                            "[BIL] 动态页待隐藏标签“$label”是默认项，本次保留以避免页签错位"
                        )
                        return@before
                    }
                    result = null
                    environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                    val capabilityId = when (hidden) {
                        HiddenKind.CITY -> "dynamic_city_tab_hidden"
                        HiddenKind.SCHOOL -> "dynamic_school_tab_hidden"
                    }
                    environment.reportRuntimeEvidence(capabilityId, FeatureRuntimeStage.APPLIED)
                    val first = when (hidden) {
                        HiddenKind.CITY -> cityLogged.compareAndSet(false, true)
                        HiddenKind.SCHOOL -> schoolLogged.compareAndSet(false, true)
                    }
                    if (first) {
                        environment.logInfo(
                            "dynamic_tab_hidden_${hidden.name.lowercase()}",
                            "[BIL] 已隐藏动态页标签“$label”"
                        )
                    }
                }
                after {
                    val layout = instance as? View ?: return@after
                    if (layout.javaClass.name != adapted.mediatorTabClassName || !preferVideo) return@after
                    val tab = args.firstOrNull() ?: return@after
                    val customView = runCatching { customViewGetter.invoke(tab) as? View }
                        .getOrNull() ?: return@after
                    if (!isVideoTab(findTabLabel(customView), null)) return@after
                    videoPreference.schedule(layout, tab, onSelected = {
                        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                        environment.reportRuntimeEvidence("dynamic_video_tab_preferred", FeatureRuntimeStage.APPLIED)
                        if (videoPreferredLogged.compareAndSet(false, true)) {
                            environment.logInfo(
                                "dynamic_tab_preferred_video",
                                "[BIL] 动态页初始化完成后已切换到“视频”标签"
                            )
                        }
                    }, onError = {
                        environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.ERROR)
                        environment.reportRuntimeEvidence("dynamic_video_tab_preferred", FeatureRuntimeStage.ERROR)
                        environment.logError(
                            "dynamic_tab_preferred_video_failed",
                            "[BIL] 动态页默认视频切换失败: $it"
                        )
                    })
                }
            }
            installedCount += 1
        }.isSuccess

        val missing = buildList {
            if (!listInstalled) add("list")
            if (!addInstalled) add("add")
        }
        return UiFallbackOutcome(installedCount, 2, missing)
    }

    private fun missing(
        environment: HookEnvironment,
        reason: String
    ): FeatureInstallResult.Skipped {
        environment.reportStatus(CHANNEL_STATUS, reason)
        environment.logError("dynamic_tabs_missing", "[BIL] 动态页标签适配不完整: $reason")
        return FeatureInstallResult.Skipped(reason)
    }

    companion object {
        const val ID = "dynamic_tabs_purify"
        private const val TARGET_PACKAGE = "tv.danmaku.bili"
        private const val CHANNEL_STATUS = "dynamic_tabs_status"
        private const val MOSS_HANDLER_CLASS = "com.bilibili.lib.moss.api.MossResponseHandler"
        private const val RPC_DYN_TAB = "dynTab"
        private const val SYNC_DYN_TAB_METHOD = "executeDynTab"
        private const val MAX_TAB_VIEW_NODES = 24

        internal enum class HiddenKind { CITY, SCHOOL }

        internal fun hiddenKind(
            title: String?,
            name: String?,
            hideCity: Boolean,
            hideSchool: Boolean
        ): HiddenKind? {
            val normalizedTitle = title?.trim()
            val normalizedName = name?.trim()?.lowercase()
            if (hideCity && (normalizedTitle == "同城" || normalizedName in CITY_NAMES)) {
                return HiddenKind.CITY
            }
            if (hideSchool && (normalizedTitle == "校园" || normalizedName in SCHOOL_NAMES)) {
                return HiddenKind.SCHOOL
            }
            return null
        }

        internal fun isVideoTab(title: String?, name: String?): Boolean =
            title?.trim() == "视频" || name?.trim()?.lowercase() in VIDEO_NAMES

        internal fun isVideoDynTab(title: String?, anchor: String?, uri: String?): Boolean {
            if (isVideoTab(title, anchor)) return true
            val normalizedUri = uri?.trim()?.lowercase() ?: return false
            return "home_tab_video" in normalizedUri
        }

        private fun findTabLabel(root: View): String? {
            val pending = ArrayDeque<View>()
            pending.add(root)
            var visited = 0
            while (pending.isNotEmpty() && visited < MAX_TAB_VIEW_NODES) {
                val view = pending.removeFirst()
                visited += 1
                if (view is TextView) {
                    view.textToString().trim().takeIf { it.isNotEmpty() }?.let { return it }
                }
                if (view is ViewGroup) {
                    for (index in 0 until view.childCount) {
                        view.childOrNull(index)?.let(pending::addLast)
                    }
                }
            }
            return null
        }

        private val VIDEO_NAMES = setOf("video", "videos")
        private val CITY_NAMES = setOf("city", "same_city", "nearby")
        private val SCHOOL_NAMES = setOf("school", "campus")
    }
}
