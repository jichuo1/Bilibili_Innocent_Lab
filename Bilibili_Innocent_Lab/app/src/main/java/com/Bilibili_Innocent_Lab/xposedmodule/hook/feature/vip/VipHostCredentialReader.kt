// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.vip

import android.content.Context
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.BiliAccessKeyProbe
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import java.lang.reflect.Field
import java.lang.reflect.Method

internal sealed interface HostCurrentAccountResult {
    data class Ready(
        val accessKey: String,
        val localCookies: VipAutoClaimPolicy.WebSessionCookies?
    ) : HostCurrentAccountResult

    data object NotAuthorized : HostCurrentAccountResult
    data object NotLoggedIn : HostCurrentAccountResult
    data object Expired : HostCurrentAccountResult
    data object Unavailable : HostCurrentAccountResult
}

internal interface VipHostCredentialAccess {
    val canReadCurrentAccount: Boolean
    val canReadLocalCookies: Boolean
    val canSignSsoQuery: Boolean
    fun readCurrentAccount(context: Context?, authorized: Boolean, nowMs: Long): HostCurrentAccountResult
    fun signSsoQuery(accessKey: String, nowMs: Long): String?
}

/**
 * 宿主进程内的大会员凭据与官方签名访问器（仅预解析描述符，不强缓存宿主对象，不留存令牌原文）：
 * - 复用官方 `BiliAccounts`（与 [BiliAccessKeyProbe] 同源锚点：`get(Context)` / `getAccessToken()` /
 *   `AccessToken#getAccessKey/isValid/isExpired`，并可选读取 `getAccountCookie()` 的未过期 `SESSDATA` + `bili_jct`）；
 * - 复用宿主原生 `LibBili.signQuery(Map)`（及可选 `LibBili.getAppKey()`）完成 `/api/login/sso` 签名，
 *   避免在模块源码内硬编码任何第三方密钥；
 * - 读取当前账号严格双门禁：未获 `BILI_ACCESS_KEY_AUTHORIZED` 授权时绝不接触 `BiliAccounts`。
 */
internal class VipHostCredentialReader private constructor(
    private val accountsBindings: AccountsBindings?,
    private val cookieBindings: CookieBindings?,
    private val signerBindings: SignerBindings?
) : VipHostCredentialAccess {

    private class AccountsBindings(
        val get: Method,
        val getAccessToken: Method,
        val getAccessKey: Method,
        val isValid: Method,
        val isExpired: Method
    )

    private class CookieBindings(
        val getAccountCookie: Method,
        val cookiesField: Field,
        val nameField: Field,
        val valueField: Field,
        val expiresField: Field?
    )

    private class SignerBindings(
        val signQuery: Method,
        val getAppKey: Method?
    )

    override val canReadCurrentAccount: Boolean
        get() = accountsBindings != null

    override val canReadLocalCookies: Boolean
        get() = cookieBindings != null

    override val canSignSsoQuery: Boolean
        get() = signerBindings != null

    override fun readCurrentAccount(
        context: Context?,
        authorized: Boolean,
        nowMs: Long
    ): HostCurrentAccountResult {
        if (!authorized) return HostCurrentAccountResult.NotAuthorized
        val bindings = accountsBindings ?: return HostCurrentAccountResult.Unavailable
        return runCatching {
            val accounts = bindings.get.invoke(null, context) ?: return HostCurrentAccountResult.Unavailable
            val token = bindings.getAccessToken.invoke(accounts) ?: return HostCurrentAccountResult.NotLoggedIn
            val accessKey = (bindings.getAccessKey.invoke(token) as? String)?.trim().orEmpty()
            val valid = bindings.isValid.invoke(token) as? Boolean == true
            val expired = bindings.isExpired.invoke(token) as? Boolean != false
            if (accessKey.isEmpty()) return HostCurrentAccountResult.NotLoggedIn
            if (!valid || expired) return HostCurrentAccountResult.Expired
            val localCookies = readLocalCookies(accounts, nowMs)
            HostCurrentAccountResult.Ready(accessKey = accessKey, localCookies = localCookies)
        }.getOrDefault(HostCurrentAccountResult.Unavailable)
    }

    override fun signSsoQuery(accessKey: String, nowMs: Long): String? {
        val bindings = signerBindings ?: return null
        val trimmed = accessKey.trim()
        if (trimmed.isEmpty()) return null
        return runCatching {
            val appKey = runCatching {
                (bindings.getAppKey?.invoke(null) as? String)?.trim()?.takeIf { it.isNotEmpty() }
            }.getOrNull()
            val params = VipAutoClaimPolicy.buildSsoParams(
                accessKey = trimmed,
                nowMs = nowMs,
                appKey = appKey
            )
            val signed = bindings.signQuery.invoke(null, params)?.toString()?.trim().orEmpty()
            signed.takeIf { it.isNotEmpty() && !it.contains('\r') && !it.contains('\n') }
        }.getOrNull()
    }

    private fun readLocalCookies(accounts: Any, nowMs: Long): VipAutoClaimPolicy.WebSessionCookies? {
        val cb = cookieBindings ?: return null
        return runCatching {
            val info = cb.getAccountCookie.invoke(accounts) ?: return null
            val list = cb.cookiesField.get(info) as? Iterable<*> ?: return null
            var sessdata: String? = null
            var biliJct: String? = null
            for (bean in list) {
                if (bean == null) continue
                val expiresSec = cb.expiresField?.let { (it.get(bean) as? Number)?.toLong() } ?: 0L
                if (expiresSec > 0L && expiresSec * 1000L <= nowMs) continue
                val name = cb.nameField.get(bean) as? String ?: continue
                val value = VipAutoClaimPolicy.sanitizeCookieValue(cb.valueField.get(bean) as? String) ?: continue
                when (name) {
                    "SESSDATA" -> sessdata = value
                    "bili_jct" -> biliJct = value
                }
            }
            val s = sessdata ?: return null
            val c = biliJct ?: return null
            VipAutoClaimPolicy.WebSessionCookies(sessdata = s, biliJct = c)
        }.getOrNull()
    }

    companion object {
        const val COOKIE_INFO_CLASS = "com.bilibili.lib.accounts.model.CookieInfo"
        const val COOKIE_BEAN_CLASS = "com.bilibili.lib.accounts.model.CookieInfo\$CookieBean"
        const val LIB_BILI_CLASS = "com.bilibili.nativelibrary.LibBili"

        fun resolve(
            loader: ClassLoader,
            accountsClass: String = BiliAccessKeyProbe.ACCOUNTS_CLASS,
            tokenClass: String = BiliAccessKeyProbe.TOKEN_CLASS,
            cookieInfoClass: String = COOKIE_INFO_CLASS,
            cookieBeanClass: String = COOKIE_BEAN_CLASS,
            libBiliClass: String = LIB_BILI_CLASS
        ): VipHostCredentialReader {
            val accountsBindings = resolveAccounts(loader, accountsClass, tokenClass)
            val cookieBindings = if (accountsBindings != null) {
                resolveCookies(loader, accountsClass, cookieInfoClass, cookieBeanClass)
            } else {
                null
            }
            val signerBindings = resolveSigner(loader, libBiliClass)
            return VipHostCredentialReader(accountsBindings, cookieBindings, signerBindings)
        }

        private fun resolveAccounts(
            loader: ClassLoader,
            accountsClass: String,
            tokenClass: String
        ): AccountsBindings? = runCatching {
            val accounts = KavaMemberLookup.classOrNull(loader, accountsClass) ?: return null
            val getAccessToken = KavaMemberLookup.methodOrNull(accounts, "getAccessToken")
                ?.takeIf { !it.isStatic && it.parameterCount == 0 && it.returnType != Void.TYPE }
                ?: return null
            val token = getAccessToken.returnType
                .takeIf { it != Any::class.java }
                ?: KavaMemberLookup.classOrNull(loader, tokenClass)
                ?: return null
            fun noArg(owner: Class<*>, name: String, returns: Class<*>) =
                KavaMemberLookup.methodOrNull(owner, name)
                    ?.takeIf { !it.isStatic && it.parameterCount == 0 && it.returnType == returns }
            AccountsBindings(
                get = KavaMemberLookup.methodOrNull(accounts, "get", classOf<Context>())
                    ?.takeIf { it.isStatic && it.returnType == accounts } ?: return null,
                getAccessToken = getAccessToken,
                getAccessKey = noArg(token, "getAccessKey", classOf<String>()) ?: return null,
                isValid = noArg(token, "isValid", classOf<Boolean>()) ?: return null,
                isExpired = noArg(token, "isExpired", classOf<Boolean>()) ?: return null
            )
        }.getOrNull()

        private fun resolveCookies(
            loader: ClassLoader,
            accountsClass: String,
            cookieInfoClass: String,
            cookieBeanClass: String
        ): CookieBindings? = runCatching {
            val accounts = KavaMemberLookup.classOrNull(loader, accountsClass) ?: return null
            val getter = KavaMemberLookup.methodOrNull(accounts, "getAccountCookie")
                ?.takeIf { !it.isStatic && it.parameterCount == 0 && it.returnType != Void.TYPE }
                ?: return null
            val cookieInfo = getter.returnType
                .takeIf { it != Any::class.java }
                ?: KavaMemberLookup.classOrNull(loader, cookieInfoClass)
                ?: return null
            val cookieBean = KavaMemberLookup.classOrNull(loader, cookieBeanClass) ?: return null
            val cookiesField = KavaMemberLookup.fieldOrNull(cookieInfo, "cookies")
                ?.takeIf { !it.isStatic } ?: return null
            val nameField = KavaMemberLookup.fieldOrNull(cookieBean, "name")
                ?.takeIf { !it.isStatic && it.type == String::class.java } ?: return null
            val valueField = KavaMemberLookup.fieldOrNull(cookieBean, "value")
                ?.takeIf { !it.isStatic && it.type == String::class.java } ?: return null
            val expiresField = KavaMemberLookup.fieldOrNull(cookieBean, "expires")
                ?.takeIf { !it.isStatic }
            CookieBindings(getter, cookiesField, nameField, valueField, expiresField)
        }.getOrNull()

        private fun resolveSigner(
            loader: ClassLoader,
            libBiliClass: String
        ): SignerBindings? = runCatching {
            val libBili = KavaMemberLookup.classOrNull(loader, libBiliClass) ?: return null
            val signQuery = KavaMemberLookup.methodOrNull(libBili, "signQuery", classOf<Map<*, *>>())
                ?.takeIf { it.isStatic } ?: return null
            val getAppKey = KavaMemberLookup.methodOrNull(libBili, "getAppKey")
                ?.takeIf { it.isStatic && it.parameterCount == 0 && it.returnType == String::class.java }
            SignerBindings(signQuery = signQuery, getAppKey = getAppKey)
        }.getOrNull()
    }
}
