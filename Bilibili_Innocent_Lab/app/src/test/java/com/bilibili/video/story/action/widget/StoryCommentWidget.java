// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.video.story.action.widget;

/** Story 右侧互动组件形状夹具：宿主组件都有 (Context) 构造与生命周期 onStart(int)。 */
public final class StoryCommentWidget {
    public int starts;

    public StoryCommentWidget(android.content.Context context) {}

    public final void onStart(int position) { starts++; }
}
