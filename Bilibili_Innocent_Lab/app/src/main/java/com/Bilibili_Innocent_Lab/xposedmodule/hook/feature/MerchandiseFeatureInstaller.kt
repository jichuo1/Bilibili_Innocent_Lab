package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.content.Context
import android.view.View
import android.view.ViewGroup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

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
        val owner = KavaMemberLookup.classOrNull(environment.classLoader, COMPONENT_CLASS)
            ?: return FeatureInstallResult.Skipped("missing:$COMPONENT_CLASS")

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
        return FeatureInstallResult.Installed()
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
        private const val MAX_VIEW_ENTRY_CACHE = 64
        private val MISSING_GET_ROOT = Any()
        private const val COMPONENT_CLASS =
            "com.bilibili.ship.theseus.united.page.intro.module.merchandise.MerchandiseComponent"
    }
}
