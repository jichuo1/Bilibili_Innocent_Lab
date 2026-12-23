// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.app.comment3.data.state;

public final class PublishDialogIntent {
    public final boolean withEmote;
    public final boolean isReply;
    public final Pos pos;

    public PublishDialogIntent(boolean withEmote, boolean isReply, Pos pos) {
        this.withEmote = withEmote;
        this.isReply = isReply;
        this.pos = pos;
    }

    public enum Pos {
        UNCONCERNED,
        REPLY_BUTTON,
        CARD,
        BAR,
        MORE_MENU
    }
}
