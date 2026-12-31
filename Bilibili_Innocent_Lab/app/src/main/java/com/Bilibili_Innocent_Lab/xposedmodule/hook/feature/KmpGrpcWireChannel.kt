// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.BuildConfig
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.KmpGrpcWireAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.KotlinMossBridgeMembers.JavaReplyCodec
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.KotlinMossResponseHandlerProxy.ConfirmedReply
import com.Bilibili_Innocent_Lab.xposedmodule.hook.modern.ModernHookParam
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Shares one coordinator registration per KMP engine entry. RPCs keep an ordered snapshot of their transforms.
 * Compatible typed steps share a Java protobuf mirror until the next raw step or the end of the batch.
 */
internal object KmpGrpcWireChannel {
    private const val HOOK_ID = "kmp.grpc.wire.channel"
    internal const val FAULT_OWNER = "kmp_grpc_wire_channel"
    private val EMPTY_ARGS = emptyArray<Any?>()

    private val dispatchersLock = Any()
    private val dispatchers = WeakHashMap<HookRegistrar, MutableMap<Method, Dispatcher>>()
    private val pending = WeakHashMap<HookRegistrar, PendingBucket>()

    private class PendingBucket {
        val entries = ArrayList<PendingRegistration>()
    }

    private class PendingRegistration(
        val rpc: String,
        val rpcFullName: String,
        val registration: Registration
    )

    private class Registration(
        val what: String,
        val logKey: String,
        val rpcFullName: String,
        val javaReplyClass: Class<*>?,
        val replyCodec: JavaReplyCodec?,
        val javaRequestClass: Class<*>?,
        val requestCodec: JavaReplyCodec?,
        val transformRequest: ((Any) -> Any)?,
        val transformRawRequest: ((ByteArray) -> ByteArray)?,
        val confirmedTransform: ((Any) -> ConfirmedReply)?,
        val transformWithRequest: ((Any?, Any) -> Any)?,
        val onErrorWithRequest: ((Any?, Throwable) -> Unit)?,
        val transformJava: ((Any) -> Any)?,
        val transformRawReply: ((ByteArray) -> ByteArray)?,
        val onRawReplyApplied: (() -> Unit)?,
        val wireActive: AtomicBoolean?,
        val onCall: () -> Unit,
        val onRequestFailed: (Throwable) -> Unit,
        val onReplyFailed: (Throwable) -> Unit,
        val readbackVerifySamplePending: AtomicBoolean = AtomicBoolean(true)
    )

    private class RpcSlot(
        val steps: Array<Registration>,
        val needsRequestHandle: Boolean,
        val capturesRequest: Boolean
    )

    private class Dispatcher(
        val surface: KmpGrpcWireAdapter.WireSurface,
        private val refreshLog: ((String, String) -> Unit)?
    ) {
        val registrations = ConcurrentHashMap<String, RpcSlot>()
        private val handlerType = surface.engineEntry.parameterTypes[surface.handlerIndex]

        fun onEngineCall(param: ModernHookParam) {
            if (registrations.isEmpty()) return
            val descriptor = param.argOrNull(surface.descriptorIndex) ?: return
            val rpc = parseDescriptorName(descriptor) ?: return
            val slot = registrations[rpc] ?: return
            val steps = slot.steps
            if (steps.isEmpty()) return
            val timing = if (refreshLog != null && rpc in DYNAMIC_LIST_RPCS) {
                RefreshTiming(rpc.substringAfterLast('/'), refreshLog)
            } else null
            for (index in steps.indices) {
                steps[index].onCall()
            }
            val capturedRequests = if (slot.capturesRequest) arrayOfNulls<Any?>(steps.size) else null
            val rawRequest = if (slot.needsRequestHandle) param.argOrNull(surface.requestBytesIndex) as? ByteArray else null
            if (rawRequest != null) {
                var currentBytes: ByteArray = rawRequest
                var parsedRequest: Any? = null
                var parsedRequestClass: Class<*>? = null
                var parsedRequestCodec: JavaReplyCodec? = null
                var requestDirty = false
                var dirtyReqErrors: MutableList<(Throwable) -> Unit>? = null

                fun flushRequestIfDirty() {
                    if (!requestDirty) return
                    val codec = parsedRequestCodec
                    val message = parsedRequest
                    if (codec != null && message != null) {
                        try {
                            currentBytes = codec.serialize(message)
                        } catch (failure: Throwable) {
                            dirtyReqErrors?.forEach { callback -> runCatching { callback(failure) } }
                            parsedRequest = null
                            parsedRequestClass = null
                            parsedRequestCodec = null
                        }
                    }
                    requestDirty = false
                    dirtyReqErrors = null
                }

                for (index in steps.indices) {
                    val step = steps[index]
                    if (step.transformRawRequest != null) {
                        flushRequestIfDirty()
                        try {
                            val updatedBytes = step.transformRawRequest.invoke(currentBytes)
                            if (updatedBytes !== currentBytes) {
                                currentBytes = updatedBytes
                                parsedRequest = null
                                parsedRequestClass = null
                                parsedRequestCodec = null
                            }
                        } catch (failure: Throwable) {
                            runCatching { step.onRequestFailed(failure) }
                        }
                    }
                    val codec = step.requestCodec ?: continue
                    val transform = step.transformRequest
                    val capturesRequest = step.transformWithRequest != null || step.onErrorWithRequest != null
                    if (transform == null && !capturesRequest) continue
                    try {
                        if (parsedRequestClass !== step.javaRequestClass) {
                            flushRequestIfDirty()
                        }
                        val cachedRequest = parsedRequest
                        val source: Any = if (cachedRequest != null && parsedRequestClass === step.javaRequestClass) {
                            cachedRequest
                        } else {
                            codec.parse(currentBytes).also {
                                parsedRequest = it
                                parsedRequestClass = step.javaRequestClass
                                parsedRequestCodec = codec
                            }
                        }
                        val effective = if (transform != null) {
                            val updated = transform(source)
                            if (updated !== source) {
                                parsedRequest = updated
                                parsedRequestClass = step.javaRequestClass
                                parsedRequestCodec = codec
                                requestDirty = true
                                val callbacks = dirtyReqErrors
                                    ?: ArrayList<(Throwable) -> Unit>(2).also { dirtyReqErrors = it }
                                callbacks += step.onRequestFailed
                            }
                            updated
                        } else source
                        if (capturedRequests != null && capturesRequest) {
                            capturedRequests[index] = effective
                        }
                    } catch (failure: Throwable) {
                        runCatching { step.onRequestFailed(failure) }
                    }
                }
                flushRequestIfDirty()
                if (currentBytes !== rawRequest) {
                    param.setArg(surface.requestBytesIndex, currentBytes)
                }
            }
            val delegate = param.argOrNull(surface.handlerIndex) ?: return
            if (!handlerType.isInstance(delegate)) return
            val loader = handlerType.classLoader ?: return
            runCatching {
                param.setArg(
                    surface.handlerIndex,
                    Proxy.newProxyInstance(
                        loader,
                        arrayOf(handlerType),
                        WireHandler(delegate, steps, capturedRequests, timing)
                    )
                )
            }
        }
    }

    private val DYNAMIC_LIST_RPCS = setOf("bilibili.app.dynamic.v2.Dynamic/DynAll", "bilibili.app.dynamic.v2.Dynamic/DynVideo")

    /** Report only durations for the first reply (or a terminal callback without one) of this call. */
    internal class RefreshTiming(
        private val rpc: String,
        private val log: (String, String) -> Unit,
        private val clock: () -> Long = System::nanoTime
    ) {
        private val started = clock()
        private val waiting = AtomicBoolean(true)

        fun receive(event: String): Long? = when (event) {
            "onNext", "onError", "onCompleted" -> if (waiting.compareAndSet(true, false)) clock() else null
            else -> null
        }

        fun forwarding() = clock()

        fun finish(event: String, received: Long, forwarded: Long, delivered: Boolean) {
            val finished = clock()
            val waitMs = (received - started) / 1_000_000L
            val filterMs = (forwarded - received) / 1_000_000L
            val hostMs = (finished - forwarded) / 1_000_000L
            // The host logger emits once per key. Keep an ordinary sample and separate slow stages.
            val peak = maxOf(waitMs, filterMs, hostMs)
            val stage = when {
                peak < 1_000 -> "normal"
                peak == waitMs -> "response"
                peak == filterMs -> "filter"
                else -> "delegate"
            }
            val severity = if (peak >= 10_000) "long" else "sample"
            log("dynamic_refresh_${rpc}_${event}_${delivered}_${stage}_$severity",
                "[BIL] 动态刷新 $rpc $event 等待回调=${waitMs}ms 模块处理=${filterMs}ms 宿主回调=${hostMs}ms 正常返回=$delivered")
        }
    }

    private class WireHandler(
        private val delegate: Any,
        private val steps: Array<Registration>,
        private val capturedRequests: Array<Any?>?,
        private val timing: RefreshTiming?
    ) : InvocationHandler {
        override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
            if (method.declaringClass == Any::class.java) {
                return when (method.name) {
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args?.getOrNull(0)
                    else -> delegate.toString()
                }
            }
            var arguments = args ?: EMPTY_ARGS
            val received = timing?.receive(method.name)
            var receipts: MutableList<() -> Unit>? = null
            if (method.name == "onNext" && arguments.size == 1) {
                val originalBytes = arguments[0] as? ByteArray
                if (originalBytes != null) {
                    var currentBytes: ByteArray = originalBytes
                    var mirror: Any? = null
                    var mirrorClass: Class<*>? = null
                    var mirrorCodec: JavaReplyCodec? = null
                    var mirrorDirty = false
                    var verifyMirror = false
                    var dirtyErrorCallbacks: MutableList<(Throwable) -> Unit>? = null
                    var pendingBatchReceipts: MutableList<() -> Unit>? = null

                    // 连续 Java 变换步进在内存中直传同一个 mirror，仅在遇到 raw 步进、跨消息类或链尾时统一序列化一次，
                    // 避免 View/View、Reply/MainList 等多步 RPC 重复全量 serialize + readback parse。
                    fun flushMirrorIfDirty() {
                        if (!mirrorDirty) return
                        val codec = mirrorCodec
                        val message = mirror
                        if (codec != null && message != null) {
                            try {
                                val rewritten = codec.serialize(message)
                                val nextMirror = if (verifyMirror) {
                                    codec.parse(rewritten).also {
                                        check(it == message) { "Wire reply readback changed the Java message" }
                                    }
                                } else {
                                    message
                                }
                                currentBytes = rewritten
                                mirror = nextMirror
                                pendingBatchReceipts?.let { batch ->
                                    val committed = receipts ?: ArrayList<() -> Unit>(batch.size).also { receipts = it }
                                    committed.addAll(batch)
                                }
                            } catch (failure: Throwable) {
                                dirtyErrorCallbacks?.forEach { callback -> runCatching { callback(failure) } }
                                mirror = null
                                mirrorClass = null
                                mirrorCodec = null
                            }
                        }
                        mirrorDirty = false
                        verifyMirror = false
                        dirtyErrorCallbacks = null
                        pendingBatchReceipts = null
                    }

                    for (index in steps.indices) {
                        val step = steps[index]
                        val rawTransform = step.transformRawReply
                        if (rawTransform != null) {
                            flushMirrorIfDirty()
                            try {
                                val updatedBytes = rawTransform(currentBytes)
                                if (updatedBytes !== currentBytes) {
                                    currentBytes = updatedBytes
                                    step.onRawReplyApplied?.let { callback ->
                                        val committed = receipts ?: ArrayList<() -> Unit>(2).also { receipts = it }
                                        committed += callback
                                    }
                                    mirror = null
                                    mirrorClass = null
                                    mirrorCodec = null
                                }
                            } catch (failure: Throwable) {
                                runCatching { step.onReplyFailed(failure) }
                            }
                            continue
                        }
                        val codec = step.replyCodec ?: continue
                        val replyClass = step.javaReplyClass ?: continue
                        try {
                            if (mirrorClass !== replyClass) {
                                flushMirrorIfDirty()
                            }
                            val cachedMirror = mirror
                            val source: Any = if (cachedMirror != null && mirrorClass === replyClass) {
                                cachedMirror
                            } else {
                                codec.parse(currentBytes).also {
                                    mirror = it
                                    mirrorClass = replyClass
                                    mirrorCodec = codec
                                }
                            }
                            val confirmed = step.confirmedTransform?.invoke(source)
                            val updated = confirmed?.message
                                ?: step.transformWithRequest?.invoke(capturedRequests?.getOrNull(index), source)
                                ?: step.transformJava?.invoke(source)
                                ?: source
                            if (updated !== source) {
                                mirror = updated
                                mirrorClass = replyClass
                                mirrorCodec = codec
                                mirrorDirty = true
                                val callbacks = dirtyErrorCallbacks
                                    ?: ArrayList<(Throwable) -> Unit>(2).also { dirtyErrorCallbacks = it }
                                callbacks += step.onReplyFailed
                                if (confirmed != null) {
                                    if (BuildConfig.DEBUG || step.readbackVerifySamplePending.compareAndSet(true, false)) {
                                        verifyMirror = true
                                    }
                                    val batch = pendingBatchReceipts
                                        ?: ArrayList<() -> Unit>(2).also { pendingBatchReceipts = it }
                                    batch += confirmed.onReplyTransformed
                                }
                            }
                        } catch (failure: Throwable) {
                            runCatching { step.onReplyFailed(failure) }
                        }
                    }
                    flushMirrorIfDirty()
                    if (currentBytes !== originalBytes) {
                        arguments = arrayOf(currentBytes)
                    } else {
                        receipts = null
                    }
                }
            } else if (method.name == "onError" && arguments.size == 1) {
                val error = arguments[0] as? Throwable
                if (error != null) {
                    for (index in steps.indices) {
                        val callback = steps[index].onErrorWithRequest ?: continue
                        val req = capturedRequests?.getOrNull(index)
                        HostThreadGuard.run("kmp.grpc.wire.error") { callback(req, error) }
                    }
                }
            }
            val forwarded = if (received != null) timing.forwarding() else 0L
            var delivered = false
            val returned = try {
                method.invoke(delegate, *arguments).also { delivered = true }
            } catch (invocation: InvocationTargetException) {
                throw invocation.targetException ?: invocation
            } finally {
                if (received != null) runCatching { timing?.finish(method.name, received, forwarded, delivered) }
            }
            receipts?.forEach { receipt -> HostThreadGuard.run("kmp.grpc.wire.receipt", receipt) }
            return returned
        }
    }

    internal fun fullMethodName(javaMossClassName: String, rpc: String): String? {
        val normalized = KotlinMossBridgeMembers.rpcName(rpc)
        val trimmed = javaMossClassName.removePrefix("com.bapis.")
        val dot = trimmed.lastIndexOf('.')
        if (dot <= 0) return null
        val pkg = trimmed.substring(0, dot)
            .split('.')
            .joinToString(".") { if (it == "interfaces") "interface" else it }
        val service = trimmed.substring(dot + 1).removeSuffix("Moss")
        if (pkg.isEmpty() || service.isEmpty() || normalized.isEmpty()) return null
        val method = normalized.replaceFirstChar { it.uppercaseChar() }
        return "$pkg.$service/$method"
    }

    internal fun parseDescriptorName(descriptor: Any): String? =
        KmpMethodDescriptorResolver.resolve(descriptor)

    fun install(
        environment: HookEnvironment,
        surface: KmpGrpcWireAdapter.WireSurface,
        javaMossClassName: String,
        rpc: String,
        javaReplyClass: Class<*>,
        what: String,
        logKey: String,
        javaRequestClass: Class<*>? = null,
        transformRequest: ((Any) -> Any)? = null,
        confirmedTransform: ((Any) -> ConfirmedReply)? = null,
        transformWithRequest: ((Any?, Any) -> Any)? = null,
        onErrorWithRequest: ((Any?, Throwable) -> Unit)? = null,
        wireActive: AtomicBoolean? = null,
        transformJava: (Any) -> Any
    ): Boolean {
        val pendingReg = buildJavaRegistration(
            environment = environment,
            javaMossClassName = javaMossClassName,
            rpc = rpc,
            javaReplyClass = javaReplyClass,
            what = what,
            logKey = logKey,
            javaRequestClass = javaRequestClass,
            transformRequest = transformRequest,
            confirmedTransform = confirmedTransform,
            transformWithRequest = transformWithRequest,
            onErrorWithRequest = onErrorWithRequest,
            wireActive = wireActive,
            transformJava = transformJava
        ) ?: return false
        return bindRegistration(environment, surface, pendingReg)
    }

    fun installOrDefer(
        environment: HookEnvironment,
        surface: KmpGrpcWireAdapter.WireSurface?,
        javaMossClassName: String,
        rpc: String,
        javaReplyClass: Class<*>,
        what: String,
        logKey: String,
        javaRequestClass: Class<*>? = null,
        transformRequest: ((Any) -> Any)? = null,
        confirmedTransform: ((Any) -> ConfirmedReply)? = null,
        transformWithRequest: ((Any?, Any) -> Any)? = null,
        onErrorWithRequest: ((Any?, Throwable) -> Unit)? = null,
        wireActive: AtomicBoolean? = null,
        transformJava: (Any) -> Any
    ): Boolean {
        val pendingReg = buildJavaRegistration(
            environment = environment,
            javaMossClassName = javaMossClassName,
            rpc = rpc,
            javaReplyClass = javaReplyClass,
            what = what,
            logKey = logKey,
            javaRequestClass = javaRequestClass,
            transformRequest = transformRequest,
            confirmedTransform = confirmedTransform,
            transformWithRequest = transformWithRequest,
            onErrorWithRequest = onErrorWithRequest,
            wireActive = wireActive,
            transformJava = transformJava
        ) ?: return false
        if (surface != null) {
            return bindRegistration(environment, surface, pendingReg)
        }
        queuePending(environment.registrar, pendingReg)
        return false
    }

    fun installRawBytes(
        environment: HookEnvironment,
        surface: KmpGrpcWireAdapter.WireSurface?,
        rpcFullName: String,
        what: String,
        logKey: String,
        transformRawRequest: ((ByteArray) -> ByteArray)? = null,
        wireActive: AtomicBoolean? = null,
        onRawReplyApplied: (() -> Unit)? = null,
        transformRawReply: (ByteArray) -> ByteArray
    ): Boolean {
        val pendingReg = buildRawRegistration(
            environment = environment,
            rpcFullName = rpcFullName,
            what = what,
            logKey = logKey,
            transformRawRequest = transformRawRequest,
            wireActive = wireActive,
            transformRawReply = transformRawReply,
            onRawReplyApplied = onRawReplyApplied
        ) ?: return false
        if (surface != null) {
            return bindRegistration(environment, surface, pendingReg)
        }
        queuePending(environment.registrar, pendingReg)
        return false
    }

    fun deferRawBytes(
        environment: HookEnvironment,
        rpcFullName: String,
        what: String,
        logKey: String,
        transformRawRequest: ((ByteArray) -> ByteArray)? = null,
        wireActive: AtomicBoolean? = null,
        transformRawReply: (ByteArray) -> ByteArray
    ): Boolean {
        val pendingReg = buildRawRegistration(
            environment = environment,
            rpcFullName = rpcFullName,
            what = what,
            logKey = logKey,
            transformRawRequest = transformRawRequest,
            wireActive = wireActive,
            transformRawReply = transformRawReply
        ) ?: return false
        queuePending(environment.registrar, pendingReg)
        return true
    }

    fun bindDeferred(environment: HookEnvironment, surface: KmpGrpcWireAdapter.WireSurface): Int {
        val key = environment.registrar.rootRegistrar
        val entries = synchronized(dispatchersLock) {
            pending.remove(key)?.entries?.toList().orEmpty()
        }
        if (entries.isEmpty()) return 0
        var bound = 0
        for (entry in entries) {
            if (bindRegistration(environment, surface, entry, countDeduped = false)) {
                bound++
            }
        }
        return bound
    }

    private fun buildJavaRegistration(
        environment: HookEnvironment,
        javaMossClassName: String,
        rpc: String,
        javaReplyClass: Class<*>,
        what: String,
        logKey: String,
        javaRequestClass: Class<*>?,
        transformRequest: ((Any) -> Any)?,
        confirmedTransform: ((Any) -> ConfirmedReply)?,
        transformWithRequest: ((Any?, Any) -> Any)?,
        onErrorWithRequest: ((Any?, Throwable) -> Unit)?,
        wireActive: AtomicBoolean?,
        transformJava: (Any) -> Any
    ): PendingRegistration? {
        fun skip(reason: String): Nothing? {
            environment.logInfo("${logKey}_wire_skip_$rpc", "[BIL] $what 线格式通道跳过 $rpc: $reason")
            return null
        }
        val rpcFullName = fullMethodName(javaMossClassName, rpc) ?: return skip("no-full-method-name")
        val replyCodec = JavaReplyCodec.resolve(javaReplyClass) ?: return skip("no-java-codec")
        val requestCodec = javaRequestClass?.takeIf {
            transformRequest != null || transformWithRequest != null || onErrorWithRequest != null
        }?.let { JavaReplyCodec.resolve(it) ?: return skip("no-java-request-codec") }
        return PendingRegistration(
            rpc = rpc,
            rpcFullName = rpcFullName,
            registration = createRegistration(
                logInfo = environment.logInfo,
                logError = environment.logError,
                rpc = rpc,
                rpcFullName = rpcFullName,
                what = what,
                logKey = logKey,
                javaReplyClass = javaReplyClass,
                replyCodec = replyCodec,
                javaRequestClass = javaRequestClass,
                requestCodec = requestCodec,
                transformRequest = transformRequest,
                transformRawRequest = null,
                confirmedTransform = confirmedTransform,
                transformWithRequest = transformWithRequest,
                onErrorWithRequest = onErrorWithRequest,
                transformJava = transformJava,
                transformRawReply = null,
                wireActive = wireActive
            )
        )
    }

    private fun buildRawRegistration(
        environment: HookEnvironment,
        rpcFullName: String,
        what: String,
        logKey: String,
        transformRawRequest: ((ByteArray) -> ByteArray)?,
        wireActive: AtomicBoolean?,
        transformRawReply: (ByteArray) -> ByteArray,
        onRawReplyApplied: (() -> Unit)? = null
    ): PendingRegistration? {
        val cleanName = rpcFullName.trim()
        if (cleanName.isEmpty() || '/' !in cleanName) {
            environment.logInfo("${logKey}_wire_skip_raw", "[BIL] $what 线格式通道跳过: invalid-rpc-name")
            return null
        }
        val shortRpc = cleanName.substringAfterLast('/')
        return PendingRegistration(
            rpc = shortRpc,
            rpcFullName = cleanName,
            registration = createRegistration(
                logInfo = environment.logInfo,
                logError = environment.logError,
                rpc = shortRpc,
                rpcFullName = cleanName,
                what = what,
                logKey = logKey,
                javaReplyClass = null,
                replyCodec = null,
                javaRequestClass = null,
                requestCodec = null,
                transformRequest = null,
                transformRawRequest = transformRawRequest,
                confirmedTransform = null,
                transformWithRequest = null,
                onErrorWithRequest = null,
                transformJava = null,
                transformRawReply = transformRawReply,
                wireActive = wireActive,
                onRawReplyApplied = onRawReplyApplied
            )
        )
    }

    private fun createRegistration(
        logInfo: (String, String) -> Unit,
        logError: (String, String) -> Unit,
        rpc: String,
        rpcFullName: String,
        what: String,
        logKey: String,
        javaReplyClass: Class<*>?,
        replyCodec: JavaReplyCodec?,
        javaRequestClass: Class<*>?,
        requestCodec: JavaReplyCodec?,
        transformRequest: ((Any) -> Any)?,
        transformRawRequest: ((ByteArray) -> ByteArray)?,
        confirmedTransform: ((Any) -> ConfirmedReply)?,
        transformWithRequest: ((Any?, Any) -> Any)?,
        onErrorWithRequest: ((Any?, Throwable) -> Unit)?,
        transformJava: ((Any) -> Any)?,
        transformRawReply: ((ByteArray) -> ByteArray)?,
        wireActive: AtomicBoolean?,
        onRawReplyApplied: (() -> Unit)? = null
    ): Registration {
        val called = AtomicBoolean(false)
        val failedLogged = AtomicBoolean(false)
        val requestFailedLogged = AtomicBoolean(false)
        return Registration(
            what = what,
            logKey = logKey,
            rpcFullName = rpcFullName,
            javaReplyClass = javaReplyClass,
            replyCodec = replyCodec,
            javaRequestClass = javaRequestClass,
            requestCodec = requestCodec,
            transformRequest = transformRequest,
            transformRawRequest = transformRawRequest,
            confirmedTransform = confirmedTransform,
            transformWithRequest = transformWithRequest,
            onErrorWithRequest = onErrorWithRequest,
            transformJava = transformJava,
            transformRawReply = transformRawReply,
            onRawReplyApplied = onRawReplyApplied,
            wireActive = wireActive,
            onCall = {
                if (called.compareAndSet(false, true)) {
                    logInfo("${logKey}_wire_call", "[BIL] $what 线格式通道请求已进入 $rpcFullName")
                }
            },
            onRequestFailed = { throwable ->
                if (requestFailedLogged.compareAndSet(false, true)) {
                    logError(
                        "${logKey}_wire_request_failed",
                        "[BIL] $what 线格式请求改写失败，已放行原请求($rpc): $throwable"
                    )
                }
            },
            onReplyFailed = { throwable ->
                if (failedLogged.compareAndSet(false, true)) {
                    logError(
                        "${logKey}_wire_failed",
                        "[BIL] $what 线格式处理失败，已放行原响应($rpc): $throwable"
                    )
                }
            }
        )
    }

    private fun queuePending(registrar: HookRegistrar, pendingReg: PendingRegistration) {
        val key = registrar.rootRegistrar
        synchronized(dispatchersLock) {
            val bucket = pending.getOrPut(key) { PendingBucket() }
            if (bucket.entries.none { it.registration.logKey == pendingReg.registration.logKey && it.rpcFullName == pendingReg.rpcFullName }) {
                bucket.entries += pendingReg
            }
        }
    }

    private fun bindRegistration(
        environment: HookEnvironment,
        surface: KmpGrpcWireAdapter.WireSurface,
        pendingReg: PendingRegistration,
        countDeduped: Boolean = true
    ): Boolean {
        val reg = pendingReg.registration
        val dispatcher = obtainDispatcher(environment, surface, pendingReg.rpc, reg.what, reg.logKey) ?: return false
        synchronized(dispatchersLock) {
            val existing = dispatcher.registrations[pendingReg.rpcFullName]
            val previousSteps = existing?.steps
            if (previousSteps != null && previousSteps.any { it.logKey == reg.logKey && it.rpcFullName == reg.rpcFullName }) {
                reg.wireActive?.set(true)
                return countDeduped
            }
            val updatedSteps = if (previousSteps == null) {
                arrayOf(reg)
            } else {
                previousSteps + reg
            }
            val needsRequestHandle = updatedSteps.any {
                it.transformRawRequest != null ||
                    (it.requestCodec != null && (it.transformRequest != null || it.transformWithRequest != null || it.onErrorWithRequest != null))
            }
            val capturesRequest = updatedSteps.any { it.transformWithRequest != null || it.onErrorWithRequest != null }
            dispatcher.registrations[pendingReg.rpcFullName] = RpcSlot(
                steps = updatedSteps,
                needsRequestHandle = needsRequestHandle,
                capturesRequest = capturesRequest
            )
        }
        reg.wireActive?.set(true)
        return true
    }

    private fun obtainDispatcher(
        environment: HookEnvironment,
        surface: KmpGrpcWireAdapter.WireSurface,
        rpc: String,
        what: String,
        logKey: String
    ): Dispatcher? = synchronized(dispatchersLock) {
        val key = environment.registrar.rootRegistrar
        val byEntry = dispatchers.getOrPut(key) { HashMap() }
        byEntry[surface.engineEntry]?.let { return it }
        val created = Dispatcher(surface, environment.logInfo.takeIf { environment.traceDynamicRefresh })
        val registered = runCatching {
            val entry = surface.engineEntry
            key.exact(HOOK_ID, surface.engine, entry.name, *entry.parameterTypes) {
                faultOwner = FAULT_OWNER
                before { created.onEngineCall(this) }
            }
            true
        }.getOrElse { throwable ->
            environment.logError("${logKey}_wire_register_$rpc", "[BIL] $what 线格式通道注册失败($rpc): $throwable")
            false
        }
        if (!registered) return null
        byEntry[surface.engineEntry] = created
        created
    }
}
