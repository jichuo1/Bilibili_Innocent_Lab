// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.graphics.Bitmap
import android.os.Looper
import android.webkit.WebView
import android.webkit.WebViewClient
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment.CommentReportUnblockPolicy
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Unchecks "block this user" by default on Bilibili's shared H5 comment report page
 * (`https://www.bilibili.com/h5/comment/report`) while preserving manual re-checking and leaving
 * the submit API (`add_blacklist`) and "delete comment" option completely untouched.
 *
 * Works across all comment families (`comment2`, `comment3`, `kntr`/KMP) and host versions without
 * hardcoding version codes or obfuscated class names: hooks `WebView.loadUrl` / `setWebViewClient`
 * and lazily attaches to concrete `WebViewClient` classes only when a comment report URL is seen.
 */
internal class CommentReportUnblockFeatureInstaller(
    private val enabled: Boolean
) : FeatureInstaller {
    override val id: String = ID
    override val capabilityIds: List<String> = listOf(CAPABILITY)

    private val hookedClientClasses = ConcurrentHashMap.newKeySet<Class<*>>()
    private val hookedClientMethods = ConcurrentHashMap.newKeySet<Method>()
    private val loggedError = AtomicBoolean(false)

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!enabled) {
            environment.reportStatus(CHANNEL_STATUS, "disabled")
            return FeatureInstallResult.Skipped("disabled")
        }
        if (environment.processName !in ALLOWED_PROCESSES) {
            return FeatureInstallResult.Skipped("unsupported-process")
        }
        val webViewClass = classOf<WebView>()
        val loadTargets = listOfNotNull(
            Lookup.methodOrNull(webViewClass, "loadUrl", classOf<String>()),
            Lookup.methodOrNull(webViewClass, "loadUrl", classOf<String>(), classOf<Map<*, *>>())
        )
        var installed = 0
        loadTargets.forEachIndexed { idx, method ->
            val ok = runCatching {
                environment.registrar.exact(
                    "$ID.webview.load_url.$idx",
                    webViewClass,
                    method.name,
                    *method.parameterTypes
                ) {
                    after {
                        if (hasThrowable) return@after
                        val url = argOrNull(0) as? String ?: return@after
                        if (!CommentReportUnblockPolicy.isCommentReportUrl(url)) return@after
                        val view = instance as? WebView ?: return@after
                        environment.reportRuntimeEvidence(CAPABILITY, FeatureRuntimeStage.OBSERVED)
                        runCatching { ensureClientHooked(environment, view.webViewClient) }
                            .onFailure { logOnce(environment, "getWebViewClient", it) }
                        if (CommentReportUnblockPolicy.isCommentReportUrl(runCatching { view.url }.getOrNull())) {
                            scheduleInject(environment, view, phase = "start")
                        }
                    }
                }
                true
            }.getOrElse {
                logOnce(environment, "loadUrl", it)
                false
            }
            if (ok) installed++
        }

        val setClientOk = runCatching {
            environment.registrar.exact(
                "$ID.webview.set_client",
                webViewClass,
                "setWebViewClient",
                classOf<WebViewClient>()
            ) {
                after {
                    if (hasThrowable) return@after
                    val view = instance as? WebView ?: return@after
                    val client = argOrNull(0) as? WebViewClient ?: return@after
                    ensureClientHooked(environment, client)
                    val currentUrl = runCatching { view.url }.getOrNull()
                    if (CommentReportUnblockPolicy.isCommentReportUrl(currentUrl)) {
                        environment.reportRuntimeEvidence(CAPABILITY, FeatureRuntimeStage.OBSERVED)
                        scheduleInject(environment, view, phase = "finish")
                    }
                }
            }
            true
        }.getOrElse {
            logOnce(environment, "setWebViewClient", it)
            false
        }
        if (setClientOk) installed++

        val result = if (installed == 0) {
            FeatureInstallResult.Skipped("registration-failed")
        } else {
            FeatureInstallResult.Installed(installed, complete = installed == loadTargets.size + 1)
        }
        environment.reportStatus(
            CHANNEL_STATUS,
            if (installed == loadTargets.size + 1) "success" else "partial:$installed/${loadTargets.size + 1}"
        )
        environment.reportCapability(CAPABILITY, result)
        return result
    }

    private fun ensureClientHooked(environment: HookEnvironment, client: WebViewClient?) {
        val type = client?.javaClass ?: return
        if (type in hookedClientClasses) return
        if (hookedClientClasses.size >= MAX_CLIENT_CLASSES) return
        if (!hookedClientClasses.add(type)) return

        val onPageStarted = Lookup.inheritedMethodOrNull(
            type, "onPageStarted", classOf<WebView>(), classOf<String>(), classOf<Bitmap>()
        )
        val onPageFinished = Lookup.inheritedMethodOrNull(
            type, "onPageFinished", classOf<WebView>(), classOf<String>()
        )
        listOfNotNull(onPageStarted, onPageFinished).forEach { method ->
            if (!hookedClientMethods.add(method)) return@forEach
            val ok = runCatching {
                environment.registrar.exact(
                    "$ID.client.${method.declaringClass.name}.${method.name}",
                    method.declaringClass,
                    method.name,
                    *method.parameterTypes
                ) {
                    after {
                        if (hasThrowable) return@after
                        val url = argOrNull(1) as? String ?: return@after
                        if (!CommentReportUnblockPolicy.isCommentReportUrl(url)) return@after
                        val view = argOrNull(0) as? WebView ?: return@after
                        environment.reportRuntimeEvidence(CAPABILITY, FeatureRuntimeStage.OBSERVED)
                        val phase = if (method.name == "onPageFinished") "finish" else "start"
                        scheduleInject(environment, view, phase)
                    }
                }
                true
            }.getOrElse {
                hookedClientMethods.remove(method)
                logOnce(environment, "client.${method.name}", it)
                false
            }
            if (!ok) environment.reportRuntimeEvidence(CAPABILITY, FeatureRuntimeStage.ERROR)
        }
    }

    private fun scheduleInject(environment: HookEnvironment, view: WebView, phase: String) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            evaluate(environment, view, phase)
            return
        }
        val ref = WeakReference(view)
        view.post {
            ref.get()?.let { evaluate(environment, it, phase) }
        }
    }

    private fun evaluate(environment: HookEnvironment, view: WebView, phase: String) {
        val script = if (phase == "start") {
            CommentReportUnblockPolicy.START_UNCHECK_SCRIPT
        } else {
            CommentReportUnblockPolicy.UNCHECK_SCRIPT
        }
        val viewRef = WeakReference(view)
        runCatching {
            view.evaluateJavascript(script) { raw ->
                val token = raw?.trim()?.trim('"')
                when (token) {
                    "applied" -> environment.reportRuntimeEvidence(CAPABILITY, FeatureRuntimeStage.APPLIED)
                    "checked_scheduled", "armed_waiting" -> {
                        if (phase == "finish" || token == "checked_scheduled") {
                            scheduleStatusProbe(environment, viewRef, PROBE_FIRST_DELAY_MS, remainingProbes = 2)
                        }
                    }
                    "error" -> environment.reportRuntimeEvidence(CAPABILITY, FeatureRuntimeStage.ERROR)
                }
            }
        }.onFailure {
            environment.reportRuntimeEvidence(CAPABILITY, FeatureRuntimeStage.ERROR)
            logOnce(environment, "evaluateJavascript", it)
        }
    }

    private fun scheduleStatusProbe(
        environment: HookEnvironment,
        viewRef: WeakReference<WebView>,
        delayMs: Long,
        remainingProbes: Int
    ) {
        if (remainingProbes <= 0) return
        val hostView = viewRef.get() ?: return
        if (!hostView.isAttachedToWindow) return
        hostView.postDelayed({
            val active = viewRef.get() ?: return@postDelayed
            if (!active.isAttachedToWindow) return@postDelayed
            runCatching {
                active.evaluateJavascript(CommentReportUnblockPolicy.STATUS_PROBE_SCRIPT) { raw ->
                    when (raw?.trim()?.trim('"')) {
                        "applied" -> environment.reportRuntimeEvidence(CAPABILITY, FeatureRuntimeStage.APPLIED)
                        "waiting" -> if (remainingProbes > 1) {
                            scheduleStatusProbe(environment, viewRef, PROBE_SECOND_DELAY_MS, remainingProbes - 1)
                        }
                        "error" -> environment.reportRuntimeEvidence(CAPABILITY, FeatureRuntimeStage.ERROR)
                    }
                }
            }.onFailure {
                logOnce(environment, "statusProbe", it)
            }
        }, delayMs)
    }

    private fun logOnce(environment: HookEnvironment, stage: String, failure: Throwable) {
        if (loggedError.compareAndSet(false, true)) {
            environment.logError(ID, "[BIL] Comment report unblock failed ($stage): ${failure.javaClass.simpleName}")
        }
    }

    companion object {
        const val ID = "comment_report_unblock"
        const val CAPABILITY = "comments_report_default_unblock_enabled"
        private const val CHANNEL_STATUS = "comment_report_unblock_status"
        internal val ALLOWED_PROCESSES = setOf("tv.danmaku.bili", "tv.danmaku.bili:web")
        private const val MAX_CLIENT_CLASSES = 64
        private const val PROBE_FIRST_DELAY_MS = 400L
        private const val PROBE_SECOND_DELAY_MS = 1200L
    }
}
