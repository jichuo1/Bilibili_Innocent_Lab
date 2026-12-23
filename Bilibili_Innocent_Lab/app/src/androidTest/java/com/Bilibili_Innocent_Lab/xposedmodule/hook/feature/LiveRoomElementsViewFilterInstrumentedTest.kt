// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LevelListDrawable
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RelativeLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LiveRoomElementsViewFilterInstrumentedTest {
    private class TestController(context: Context) : FrameLayout(context)

    private class Room(val context: Context) {
        val root = FrameLayout(context)
        fun id(name: String): Int = context.resources.getIdentifier(name, "id", context.packageName)

        fun filter(vararg selected: LiveRoomElement) = LiveRoomElementsViewFilter(
            selected.toSet(), ::id, LiveRoomControlTargets.landscape, LiveRoomControlTargets.portrait,
            emptyList(), setOf(TestController::class.java.name)
        ) {}

        fun frame(parent: ViewGroup, name: String): FrameLayout = FrameLayout(context).also {
            it.id = id(name).also { value -> check(value != 0) { name } }
            parent.addView(it)
        }
    }

    private fun inRoom(test: Room.() -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync { Room(instrumentation.context).test() }
    }

    @Test fun incompletePromotionLayoutsDoNotScanTheRoom() = inRoom {
        var childReads = 0
        val measuredRoot = object : FrameLayout(context) {
            override fun getChildAt(index: Int): View? {
                childReads++
                return super.getChildAt(index)
            }
        }
        val child = View(context).also(measuredRoot::addView)
        childReads = 0
        val filter = LiveRoomElementsViewFilter(
            setOf(LiveRoomElement.SHOPPING_CARD, LiveRoomElement.GAME_PROMOTION),
            { name -> if (name == "root_container" || name == "live_game_card_top") id(name) else 0 },
            emptyList(), emptyList(), emptyList(), emptySet()
        ) {}

        assertTrue(filter.supported.isEmpty())
        filter.apply(measuredRoot, landscape = false)
        filter.apply(measuredRoot, landscape = true)
        assertEquals(0, childReads)
        assertEquals(View.VISIBLE, child.visibility)
    }

    @Test fun collapsedGameCardLosesItsTapTargetAndReboundContentIsCheckedAgain() = inRoom {
        var playbackTouches = 0
        val player = View(context).apply {
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_UP) playbackTouches++
                true
            }
        }
        root.addView(player, FrameLayout.LayoutParams(-1, -1))
        val wrapper = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        root.addView(wrapper, FrameLayout.LayoutParams(-1, -2))
        val foldedHandle = frame(wrapper, "live_game_card_top").apply {
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(-1, 40)
        }
        val body = frame(wrapper, "live_game_card_root_view")
        frame(body, "live_game_card_auth")
        frame(body, "live_game_card_policy")
        val download = frame(body, "live_game_card_btn")
        body.visibility = View.GONE

        val filter = filter(LiveRoomElement.GAME_PROMOTION)
        try {
            filter.apply(root, landscape = false)
            assertEquals("The folded game banner still owns a clickable wrapper", View.GONE, wrapper.visibility)
            val exact = View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY)
            root.measure(exact, exact)
            root.layout(0, 0, 240, 240)
            val time = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(time, time, action, 15f, 15f, 0)
                try { assertTrue(root.dispatchTouchEvent(event)) } finally { event.recycle() }
            }
            assertEquals(1, playbackTouches)

            // The host reuses the wrapper for another offer and makes it visible again.
            wrapper.visibility = View.VISIBLE
            body.visibility = View.VISIBLE
            filter.apply(root, landscape = false)
            assertEquals(View.GONE, wrapper.visibility)

            // The same wrapper now also contains an ordinary row. Keep it and hide only the ad pair.
            val sibling = View(context).also(wrapper::addView)
            filter.apply(root, landscape = false)
            assertEquals(View.VISIBLE, wrapper.visibility)
            assertEquals(View.VISIBLE, sibling.visibility)
            assertEquals(View.GONE, foldedHandle.visibility)
            assertEquals(View.GONE, body.visibility)

            // A recycled layout with only the common IDs no longer identifies a promotion.
            body.removeView(download)
            filter.apply(root, landscape = false)
            assertEquals(View.VISIBLE, foldedHandle.visibility)
            assertEquals(View.VISIBLE, body.visibility)
            body.addView(download)
            filter.apply(root, landscape = false)
            assertEquals(View.GONE, body.visibility)
            root.removeView(wrapper)
            filter.apply(root, landscape = false)
            assertEquals(View.VISIBLE, foldedHandle.visibility)
            root.addView(wrapper)
            filter.apply(root, landscape = false)
            assertEquals(View.GONE, foldedHandle.visibility)
            filter.apply(root, landscape = true)
            assertEquals(View.VISIBLE, body.visibility)
            assertEquals(View.VISIBLE, foldedHandle.visibility)

            body.visibility = View.GONE
            filter.apply(root, landscape = false)
            body.removeView(download)
            filter.apply(root, landscape = false)
            assertEquals(View.VISIBLE, foldedHandle.visibility)
            assertEquals("Keep the host's own collapsed state after recycling", View.GONE, body.visibility)
        } finally {
            filter.release()
        }
    }

    @Test fun shoppingRequiresItsOwnLayoutAndPreservesSameNamedOuterContainers() = inRoom {
        val ordinary = frame(root, "root_container")
        val video = View(context).also(ordinary::addView)
        val shopping = frame(ordinary, "root_container")
        val motion = frame(shopping, "shopping_card_motion_layout")
        frame(motion, "shopping_type_container")
        frame(motion, "shopping_close_hotzone")
        val partial = frame(root, "root_container")
        frame(partial, "shopping_card_motion_layout")
        frame(partial, "shopping_type_container")
        frame(partial, "shopping_close_hotzone")

        val unselected = filter(LiveRoomElement.GAME_PROMOTION)
        unselected.apply(root, landscape = true)
        unselected.release()
        assertEquals(View.VISIBLE, shopping.visibility)
        val filter = filter(LiveRoomElement.SHOPPING_CARD)
        try {
            for (landscape in listOf(true, false)) {
                filter.apply(root, landscape)
                assertEquals(View.VISIBLE, ordinary.visibility)
                assertEquals(View.VISIBLE, video.visibility)
                assertEquals(View.VISIBLE, partial.visibility)
                assertEquals(View.GONE, shopping.visibility)
                shopping.visibility = View.VISIBLE
            }
            val chat = View(context).also(shopping::addView)
            filter.apply(root, landscape = false)
            assertEquals(View.VISIBLE, shopping.visibility)
            assertEquals(View.VISIBLE, chat.visibility)
            assertEquals(View.GONE, motion.visibility)
        } finally {
            filter.release()
        }
        assertEquals(View.VISIBLE, motion.visibility)
    }

    @Test fun largeShoppingCardKeepsOtherControlsAfterRebinding() = inRoom {
        val wrapper = FrameLayout(context).also(root::addView)
        val top = frame(wrapper, "container_top")
        val hotSale = frame(top, "container_hot_sale")
        val counter = frame(hotSale, "num_flipper_view")
        val card = frame(wrapper, "card_container")
        val close = frame(wrapper, "card_close_container")
        val filter = filter(LiveRoomElement.SHOPPING_CARD)
        try {
            filter.apply(root, landscape = false)
            assertEquals(View.GONE, wrapper.visibility)
            val control = FrameLayout(context).also(wrapper::addView)
            filter.apply(root, landscape = false)
            assertEquals(View.VISIBLE, wrapper.visibility)
            assertEquals(View.VISIBLE, control.visibility)
            for (part in listOf(top, card, close)) assertEquals(View.GONE, part.visibility)
            hotSale.removeView(counter)
            control.addView(counter)
            filter.apply(root, landscape = false)
            for (part in listOf(top, card, close, counter)) assertEquals(View.VISIBLE, part.visibility)
        } finally {
            filter.release()
        }
    }

    @Test fun screenLockRestoresTheUnlockAffordanceAndOnlyTargetsItsController() = inRoom {
        val controller = TestController(context).also(root::addView)
        fun button(parent: ViewGroup): FrameLayout = frame(parent, "ff_orientation_lock").apply {
            addView(ImageView(context).also { icon ->
                icon.id = id("orientation_lock")
                icon.setImageDrawable(LevelListDrawable().apply {
                    addLevel(0, 0, ColorDrawable(Color.WHITE))
                    addLevel(1, 1, ColorDrawable(Color.BLACK))
                })
            })
        }
        val lock = button(controller)
        val icon = lock.getChildAt(0) as ImageView
        val outside = button(root)
        val like = frame(frame(controller, "watched_like_switcher"), "double_click_number")
        val filter = filter(LiveRoomElement.SCREEN_LOCK)
        try {
            filter.apply(root, landscape = false)
            assertEquals(View.VISIBLE, lock.visibility)
            filter.apply(root, landscape = true)
            assertEquals(View.GONE, lock.visibility)
            assertEquals(View.VISIBLE, outside.visibility)
            assertEquals(View.VISIBLE, like.visibility)
            icon.setImageLevel(1)
            filter.apply(root, landscape = true)
            assertEquals("A locked player must offer an unlock button", View.VISIBLE, lock.visibility)
            icon.setImageLevel(0)
            filter.apply(root, landscape = true)
            assertEquals(View.GONE, lock.visibility)
            icon.setImageDrawable(ColorDrawable(Color.WHITE))
            filter.apply(root, landscape = true)
            assertEquals("An unknown lock-state drawable must stay visible", View.VISIBLE, lock.visibility)
        } finally {
            filter.release()
        }
    }

    @Test fun switchingOrientationSelectsTheCorrectGiftAndKeepsNeighbouringInputs() = inRoom {
        val controller = TestController(context).also(root::addView)
        val horizontalGift = RelativeLayout(context).also {
            it.id = id("send_gift_layout")
            controller.addView(it)
        }
        val inputArea = frame(controller, "live_room_landscape_input_view")
        val speech = frame(inputArea, "live_audio_to_text_btn")
        val danmaku = frame(inputArea, "live_send_danmaku")
        val portraitGift = frame(frame(root, "bottom_controllers_group"), "send_gift_layout")
        val unrelatedGift = frame(root, "send_gift_layout")
        val filter = filter(LiveRoomElement.GIFT, LiveRoomElement.AUDIO_TO_TEXT)
        try {
            filter.apply(root, landscape = true)
            assertEquals(View.GONE, horizontalGift.visibility)
            assertEquals(View.GONE, speech.visibility)
            assertEquals(View.VISIBLE, portraitGift.visibility)
            assertEquals(View.VISIBLE, danmaku.visibility)
            filter.apply(root, landscape = false)
            assertEquals(View.VISIBLE, horizontalGift.visibility)
            assertEquals(View.VISIBLE, speech.visibility)
            assertEquals(View.GONE, portraitGift.visibility)
            assertEquals(View.VISIBLE, unrelatedGift.visibility)
        } finally {
            filter.release()
        }
        assertEquals(View.VISIBLE, portraitGift.visibility)
    }
}
