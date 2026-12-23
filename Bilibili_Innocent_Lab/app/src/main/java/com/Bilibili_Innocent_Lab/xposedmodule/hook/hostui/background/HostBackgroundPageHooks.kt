// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.background

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.FollowFeedPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.HookEnvironment
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.CommentComposeViewAccess
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.commentOwnerActivity
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.chrome.matchesComposeName
import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.common.HostSystemBarsAppearance
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.HostThreadGuard
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup

internal object HostBackgroundPageHooks {
    fun install(environment: HookEnvironment, pages: HostBackgroundPages, followFeedPoints: FollowFeedPoints? = null,
        includeOpus: Boolean = true): Int {
        val loader = environment.classLoader ?: return 0
        val nativeCount = installNative(environment, pages)
        val fragment = KavaMemberLookup.classOrNull(loader, "androidx.fragment.app.Fragment") ?: return nativeCount
        // 框架分发点不依赖子类调用 super.onViewCreated；部分 Toolbar 页面会截断父回调。
        val created = KavaMemberLookup.methodOrNull(fragment, "performViewCreated")
            ?: KavaMemberLookup.methodOrNull(fragment, "onViewCreated", View::class.java, Bundle::class.java) ?: return nativeCount
        val getView = KavaMemberLookup.methodOrNull(fragment, "getView") ?: return nativeCount
        environment.registrar.exact("host_background.page", created.declaringClass, created.name, *created.parameterTypes) {
            after {
                if (hasThrowable) return@after
                val type = instance?.javaClass ?: return@after
                var current: Class<*>? = type
                var kind: HostBackgroundPagePolicy.Kind? = null
                while (current != null && kind == null) {
                    kind = HostBackgroundPagePolicy.kind(current.name)
                    current = current.superclass
                }
                val pageKind = kind ?: return@after
                val root = (if (created.parameterCount == 0) getView.invoke(instance) else argOrNull(0)) as? ViewGroup ?: return@after
                // 等子类 onViewCreated 和宿主 Fragment 事务完成，适配器尚无内容也能铺背景。
                root.post { HostThreadGuard.run("host.background.page.post") { pages.attach(root, pageKind) } }
            }
        }
        var count = nativeCount + 1
        val recycler = KavaMemberLookup.classOrNull(loader, "androidx.recyclerview.widget.RecyclerView")
        val attached = recycler?.let { KavaMemberLookup.methodOrNull(it, "onAttachedToWindow") }
        if (attached != null) {
            environment.registrar.exact("host_background.list_attached", attached.declaringClass, attached.name, *attached.parameterTypes) {
                after {
                    if (hasThrowable) return@after
                    val list = instance as? ViewGroup ?: return@after
                    list.post {
                        HostThreadGuard.run("host.background.list.post") {
                            if (list.isAttachedToWindow) pages.attachHomeList(list)
                        }
                    }
                }
            }
            count++
        }
        return count + (if (includeOpus) installOpusBackground(environment, followFeedPoints) else 0) +
            installCommentLayers(environment, pages) + installCommentSectionBackground(environment) + installComposeTheme(environment, pages) + installCompose(environment)
    }

    /** 图文正文和段落间距共用颜色入口；保留引用底色、按压态及所有 ItemOffsets。 */
    internal fun installOpusBackground(environment: HookEnvironment, followFeedPoints: FollowFeedPoints?): Int {
        val loader = environment.classLoader ?: return 0
        val access = HostOpusBackgroundAccess.resolve(loader, followFeedPoints) ?: return 0
        val color = access.color
        environment.registrar.exact("host_background.opus_fill", color.declaringClass, color.name, *color.parameterTypes) {
            after {
                if (hasThrowable) return@after
                val view = argOrNull(2) as? View ?: return@after
                if (HostBackgroundPages.kind(view) != HostBackgroundPagePolicy.Kind.OPUS || view.isPressed) return@after
                val item = argOrNull(1) ?: return@after
                if (!access.accepts(instance, item)) return@after
                val fill = result as? Int ?: return@after
                if (HostBackgroundPagePolicy.neutral(fill or Color.BLACK)) result = Color.TRANSPARENT
            }
        }
        return 1
    }

    private fun installCommentSectionBackground(environment: HookEnvironment): Int {
        val loader = environment.classLoader ?: return 0
        val layer = KavaMemberLookup.classOrNull(loader, "com.bilibili.app.comment3.ui.view.CommentDetailLayer") ?: return 0
        val recycler = KavaMemberLookup.classOrNull(loader, "androidx.recyclerview.widget.RecyclerView") ?: return 0
        val decoration = KavaMemberLookup.classOrNull(loader, "androidx.recyclerview.widget.RecyclerView\$ItemDecoration") ?: return 0
        val comment = KavaMemberLookup.classOrNull(loader, "com.bilibili.app.comment3.data.model.CommentItem") ?: return 0
        val rawHeader = KavaMemberLookup.classOrNull(loader, "com.bilibili.app.comment3.data.model.r")
        val commentPackage = comment.name.substringBeforeLast('.', "")
        val commentSuper = comment.superclass?.takeIf { it != Any::class.java }
        // 从内容层字段取得当前版本的装饰器类型，不绑定混淆后的装饰器类名；
        // 9.06–9.22 中 comment3.data.model.r 已被复用为富文本子类（继承 model.l$a），
        // 绝非分区标题模型，因此必须核验它与 CommentItem 共享合法列表基类且不属于内部类分支，否则走结构匹配。
        val type = KavaMemberLookup.declaredFields(layer).map { it.type }.distinct().singleOrNull { decoration.isAssignableFrom(it) } ?: return 0
        val methods = KavaMemberLookup.declaredMethods(type) {
            val parameters = it.parameterTypes
            java.lang.reflect.Modifier.isPrivate(it.modifiers) && it.returnType == Void.TYPE && parameters.size == 5 &&
                parameters[0] == Canvas::class.java && parameters[1] == recycler && parameters[2] == View::class.java &&
                parameters[3] == parameters[4] && parameters[3].isAssignableFrom(comment)
        }
        for (method in methods) {
            val itemParamType = method.parameterTypes[4]
            val header = rawHeader?.takeIf { candidate ->
                val superClass = candidate.superclass
                !comment.isAssignableFrom(candidate) &&
                    itemParamType.isAssignableFrom(candidate) &&
                    candidate.enclosingClass == null &&
                    (superClass == null || !superClass.name.contains('$')) &&
                    if (commentSuper != null) commentSuper.isAssignableFrom(candidate)
                    else superClass == Any::class.java
            }
            environment.registrar.exact("host_background.comment_section.${method.name}", type, method.name, *method.parameterTypes) {
                before {
                    val list = argOrNull(1) as? View ?: return@before
                    if (HostBackgroundPages.kind(list) != HostBackgroundPagePolicy.Kind.COMMENT) return@before
                    // 仅主评论 → 相关回复标题的分区：宿主直接画 10dp Bg3 矩形，间距由 getItemOffsets 保留。
                    // 相同形状的细线助手在该分区不执行；其他行的细线、楼中楼圆角与高亮仍走宿主绘制。
                    val prev = argOrNull(3) ?: return@before
                    val next = argOrNull(4) ?: return@before
                    if (!comment.isInstance(prev)) return@before
                    val isSectionHeader = if (header != null) {
                        header.isInstance(next)
                    } else {
                        !comment.isInstance(next) &&
                            ((commentPackage.isNotEmpty() && next.javaClass.name.startsWith("$commentPackage.")) ||
                                (commentSuper != null && commentSuper.isInstance(next)))
                    }
                    if (isSectionHeader) result = null
                }
            }
        }
        return methods.size
    }

    private fun installComposeTheme(environment: HookEnvironment, pages: HostBackgroundPages): Int {
        if (!pages.requiresNight) return 0
        val loader = environment.classLoader ?: return 0
        val access = CommentComposeViewAccess.resolve(loader) ?: return 0
        val composer = KavaMemberLookup.classOrNull(loader, "androidx.compose.runtime.Composer")
        val activities = java.util.concurrent.ConcurrentHashMap<Class<*>, Boolean>()
        val packages = listOf(
            "com.bilibili.compose.theme" to "host_background.compose_night",
            "kntr.common.bilitheme" to "host_background.compose_night.kntr"
        )
        var registered = 0
        for ((pkg, hookId) in packages) {
            registered += runCatching {
                val owner = KavaMemberLookup.classOrNull(loader, "$pkg.BiliThemeKt") ?: return@runCatching 0
                val strategy = KavaMemberLookup.classOrNull(loader, "$pkg.ThemeStrategy") ?: return@runCatching 0
                // 安装发生在 Application.attach；这里只解析字段，不能触发依赖 Foundation 的主题枚举初始化。
                val night = KavaMemberLookup.fieldOrNull(strategy, "ForceNight") ?: return@runCatching 0
                val method = KavaMemberLookup.declaredMethods(owner) {
                    it.name == "BiliTheme" && it.parameterCount == 6 && it.parameterTypes[0] == strategy
                }.singleOrNull() ?: KavaMemberLookup.declaredMethods(owner) {
                    it.name == "BiliTheme" && !it.name.endsWith("\$default") && it.parameterCount >= 4 &&
                        it.parameterTypes[0] == strategy &&
                        (composer == null || composer in it.parameterTypes) &&
                        it.parameterTypes.takeLast(2) == listOf(Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!)
                }.singleOrNull() ?: return@runCatching 0
                val composerIdx = if (composer != null) method.parameterTypes.indexOf(composer).takeIf { it >= 0 } ?: 3 else 3
                val changedIdx = method.parameterCount - 2
                val defaultsIdx = method.parameterCount - 1
                environment.registrar.exact(hookId, method.declaringClass, method.name, *method.parameterTypes) {
                    before {
                        val defaults = argOrNull(defaultsIdx) as? Int ?: return@before
                        if (defaults and 1 == 0 && (argOrNull(0) as? Enum<*>)?.name != "FollowApp") return@before
                        val composerArg = argOrNull(composerIdx) ?: return@before
                        val view = runCatching { access.read(composerArg) }.getOrNull() ?: return@before
                        if (HostBackgroundPages.protectedAncestor(view)) return@before
                        val activity = commentOwnerActivity(view.context) ?: return@before
                        if (activity.packageName != "tv.danmaku.bili") return@before
                        if (!activities.getOrPut(activity.javaClass) {
                                HostBackgroundPagePolicy.nativeActivity(generateSequence(activity.javaClass as Class<*>?) { it.superclass }.map { it.name }.toList(), activity.packageName)
                            }) return@before
                        // FollowApp 的 Compose 状态流可能仍缓存日间色；显式指定夜空页面主题，不写宿主偏好。
                        args[0] = night.get(null) ?: return@before
                        args[changedIdx] = (argOrNull(changedIdx) as? Int ?: 0) and 14.inv()
                        args[defaultsIdx] = defaults and 1.inv()
                    }
                }
                1
            }.getOrElse {
                environment.logError("host_background_compose_night_error", "[BIL] Compose 夜空主题接入失败($pkg): $it")
                0
            }
        }
        return registered
    }

    private fun installCommentLayers(environment: HookEnvironment, pages: HostBackgroundPages): Int {
        val loader = environment.classLoader ?: return 0
        var count = 0
        for (name in listOf("CommentMainLayer", "CommentDetailLayer", "CommentDialogLayer")) {
            val layer = KavaMemberLookup.classOrNull(loader, "com.bilibili.app.comment3.ui.view.$name") ?: continue
            // 三种内容层均以无参 View getter 返回 binding 根容器，不依赖混淆字段名。
            val root = KavaMemberLookup.declaredMethods(layer, makeAccessible = true) {
                it.parameterCount == 0 && it.returnType == View::class.java
            }.singleOrNull() ?: continue
            for (constructor in KavaMemberLookup.declaredConstructors(layer)) {
                environment.registrar.constructor("host_background.comment_layer.$name.${constructor.parameterCount}", constructor) {
                    after {
                        if (hasThrowable) return@after
                        val view = runCatching { root.invoke(instance) }.getOrNull() as? ViewGroup ?: return@after
                        view.post {
                            HostThreadGuard.run("host.background.comment.post") {
                                pages.attach(view, HostBackgroundPagePolicy.Kind.COMMENT)
                            }
                        }
                    }
                }
                count++
            }
        }
        return count
    }

    private fun installNative(environment: HookEnvironment, pages: HostBackgroundPages): Int {
        val resume = KavaMemberLookup.methodOrNull(Activity::class.java, "onPostResume") ?: return 0
        val activities = java.util.concurrent.ConcurrentHashMap<Class<*>, Boolean>()
        val mediaDetails = java.util.concurrent.ConcurrentHashMap<Class<*>, Boolean>()
        environment.registrar.exact("host_background.native_page", resume.declaringClass, resume.name, *resume.parameterTypes) {
            after {
                if (hasThrowable) return@after
                val activity = instance as? Activity ?: return@after
                if (activity.packageName != "tv.danmaku.bili") return@after
                val supported = activities.getOrPut(activity.javaClass) {
                    val names = generateSequence(activity.javaClass as Class<*>?) { it.superclass }.map { it.name }.toList()
                    HostBackgroundPagePolicy.nativeActivity(names, activity.packageName)
                }
                if (!supported) return@after
                val mediaDetail = mediaDetails.getOrPut(activity.javaClass) {
                    HostBackgroundPagePolicy.mediaDetailActivity(generateSequence(activity.javaClass as Class<*>?) { it.superclass }
                        .map { it.name }.toList())
                }
                val root = activity.window?.decorView as? ViewGroup ?: return@after
                HostThreadGuard.run("host.background.native.resume") {
                    val window = activity.window
                    if (mediaDetail) {
                        pages.attach(root, HostBackgroundPagePolicy.Kind.NATIVE, window)
                        return@run
                    }
                    // 非沉浸式旧页面的 Decor 背景会避开不透明系统栏；先让窗口取消这块白色占位。
                    if (Build.VERSION.SDK_INT < 35) {
                        @Suppress("DEPRECATION")
                        if (HostBackgroundPagePolicy.systemBarNeedsTransparency(window.statusBarColor)) window.statusBarColor = Color.TRANSPARENT
                        @Suppress("DEPRECATION")
                        if (HostBackgroundPagePolicy.systemBarNeedsTransparency(window.navigationBarColor)) window.navigationBarColor = Color.TRANSPARENT
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        window.isStatusBarContrastEnforced = false
                        window.isNavigationBarContrastEnforced = false
                    }
                    // 窗口原点涵盖状态栏和原生工具栏，避免窗口白底透出；夜空预设的系统栏文字保持可读。
                    if (pages.requiresNight) {
                        HostSystemBarsAppearance.applySystemBars(
                            view = root,
                            lightStatusBars = false,
                            lightNavigationBars = false
                        )
                    }
                    pages.attach(root, HostBackgroundPagePolicy.Kind.NATIVE, window)
                }
            }
        }
        return 1
    }

    /** 已接入页的纯色底板透出壁纸；媒体子树、描边和小型控件保持原样。 */
    private fun installCompose(environment: HookEnvironment): Int = runCatching {
        val loader = environment.classLoader ?: return@runCatching 0
        val access = HostComposeDrawScopeAccess.resolve(loader) ?: return@runCatching 0
        val colorSources = listOf(
            "com.bilibili.compose.theme.BiliColors" to "host_background.compose_color",
            "kntr.common.bilitheme.BiliColors" to "host_background.compose_color.kntr"
        ).mapNotNull { (className, hookId) ->
            runCatching {
                val colorsClass = KavaMemberLookup.classOrNull(loader, className) ?: return@runCatching null
                val method = KavaMemberLookup.declaredMethods(colorsClass) {
                    matchesComposeName(it.name, "getBg1") && it.parameterCount == 0 && it.returnType == Long::class.javaPrimitiveType
                }.singleOrNull() ?: return@runCatching null
                hookId to method
            }.getOrNull()
        }
        if (colorSources.isEmpty()) return@runCatching 0
        val backgroundColors = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
        val fillTypes = java.util.concurrent.ConcurrentHashMap<Class<*>, Boolean>()
        data class DrawPage(val width: Int, val height: Int, val density: Float, val native: Boolean, val preserveCards: Boolean)
        val scopes = ThreadLocal.withInitial { java.util.ArrayDeque<DrawPage>() }
        var installedCount = 0
        for ((hookId, bg) in colorSources) {
            environment.registrar.exact(hookId, bg.declaringClass, bg.name, *bg.parameterTypes) {
                after { if (!hasThrowable) (result as? Long)?.let { backgroundColors.add(it) } }
            }
            installedCount++
        }
        environment.registrar.exact("host_background.compose_scope", access.dispatch.declaringClass, access.dispatch.name, *access.dispatch.parameterTypes) {
            before {
                val node = instance as? View
                val kind = node?.let(HostBackgroundPages::kind)
                val supported = node != null && kind != null && kind != HostBackgroundPagePolicy.Kind.DYNAMIC && !HostBackgroundPages.protectedAncestor(node)
                val preserveCards = node?.let { commentOwnerActivity(it.context) }?.javaClass?.name ==
                    HostBackgroundPagePolicy.SIDE_CENTER_ACTIVITY
                scopes.get()?.push(DrawPage(if (supported) node.width else 0, if (supported) node.height else 0,
                    node?.resources?.displayMetrics?.density ?: 1f,
                    kind == HostBackgroundPagePolicy.Kind.NATIVE || kind == HostBackgroundPagePolicy.Kind.COMMENT, preserveCards))
            }
            after {
                val stack = scopes.get() ?: return@after
                if (stack.isNotEmpty()) stack.pop()
                if (stack.isEmpty()) scopes.remove()
            }
        }
        environment.registrar.exact("host_background.compose_fill", access.draw.declaringClass, access.draw.name, *access.draw.parameterTypes) {
            before {
                val page = scopes.get()?.peek() ?: return@before
                // SrcOver=3；遮罩的 DstIn 等混合方式不能按页面底板跳过。
                if (page.width == 0 || argOrNull(3) != 1f || argOrNull(5) != null || argOrNull(6) != 3) return@before
                val style = argOrNull(4)?.javaClass ?: return@before
                // Fill 在宿主中会被混淆；它是无实例字段的单例，Stroke 则携带线宽等实例字段。
                if (!fillTypes.getOrPut(style) {
                        val fields = KavaMemberLookup.declaredFieldsOrNull(style)
                        style.superclass == access.draw.parameterTypes[4] &&
                            fields != null && fields.all { java.lang.reflect.Modifier.isStatic(it.modifiers) }
                    }) return@before
                val color = argOrNull(0) as? Long ?: return@before
                // 侧边中心用 Bg2 铺页面，Bg1 绘制内容面板：圆角顶盖和矩形正文是独立节点。
                // 必须一起保留 Bg1，否则只剩白色顶盖，正文和底部填充被壁纸挖空。
                if (page.preserveCards && color in backgroundColors) return@before
                val packed = argOrNull(2) as? Long ?: return@before
                val width = Float.fromBits((packed ushr 32).toInt())
                val height = Float.fromBits(packed.toInt())
                if (color !in backgroundColors && !(page.native && HostBackgroundPagePolicy.nativeComposePanel(color, height, page.density))) return@before
                if (!HostBackgroundPagePolicy.pageRectangle(width, height, page.width)) return@before
                val y = instance?.let(access::translationY) ?: Float.NaN
                if (!HostBackgroundPagePolicy.fixedEdgeChrome(height, page.height, page.density, y)) result = null
            }
        }
        return installedCount + 2
    }.getOrElse {
        environment.logError("host_background_compose_error", "[BIL] Compose 页面背景接入失败: $it")
        0
    }
}
