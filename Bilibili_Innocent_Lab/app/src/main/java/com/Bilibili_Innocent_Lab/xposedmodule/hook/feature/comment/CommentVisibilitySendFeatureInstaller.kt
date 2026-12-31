// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment

import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.KmpGrpcWireAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.AdaptRetryableInstaller
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstallCoordinator
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureInstallResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeatureRuntimeStage
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.MossRpcChannel
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.reportRuntimeEvidence
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import org.json.JSONObject
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 全版本家族化发评回执只读观察器（跨 8.84 → 9.25+ 全覆盖，严禁单版本硬编码）：
 * - 通道家族 1：HTTP `POST /x/v2/reply/add`（`okhttp3.OkHttpClient.interceptors()` 被动只读拦截，
 *   使用非破坏性 `Response.peekBody`，绝不改写请求/响应或消费原始流）；
 * - 通道家族 2 & 3：Java `ReplyMoss.addReply` / `executeAddReply` 与 KMP `KReplyMoss.addReply`
 *   （经共享 `MossRpcChannel.mountAll` 统一挂载，带 `wireActive` 防双通道重复回调）。
 *
 * 性能与隐私边界：
 * - 插件未安装/未启用时热路径首行即返回，零开销；
 * - 仅提取数值讨论身份（`type`/`oid`/`root`/`parent`/`dialog`/`rpid`）、返回码与显式 `invisible`/`blocked`
 *   布尔标志，绝不读取或保留评论正文、作者信息、Cookie 或令牌。
 */
internal class CommentVisibilitySendFeatureInstaller(
    kmpGrpcWireEngine: VersionAdapter.HookPoint? = null,
    private val onReceipt: (CommentSendReceiptEvent) -> Unit = CommentVisibilityAutoProbeCoordinator::onSendObserved
) : AdaptRetryableInstaller {

    override val id: String = ID

    private val kmpWireRef = AtomicReference(kmpGrpcWireEngine)
    private val mossWireActive = AtomicBoolean(false)
    private val httpInstalled = AtomicBoolean(false)
    private val mossJavaInstalled = AtomicBoolean(false)
    private val mossKotlinInstalled = AtomicBoolean(false)
    private val adaptedRetryConsumed = AtomicBoolean(false)

    @Volatile
    private var retryNeeded: Boolean = false

    override val isAdaptationRetryPending: Boolean
        get() = retryNeeded

    override fun prepareAdaptedRetry(adapted: VersionAdapter.AdaptResult?): Boolean {
        if (!retryNeeded) return false
        adapted?.kmpGrpcWireEngine?.let(kmpWireRef::set)
        adaptedRetryConsumed.set(true)
        if (kmpWireRef.get() == null) {
            retryNeeded = false
        }
        return retryNeeded
    }

    override fun retryAdapted(
        environment: HookEnvironment,
        coordinator: FeatureInstallCoordinator
    ) {
        if (!retryNeeded) return
        val loader = environment.classLoader ?: return
        val members = resolveMossMembers(loader) ?: run {
            retryNeeded = false
            return
        }
        val wireSurface = MossRpcChannel.resolveWireSurface(loader, kmpWireRef.get()) ?: run {
            retryNeeded = false
            return
        }
        val kmp = MossRpcChannel.mountKmpWireOrKotlin(
            environment = environment,
            loader = loader,
            javaMossClassName = REPLY_MOSS_CLASS,
            rpc = RPC_ADD_REPLY,
            javaReplyClass = members.respClass,
            javaRequestClass = members.reqClass,
            what = "评论可见性发评回执",
            logKey = LOG_KEY,
            kotlinHookId = "comment.visibility.send.kmoss",
            wireSurface = wireSurface,
            deferWireIfUnavailable = false,
            wireActive = mossWireActive,
            prepareKotlinIfMissing = false,
            allowKotlinFallback = false,
            shareUnchangedReply = true,
            transformWithRequest = { req, resp ->
                observeMossReceipt(environment, members, req, resp, "kmp_wire")
                resp
            },
            onErrorWithRequest = { req, err ->
                observeMossError(environment, members, req, err, "kmp_wire")
            }
        ) { resp ->
            observeMossReceipt(environment, members, null, resp, "kmp_wire")
            resp
        }
        if (kmp.kmpWireInstalled) {
            retryNeeded = false
        }
    }

    @Synchronized
    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (environment.processName != TARGET_PACKAGE) {
            retryNeeded = false
            return FeatureInstallResult.Skipped("non-main-process")
        }
        val loader = environment.classLoader ?: return FeatureInstallResult.Skipped("missing-class-loader")
        var hooks = 0

        if (!httpInstalled.get() && installHttpObserver(environment, loader)) {
            httpInstalled.set(true)
            hooks++
        }

        val mossMembers = resolveMossMembers(loader)
        if (mossMembers != null) {
            val wireSurface = MossRpcChannel.resolveWireSurface(loader, kmpWireRef.get())
            val mounted = MossRpcChannel.mountAll(
                environment = environment,
                loader = loader,
                hookIdPrefix = "comment.visibility.send",
                javaMossClassName = REPLY_MOSS_CLASS,
                rpc = RPC_ADD_REPLY,
                javaReplyClass = mossMembers.respClass,
                javaRequestClass = mossMembers.reqClass,
                syncMethod = SYNC_ADD_REPLY,
                what = "评论可见性发评回执",
                logKey = LOG_KEY,
                wireSurface = wireSurface,
                deferWireIfUnavailable = true,
                wireActive = mossWireActive,
                prepareKotlinIfMissing = true,
                allowKotlinFallback = true,
                shareUnchangedReply = true,
                transformWithRequest = { req, resp ->
                    observeMossReceipt(environment, mossMembers, req, resp, "moss_kmp")
                    resp
                },
                onErrorWithRequest = { req, err ->
                    observeMossError(environment, mossMembers, req, err, "moss_error")
                }
            ) { req, resp ->
                observeMossReceipt(environment, mossMembers, req, resp, "moss_java")
                resp
            }
            if (mounted.javaRouteCount > 0) mossJavaInstalled.set(true)
            if (mounted.kotlinChannelInstalled) mossKotlinInstalled.set(true)
            hooks += mounted.totalInstalledCount
            retryNeeded = !mossWireActive.get() &&
                !adaptedRetryConsumed.get() &&
                KmpGrpcWireAdapter.applicable(loader)
        } else {
            // 8.84 等早期版本不存在 AddReplyReq/AddReplyResp，发评完全经由 HTTP /x/v2/reply/add 通道。
            retryNeeded = false
        }

        return if (hooks > 0) {
            environment.reportStatus(CHANNEL_STATUS, "installed:$hooks")
            FeatureInstallResult.Installed(hooks, complete = httpInstalled.get())
        } else {
            environment.reportStatus(CHANNEL_STATUS, "missing")
            FeatureInstallResult.Skipped("missing-send-channels")
        }
    }

    private fun installHttpObserver(environment: HookEnvironment, loader: ClassLoader): Boolean {
        val client = Lookup.classOrNull(loader, "okhttp3.OkHttpClient") ?: return false
        val interceptor = Lookup.classOrNull(loader, "okhttp3.Interceptor") ?: return false
        val chainType = Lookup.classOrNull(loader, "okhttp3.Interceptor\$Chain") ?: return false
        val requestType = Lookup.classOrNull(loader, "okhttp3.Request") ?: return false
        val responseType = Lookup.classOrNull(loader, "okhttp3.Response") ?: return false
        val responseBodyType = Lookup.classOrNull(loader, "okhttp3.ResponseBody") ?: return false
        val interceptorsGetter = Lookup.methodOrNull(client, "interceptors")
            ?: Lookup.methodOrNull(client, "getInterceptors")
            ?: return false
        val chainRequest = Lookup.methodOrNull(chainType, "request") ?: return false
        val chainProceed = Lookup.methodOrNull(chainType, "proceed", requestType) ?: return false
        val reqMethod = Lookup.methodOrNull(requestType, "method") ?: return false
        val reqUrl = Lookup.methodOrNull(requestType, "url") ?: return false
        val reqBody = Lookup.methodOrNull(requestType, "body") ?: return false
        val httpUrlType = reqUrl.returnType
        val urlEncodedPath = Lookup.methodOrNull(httpUrlType, "encodedPath") ?: return false
        val urlQueryParam = Lookup.methodOrNull(httpUrlType, "queryParameter", String::class.java)
        val respCode = Lookup.methodOrNull(responseType, "code") ?: return false
        val respPeekBody = Lookup.methodOrNull(responseType, "peekBody", Long::class.javaPrimitiveType!!) ?: return false
        val bodyString = Lookup.methodOrNull(responseBodyType, "string") ?: return false

        val formType = Lookup.classOrNull(loader, "okhttp3.FormBody")
        val formSize = formType?.let { Lookup.methodOrNull(it, "size") }
        val formName = formType?.let { Lookup.methodOrNull(it, "name", Int::class.javaPrimitiveType!!) }
        val formValue = formType?.let { Lookup.methodOrNull(it, "value", Int::class.javaPrimitiveType!!) }

        val proxy = Proxy.newProxyInstance(loader, arrayOf(interceptor)) { self, method, args ->
            when (method.name) {
                "toString" -> "BIL comment visibility HTTP send observer"
                "hashCode" -> System.identityHashCode(self)
                "equals" -> self === args?.getOrNull(0)
                "intercept" -> {
                    val chain = requireNotNull(args?.getOrNull(0))
                    val original = requireNotNull(chainRequest.invoke(chain))
                    val provider = CommentVisibilityProviderBridge.activeProvider()
                    val deferBootstrap = provider == null && CommentVisibilityProviderBridge.isBootstrapUnavailable()
                    if ((provider == null && !deferBootstrap) ||
                        (provider != null && !provider.isAutoCheckOnSendEnabled())
                    ) {
                        return@newProxyInstance proceedSafely(chainProceed, chain, original)
                    }
                    val isReplyAddPost = try {
                        val httpMethod = reqMethod.invoke(original) as? String
                        if (!httpMethod.equals("POST", ignoreCase = true)) {
                            false
                        } else {
                            val url = reqUrl.invoke(original)
                            val path = url?.let { urlEncodedPath.invoke(it) as? String }.orEmpty()
                            path.endsWith(HTTP_REPLY_ADD_PATH)
                        }
                    } catch (_: Throwable) {
                        false
                    }
                    if (!isReplyAddPost) {
                        return@newProxyInstance proceedSafely(chainProceed, chain, original)
                    }
                    if (deferBootstrap) {
                        CommentVisibilityProviderBridge.requestDeferredReprobe()
                    }

                    val reqMeta = try {
                        extractHttpRequestMeta(
                            request = original,
                            reqUrl = reqUrl,
                            reqBody = reqBody,
                            urlQueryParam = urlQueryParam,
                            formType = formType,
                            formSize = formSize,
                            formName = formName,
                            formValue = formValue
                        )
                    } catch (_: Throwable) {
                        HttpSendRequestMeta()
                    }

                    val response = proceedSafely(chainProceed, chain, original)
                    try {
                        val httpStatus = (respCode.invoke(response) as? Int) ?: 0
                        if (httpStatus in 200..299) {
                            val peeked = respPeekBody.invoke(response, MAX_PEEK_BYTES)
                            val rawJson = peeked?.let { bodyString.invoke(it) as? String }
                            if (!rawJson.isNullOrBlank()) {
                                parseHttpReplyAddReceipt(
                                    rawJson = rawJson,
                                    fallbackType = reqMeta.type,
                                    fallbackOid = reqMeta.oid,
                                    fallbackRoot = reqMeta.root,
                                    fallbackParent = reqMeta.parent
                                )?.let { event ->
                                    environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
                                    onReceipt(event)
                                }
                            }
                        }
                    } catch (_: Throwable) {
                        // 只读观察器绝不干扰宿主正常发评响应。
                    }
                    response
                }
                else -> null
            }
        }

        return try {
            environment.registrar.exact("comment.visibility.http.interceptors", client, interceptorsGetter.name) {
                after {
                    if (!hasThrowable) {
                        val existing = result as? List<*> ?: return@after
                        if (existing.any { it === proxy }) return@after
                        result = existing + proxy
                    }
                }
            }
            true
        } catch (throwable: Throwable) {
            environment.logError(LOG_KEY, "[BIL] 评论可见性 HTTP 发评观察器注册失败: ${throwable.javaClass.simpleName}")
            false
        }
    }

    private fun proceedSafely(proceed: Method, chain: Any, request: Any): Any = try {
        requireNotNull(proceed.invoke(chain, request))
    } catch (e: InvocationTargetException) {
        throw e.targetException
    }

    private data class HttpSendRequestMeta(
        val type: Long = -1L,
        val oid: Long = 0L,
        val root: Long = 0L,
        val parent: Long = 0L
    )

    private fun extractHttpRequestMeta(
        request: Any,
        reqUrl: Method,
        reqBody: Method,
        urlQueryParam: Method?,
        formType: Class<*>?,
        formSize: Method?,
        formName: Method?,
        formValue: Method?
    ): HttpSendRequestMeta {
        var type = -1L
        var oid = 0L
        var root = 0L
        var parent = 0L

        val body = reqBody.invoke(request)
        if (body != null && formType != null && formType.isInstance(body) &&
            formSize != null && formName != null && formValue != null
        ) {
            val count = (formSize.invoke(body) as? Int ?: 0).coerceAtMost(MAX_FORM_FIELDS)
            for (i in 0 until count) {
                val key = formName.invoke(body, i) as? String ?: continue
                when (key) {
                    "type" -> (formValue.invoke(body, i) as? String)?.toLongOrNull()?.let { type = it }
                    "oid" -> (formValue.invoke(body, i) as? String)?.toLongOrNull()?.let { oid = it }
                    "root" -> (formValue.invoke(body, i) as? String)?.toLongOrNull()?.let { root = it }
                    "parent" -> (formValue.invoke(body, i) as? String)?.toLongOrNull()?.let { parent = it }
                }
            }
        }
        val url = reqUrl.invoke(request)
        if (url != null && urlQueryParam != null) {
            if (type <= 0L) (urlQueryParam.invoke(url, "type") as? String)?.toLongOrNull()?.let { type = it }
            if (oid <= 0L) (urlQueryParam.invoke(url, "oid") as? String)?.toLongOrNull()?.let { oid = it }
            if (root <= 0L) (urlQueryParam.invoke(url, "root") as? String)?.toLongOrNull()?.let { root = it }
            if (parent <= 0L) (urlQueryParam.invoke(url, "parent") as? String)?.toLongOrNull()?.let { parent = it }
        }
        return HttpSendRequestMeta(type = type, oid = oid, root = root, parent = parent)
    }

    private data class MossAddReplyMembers(
        val reqClass: Class<*>,
        val respClass: Class<*>,
        val reqOid: Method?,
        val reqType: Method?,
        val reqRoot: Method?,
        val reqParent: Method?,
        val respReply: Method,
        val replyId: Method,
        val replyOid: Method?,
        val replyType: Method?,
        val replyRoot: Method?,
        val replyParent: Method?,
        val replyDialog: Method?,
        val replyControl: Method?,
        val controlInvisible: Method?,
        val controlBlocked: Method?
    )

    private fun resolveMossMembers(loader: ClassLoader): MossAddReplyMembers? {
        val reqClass = Lookup.classOrNull(loader, ADD_REPLY_REQ_CLASS) ?: return null
        val respClass = Lookup.classOrNull(loader, ADD_REPLY_RESP_CLASS) ?: return null
        val respReply = Lookup.methodOrNull(respClass, "getReply") ?: return null
        val replyClass = respReply.returnType
        val replyId = Lookup.methodOrNull(replyClass, "getId") ?: return null
        val replyControl = Lookup.methodOrNull(replyClass, "getReplyControl")
        val controlClass = replyControl?.returnType
        return MossAddReplyMembers(
            reqClass = reqClass,
            respClass = respClass,
            reqOid = Lookup.methodOrNull(reqClass, "getOid"),
            reqType = Lookup.methodOrNull(reqClass, "getType"),
            reqRoot = Lookup.methodOrNull(reqClass, "getRoot"),
            reqParent = Lookup.methodOrNull(reqClass, "getParent"),
            respReply = respReply,
            replyId = replyId,
            replyOid = Lookup.methodOrNull(replyClass, "getOid"),
            replyType = Lookup.methodOrNull(replyClass, "getType"),
            replyRoot = Lookup.methodOrNull(replyClass, "getRoot"),
            replyParent = Lookup.methodOrNull(replyClass, "getParent"),
            replyDialog = Lookup.methodOrNull(replyClass, "getDialog"),
            replyControl = replyControl,
            controlInvisible = controlClass?.let { Lookup.methodOrNull(it, "getInvisible") },
            controlBlocked = controlClass?.let { Lookup.methodOrNull(it, "getBlocked") }
        )
    }

    private fun observeMossReceipt(
        environment: HookEnvironment,
        members: MossAddReplyMembers,
        request: Any?,
        response: Any,
        channel: String
    ) {
        val provider = CommentVisibilityProviderBridge.activeProvider()
        if (provider == null) {
            if (!CommentVisibilityProviderBridge.isBootstrapUnavailable()) return
            CommentVisibilityProviderBridge.requestDeferredReprobe()
        } else if (!provider.isAutoCheckOnSendEnabled()) {
            return
        }
        try {
            val reply = members.respReply.invoke(response) ?: return
            val targetRpid = (members.replyId.invoke(reply) as? Number)?.toLong() ?: return
            if (targetRpid <= 0L) return

            val reqOid = request?.let { (members.reqOid?.invoke(it) as? Number)?.toLong() } ?: 0L
            val reqType = request?.let { (members.reqType?.invoke(it) as? Number)?.toLong() } ?: -1L
            val reqRoot = request?.let { (members.reqRoot?.invoke(it) as? Number)?.toLong() } ?: 0L
            val reqParent = request?.let { (members.reqParent?.invoke(it) as? Number)?.toLong() } ?: 0L

            val oid = ((members.replyOid?.invoke(reply) as? Number)?.toLong() ?: 0L).takeIf { it > 0L } ?: reqOid
            val type = ((members.replyType?.invoke(reply) as? Number)?.toLong() ?: 0L).takeIf { it > 0L } ?: reqType
            val rawRoot = ((members.replyRoot?.invoke(reply) as? Number)?.toLong() ?: 0L).takeIf { it > 0L } ?: reqRoot
            val rootRpid = if (rawRoot > 0L) rawRoot else targetRpid
            val parentRpid = ((members.replyParent?.invoke(reply) as? Number)?.toLong() ?: 0L).takeIf { it > 0L } ?: reqParent
            val dialogId = (members.replyDialog?.invoke(reply) as? Number)?.toLong() ?: 0L

            val control = members.replyControl?.invoke(reply)
            val invisible = control?.let { (members.controlInvisible?.invoke(it) as? Boolean) == true } == true ||
                control?.let { (members.controlBlocked?.invoke(it) as? Boolean) == true } == true

            if (oid <= 0L || type <= 0L) return
            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
            onReceipt(
                CommentSendReceiptEvent(
                    replyType = type,
                    oid = oid,
                    rootRpid = rootRpid,
                    targetRpid = targetRpid,
                    parentRpid = parentRpid,
                    dialogId = dialogId,
                    platformCode = 0,
                    accepted = true,
                    platformMarkedInvisible = if (invisible) true else null,
                    channel = channel
                )
            )
        } catch (_: Throwable) {
            // 只读观察器绝不抛出到宿主 Moss 响应链。
        }
    }

    private fun observeMossError(
        environment: HookEnvironment,
        members: MossAddReplyMembers,
        request: Any?,
        throwable: Throwable,
        channel: String
    ) {
        val provider = CommentVisibilityProviderBridge.activeProvider()
        if (provider == null) {
            if (!CommentVisibilityProviderBridge.isBootstrapUnavailable()) return
            CommentVisibilityProviderBridge.requestDeferredReprobe()
        } else if (!provider.isAutoCheckOnSendEnabled()) {
            return
        }
        if (request == null) return
        try {
            val code = extractBusinessErrorCode(throwable) ?: return
            val oid = (members.reqOid?.invoke(request) as? Number)?.toLong() ?: 0L
            val type = (members.reqType?.invoke(request) as? Number)?.toLong() ?: 0L
            if (oid <= 0L || type <= 0L) return
            val root = (members.reqRoot?.invoke(request) as? Number)?.toLong() ?: 0L
            val parent = (members.reqParent?.invoke(request) as? Number)?.toLong() ?: 0L
            environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
            onReceipt(
                CommentSendReceiptEvent(
                    replyType = type,
                    oid = oid,
                    rootRpid = root,
                    targetRpid = 0L,
                    parentRpid = parent,
                    dialogId = 0L,
                    platformCode = code,
                    accepted = false,
                    platformMarkedInvisible = null,
                    channel = channel
                )
            )
        } catch (_: Throwable) {
            // 只读观察器绝不抛出到宿主 Moss 异常链。
        }
    }

    companion object {
        const val ID = "comment_visibility_send"
        private const val TARGET_PACKAGE = "tv.danmaku.bili"
        private const val CHANNEL_STATUS = "comment_visibility_send"
        private const val LOG_KEY = "comment_visibility_send"
        private const val HTTP_REPLY_ADD_PATH = "/x/v2/reply/add"
        private const val MAX_PEEK_BYTES = 64L * 1024L
        private const val MAX_FORM_FIELDS = 64
        private const val REPLY_V1_PACKAGE = "com.bapis.bilibili.main.community.reply.v1"
        private const val REPLY_MOSS_CLASS = "$REPLY_V1_PACKAGE.ReplyMoss"
        private const val ADD_REPLY_REQ_CLASS = "$REPLY_V1_PACKAGE.AddReplyReq"
        private const val ADD_REPLY_RESP_CLASS = "$REPLY_V1_PACKAGE.AddReplyResp"
        private const val RPC_ADD_REPLY = "addReply"
        private const val SYNC_ADD_REPLY = "executeAddReply"

        /**
         * Parses metadata-only fields from Bilibili's `POST /x/v2/reply/add` JSON response without
         * touching comment message text, author info, or credentials.
         */
        internal fun parseHttpReplyAddReceipt(
            rawJson: String,
            fallbackType: Long,
            fallbackOid: Long,
            fallbackRoot: Long = 0L,
            fallbackParent: Long = 0L
        ): CommentSendReceiptEvent? {
            if (rawJson.length > MAX_PEEK_BYTES.toInt()) return null
            if (rawJson.firstOrNull { !it.isWhitespace() } != '{') return null
            val rootObj = try {
                JSONObject(rawJson)
            } catch (_: Throwable) {
                return null
            }
            if (!rootObj.has("code")) return null
            val code = rootObj.optInt("code", Int.MIN_VALUE)
            if (code == Int.MIN_VALUE) return null

            val data = rootObj.optJSONObject("data")
            val reply = data?.optJSONObject("reply")
            val replyControl = reply?.optJSONObject("reply_control")

            val targetRpid = firstPositiveLong(
                data?.optLong("rpid", 0L),
                reply?.optLong("rpid", 0L),
                data?.optString("rpid_str")?.toLongOrNull(),
                reply?.optString("rpid_str")?.toLongOrNull()
            )
            val oid = firstPositiveLong(
                reply?.optLong("oid", 0L),
                data?.optLong("oid", 0L),
                fallbackOid
            )
            val type = firstPositiveLong(
                reply?.takeIf { it.has("type") }?.optLong("type", 0L),
                data?.takeIf { it.has("type") }?.optLong("type", 0L),
                fallbackType
            )
            val rawRoot = firstPositiveLong(
                data?.optLong("root", 0L),
                reply?.optLong("root", 0L),
                fallbackRoot
            )
            val parent = firstPositiveLong(
                data?.optLong("parent", 0L),
                reply?.optLong("parent", 0L),
                fallbackParent
            )
            val dialog = firstPositiveLong(
                data?.optLong("dialog", 0L),
                reply?.optLong("dialog", 0L)
            )
            val invisible = (reply?.optBoolean("invisible", false) == true) ||
                (replyControl?.optBoolean("invisible", false) == true) ||
                (replyControl?.optBoolean("blocked", false) == true)

            if (oid <= 0L || type <= 0L) return null
            val accepted = code == 0
            if (accepted && targetRpid <= 0L) return null
            val rootRpid = if (rawRoot > 0L) rawRoot else targetRpid

            return CommentSendReceiptEvent(
                replyType = type,
                oid = oid,
                rootRpid = rootRpid,
                targetRpid = targetRpid,
                parentRpid = parent,
                dialogId = dialog,
                platformCode = code,
                accepted = accepted,
                platformMarkedInvisible = if (invisible) true else null,
                channel = "http_reply_add"
            )
        }

        private fun firstPositiveLong(vararg candidates: Long?): Long {
            for (c in candidates) {
                if (c != null && c > 0L) return c
            }
            return 0L
        }

        private fun findBusinessCodeGetter(type: Class<*>): Method? {
            var current: Class<*>? = type
            var matchedFamily = false
            var getter: Method? = null
            var depth = 0
            while (current != null && current != Any::class.java && depth < 8) {
                val simple = current.simpleName
                if (simple == "BusinessException" ||
                    simple == "KBusinessException" ||
                    simple == "BiliApiException" ||
                    simple == "MossException" ||
                    simple == "KMossException" ||
                    simple.endsWith("BusinessException") ||
                    simple.endsWith("MossException")
                ) {
                    matchedFamily = true
                }
                if (getter == null) {
                    getter = Lookup.methodOrNull(current, "getCode")
                        ?.takeIf { it.parameterCount == 0 }
                }
                if (matchedFamily && getter != null) return getter
                current = current.superclass
                depth++
            }
            return if (matchedFamily) getter else null
        }

        internal fun extractBusinessErrorCode(throwable: Throwable): Int? {
            var current: Throwable? = throwable
            var depth = 0
            while (current != null && depth < 5) {
                val getter = findBusinessCodeGetter(current.javaClass)
                if (getter != null) {
                    val raw = runCatching { getter.invoke(current) }.getOrNull()
                    val code = (raw as? Number)?.toInt()
                    if (code != null && code != 0) return code
                }
                val next = current.cause
                if (next === current) break
                current = next
                depth++
            }
            return null
        }
    }
}
