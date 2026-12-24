// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilibili.video.story.action.widget;

/** Story 右侧互动组件形状夹具：宿主组件都有 (Context) 构造与生命周期 onStart(int)。 */
public final class StoryCommentWidget {
    public int starts;

    public StoryCommentWidget(android.content.Context context) {}

    public final void onStart(int position) { starts++; }
}
