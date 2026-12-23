// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.CommentDislikeAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.KmpGrpcWireAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.wire.CommentDislikeFoldWireFilter
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps disliked comments visible without auto-folding while preserving the dislike request,
 * visual disliked state, and cancel-dislike capability across all comment families:
 *
 * 1. Comment3 immediate HTTP response (`DislikeResponse.getFolded()`): suppresses only `true` -> `null`
 *    so `InteractionReducer$handleDislike$1` still emits highlight actions while skipping fold events.
 * 2. KMP/Compose immediate HTTP helper (`requestReplyDislike`): sets the host's own suppress-fold
 *    boolean parameter to `true` (keeping POST `/x/v2/reply/hate` body intact).
 * 3. Reload/re-enter (`MainListReply` / `DetailListReply` / `DialogListReply` / `FoldListResp` /
 *    `ReplyInfoReply`): clears `ReplyControl.is_folded_reply` strictly when `action == 2` on both
 *    Java (`ReplyControl.getIsFoldedReply()`) and KMP wire/Kotlin Moss channels.
 */
internal class CommentDislikeFoldFeatureInstaller(
    private val enabled: Boolean,
    private val kmpDislikeHttpProvider: () -> VersionAdapter.HookPoint? = { null },
    private val kmpGrpcWireEngineProvider: () -> VersionAdapter.HookPoint? = { null }
) : FeatureInstaller {
    override val id: String = ID
    override val capabilityIds: List<String> = listOf(CAPABILITY)

    @Volatile
    var requiresAdaptationRetry: Boolean = false
        private set

    private var initialRun = false
    private var retryConsumed = false
    private var comment3Installed = false
    private var javaReloadInstalled = false
    private var kmpHttpInstalled = false
    private val kmpWireActiveByRpc = ConcurrentHashMap<String, AtomicBoolean>()
    private val kmpFallbackInstalled = HashSet<String>()
    private var kmpWireAllInstalled = false

    @Synchronized
    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!enabled) {
            requiresAdaptationRetry = false
            environment.reportStatus(CHANNEL_STATUS, "disabled")
            return FeatureInstallResult.Skipped("disabled")
        }
        if (environment.processName != TARGET_PACKAGE) {
            requiresAdaptationRetry = false
            return FeatureInstallResult.Skipped("non-main-process")
        }
        val loader = environment.classLoader ?: return FeatureInstallResult.Skipped("missing-class-loader")
        var expected = 0
        var installed = 0
        val missing = LinkedHashSet<String>()
        val loggedError = AtomicBoolean(false)

        // 1. Comment3 DislikeResponse.getFolded() (6/6 versions, @Keep)
        val dislikeRespClass = KavaMemberLookup.classOrNull(loader, DISLIKE_RESPONSE_CLASS)
        if (dislikeRespClass != null) {
            val getFolded = instanceMethod(dislikeRespClass, "getFolded")
                ?.takeIf { it.returnType == Boolean::class.javaObjectType }
            if (getFolded != null) {
                expected++
                if (comment3Installed || runCatching {
                        environment.registrar.exact(
                            "$ID.comment3.dislike_response",
                            dislikeRespClass,
                            getFolded.name
                        ) {
                            after {
                                if (hasThrowable) return@after
                                if (result == true) {
                                    environment.reportRuntimeEvidence(CAPABILITY, FeatureRuntimeStage.OBSERVED)
                                    result = null
                                    environment.reportRuntimeEvidence(CAPABILITY, FeatureRuntimeStage.APPLIED)
                                }
                            }
                        }
                        comment3Installed = true
                        true
                    }.getOrElse {
                        if (loggedError.compareAndSet(false, true)) {
                            environment.logError(ID, "[BIL] Comment3 DislikeResponse hook failed: ${it.javaClass.simpleName}")
                        }
                        false
                    }
                ) {
                    installed++
                } else {
                    missing += "comment3-dislike"
                }
            }
        }

        // 2. Java ReplyControl.getIsFoldedReply() gated on raw getAction() == 2L
        val replyInfoClass = KavaMemberLookup.classOrNull(loader, "$REPLY_PACKAGE.ReplyInfo")
        val replyControlClass = KavaMemberLookup.classOrNull(loader, "$REPLY_PACKAGE.ReplyControl")
        if (replyControlClass != null) {
            val getIsFolded = instanceMethod(replyControlClass, "getIsFoldedReply")
                ?.takeIf { it.returnType == Boolean::class.javaPrimitiveType }
            val getAction = instanceMethod(replyControlClass, "getAction")
                ?.takeIf { it.returnType == Long::class.javaPrimitiveType }
            if (getIsFolded != null && getAction != null) {
                expected++
                if (javaReloadInstalled || runCatching {
                        environment.registrar.exact(
                            "$ID.java.reply_control",
                            replyControlClass,
                            getIsFolded.name
                        ) {
                            after {
                                if (hasThrowable || KotlinMossChannel.isRaw() || result != true) return@after
                                val target = instance ?: return@after
                                val action = KotlinMossChannel.raw {
                                    runCatching { getAction.invoke(target) as? Long }.getOrNull()
                                }
                                if (action == CommentDislikeAdapter.ACTION_DISLIKED) {
                                    environment.reportRuntimeEvidence(CAPABILITY, FeatureRuntimeStage.OBSERVED)
                                    result = false
                                    environment.reportRuntimeEvidence(CAPABILITY, FeatureRuntimeStage.APPLIED)
                                }
                            }
                        }
                        javaReloadInstalled = true
                        true
                    }.getOrElse {
                        if (loggedError.compareAndSet(false, true)) {
                            environment.logError(ID, "[BIL] ReplyControl reload hook failed: ${it.javaClass.simpleName}")
                        }
                        false
                    }
                ) {
                    installed++
                } else {
                    missing += "java-reload"
                }
            }
        }

        // 3. KMP requestReplyDislike HTTP helper (sets host suppress-fold flag without touching POST body)
        val kmpApplicable = CommentDislikeAdapter.applicable(loader)
        if (kmpApplicable) {
            expected++
            val resolved = CommentDislikeAdapter.resolve(loader, kmpDislikeHttpProvider())
            if (kmpHttpInstalled || (resolved != null && runCatching {
                    val m = resolved.method
                    val boolIdx = resolved.boolParamIndex
                    environment.registrar.exact(
                        "$ID.kmp.dislike_http",
                        m.declaringClass,
                        m.name,
                        *m.parameterTypes
                    ) {
                        before {
                            val argArr = args
                            if (boolIdx < argArr.size && argArr[boolIdx] != true) {
                                environment.reportRuntimeEvidence(CAPABILITY, FeatureRuntimeStage.OBSERVED)
                                argArr[boolIdx] = true
                                environment.reportRuntimeEvidence(CAPABILITY, FeatureRuntimeStage.APPLIED)
                            }
                        }
                    }
                    kmpHttpInstalled = true
                    true
                }.getOrElse {
                    if (loggedError.compareAndSet(false, true)) {
                        environment.logError(ID, "[BIL] KMP requestReplyDislike hook failed: ${it.javaClass.simpleName}")
                    }
                    false
                })
            ) {
                installed++
            } else {
                missing += "kmp-dislike-http"
            }
        }

        // 4. KMP reload RPCs (raw protobuf wire first, KotlinMossChannel fallback if wire unavailable)
        val kotlinMoss = KavaMemberLookup.classOrNull(loader, "$REPLY_PACKAGE.KReplyMoss")
        if (kotlinMoss != null && replyInfoClass != null && replyControlClass != null) {
            val wireSurface = KmpGrpcWireAdapter.resolve(loader, kmpGrpcWireEngineProvider())
            val kotlinBridge by lazy(LazyThreadSafetyMode.NONE) {
                KotlinMossChannel.prepare(environment, loader, LABEL, ID)
            }
            var wireSurfacesExpected = 0
            var wireSurfacesActive = 0
            for (surface in RELOAD_SURFACES) {
                val replyClass = KavaMemberLookup.classOrNull(loader, "$REPLY_PACKAGE.${surface.reply}") ?: continue
                if (KavaMemberLookup.classOrNull(loader, "$REPLY_PACKAGE.K${surface.reply}") == null) continue
                expected++
                val wireActive = kmpWireActiveByRpc.getOrPut(surface.rpc) { AtomicBoolean(false) }
                val wireFilter = CommentDislikeFoldWireFilter.resolve(
                    replyClass = replyClass,
                    replyInfoClass = replyInfoClass,
                    replyControlClass = replyControlClass,
                    listFieldConsts = surface.listFieldConsts,
                    singleFieldConsts = surface.singleFieldConsts
                )
                wireSurfacesExpected++
                val fullMethod = KmpGrpcWireChannel.fullMethodName(JAVA_MOSS, surface.rpc)
                val wireBound = wireActive.get() || (wireFilter != null && fullMethod != null &&
                    KmpGrpcWireChannel.installRawBytes(
                        environment = environment,
                        surface = wireSurface,
                        rpcFullName = fullMethod,
                        what = LABEL,
                        logKey = ID,
                        wireActive = wireActive,
                        onRawReplyApplied = {
                            environment.reportRuntimeEvidence(CAPABILITY, FeatureRuntimeStage.APPLIED)
                        }
                    ) { bytes ->
                        wireFilter.rewrite(bytes).also {
                            if (it !== bytes) {
                                environment.reportRuntimeEvidence(CAPABILITY, FeatureRuntimeStage.OBSERVED)
                            }
                        }
                    })
                if (wireBound) wireSurfacesActive++

                var fallbackBound = surface.rpc in kmpFallbackInstalled
                if (!wireBound && !fallbackBound) {
                    val javaUnfolder = JavaReplyUnfolder.resolve(replyInfoClass, replyControlClass)
                    val bridge = if (javaUnfolder != null) kotlinBridge else null
                    if (bridge != null && javaUnfolder != null) {
                        val rewriter = ProtobufReplyTreeRewriter(
                            replyInfoClass = replyInfoClass,
                            removableSingles = emptySet(),
                            mapReply = javaUnfolder::unfoldIfDisliked
                        ) { emptySet() }
                        fallbackBound = KotlinMossChannel.install(
                            environment = environment,
                            loader = loader,
                            members = bridge,
                            javaMossClassName = JAVA_MOSS,
                            rpc = surface.rpc,
                            javaReplyClass = replyClass,
                            hookId = "$ID.${surface.rpc}.kotlin",
                            what = LABEL,
                            logKey = ID,
                            supersededBy = wireActive,
                            confirmedTransform = { original ->
                                val rewritten = runCatching { rewriter.rewrite(original).message }.getOrElse {
                                    environment.reportRuntimeEvidence(CAPABILITY, FeatureRuntimeStage.ERROR)
                                    original
                                }
                                KotlinMossResponseHandlerProxy.ConfirmedReply(rewritten) {
                                    if (rewritten !== original) {
                                        environment.reportRuntimeEvidence(CAPABILITY, FeatureRuntimeStage.OBSERVED)
                                        environment.reportRuntimeEvidence(CAPABILITY, FeatureRuntimeStage.APPLIED)
                                    }
                                }
                            }
                        ) { it }
                        if (fallbackBound) kmpFallbackInstalled += surface.rpc
                    }
                }
                if (wireBound || fallbackBound) installed++ else missing += "kmp-${surface.rpc}"
            }
            kmpWireAllInstalled = wireSurfacesExpected > 0 && wireSurfacesActive == wireSurfacesExpected
        }

        if (initialRun) {
            retryConsumed = true
            requiresAdaptationRetry = false
        } else {
            initialRun = true
            val needKmpHttpRetry = kmpApplicable && !kmpHttpInstalled
            val needKmpWireRetry = kotlinMoss != null && !kmpWireAllInstalled && KmpGrpcWireAdapter.applicable(loader)
            requiresAdaptationRetry = !retryConsumed && (needKmpHttpRetry || needKmpWireRetry)
        }

        val result = when {
            expected == 0 -> FeatureInstallResult.Skipped("no-comment-dislike-target")
            installed == 0 -> FeatureInstallResult.Skipped("registration-failed")
            else -> FeatureInstallResult.Installed(installed, complete = installed == expected && missing.isEmpty())
        }
        val status = when {
            result is FeatureInstallResult.Skipped -> result.reason
            missing.isEmpty() && installed == expected -> "success"
            else -> "partial:$installed/$expected" +
                missing.takeIf { it.isNotEmpty() }?.joinToString(prefix = ";missing=", separator = ",").orEmpty()
        }
        environment.reportStatus(CHANNEL_STATUS, status)
        environment.reportCapability(CAPABILITY, result)
        return result
    }

    internal class JavaReplyUnfolder private constructor(
        private val replyDefault: Any?,
        private val controlDefault: Any?,
        private val hasControl: Method,
        private val getControl: Method,
        private val getAction: Method,
        private val getIsFolded: Method,
        private val replyPlan: ProtobufBuilderPlan,
        private val setControl: Method,
        private val controlPlan: ProtobufBuilderPlan,
        private val setIsFolded: Method
    ) {
        fun unfoldIfDisliked(reply: Any): Any {
            if (replyDefault != null && reply === replyDefault) return reply
            val has = KotlinMossChannel.raw { hasControl.invoke(reply) as? Boolean } == true
            if (!has) return reply
            val control = KotlinMossChannel.raw { getControl.invoke(reply) } ?: return reply
            if (controlDefault != null && control === controlDefault) return reply
            val folded = KotlinMossChannel.raw { getIsFolded.invoke(control) as? Boolean } == true
            if (!folded) return reply
            val action = KotlinMossChannel.raw { getAction.invoke(control) as? Long }
            if (action != CommentDislikeAdapter.ACTION_DISLIKED) return reply
            val updatedControl = controlPlan.edit(control) { builder -> setIsFolded.invoke(builder, false) }
            return replyPlan.edit(reply) { builder -> setControl.invoke(builder, updatedControl) }
        }

        companion object {
            fun resolve(replyInfoClass: Class<*>, replyControlClass: Class<*>): JavaReplyUnfolder? = runCatching {
                val hasControl = instanceMethod(replyInfoClass, "hasReplyControl")
                    ?.takeIf { it.returnType == Boolean::class.javaPrimitiveType } ?: return@runCatching null
                val getControl = instanceMethod(replyInfoClass, "getReplyControl")
                    ?.takeIf { it.returnType == replyControlClass } ?: return@runCatching null
                val getAction = instanceMethod(replyControlClass, "getAction")
                    ?.takeIf { it.returnType == Long::class.javaPrimitiveType } ?: return@runCatching null
                val getIsFolded = instanceMethod(replyControlClass, "getIsFoldedReply")
                    ?.takeIf { it.returnType == Boolean::class.javaPrimitiveType } ?: return@runCatching null
                val replyPlan = ProtobufBuilderPlan.resolve(replyInfoClass) ?: return@runCatching null
                val setControl = replyPlan.method("setReplyControl", replyControlClass) ?: return@runCatching null
                val controlPlan = ProtobufBuilderPlan.resolve(replyControlClass) ?: return@runCatching null
                val boolType = Boolean::class.javaPrimitiveType ?: return@runCatching null
                val setIsFolded = controlPlan.method("setIsFoldedReply", boolType)
                    ?: return@runCatching null
                val replyDefault = defaultInstance(replyInfoClass)
                val controlDefault = defaultInstance(replyControlClass)
                JavaReplyUnfolder(
                    replyDefault, controlDefault, hasControl, getControl, getAction, getIsFolded,
                    replyPlan, setControl, controlPlan, setIsFolded
                )
            }.getOrNull()

            private fun defaultInstance(type: Class<*>): Any? =
                KavaMemberLookup.publicMethodOrNull(type, "getDefaultInstance")
                    ?.takeIf { it.parameterCount == 0 && Modifier.isStatic(it.modifiers) }
                    ?.let { runCatching { it.invoke(null) }.getOrNull() }
        }
    }

    private data class ReloadSurface(
        val rpc: String,
        val reply: String,
        val listFieldConsts: List<String>,
        val singleFieldConsts: List<String>
    )

    companion object {
        const val ID = "comment_dislike_fold"
        const val CAPABILITY = "comments_dislike_auto_fold_disabled"
        private const val CHANNEL_STATUS = "comment_dislike_fold_status"
        private const val LABEL = "点踩不自动折叠评论"
        private const val TARGET_PACKAGE = "tv.danmaku.bili"
        private const val DISLIKE_RESPONSE_CLASS = "com.bilibili.app.comment3.data.api.DislikeResponse"
        private const val REPLY_PACKAGE = "com.bapis.bilibili.main.community.reply.v1"
        private const val JAVA_MOSS = "$REPLY_PACKAGE.ReplyMoss"

        private val RELOAD_SURFACES = listOf(
            ReloadSurface(
                rpc = "mainList",
                reply = "MainListReply",
                listFieldConsts = listOf("REPLIES_FIELD_NUMBER", "TOP_REPLIES_FIELD_NUMBER"),
                singleFieldConsts = listOf("UP_TOP_FIELD_NUMBER", "ADMIN_TOP_FIELD_NUMBER", "VOTE_TOP_FIELD_NUMBER")
            ),
            ReloadSurface(
                rpc = "detailList",
                reply = "DetailListReply",
                listFieldConsts = listOf("REPLIES_FIELD_NUMBER"),
                singleFieldConsts = listOf("ROOT_FIELD_NUMBER")
            ),
            ReloadSurface(
                rpc = "dialogList",
                reply = "DialogListReply",
                listFieldConsts = listOf("REPLIES_FIELD_NUMBER"),
                singleFieldConsts = emptyList()
            ),
            ReloadSurface(
                rpc = "foldList",
                reply = "FoldListResp",
                listFieldConsts = listOf("REPLIES_FIELD_NUMBER"),
                singleFieldConsts = emptyList()
            ),
            ReloadSurface(
                rpc = "replyInfo",
                reply = "ReplyInfoReply",
                listFieldConsts = emptyList(),
                singleFieldConsts = listOf("REPLY_FIELD_NUMBER")
            )
        )

        private fun instanceMethod(type: Class<*>, name: String, vararg params: Class<*>): Method? =
            KavaMemberLookup.inheritedMethodOrNull(type, name, *params)?.takeIf { !Modifier.isStatic(it.modifiers) }
    }
}
