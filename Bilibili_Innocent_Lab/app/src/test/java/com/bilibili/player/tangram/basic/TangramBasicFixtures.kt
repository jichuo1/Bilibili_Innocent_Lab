// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilibili.player.tangram.basic

// From PlaySpeedManagerImpl.kt
/** Host-shaped fixture for the speed manager type used by PlayerSpeedSessionLocator tests. */
class PlaySpeedManagerImpl

// From StoryPreferenceFixture.kt
abstract class StoryPreferenceFixture {
    object Auto : StoryPreferenceFixture()
    class Fixed(val qn: Int) : StoryPreferenceFixture()
}
