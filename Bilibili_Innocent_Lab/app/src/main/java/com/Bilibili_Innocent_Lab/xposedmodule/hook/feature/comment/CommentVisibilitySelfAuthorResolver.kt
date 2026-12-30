// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.comment

import android.content.Context
import android.os.SystemClock
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicReference

/**
 * 宿主内纯内存「本人评论」判定器：
 * - 仅读取 `com.bilibili.lib.accounts.BiliAccounts.get(Context)` 的数值 `mid()`（或 `getMid()`）
 *   与登录态 `isLogin()`，绝不接触任何 AccessToken、Cookie 或登录凭据；
 * - MID 仅在宿主内存中与评论节点 `authorMid` 做相等比对，不落盘、不打日志、不传给插件、不发往网络；
 * - 叠加本进程发评钩子捕获的有界 `selfSentRpids`（最多 64 条）作为兜底，确保刚发出的评论必然识别为本人评论。
 */
internal object CommentVisibilitySelfAuthorResolver {

    private const val ACCOUNTS_CLASS = "com.bilibili.lib.accounts.BiliAccounts"
    private const val MID_CACHE_TTL_MS = 5_000L
    private const val MAX_SELF_SENT_RPIDS = 64

    private data class AccountsBindings(
        val loaderRef: WeakReference<ClassLoader>,
        val getMethod: Method,
        val isLoginMethod: Method?,
        val midMethod: Method
    )

    private val bindingsRef = AtomicReference<AccountsBindings?>(null)
    private val midCacheLock = Any()
    private var cachedMid: Long = 0L
    private var cachedMidAtMs: Long = -1L

    private val sentLock = Any()
    private val selfSentRpids = object : LinkedHashMap<Long, Boolean>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Boolean>?): Boolean =
            size > MAX_SELF_SENT_RPIDS
    }

    fun resolveCurrentMid(context: Context?): Long {
        val ctx = context?.applicationContext ?: context ?: return 0L
        val nowMs = try {
            SystemClock.elapsedRealtime()
        } catch (_: Throwable) {
            0L
        }
        synchronized(midCacheLock) {
            if (cachedMidAtMs >= 0L && (nowMs - cachedMidAtMs) in 0L..MID_CACHE_TTL_MS) {
                return cachedMid
            }
        }
        val resolved = queryHostMid(ctx)
        var accountChanged = false
        synchronized(midCacheLock) {
            if (cachedMid > 0L && resolved != cachedMid) {
                accountChanged = true
            }
            cachedMid = resolved
            cachedMidAtMs = nowMs
        }
        if (accountChanged) {
            synchronized(sentLock) {
                selfSentRpids.clear()
            }
        }
        return resolved
    }

    fun recordSelfSentRpid(rpid: Long) {
        if (rpid <= 0L) return
        synchronized(sentLock) {
            selfSentRpids[rpid] = true
        }
    }

    fun isSelfSentRpid(rpid: Long): Boolean {
        if (rpid <= 0L) return false
        synchronized(sentLock) {
            return selfSentRpids.containsKey(rpid)
        }
    }

    fun snapshotSelfSentRpids(): Set<Long> = synchronized(sentLock) {
        if (selfSentRpids.isEmpty()) emptySet() else LinkedHashSet(selfSentRpids.keys)
    }

    fun isSelfAuthored(authorMid: Long, rpid: Long, selfMid: Long): Boolean {
        if (selfMid > 0L && authorMid > 0L && authorMid == selfMid) return true
        return isSelfSentRpid(rpid)
    }

    internal fun clearForTest() {
        synchronized(midCacheLock) {
            cachedMid = 0L
            cachedMidAtMs = -1L
        }
        synchronized(sentLock) {
            selfSentRpids.clear()
        }
    }

    private fun queryHostMid(context: Context): Long {
        val loader = context.classLoader ?: return 0L
        val bindings = resolveBindings(loader) ?: return 0L
        return try {
            val accounts = bindings.getMethod.invoke(null, context) ?: return 0L
            val loggedIn = bindings.isLoginMethod?.let { it.invoke(accounts) as? Boolean } ?: true
            if (!loggedIn) return 0L
            ((bindings.midMethod.invoke(accounts) as? Number)?.toLong() ?: 0L).coerceAtLeast(0L)
        } catch (_: Throwable) {
            0L
        }
    }

    private fun resolveBindings(loader: ClassLoader): AccountsBindings? {
        val existing = bindingsRef.get()
        if (existing != null && existing.loaderRef.get() === loader) {
            return existing
        }
        val accountsClass = KavaMemberLookup.classOrNull(loader, ACCOUNTS_CLASS) ?: return null
        val getMethod = KavaMemberLookup.methodOrNull(accountsClass, "get", Context::class.java)
            ?.takeIf { it.isStatic && it.returnType == accountsClass }
            ?: return null
        val isLoginMethod = KavaMemberLookup.methodOrNull(accountsClass, "isLogin")
            ?.takeIf { !it.isStatic && it.parameterCount == 0 && it.returnType == Boolean::class.javaPrimitiveType }
        val midMethod = (KavaMemberLookup.methodOrNull(accountsClass, "mid")
            ?: KavaMemberLookup.methodOrNull(accountsClass, "getMid"))
            ?.takeIf {
                !it.isStatic && it.parameterCount == 0 &&
                    (it.returnType == Long::class.javaPrimitiveType || it.returnType == Long::class.javaObjectType)
            }
            ?: return null
        return AccountsBindings(
            loaderRef = WeakReference(loader),
            getMethod = getMethod,
            isLoginMethod = isLoginMethod,
            midMethod = midMethod
        ).also { bindingsRef.set(it) }
    }
}
