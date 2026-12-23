// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.content.Context
import android.view.View
import android.view.ViewGroup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** 隐藏视频简介区的“UP 主分享好物”商品模块。 */
internal class MerchandiseFeatureInstaller(
    private val enabled: Boolean
) : FeatureInstaller {

    override val id: String = ID
    private val getRootCache = ConcurrentHashMap<Class<*>, Any>()

    override fun install(environment: HookEnvironment): FeatureInstallResult {
        if (!enabled) return FeatureInstallResult.Skipped("disabled")
        if (environment.processName != TARGET_PACKAGE) {
            return FeatureInstallResult.Skipped("non-main-process")
        }
        val loader = environment.classLoader
        var installed = 0

        val owner = KavaMemberLookup.classOrNull(loader, COMPONENT_CLASS)
        if (owner != null) {
            runCatching {
                environment.registrar.exact(
                    HOOK_CREATE_VIEW_ENTRY,
                    owner,
                    "createViewEntry",
                    classOf<Context>(),
                    classOf<ViewGroup>()
                ) {
                    after {
                        val viewEntry = result ?: return@after
                        val root = runCatching {
                            resolveGetRoot(viewEntry.javaClass)?.invoke(viewEntry) as? View
                        }.getOrNull() ?: return@after
                        runCatching { collapse(root) }
                        environment.logInfo(
                            "merch_blocked",
                            "[BIL] 已隐藏UP主分享好物 createViewEntry"
                        )
                    }
                }
                installed++
            }.onFailure { throwable ->
                environment.logError(
                    "merch_legacy_register",
                    "[BIL] 商品模块旧入口 Hook 注册失败: $throwable"
                )
            }
        }

        val theseus2 = loader?.let(::resolveTheseus2Serializer)
        if (theseus2 != null) {
            val observed = AtomicBoolean(false)
            val applied = AtomicBoolean(false)
            runCatching {
                environment.registrar.exact(
                    HOOK_THESEUS2_DESERIALIZE,
                    theseus2.serializerClass,
                    theseus2.deserialize.name,
                    *theseus2.deserialize.parameterTypes
                ) {
                    after {
                        if (hasThrowable || result == null) return@after
                        if (observed.compareAndSet(false, true)) {
                            runCatching {
                                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.OBSERVED)
                            }
                        }
                        result = theseus2.emptyData
                        if (applied.compareAndSet(false, true)) {
                            runCatching {
                                environment.reportRuntimeEvidence(ID, FeatureRuntimeStage.APPLIED)
                            }
                        }
                        environment.logInfo(
                            "merch_theseus2_blocked",
                            "[BIL] 已清空 theseus2 UP主分享好物反序列化数据"
                        )
                    }
                }
                installed++
            }.onFailure { throwable ->
                environment.logError(
                    "merch_theseus2_register",
                    "[BIL] theseus2 商品模块 Hook 注册失败: $throwable"
                )
            }
        }

        if (installed == 0) {
            return FeatureInstallResult.Skipped("missing:$COMPONENT_CLASS")
        }
        return FeatureInstallResult.Installed(installed)
    }

    internal data class Theseus2SerializerAccess(
        val serializerClass: Class<*>,
        val deserialize: Method,
        val emptyData: Any
    )

    internal fun resolveTheseus2Serializer(loader: ClassLoader): Theseus2SerializerAccess? {
        val serializerClass = KavaMemberLookup.classOrNull(loader, THESEUS2_SERIALIZER_CLASS) ?: return null
        val dataClass = KavaMemberLookup.classOrNull(loader, THESEUS2_DATA_CLASS) ?: return null
        val decoderClass = KavaMemberLookup.classOrNull(loader, DECODER_CLASS) ?: return null
        val deserialize = KavaMemberLookup.declaredMethods(serializerClass) { method ->
            method.name == "deserialize" &&
                !Modifier.isStatic(method.modifiers) &&
                !Modifier.isAbstract(method.modifiers) &&
                method.parameterTypes.contentEquals(arrayOf(decoderClass)) &&
                method.returnType != Void.TYPE &&
                !method.returnType.isPrimitive
        }.singleOrNull() ?: return null
        val emptyData = runCatching {
            KavaMemberLookup.constructorOrNull(dataClass)?.newInstance()
        }.getOrNull() ?: return null
        return Theseus2SerializerAccess(serializerClass, deserialize, emptyData)
    }

    internal fun resolveGetRoot(entryClass: Class<*>): Method? {
        val cached = getRootCache[entryClass] ?: run {
            val resolved: Any = KavaMemberLookup.inheritedMethodOrNull(entryClass, "getRoot")
                ?.takeIf { !Modifier.isStatic(it.modifiers) }
                ?: MISSING_GET_ROOT
            if (getRootCache.size < MAX_VIEW_ENTRY_CACHE) {
                getRootCache.putIfAbsent(entryClass, resolved)
            }
            resolved
        }
        return cached as? Method
    }

    private fun collapse(view: View) {
        view.visibility = View.GONE
        view.layoutParams?.let { params ->
            if (params.height != 0) {
                params.height = 0
                view.requestLayout()
            }
        }
    }

    companion object {
        const val ID = "merchandise"
        private const val TARGET_PACKAGE = "tv.danmaku.bili"
        const val HOOK_CREATE_VIEW_ENTRY = "merchandise.create_view_entry"
        const val HOOK_THESEUS2_DESERIALIZE = "merchandise.theseus2.deserialize"
        private const val MAX_VIEW_ENTRY_CACHE = 64
        private val MISSING_GET_ROOT = Any()
        private const val COMPONENT_CLASS =
            "com.bilibili.ship.theseus.united.page.intro.module.merchandise.MerchandiseComponent"
        internal const val THESEUS2_DATA_CLASS =
            "com.bilibili.ship.theseus2.united.page.intro.module.merchandise.MerchandiseData"
        internal const val THESEUS2_SERIALIZER_CLASS =
            "com.bilibili.ship.theseus2.united.page.intro.module.merchandise.MerchandiseData\$\$serializer"
        private const val DECODER_CLASS = "kotlinx.serialization.encoding.Decoder"
    }
}
