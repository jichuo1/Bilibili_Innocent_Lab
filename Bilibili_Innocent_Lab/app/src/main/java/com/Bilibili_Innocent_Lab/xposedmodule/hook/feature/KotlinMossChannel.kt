// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import io.github.jichuo1.meguviz.hook.api.ParameterAccess
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

/**
 * KMP 字节入口尚未激活时，按 RPC 复用 Kotlin Moss 回调入口。这里通过 [KotlinMossReplyBridge]
 * 将 Kotlin 模型转换为等价的 Java protobuf，实际修改后再转换回宿主模型。
 *
 * Java getter 可用 [isRaw] 识别 [raw] 作用域，让协议改写能读到完整字段。无法安装、无法转换或
 * 变换失败时，继续使用宿主原请求或响应。
 */
internal object KotlinMossChannel {

    private val rawDepth = ThreadLocal<IntArray>()

    /** 在"原始读取"作用域里执行：本线程上的 getter 过滤一律放行。可重入。 */
    fun <T> raw(block: () -> T): T {
        val depth = rawDepth.get() ?: IntArray(1).also(rawDepth::set)
        depth[0]++
        try {
            return block()
        } finally {
            depth[0]--
        }
    }

    /** getter 过滤开头调用：处于 [raw] 作用域时不过滤。 */
    fun isRaw(): Boolean = (rawDepth.get()?.get(0) ?: 0) > 0

    /** 解析 kotlinx.serialization 成员并跑一次真实往返自检；不可用返回 null。 */
    fun prepare(environment: HookEnvironment, loader: ClassLoader, what: String, logKey: String): KotlinMossBridgeMembers? {
        val members = KotlinMossBridgeMembers.resolve(loader)
        if (members == null) {
            environment.logInfo("${logKey}_skip", "[BIL] $what 新通道未安装: kotlinx.serialization 成员缺失")
            return null
        }
        return members.takeIf { KotlinMossBridgeSelfTest.allows(environment, loader, it, what) }
    }

    /**
     * 在 Kotlin 孪生 moss 的 [rpc] 回调入口上装过滤。
     *
     * @param javaMossClassName Java moss 全名；Kotlin 版按 `K` + 简单名推出。
     * @param javaReplyClass 与 Kotlin 响应同一 proto 的 Java 响应类。
     * @param transformJava 在 Java 响应上做过滤；返回同一个对象表示没改动。
     */
    fun install(
        environment: HookEnvironment,
        loader: ClassLoader,
        members: KotlinMossBridgeMembers,
        javaMossClassName: String,
        rpc: String,
        javaReplyClass: Class<*>,
        hookId: String,
        what: String,
        logKey: String,
        /** 可选：请求也走同样的往返（例如在请求里声明宿主自己的开关）；返回同一对象表示不改。 */
        javaRequestClass: Class<*>? = null,
        transformRequest: ((Any) -> Any)? = null,
        /** 评论管线显式启用；其他 RPC 保持原代理与变换行为。 */
        shareUnchangedReply: Boolean = false,
        /** 适配器缓存的 DEX 定位结果；传入前后都复核 ABI，不在这里做 DEX 查询。 */
        resolvedEntry: Method? = null,
        /** 可选确认回执：只在改写往返验真且宿主成功收到最终新响应后执行。 */
        confirmedTransform: ((Any) -> KotlinMossResponseHandlerProxy.ConfirmedReply)? = null,
        /** 当延迟 wire 通道激活后置 true，立即跳过 KotlinMoss 回调避免双重处理。 */
        supersededBy: AtomicBoolean? = null,
        /** 可选：携带解码后的 Java 请求对象一并观测/变换响应。 */
        transformWithRequest: ((Any?, Any) -> Any)? = null,
        /** 可选：携带解码后的 Java 请求对象只读观察 `onError`。 */
        onErrorWithRequest: ((Any?, Throwable) -> Unit)? = null,
        transformJava: (Any) -> Any
    ): Boolean {
        fun skip(reason: String): Boolean {
            environment.logInfo("${logKey}_skip_$rpc", "[BIL] $what 新通道跳过 $rpc: $reason")
            return false
        }
        val kotlinName = KotlinMossBridgeMembers.kotlinMossClassName(javaMossClassName) ?: return skip("no-kotlin-name")
        if (resolvedEntry != null &&
            !KotlinMossBridgeMembers.isCallbackEntry(resolvedEntry) &&
            !KotlinMossBridgeMembers.isLegacyCallbackEntry(resolvedEntry)
        ) return skip("invalid-adapted-entry")
        val kotlinMoss = resolvedEntry?.declaringClass ?: KavaMemberLookup.classOrNull(loader, kotlinName)
            ?: return skip("no-kotlin-moss")
        val codec = KotlinMossBridgeMembers.JavaReplyCodec.resolve(javaReplyClass) ?: return skip("no-java-codec")
        val entry = resolvedEntry
            ?: KotlinMossBridgeMembers.callbackEntry(kotlinMoss, rpc)
            ?: KotlinMossBridgeMembers.legacyCallbackEntry(kotlinMoss, rpc)
            ?: return skip("no-callback-entry")
        val hasProtoBufParam = entry.parameterCount >= 5
        val fallbackProtoBuf = if (hasProtoBufParam) null else members.defaultProtoBuf()
            ?: return skip("no-default-protobuf")
        val handlerClass = entry.parameterTypes[3]
        val needsRequestBridge = transformRequest != null || transformWithRequest != null || onErrorWithRequest != null
        val requestCodec = if (javaRequestClass != null && needsRequestBridge) {
            val resolved = KotlinMossBridgeMembers.JavaReplyCodec.resolve(javaRequestClass)
            if (resolved == null && transformRequest != null) return skip("no-java-request-codec")
            resolved
        } else {
            null
        }
        val called = AtomicBoolean(false)
        val failedLogged = AtomicBoolean(false)
        val requestFailedLogged = AtomicBoolean(false)
        return runCatching {
            environment.registrar.exact(hookId, entry.declaringClass, entry.name, *entry.parameterTypes) {
                before(ParameterAccess.MUTABLE_ARGS) {
                    if (supersededBy?.get() == true) return@before
                    if (called.compareAndSet(false, true)) {
                        environment.logInfo("${logKey}_call", "[BIL] $what 新通道请求已进入 ${kotlinMoss.simpleName}#${entry.name}")
                    }
                    val protoBuf = if (hasProtoBufParam) argOrNull(4) else fallbackProtoBuf
                    var capturedJavaRequest: Any? = null
                    if (requestCodec != null && needsRequestBridge) {
                        val request = argOrNull(0)
                        // 请求的生成 `$serializer` 同时是序列化与反序列化策略，可以原样往返。
                        val requestBridge = members.bridgeFor(protoBuf, argOrNull(1), requestCodec)
                        if (request != null && requestBridge != null) {
                            runCatching {
                                val parsedJava = requestBridge.read(request)
                                if (transformRequest != null) {
                                    val updatedJava = transformRequest(parsedJava)
                                    capturedJavaRequest = updatedJava
                                    if (updatedJava !== parsedJava) {
                                        setArg(0, requestBridge.write(updatedJava))
                                    }
                                } else {
                                    capturedJavaRequest = parsedJava
                                }
                            }.onFailure { throwable ->
                                if (requestFailedLogged.compareAndSet(false, true)) {
                                    environment.logError(
                                        "${logKey}_request_failed",
                                        "[BIL] $what 新通道请求改写失败，已放行原请求(${entry.name}): $throwable"
                                    )
                                }
                            }
                        }
                    }
                    val delegate = argOrNull(3) ?: return@before
                    val serializer = argOrNull(2) ?: return@before
                    val bridge = members.bridgeFor(protoBuf, serializer, codec) ?: return@before
                    val failed: (Throwable) -> Unit = { throwable ->
                        if (failedLogged.compareAndSet(false, true)) {
                            environment.logError("${logKey}_failed",
                                "[BIL] $what 新通道过滤失败，已放行原响应(${entry.name}): $throwable")
                        }
                    }
                    val effectiveTransform: (Any) -> Any = if (transformWithRequest != null) {
                        { reply -> transformWithRequest(capturedJavaRequest, reply) }
                    } else {
                        transformJava
                    }
                    val errorObserver: ((Throwable) -> Unit)? = onErrorWithRequest?.let { callback ->
                        { error -> callback(capturedJavaRequest, error) }
                    }
                    val proxy = if (shareUnchangedReply || confirmedTransform != null) {
                        val safeProtoBuf = protoBuf ?: return@before
                        val key = KotlinMossResponseHandlerProxy.Key(entry, javaReplyClass, safeProtoBuf, serializer)
                        KotlinMossResponseHandlerProxy.wrap(
                            handlerClass,
                            delegate,
                            key,
                            bridge,
                            failed,
                            effectiveTransform,
                            confirmedTransform,
                            errorObserver
                        )
                    } else MossResponseHandlerProxy.wrapTransform(handlerClass, delegate, errorObserver) { reply ->
                        runCatching { bridge.transform(reply, effectiveTransform) }.getOrElse { throwable ->
                            failed(throwable)
                            reply
                        }
                    } ?: return@before
                    if (proxy !== delegate) setArg(3, proxy)
                }
            }
            true
        }.getOrElse { throwable ->
            environment.logError("${logKey}_register_$rpc", "[BIL] $what 新通道注册失败($rpc): $throwable")
            false
        }
    }
}
