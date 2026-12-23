// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.lib.blrouter;

import java.util.List;

/** Shape fixture: the list of routes the router matched for a request. */
public final class MatchedRoutes {
    private final List<?> info;

    MatchedRoutes(List<?> info) {
        this.info = info;
    }

    public List<?> getInfo() {
        return info;
    }
}
