// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.community.favorite;

import java.util.ArrayList;
import java.util.List;

/** Test double shaped like the host's obfuscated per-aid favorite cache: a static writer {@code c(long, boolean)} and a reader. */
public final class e {
    public static final List<String> calls = new ArrayList<>();

    private e() {
    }

    public static void c(long aid, boolean favorited) {
        calls.add(aid + ":" + favorited);
    }

    public static boolean d(long aid) {
        return false;
    }
}
