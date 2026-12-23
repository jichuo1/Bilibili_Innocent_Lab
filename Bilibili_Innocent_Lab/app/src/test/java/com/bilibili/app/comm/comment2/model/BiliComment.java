// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.app.comm.comment2.model;

import java.util.HashMap;

public final class BiliComment {
    public Content mContent;
    public BiliComment(Content content) { mContent = content; }
    public static final class Content {
        public String mMsg;
        public HashMap<String, Object> emote = new HashMap<>();
        public Content(String message) { mMsg = message; }
    }
}
