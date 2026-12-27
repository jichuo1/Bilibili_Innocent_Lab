// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.BOOL
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.LONG
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.cls
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.findMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.isConcreteInstance
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.isInstanceMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.staticSingleton
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.typedField
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.uniqueDeclaredCtor
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.MemberReflectSupport.uniqueDeclaredMethod
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.AdInfoPayloadInspector
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor.StoryDetailSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.sponsor.StoryPlayableIdentity
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup as Lookup
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method

/** Story（竖屏短视频）播放页商单跳过宿主成员：纯反射结构解析，任一角色缺失或不唯一则整体放弃。 */
internal class SponsorStoryAccess private constructor(
    val onCreate: Method, val release: Method, val onDestroy: Method,
    val pagerConstructor: Constructor<*>, val activityClasses: List<Class<*>>, val core: SponsorCoreApi,
    private val coreField: Field, private val contextField: Field?,
    private val currentPlayable: Method, private val pagerPlayer: Field, private val pagerItem: Method,
    private val playableId: Method, private val display: Method, private val avid: Method, private val cid: Method,
    private val from: Method, private val bizType: Method, private val ugc: Any, private val detail: DetailMembers
) {
    /** 兼容既有单 Activity 引用；至少包含一个已解析的 Story Activity 家族成员。 */
    val activityClass: Class<*> = activityClasses.first()

    class DetailMembers(
        val aid: Method,
        val cid: Method,
        val bvid: Method,
        val ugc: Method,
        val playable: Method,
        val ad: Method,
        val naturalAd: Method?,
        val adInfo: Method,
        val adInfoInspector: AdInfoPayloadInspector?,
        val bangumi: Method?,
        val live: Method?,
        val cheese: Method?
    )

    fun isStoryActivity(activity: Activity): Boolean = activityClasses.any { it.isInstance(activity) }

    fun coreOf(owner: Any): Any? = runCatching { coreField.get(owner) }.getOrNull()

    fun activityOf(owner: Any, lifecycleOwner: Any?): Activity? =
        unwrap(runCatching { contextField?.get(owner) as? Context }.getOrNull())
            ?: (lifecycleOwner as? Activity)?.takeIf(::isStoryActivity)

    private fun unwrap(context: Context?): Activity? {
        var cur = context
        repeat(8) {
            if (cur is Activity) return (cur as Activity).takeIf(::isStoryActivity)
            val next = (cur as? ContextWrapper)?.baseContext ?: return null
            if (next === cur) return null
            cur = next
        }
        return null
    }

    fun playable(owner: Any): StoryPlayableIdentity? = runCatching {
        val params = currentPlayable.invoke(owner) ?: return null
        val details = display.invoke(params) ?: return null
        StoryPlayableIdentity(
            id = playableId.invoke(params) as? String ?: return null,
            aid = avid.invoke(details) as? Long ?: return null,
            cid = cid.invoke(details) as? Long ?: return null,
            vupload = from.invoke(params) == "vupload",
            ugc = bizType.invoke(params) === ugc
        )
    }.getOrNull()

    fun isPagerOf(pager: Any, owner: Any): Boolean = runCatching { pagerPlayer.get(pager) === owner }.getOrDefault(false)

    fun detail(pager: Any): StoryDetailSnapshot? = runCatching {
        val item = pagerItem.invoke(pager) ?: return null
        val positiveAd = detail.adInfoInspector != null &&
            detail.adInfoInspector.isPositiveAd(detail.adInfo.invoke(item))
        StoryDetailSnapshot(
            aid = detail.aid.invoke(item) as? Long ?: return null,
            cid = detail.cid.invoke(item) as? Long ?: return null,
            bvid = detail.bvid.invoke(item) as? String ?: "",
            ugc = detail.ugc.invoke(item) == true,
            playable = detail.playable.invoke(item) == true,
            ad = detail.ad.invoke(item) != false || detail.naturalAd?.invoke(item) == true,
            hasAdInfo = positiveAd,
            bangumi = detail.bangumi?.invoke(item) == true,
            live = detail.live?.invoke(item) == true,
            cheese = detail.cheese?.invoke(item) == true
        )
    }.getOrNull()

    companion object {
        const val PLAYER = "com.bilibili.video.story.player.StoryPlayer"
        const val PAGER = "com.bilibili.video.story.player.StoryPagerPlayer"
        const val DETAIL = "com.bilibili.video.story.StoryDetail"
        const val ACTIVITY = "com.bilibili.video.story.StoryVideoActivity"
        const val TRANSPARENT_ACTIVITY = "com.bilibili.video.story.StoryTransparentActivity"
        val ACTIVITIES: List<String> = listOf(ACTIVITY, TRANSPARENT_ACTIVITY)
        const val PLAYABLE = "tv.danmaku.biliplayerv2.service.Video\$PlayableParams"
        const val DISPLAY = "tv.danmaku.biliplayerv2.service.Video\$DisplayParams"
        const val BIZ_TYPE = "tv.danmaku.videoplayer.coreV2.VideoBizType"
        private const val LIFECYCLE_OWNER = "androidx.lifecycle.LifecycleOwner"

        fun resolve(loader: ClassLoader): SponsorStoryAccess? = runCatching {
            val owner = Lookup.classOrNull(loader, PLAYER) ?: return null
            val pager = loader.cls(PAGER) ?: return null
            val detailClass = loader.cls(DETAIL) ?: return null
            val activities = ACTIVITIES.mapNotNull { name ->
                loader.cls(name)?.takeIf { Activity::class.java.isAssignableFrom(it) }
            }.distinct()
            if (activities.isEmpty()) return null
            val params = loader.cls(PLAYABLE) ?: return null
            val displayClass = loader.cls(DISPLAY) ?: return null
            val type = loader.cls(BIZ_TYPE) ?: return null
            val core = SponsorCoreApi.resolve(loader) ?: return null
            val lifecycleOwner = loader.cls(LIFECYCLE_OWNER) ?: return null
            val adInfoMethod = detailClass.uniqueDeclaredMethod {
                it.isInstanceMethod() && it.name == "getAdInfo" && it.parameterCount == 0 && !it.returnType.isPrimitive
            } ?: return null
            val adInfoInspector = AdInfoPayloadInspector.resolve(adInfoMethod.returnType, treatOpaqueAsAd = false)
            fun lifecycle(name: String, vararg ps: Class<*>) = owner.uniqueDeclaredMethod {
                it.isInstanceMethod() && it.name == name && it.returnType == Void.TYPE && it.parameterTypes.contentEquals(ps)
            }
            SponsorStoryAccess(
                onCreate = lifecycle("onCreate", lifecycleOwner) ?: return null,
                release = lifecycle("release") ?: return null,
                onDestroy = lifecycle("onDestroy", lifecycleOwner) ?: return null,
                pagerConstructor = pager.uniqueDeclaredCtor { it.parameterTypes.contentEquals(arrayOf(String::class.java)) } ?: return null,
                activityClasses = activities, core = core,
                coreField = owner.typedField(core.core) ?: return null,
                contextField = owner.typedField(Context::class.java),
                currentPlayable = owner.findMethod("getCurrentPlayableParam", params) ?: return null,
                pagerPlayer = pager.typedField(owner) ?: return null,
                pagerItem = pager.uniqueDeclaredMethod { it.isConcreteInstance() && it.parameterCount == 0 && it.returnType == detailClass } ?: return null,
                playableId = params.findMethod("id", String::class.java, allowAbstract = true) ?: return null,
                display = params.findMethod("getDisplayParams", displayClass, allowAbstract = true) ?: return null,
                avid = displayClass.findMethod("getAvid", LONG) ?: return null,
                cid = displayClass.findMethod("getCid", LONG) ?: return null,
                from = params.findMethod("getFrom", String::class.java) ?: return null,
                bizType = params.findMethod("getBizType", type) ?: return null,
                ugc = type.staticSingleton("UGC") ?: return null,
                detail = DetailMembers(
                    aid = detailClass.findMethod("getAid", LONG) ?: return null,
                    cid = detailClass.findMethod("getCid", LONG) ?: return null,
                    bvid = detailClass.findMethod("getBvid", String::class.java) ?: return null,
                    ugc = detailClass.findMethod("isUgc", BOOL) ?: return null,
                    playable = detailClass.findMethod("isPlayableVideo", BOOL) ?: return null,
                    ad = detailClass.findMethod("isAd", BOOL) ?: return null,
                    naturalAd = detailClass.findMethod("isNaturalAd", BOOL),
                    adInfo = adInfoMethod,
                    adInfoInspector = adInfoInspector,
                    bangumi = detailClass.findMethod("isBangumi", BOOL),
                    live = detailClass.findMethod("isLive", BOOL),
                    cheese = detailClass.findMethod("isCheese", BOOL)
                )
            )
        }.getOrNull()
    }
}
