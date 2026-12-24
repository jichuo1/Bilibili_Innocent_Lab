// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.ui.skin.background

import android.content.ActivityNotFoundException
import com.Bilibili_Innocent_Lab.xposedmodule.ui.activity.tryLaunchPicker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidBackgroundPickerPolicyTest {

    @Test
    fun onlyUnavailableOrDeniedPickersAreHandled() {
        assertFalse(tryLaunchPicker { throw ActivityNotFoundException() })
        assertFalse(tryLaunchPicker { throw SecurityException("picker denied") })
        assertTrue(tryLaunchPicker { })
        assertThrows(IllegalArgumentException::class.java) { tryLaunchPicker { throw IllegalArgumentException("invalid request") } }
    }

    @Test
    fun `gallery permission follows the media permission split at api 33`() {
        val legacy = "android.permission.READ_EXTERNAL_STORAGE"
        val media = "android.permission.READ_MEDIA_IMAGES"
        assertEquals(legacy, LiquidBackgroundPickerPolicy.galleryPermission(27))
        assertEquals(legacy, LiquidBackgroundPickerPolicy.galleryPermission(32))
        assertEquals(media, LiquidBackgroundPickerPolicy.galleryPermission(33))
        assertEquals(media, LiquidBackgroundPickerPolicy.galleryPermission(36))
    }
}
