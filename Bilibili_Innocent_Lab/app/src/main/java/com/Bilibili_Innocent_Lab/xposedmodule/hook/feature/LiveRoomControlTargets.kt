// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.LevelListDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import com.Bilibili_Innocent_Lab.xposedmodule.runtime.KavaMemberLookup
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Native room chrome. The host sets its IDs at build time, so only resource names are retained. */
internal object LiveRoomControlTargets {
    private const val POPULARITY_VIEW = "com.bilibili.bililive.biz.rank.online.LiveRoomPopularityEntranceWidget"
    private const val MORE_SWITCHER = "com.bilibili.bililive.room.ui.topic.entrance.LiveRoomEntranceViewSwitcher"
    private const val NEST = "com.bilibili.bililive.infra.widget.nestscroller."
    private const val MORE_LIVE_ITEM_TYPE = 3
    private const val SHARE_ICON = "ic_live_menu_share"

    // The stock landscape share widget creates a plain ImageView with a generated ID. Its host
    // drawable distinguishes it from the adjacent more/settings buttons in the same top row.
    private data class ShareIcon(val configuration: Configuration, val bitmap: WeakReference<Bitmap>)
    private val shareIcons = WeakHashMap<Resources, ShareIcon>()

    val landscape = listOf(
        LiveRoomTarget(LiveRoomElement.LIKE_COUNT, "double_click_number", ancestorId = "watched_like_switcher"),
        LiveRoomTarget(LiveRoomElement.POPULARITY, className = POPULARITY_VIEW),
        LiveRoomTarget(LiveRoomElement.SHARE, className = "android.widget.ImageView", ancestorId = "ll_top_area",
            mayHide = ::isShareIcon),
        LiveRoomTarget(LiveRoomElement.BATTERY, className = "com.bilibili.bililive.blps.xplayer.view.BatteryView2"),
        LiveRoomTarget(LiveRoomElement.BATTERY, className = "com.bilibili.bililive.infra.widget.view.BatteryTextView"),
        LiveRoomTarget(LiveRoomElement.SCREEN_LOCK, "ff_orientation_lock", mayHide = ::isUnlockedButton),
        LiveRoomTarget(LiveRoomElement.AUDIO_TO_TEXT, "live_audio_to_text_btn", ancestorId = "live_room_landscape_input_view"),
        LiveRoomTarget(LiveRoomElement.DANMAKU_INPUT, "live_send_danmaku", ancestorId = "live_room_landscape_input_view")
    )

    val portrait = listOf(
        LiveRoomTarget(LiveRoomElement.LIKE_COUNT, "double_click_number", ancestorId = "live_top_view_container"),
        LiveRoomTarget(LiveRoomElement.POPULARITY, "rank_count_popularity_entrance", POPULARITY_VIEW,
            ancestorId = "live_top_view_container"),
        LiveRoomTarget(LiveRoomElement.DANMAKU_INPUT, "live_send_danmaku", ancestorId = "bottom_controllers_group")
    )

    /** The same entrance switches between live recommendations, topics and match tabs. Resolve
     * the host model accessors once and only suppress a recommendation-only configuration. */
    fun shared(loader: ClassLoader): List<LiveRoomTarget> {
        val switcher = KavaMemberLookup.classOrNull(loader, MORE_SWITCHER) ?: return emptyList()
        val adapter = KavaMemberLookup.classOrNull(loader, NEST + "NestSwitcherAdapter") ?: return emptyList()
        val child = KavaMemberLookup.classOrNull(loader, NEST + "ChildView") ?: return emptyList()
        val getAdapter = KavaMemberLookup.methodOrNull(switcher, "getMAdapter")
            ?.takeIf { it.returnType == adapter } ?: return emptyList()
        val getItems = KavaMemberLookup.methodOrNull(adapter, "getMChildViews")
            ?.takeIf { List::class.java.isAssignableFrom(it.returnType) } ?: return emptyList()
        val getType = KavaMemberLookup.methodOrNull(child, "getItemType")
            ?.takeIf { it.returnType == Int::class.javaPrimitiveType } ?: return emptyList()
        return listOf(LiveRoomTarget(LiveRoomElement.MORE_LIVE, "live_room_view_switcher", MORE_SWITCHER) { view ->
            val items = getItems.invoke(getAdapter.invoke(view)) as? List<*>
            // The host builds a singleton list for MoreLiveInfo. Preserve empty, mixed and unknown lists.
            val item = items?.singleOrNull()
            child.isInstance(item) && getType.invoke(item) == MORE_LIVE_ITEM_TYPE
        })
    }

    private fun isUnlockedButton(view: View): Boolean {
        val group = view as? ViewGroup ?: return false
        val icon = group.getChildAt(0) as? ImageView ?: return false
        val states = icon.drawable as? LevelListDrawable ?: return false
        return group.childCount == 1 && states.level == 0 && icon.id != View.NO_ID &&
            runCatching { icon.resources.getResourceEntryName(icon.id) }.getOrNull() == "orientation_lock"
    }

    private fun isShareIcon(view: View): Boolean {
        val actual = ((view as? ImageView)?.drawable as? BitmapDrawable)?.bitmap ?: return false
        val resources = view.resources
        val cached = shareIcons[resources]
        val reference = cached?.takeIf { it.configuration == resources.configuration }?.bitmap?.get()
        if (reference != null) return actual === reference
        val id = resources.getIdentifier(SHARE_ICON, "drawable", "tv.danmaku.bili")
        if (id == 0) return false
        val expected = (resources.getDrawable(id, view.context.theme) as? BitmapDrawable)?.bitmap ?: return false
        shareIcons[resources] = ShareIcon(Configuration(resources.configuration), WeakReference(expected))
        return actual === expected
    }
}
