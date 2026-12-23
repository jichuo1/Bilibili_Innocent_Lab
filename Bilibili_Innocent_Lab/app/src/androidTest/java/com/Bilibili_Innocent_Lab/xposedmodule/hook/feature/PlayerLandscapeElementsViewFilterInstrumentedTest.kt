// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.app.Dialog
import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlayerLandscapeElementsViewFilterInstrumentedTest {

    private class Harness(val context: Context) {
        private val idMap = mapOf(
            "left_widget_group" to 2001,
            "top_end_widget_group" to 2002,
            "end_widget_group" to 2003,
            "theseus_side_bar" to 2004,
            "bbplayer_fullscreen_like" to 2005,
            "bbplayer_fullscreen_dislike" to 2006,
            "bbplayer_fullscreen_coins" to 2007,
            "bbplayer_fullscreen_screenshot" to 2008,
            "bbplayer_fullscreen_lockscreen_on" to 2009,
            "bbplayer_fullscreen_lockscreen_off_left" to 2010,
            "bbplayer_fullscreen_lockscreen_off_right" to 2011,
            "bbplayer_fullscreen_dminput" to 2012,
            "bbplayer_fullscreen_dmrecommend" to 2013,
            "bbplayer_fullscreen_playersetting" to 2014,
            "bbplayer_fullscreen_dmswitch" to 2015,
            "bbplayer_fullscreen_dmsetting" to 2016,
            "vertical_fullscreen_title" to 2017
        )

        val root = FrameLayout(context)
        val hiddenEvents = mutableListOf<PlayerLandscapeElement>()

        fun id(name: String): Int = idMap[name] ?: 0

        fun addView(parent: ViewGroup, name: String, view: View = View(context)): View = view.also {
            it.id = id(name)
            parent.addView(it)
        }

        fun filter(vararg selected: PlayerLandscapeElement, customTargets: List<PlayerLandscapeTarget>? = null) =
            PlayerLandscapeElementsViewFilter(
                selected = selected.toSet(),
                resourceId = ::id,
                targets = customTargets ?: PlayerLandscapeControlTargets.targets,
                onHidden = hiddenEvents::add
            )
    }

    private fun runOnMain(block: Harness.() -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync { Harness(instrumentation.context).block() }
    }

    @Test fun removingControlsDuringLayoutRestoresThemUntilReattached() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var dialog: Dialog
            lateinit var parent: FrameLayout
            scenario.onActivity { activity ->
                val landscape = Configuration(activity.resources.configuration).apply {
                    orientation = Configuration.ORIENTATION_LANDSCAPE
                }
                parent = FrameLayout(activity.createConfigurationContext(landscape))
                dialog = Dialog(activity).apply { setContentView(parent); show() }
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                try {
                    val player = Harness(parent.context)
                    val like = player.addView(player.root, "bbplayer_fullscreen_like")
                    val live = FrameLayout(parent.context)
                    val popularity = View(parent.context).apply { id = View.generateViewId() }
                    live.addView(popularity)
                    parent.addView(player.root)
                    parent.addView(live)
                    val tree = parent.viewTreeObserver
                    val detach = ViewTreeObserver.OnGlobalLayoutListener { parent.removeAllViews() }
                    tree.addOnGlobalLayoutListener(detach)
                    PlayerLandscapeElementsFeatureInstaller.ControllerWindow(player.root,
                        player.filter(PlayerLandscapeElement.LIKE)).install()
                    val liveFilter = LiveRoomElementsViewFilter(setOf(LiveRoomElement.POPULARITY),
                        { if (it == "popularity") popularity.id else 0 }, emptyList(), emptyList(),
                        listOf(LiveRoomTarget(LiveRoomElement.POPULARITY, "popularity")), emptySet()) { }
                    LiveRoomElementsFeatureInstaller.RoomWindow(live, liveFilter).install()

                    tree.dispatchOnGlobalLayout()
                    tree.removeOnGlobalLayoutListener(detach)
                    assertFalse(player.root.isAttachedToWindow)
                    assertFalse(live.isAttachedToWindow)
                    assertEquals(View.VISIBLE, like.visibility)
                    assertEquals(View.VISIBLE, popularity.visibility)

                    parent.addView(player.root)
                    parent.addView(live)
                    tree.dispatchOnGlobalLayout()
                    assertEquals(View.GONE, like.visibility)
                    assertEquals(View.GONE, popularity.visibility)
                } finally {
                    dialog.dismiss()
                }
            }
        }
    }

    @Test
    fun hidesSelectedLandscapeControlsPreservesNeighborsAndRestoresOnPortrait() = runOnMain {
        val topEnd = LinearLayout(context).also { it.id = id("top_end_widget_group"); root.addView(it) }
        val like = addView(topEnd, "bbplayer_fullscreen_like")
        val dislike = addView(topEnd, "bbplayer_fullscreen_dislike")
        val coin = addView(topEnd, "bbplayer_fullscreen_coins")
        val moreSettings = addView(root, "bbplayer_fullscreen_playersetting")
        val endGroup = LinearLayout(context).also { it.id = id("end_widget_group"); root.addView(it) }
        val sideBar = addView(endGroup, "theseus_side_bar", LinearLayout(context))
        val dmSwitch = addView(root, "bbplayer_fullscreen_dmswitch")
        val dmSetting = addView(root, "bbplayer_fullscreen_dmsetting")
        val dmInput = addView(root, "bbplayer_fullscreen_dminput", TextView(context))
        val dmRecommend = addView(root, "bbplayer_fullscreen_dmrecommend", TextView(context))
        val unlockLeft = addView(root, "bbplayer_fullscreen_lockscreen_off_left")

        val targets = PlayerLandscapeControlTargets.targets + listOf(
            PlayerLandscapeTarget(
                element = PlayerLandscapeElement.DANMAKU_INPUT,
                viewId = "bbplayer_fullscreen_dminput",
                hiddenVisibility = View.INVISIBLE
            )
        )
        val filter = filter(
            PlayerLandscapeElement.LIKE,
            PlayerLandscapeElement.COIN,
            PlayerLandscapeElement.SIDE_RECOMMEND,
            PlayerLandscapeElement.DANMAKU_INPUT,
            PlayerLandscapeElement.SCREEN_LOCK,
            customTargets = targets
        )
        try {
            filter.apply(root, landscape = true)
            assertEquals(View.GONE, like.visibility)
            assertEquals(View.VISIBLE, dislike.visibility)
            assertEquals(View.GONE, coin.visibility)
            assertEquals(View.GONE, sideBar.visibility)
            assertEquals(View.INVISIBLE, dmInput.visibility)
            assertEquals(View.GONE, dmRecommend.visibility)
            assertEquals(View.VISIBLE, moreSettings.visibility)
            assertEquals(View.VISIBLE, dmSwitch.visibility)
            assertEquals(View.VISIBLE, dmSetting.visibility)
            assertEquals(View.VISIBLE, unlockLeft.visibility)
            assertTrue(filter.hasHiddenInvisible)

            // 宿主将弹幕输入框从 INVISIBLE 直接改回 VISIBLE 时，绘制前守卫立即压回 INVISIBLE。
            dmInput.visibility = View.VISIBLE
            filter.reapplyInvisible(landscape = true)
            assertEquals(View.INVISIBLE, dmInput.visibility)

            // 切回竖屏时自动还原由本过滤器隐藏的控件，且清空绘制前守卫。
            filter.apply(root, landscape = false)
            assertEquals(View.VISIBLE, like.visibility)
            assertEquals(View.VISIBLE, coin.visibility)
            assertEquals(View.VISIBLE, sideBar.visibility)
            assertEquals(View.VISIBLE, dmInput.visibility)
            assertEquals(View.VISIBLE, dmRecommend.visibility)
            assertFalse(filter.hasHiddenInvisible)
        } finally {
            filter.release()
        }
    }

    @Test
    fun verticalFullscreenControllerIsNeverModifiedEvenInLandscapeOrientation() = runOnMain {
        addView(root, "vertical_fullscreen_title", TextView(context))
        val like = addView(root, "bbplayer_fullscreen_like")
        val filter = filter(PlayerLandscapeElement.LIKE)
        try {
            filter.apply(root, landscape = true)
            assertEquals(View.VISIBLE, like.visibility)
            assertTrue(hiddenEvents.isEmpty())
        } finally {
            filter.release()
        }
    }
}
