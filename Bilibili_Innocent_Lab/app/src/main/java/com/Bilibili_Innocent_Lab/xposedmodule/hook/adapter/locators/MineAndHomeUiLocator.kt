// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.locators

import android.os.Bundle
import android.view.Menu
import android.view.MenuInflater
import android.view.View
import android.widget.TextView
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.BannerPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.BottomBarPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.DynamicTabsPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.FullNumberPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HomeComponentPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HomeTabPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HomeTopBarPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.HookPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.MineAccountMinePoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.MineComponentPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.MineEntryPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.MineVipPoint
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.StoryFeedPoints
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.HomeTabResourceAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.KotlinDefaultWordsLocator
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.classOf
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isAbstract
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isFinal
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isPublic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isStatic
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.ref.isSubclassOf
import java.lang.reflect.Field
import java.lang.reflect.Method

/** 我的页、首页顶栏/Tab/底栏/组件/Banner、动态页签、完整数字与 Story 竖屏流定位器。 */
internal object MineAndHomeUiLocator {

    internal const val HOME_MENU_ITEM_CLASS = "com.bilibili.lib.homepage.startdust.menu.a"
    internal const val HOME_TOP_RIGHT_LAMBDA_CLASS = "tv.danmaku.bili.home.components.topbar.TopRightComponent\$initTopRight\$1\$1"
    internal const val HOME_TOP_BAR_MORE_LAMBDA_CLASS = "tv.danmaku.bili.home.components.topbar.TopBarComponent\$initTopMore\$1\$1"
    internal val HOME_TOP_RIGHT_LAMBDA_CANDIDATES = listOf(HOME_TOP_RIGHT_LAMBDA_CLASS, HOME_TOP_BAR_MORE_LAMBDA_CLASS)
    internal val HOME_BASE_FRAGMENT_CANDIDATES = listOf("tv.danmaku.bili.ui.main2.basic.BaseMainFrameFragment")
    internal val HOME_MAIN_FRAGMENT_CANDIDATES = listOf("tv.danmaku.bili.ui.main2.MainFragment")
    internal val HOME_DEFAULT_WORD_CLASS_CANDIDATES = setOf("com.bilibili.app.comm.list.common.api.d", "com.bilibili.app.comm.list.common.api.b")
    internal val HOME_TOP_BAR_CANDIDATES = listOf(HOME_MENU_ITEM_CLASS) + HOME_TOP_RIGHT_LAMBDA_CANDIDATES + HOME_BASE_FRAGMENT_CANDIDATES + HOME_MAIN_FRAGMENT_CANDIDATES
    internal const val MINE_FRAGMENT_CLASS = "tv.danmaku.bili.ui.main2.mine.HomeUserCenterFragment"
    internal const val MINE_VIP_MANAGER_CLASS = "tv.danmaku.bili.ui.main2.mine.modularvip.MineVipModuleManager"
    internal const val DYNAMIC_MEDIATOR_FRAGMENT_CLASS = "com.bilibili.bplus.followinglist.home.mediator.MediatorFragment"
    internal const val DYNAMIC_MEDIATOR_TAB_CLASS = "com.bilibili.bplus.followinglist.home.mediator.MediatorTabLayout"
    internal const val KNTR_NUMBER_FORMAT_CLASS = "kntr.base.localization.NumberFormat_androidKt"
    internal val FULL_NUMBER_CLASS_CANDIDATES = listOf(
        "com.bilibili.base.util.NumberFormat", "com.bilibili.n9.util.NumberFormat",
        "com.bilibili.lib.utils.NumberFormat", KNTR_NUMBER_FORMAT_CLASS
    )
    internal val HOME_FRAGMENT_V2_CLASS_CANDIDATES = listOf("tv.danmaku.bili.ui.main2.HomeFragmentV2")
    internal val HOME_TAB_RESOURCE_CLASS_CANDIDATES = listOf("tv.danmaku.bili.ui.main2.resource.y", "tv.danmaku.bili.ui.main2.resource.z")
    internal const val HOST_FRAGMENT_CLASS = "androidx.fragment.app.Fragment"
    internal val MINE_MENU_GROUP_CLASS_CANDIDATES = listOf("com.bilibili.lib.homepage.mine.MenuGroupV2", "com.bilibili.lib.homepage.mine.MenuGroup")
    internal val MINE_MENU_ITEM_CLASS_CANDIDATES = listOf("com.bilibili.lib.homepage.mine.MenuGroupV2\$Item", "com.bilibili.lib.homepage.mine.MenuGroup\$Item")
    internal const val STORY_FEED_RESPONSE_CLASS = "com.bilibili.video.story.api.StoryFeedResponse"
    internal const val STORY_DETAIL_CLASS = "com.bilibili.video.story.StoryDetail"
    internal const val STORY_PAGER_PLAYER_CLASS = "com.bilibili.video.story.player.StoryPagerPlayer"
    internal val BOTTOM_TAB_HOST_CLASS_CANDIDATES = listOf("com.bilibili.lib.homepage.widget.TabHost")

    private const val ACCOUNT_MINE_CLASS = "tv.danmaku.bili.ui.main2.api.AccountMine"
    private const val MENU_GROUP_CLASS = "com.bilibili.lib.homepage.mine.MenuGroup"
    private const val MENU_ITEM_CLASS = "com.bilibili.lib.homepage.mine.MenuGroup\$Item"

    internal fun locateMineEntry(
        loader: ClassLoader, allowModuleInstance: Boolean = false, verifiedModuleBuild: HookPoint? = null
    ): MineEntryPoint? = runCatching {
        val fragment = KavaMemberLookup.classOrNull(loader, MINE_FRAGMENT_CLASS) ?: return@runCatching null
        val accountMine = KavaMemberLookup.classOrNull(loader, ACCOUNT_MINE_CLASS) ?: return@runCatching null
        val itemClass = KavaMemberLookup.classOrNull(loader, MENU_ITEM_CLASS) ?: return@runCatching null

        val staticBuilds = KavaMemberLookup.declaredMethods(fragment, makeAccessible = true) {
            it.isStatic && it.returnType == Void.TYPE && it.parameterTypes.contentEquals(arrayOf(fragment, accountMine))
        }
        val moduleInstance = staticBuilds.isEmpty()
        val builds = if (moduleInstance) {
            if (!allowModuleInstance) return@runCatching null
            listOf(resolveModuleBuildMethod(fragment, accountMine, verifiedModuleBuild) ?: return@runCatching null)
        } else staticBuilds

        val menuGroupClass = KavaMemberLookup.classOrNull(loader, MENU_GROUP_CLASS)
        val groups = selectMenuGroupListField(fragment, menuGroupClass)
            ?: return@runCatching null
        val adapter = KavaMemberLookup.declaredFields(fragment, makeAccessible = true) {
            !it.isStatic && it.type.hasSuperclassNamed("androidx.recyclerview.widget.RecyclerView\$Adapter")
        }.singleOrNull()
        val clickOwners = (listOf("$MINE_FRAGMENT_CLASS\$e", "$MINE_FRAGMENT_CLASS\$i") + fragment.declaredClasses.map { it.name }).distinct()
        val click = loader.loadClasses(clickOwners).mapNotNull { c ->
            c.uniqueMethod(includeSupers = false) {
                !it.isStatic && !it.isSynthetic && it.returnType == Void.TYPE &&
                    it.parameterTypes.contentEquals(arrayOf(itemClass)) && (!moduleInstance || (it.isPublic && it.isFinal))
            }
        }.firstOrNull() ?: return@runCatching null

        MineEntryPoint(builds.map { it.toHookPoint() }, groups.name, adapter?.name, click.toHookPoint())
    }.getOrNull()

    /**
     * 9.25.0 起 HomeUserCenterFragment 新增非 final 的 List 字段（如 d0），而菜单分组列表保持 final（如 j1）。
     * 单字段先排除显式不兼容泛型参数；多字段优先泛型精确匹配 MenuGroup（多命中时再按 final 消歧），
     * 其次在未声明冲突泛型的唯一 final List 字段中消歧；仍歧义则失败封闭。
     */
    internal fun selectMenuGroupListField(fragment: Class<*>, menuGroupClass: Class<*>?): Field? {
        val listFields = KavaMemberLookup.declaredFields(fragment, makeAccessible = true) {
            !it.isStatic && it.type isSubclassOf classOf<List<*>>()
        }
        if (listFields.isEmpty()) return null
        fun genericCompatible(field: Field, target: Class<*>): Boolean {
            val arg = field.genericType.singleTypeArgRawClass()
            return arg == null || arg == Any::class.java || arg == target
        }
        if (listFields.size == 1) {
            val only = listFields.single()
            if (menuGroupClass != null && !genericCompatible(only, menuGroupClass)) return null
            return only
        }
        if (menuGroupClass != null) {
            val genericMatches = listFields.filter { it.genericType.singleTypeArgRawClass() == menuGroupClass }
            genericMatches.singleOrNull()?.let { return it }
            if (genericMatches.isNotEmpty()) {
                return genericMatches.filter { it.isFinal }.singleOrNull()
            }
            return listFields.filter { it.isFinal && genericCompatible(it, menuGroupClass) }.singleOrNull()
        }
        return listFields.filter { it.isFinal }.singleOrNull()
    }

    private fun resolveModuleBuildMethod(
        fragment: Class<*>, accountMine: Class<*>, verifiedModuleBuild: HookPoint?
    ): Method? {
        val (oneArg, twoArg) = moduleMenuBuilders(fragment, accountMine).partition { it.parameterCount == 1 }
        return when {
            oneArg.size == 1 -> oneArg.single()
            oneArg.isEmpty() && twoArg.size == 1 -> twoArg.single()
            else -> (oneArg + twoArg).singleOrNull { it.toHookPoint() == verifiedModuleBuild }
        }
    }

    private fun moduleMenuBuilders(fragment: Class<*>, accountMine: Class<*>): List<Method> =
        KavaMemberLookup.declaredMethods(fragment, makeAccessible = true) {
            it.isPublic && it.isFinal && !it.isStatic && !it.isSynthetic && it.returnType == Void.TYPE &&
                (it.parameterTypes.contentEquals(arrayOf(accountMine)) || it.parameterTypes.contentEquals(arrayOf(accountMine, classOf<Boolean>())))
        }

    internal fun ambiguousModuleMenu(loader: ClassLoader): Boolean {
        val fragment = KavaMemberLookup.classOrNull(loader, MINE_FRAGMENT_CLASS) ?: return false
        val account = KavaMemberLookup.classOrNull(loader, ACCOUNT_MINE_CLASS) ?: return false
        val builders = moduleMenuBuilders(fragment, account)
        val singleArg = builders.count { it.parameterCount == 1 }
        return singleArg > 1 || (singleArg == 0 && builders.size > 1)
    }

    internal fun locateMineVip(loader: ClassLoader): MineVipPoint? = runCatching {
        val fragment = KavaMemberLookup.classOrNull(loader, MINE_FRAGMENT_CLASS) ?: return@runCatching null
        val manager = KavaMemberLookup.classOrNull(loader, MINE_VIP_MANAGER_CLASS) ?: return@runCatching null
        val viewBinding = KavaMemberLookup.classOrNull(loader, "androidx.viewbinding.ViewBinding")?.takeIf { it.isInterface } ?: return@runCatching null
        val onResume = fragment.uniqueMethod(includeSupers = false) { !it.isStatic && it.name == "onResume" && it.parameterCount == 0 && it.returnType == Void.TYPE }
            ?: return@runCatching null
        val managerField = KavaMemberLookup.declaredFields(fragment, makeAccessible = true) { !it.isStatic && it.type isSubclassOf manager }.singleOrNull()
            ?: return@runCatching null
        val bindingField = KavaMemberLookup.declaredFields(manager, makeAccessible = true) { !it.isStatic && viewBinding.isAssignableFrom(it.type) }.singleOrNull()
            ?: return@runCatching null
        val rootGetters = KavaMemberLookup.declaredMethods(bindingField.type, makeAccessible = true) {
            !it.isStatic && !it.isAbstract && it.name == "getRoot" && it.parameterCount == 0 && it.returnType isSubclassOf classOf<View>()
        }
        val rootGetter = rootGetters.filterNot(Method::isBridge).ifEmpty { rootGetters }.singleOrNull() ?: return@runCatching null
        MineVipPoint(onResume.toHookPoint().copy(viewField = managerField.name), bindingField.name, rootGetter.toHookPoint())
    }.getOrNull()

    internal fun locateMineAccountMinePoints(loader: ClassLoader, verifiedModuleBuild: HookPoint? = null): MineAccountMinePoints? = runCatching {
        val fragment = KavaMemberLookup.classOrNull(loader, MINE_FRAGMENT_CLASS) ?: return@runCatching null
        val accountMine = KavaMemberLookup.classOrNull(loader, ACCOUNT_MINE_CLASS) ?: return@runCatching null
        val group = KavaMemberLookup.classOrNull(loader, MENU_GROUP_CLASS) ?: return@runCatching null
        val item = KavaMemberLookup.classOrNull(loader, MENU_ITEM_CLASS) ?: return@runCatching null
        val builds = KavaMemberLookup.declaredMethods(fragment, makeAccessible = true) {
            it.isStatic && it.returnType == Void.TYPE && it.parameterTypes.contentEquals(arrayOf(fragment, accountMine))
        }.map { it.toHookPoint() }.ifEmpty {
            listOfNotNull(resolveModuleBuildMethod(fragment, accountMine, verifiedModuleBuild)?.toHookPoint())
        }
        if (builds.isEmpty()) return@runCatching null

        fun fieldName(owner: Class<*>, pred: (Field) -> Boolean) = KavaMemberLookup.firstDeclaredFieldOrNull(owner, makeAccessible = true, pred)?.name
        val sections = fieldName(accountMine) { it.name == "sectionListV2" && it.type isSubclassOf classOf<List<*>>() }
            ?: fieldName(accountMine) { it.name.startsWith("sectionListV2") && it.type isSubclassOf classOf<List<*>>() } ?: return@runCatching null
        val groupItems = fieldName(group) {
            !it.isStatic && !it.isFinal && it.type isSubclassOf classOf<List<*>>() && it.genericType.singleTypeArgRawClass()?.name == MENU_ITEM_CLASS
        } ?: return@runCatching null
        val itemTitle = fieldName(item) { it.name == "title" && it.type == classOf<String>() } ?: return@runCatching null

        MineAccountMinePoints(
            buildMethods = builds, accountMineClass = ACCOUNT_MINE_CLASS, sectionListV2Field = sections,
            groupClass = MENU_GROUP_CLASS, groupTitleField = fieldName(group) { it.name == "title" && it.type == classOf<String>() },
            groupItemListField = groupItems, itemClass = MENU_ITEM_CLASS, itemTitleField = itemTitle,
            itemIdField = fieldName(item) { it.name == "id" },
            itemUriField = fieldName(item) { it.name == "uri" && it.type == classOf<String>() },
            itemVisibleField = fieldName(item) { it.name == "visible" },
            itemLocalShowField = fieldName(item) { it.name == "localShow" },
            liveTipField = fieldName(accountMine) { it.name == "liveTip" },
            vipSectionRightField = fieldName(accountMine) { it.name == "vipSectionRight" },
            sectionButtonField = fieldName(group) { it.name == "button" }
        )
    }.getOrNull()

    internal fun locateMineComponents(loader: ClassLoader, mineEntry: MineEntryPoint? = null): MineComponentPoints? = runCatching {
        val lists = loader.collectHookPoints(MINE_MENU_GROUP_CLASS_CANDIDATES) { _, m ->
            m.name == "getItemList" && m.parameterCount == 0 && (m.returnType isSubclassOf classOf<List<*>>()) && !m.isStatic
        }
        val titles = loader.collectHookPoints(MINE_MENU_ITEM_CLASS_CANDIDATES) { _, m ->
            m.name == "getTitle" && m.parameterCount == 0 && m.returnType == classOf<String>() && !m.isStatic
        }
        fun itemGetter(name: String, reqStr: Boolean) = loader.collectHookPoints(MINE_MENU_ITEM_CLASS_CANDIDATES) { _, m ->
            m.name == name && m.parameterCount == 0 && !m.isStatic && m.returnType != Void.TYPE && (!reqStr || m.returnType == classOf<String>())
        }
        val groupTitles = loader.collectHookPoints(MINE_MENU_GROUP_CLASS_CANDIDATES) { _, m ->
            m.name == "getTitle" && m.parameterCount == 0 && !m.isStatic && m.returnType == classOf<String>()
        }
        val legacy = locateLegacyMineComponents(loader, mineEntry ?: locateMineEntry(loader))
        if (lists.isNotEmpty() && titles.isNotEmpty()) {
            (legacy ?: MineComponentPoints(emptyList(), emptyList())).copy(
                itemListGetters = lists, itemTitleGetters = titles,
                itemIdGetters = itemGetter("getId", false), itemUriGetters = itemGetter("getUri", true), groupTitleGetters = groupTitles
            )
        } else legacy
    }.getOrNull()

    internal fun locateLegacyMineComponents(loader: ClassLoader, mineEntry: MineEntryPoint?): MineComponentPoints? = runCatching {
        val entry = mineEntry ?: return@runCatching null
        for (group in loader.loadClasses(MINE_MENU_GROUP_CLASS_CANDIDATES)) {
            val itemListField = KavaMemberLookup.declaredFields(group, makeAccessible = true) { f ->
                !f.isStatic && !f.isFinal && f.type isSubclassOf classOf<List<*>>() && f.genericType.singleTypeArgRawClass()?.name in MINE_MENU_ITEM_CLASS_CANDIDATES
            }.singleOrNull() ?: continue
            val itemClass = itemListField.genericType.singleTypeArgRawClass() ?: continue
            val titleField = KavaMemberLookup.declaredFields(itemClass, makeAccessible = true) { !it.isStatic && it.name == "title" && it.type == classOf<String>() }.singleOrNull()
                ?: continue
            return@runCatching MineComponentPoints(
                itemListGetters = emptyList(), itemTitleGetters = emptyList(),
                legacyBuildMethods = entry.buildMethods, legacyGroupListField = entry.groupListField,
                legacyAdapterField = entry.adapterField, legacyGroupClassName = group.name,
                legacyItemListField = itemListField.name, legacyItemClassName = itemClass.name, legacyItemTitleField = titleField.name
            )
        }
        null
    }.getOrNull()

    internal fun locateHomeTopBar(loader: ClassLoader): HomeTopBarPoints? = runCatching {
        val gameMenu = KavaMemberLookup.classOrNull(loader, HOME_MENU_ITEM_CLASS)?.let { owner ->
            val m = owner.uniqueMethod(includeSupers = false) {
                !it.isStatic && it.returnType == Void.TYPE && it.parameterTypes.contentEquals(arrayOf(classOf<Menu>(), classOf<MenuInflater>()))
            } ?: return@let null
            val cfg = KavaMemberLookup.declaredFields(owner, makeAccessible = true) { f ->
                !f.isStatic && f.type.enclosingClass == owner && KavaMemberLookup.declaredFields(f.type) { it.type == classOf<String>() }.isNotEmpty()
            }.singleOrNull() ?: return@let null
            m.toHookPoint().copy(viewField = cfg.name)
        }
        val composeGameMenu = loader.loadClasses(HOME_TOP_RIGHT_LAMBDA_CANDIDATES).mapNotNull { o ->
            o.uniqueMethod(includeSupers = false) {
                !it.isStatic && it.name == "invoke" && it.parameterCount == 2 && it.parameterTypes[0] == classOf<List<*>>() && it.returnType == classOf<Any>()
            }?.toHookPoint()
        }.firstOrNull()
        val baseOnViewCreated = loader.loadClasses(HOME_BASE_FRAGMENT_CANDIDATES).mapNotNull { o ->
            val search = KavaMemberLookup.declaredFields(o, makeAccessible = true) {
                (it.type isSubclassOf classOf<TextView>()) && it.type.simpleName == "SwitchTextView"
            }.singleOrNull() ?: return@mapNotNull null
            val m = o.uniqueMethod(includeSupers = false) {
                !it.isStatic && it.returnType == Void.TYPE && it.name == "onViewCreated" && it.parameterTypes.contentEquals(arrayOf(classOf<View>(), classOf<Bundle>()))
            } ?: return@mapNotNull null
            m.toHookPoint().copy(viewField = search.name)
        }.firstOrNull()
        val defaultWords = if (baseOnViewCreated == null) emptyList() else loader.loadClasses(HOME_MAIN_FRAGMENT_CANDIDATES).map { o ->
            KavaMemberLookup.declaredMethods(o, makeAccessible = true) {
                !it.isStatic && !it.isAbstract && it.returnType == Void.TYPE && it.parameterCount == 1 && isHomeDefaultWordEntry(it)
            }.distinctBy(Method::toGenericString)
        }.firstOrNull { it.isNotEmpty() }.orEmpty().map { it.toHookPoint() }

        val kotlinWords = KotlinDefaultWordsLocator.direct(loader)?.let(KotlinDefaultWordsLocator::point)
        if (gameMenu == null && composeGameMenu == null && baseOnViewCreated == null && defaultWords.isEmpty() && kotlinWords == null) null
        else HomeTopBarPoints(gameMenu, composeGameMenu, baseOnViewCreated, defaultWords, kotlinWords)
    }.getOrNull()

    private fun isHomeDefaultWordEntry(method: Method): Boolean {
        val model = method.parameterTypes[0]
        if (model.name in HOME_DEFAULT_WORD_CLASS_CANDIDATES) return true
        if (method.declaringClass.name !in HOME_MAIN_FRAGMENT_CANDIDATES || !model.isInterface) return false
        fun returns(name: String, type: Class<*>) = KavaMemberLookup.methodOrNull(model, name)?.let { !it.isStatic && it.returnType == type } == true
        return returns("getShow", String::class.java) && returns("getAnimationTimeMilli", Long::class.javaPrimitiveType!!) &&
            returns("enableAnimation", Boolean::class.javaPrimitiveType!!) && returns("isShowFront", Boolean::class.javaPrimitiveType!!)
    }

    internal fun locateHomeTabs(loader: ClassLoader): HomeTabPoints? = runCatching {
        val build = loader.collectMethods(HOME_FRAGMENT_V2_CLASS_CANDIDATES, includeSupers = false) { _, m ->
            !m.isStatic && !m.isAbstract && m.parameterCount == 1 &&
                (m.parameterTypes[0] isSubclassOf classOf<List<*>>()) && (m.returnType isSubclassOf classOf<List<*>>()) &&
                m.genericParameterTypes[0].toString().contains("main2.resource.")
        }.singleOrNull() ?: return@runCatching null
        val resource = build.genericParameterTypes[0].singleTypeArgClass() ?: loader.firstClass(HOME_TAB_RESOURCE_CLASS_CANDIDATES) ?: return@runCatching null
        HomeTabResourceAdapter.buildPoints(build, resource)
    }.getOrNull()

    internal fun locateHomeComponents(loader: ClassLoader): HomeComponentPoints? = runCatching {
        val fragment = KavaMemberLookup.classOrNull(loader, HOST_FRAGMENT_CLASS) ?: return@runCatching null
        val onViewCreated = KavaMemberLookup.methodOrNull(fragment, "onViewCreated", classOf<View>(), classOf<Bundle>())
            ?.takeIf { !it.isStatic && it.returnType == Void.TYPE } ?: return@runCatching null
        val parent = fragment.exactNoArg("getParentFragment") { it.returnType.name == HOST_FRAGMENT_CLASS } ?: return@runCatching null
        HomeComponentPoints(onViewCreated.toHookPoint(), parent.toHookPoint())
    }.getOrNull()

    internal fun locateBanner(loader: ClassLoader): BannerPoint? = runCatching {
        val bannerName = "com.bilibili.pegasus.holders.bannerv8.V8Banner"
        val banner = KavaMemberLookup.classOrNull(loader, bannerName) ?: return@runCatching null
        val owner = generateSequence(banner.superclass) { it.superclass }.firstOrNull { it.name == "com.bilibili.app.comm.list.widget.swiper.SwiperBanner" }
            ?: return@runCatching null
        val hooks = KavaMemberLookup.declaredMethods(owner, makeAccessible = true) {
            when (it.name) {
                "onAttachedToWindow" -> it.parameterCount == 0
                "setAdapter" -> it.parameterCount == 1 && it.parameterTypes[0].name.endsWith(".SwiperBannerAdapter")
                "onVisibilityChanged" -> it.parameterTypes.contentEquals(arrayOf(View::class.java, Integer.TYPE))
                else -> false
            }
        }.map { it.toHookPoint() }
        if (hooks.none { it.methodName == "onAttachedToWindow" }) null else BannerPoint(bannerName, hooks)
    }.getOrNull()

    internal fun locateBottomBar(loader: ClassLoader): BottomBarPoints? = runCatching {
        for (owner in loader.loadClasses(BOTTOM_TAB_HOST_CLASS_CANDIDATES)) {
            val tabs = owner.uniqueGetter("getTabs") { it.returnType isSubclassOf classOf<List<*>>() } ?: continue
            val itemClass = tabs.genericReturnType.singleTypeArgClass() ?: continue
            val bind = owner.uniqueMethod(includeSupers = false) {
                !it.isStatic && it.returnType == Void.TYPE && it.parameterCount == 2 &&
                    it.parameterTypes[0] == classOf<Int>() && (it.parameterTypes[1] isSubclassOf classOf<View>())
            } ?: continue
            val strings = KavaMemberLookup.declaredFields(itemClass, makeAccessible = true) { !it.isStatic && it.type == classOf<String>() }.map { it.name }
            if (strings.isNotEmpty()) return@runCatching BottomBarPoints(tabs.toHookPoint(), bind.toHookPoint(), itemClass.name, strings)
        }
        null
    }.getOrNull()

    internal fun locateDynamicTabs(loader: ClassLoader): DynamicTabsPoint? = runCatching {
        val fragment = KavaMemberLookup.classOrNull(loader, DYNAMIC_MEDIATOR_FRAGMENT_CLASS) ?: return@runCatching null
        val mediatorTab = KavaMemberLookup.classOrNull(loader, DYNAMIC_MEDIATOR_TAB_CLASS) ?: return@runCatching null
        if (!mediatorTab.hasSuperclassNamed("com.google.android.material.tabs.TabLayout")) return@runCatching null
        val listGetter = fragment.uniqueMethod(includeSupers = false) { !it.isStatic && it.parameterCount == 0 && it.returnType == classOf<List<*>>() }
            ?: return@runCatching null
        val itemClass = listGetter.genericReturnType.singleTypeArgClass() ?: return@runCatching null
        val strFields = KavaMemberLookup.declaredFields(itemClass, makeAccessible = true) { !it.isStatic && !it.isSynthetic && it.type == classOf<String>() }
        val namedA = strFields.singleOrNull { it.name == "a" }; val namedB = strFields.singleOrNull { it.name == "b" }
        val (titleF, nameF) = when {
            namedA != null && namedB != null -> namedA to namedB
            strFields.size == 2 -> strFields[0] to strFields[1]
            else -> return@runCatching null
        }
        val tabLayout = generateSequence(mediatorTab.superclass) { it.superclass }.firstOrNull { it.name == "com.google.android.material.tabs.TabLayout" }
            ?: return@runCatching null
        val tabClass = KavaMemberLookup.classOrNull(loader, "com.google.android.material.tabs.TabLayout\$Tab") ?: return@runCatching null
        val addTab = KavaMemberLookup.methodOrNull(tabLayout, "addTab", tabClass, classOf<Boolean>()) ?: return@runCatching null
        val customView = KavaMemberLookup.methodOrNull(tabClass, "getCustomView")?.takeIf { it.returnType isSubclassOf classOf<View>() } ?: return@runCatching null
        DynamicTabsPoint(listGetter.toHookPoint(), addTab.toHookPoint(), customView.toHookPoint(), mediatorTab.name, itemClass.name, titleF.name, nameF.name)
    }.getOrNull()

    internal fun locateFullNumbers(loader: ClassLoader): FullNumberPoints? = runCatching {
        val names = setOf("format", "formatWithComma", "formatNumber", "format\$default", "formatNumber\$default")
        loader.collectHookPoints(FULL_NUMBER_CLASS_CANDIDATES, includeSupers = false) { owner, m ->
            val first = m.parameterTypes.firstOrNull()
            m.isStatic && m.returnType == classOf<String>() && m.name in names && m.parameterCount in 1..5 &&
                (first?.isIntegralType() == true || (first == classOf<String>() && owner.name == KNTR_NUMBER_FORMAT_CLASS))
        }.takeIf { it.isNotEmpty() }?.let(::FullNumberPoints)
    }.getOrNull()

    internal fun locateStoryFeed(loader: ClassLoader): StoryFeedPoints? = runCatching {
        val detail = KavaMemberLookup.classOrNull(loader, STORY_DETAIL_CLASS) ?: return@runCatching null
        fun bool(n: String) = detail.exactNoArg(n) { it.returnType == classOf<Boolean>() }?.toHookPoint()
        fun obj(n: String) = detail.exactNoArg(n) { it.returnType.isNonPrimitive() }
        val responses = loader.collectHookPoints(listOf(STORY_FEED_RESPONSE_CLASS)) { _, m ->
            m.name == "getItems" && !m.isStatic && m.parameterCount == 0 && (m.returnType isSubclassOf classOf<List<*>>())
        }
        val pager = loader.collectHookPoints(listOf(STORY_PAGER_PLAYER_CLASS), includeSupers = false) { _, m ->
            !m.isStatic && !m.isAbstract && m.returnType == Void.TYPE && m.parameterCount == 1 &&
                (m.parameterTypes[0] isSubclassOf classOf<List<*>>()) && m.genericParameterTypes[0].toString().contains(STORY_DETAIL_CLASS)
        }
        val ad = bool("isAd"); val live = bool("isLive"); val game = bool("isGame")
        val bangumi = bool("isBangumi"); val course = bool("isCheese"); val music = bool("isMusic")
        val cart = obj("getCartIconInfo"); val drama = obj("getDramaPromptBar"); val season = obj("getSeasonInfo")
        val seasonType = season?.returnType?.exactNoArg("getSeasonType") { it.returnType == classOf<Int>() }
        if ((responses.isEmpty() && pager.isEmpty()) ||
            listOf(ad, live, game, bangumi, course, music, cart, drama, seasonType).all { it == null }
        ) return@runCatching null
        StoryFeedPoints(responses, pager, ad, live, game, bangumi, course, music, cart?.toHookPoint(), drama?.toHookPoint(), season?.takeIf { seasonType != null }?.toHookPoint(), seasonType?.toHookPoint())
    }.getOrNull()
}
