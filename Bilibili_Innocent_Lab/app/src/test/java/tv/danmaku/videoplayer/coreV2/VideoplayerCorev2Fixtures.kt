// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package tv.danmaku.videoplayer.coreV2

// From MediaItem.kt
class MediaItem(private val id: String = "") {
    fun getId(): String = id
}

// From VideoBizType.kt
enum class VideoBizType { UGC, PGC, UNKNOWN }
