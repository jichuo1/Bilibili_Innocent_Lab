// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.lib.blrouter;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Shape fixture for the router's route lookup: a static findRoutes(RouteRequest) that matches without running any
 * interceptor. The test controls which URIs count as registered.
 */
public final class BLRouter {
    public static final Set<String> registered = new HashSet<>();
    public static int lookups;

    private BLRouter() {
    }

    public static final MatchedRoutes findRoutes(RouteRequest request) {
        lookups++;
        return new MatchedRoutes(registered.contains(RouteRequestKt.lastUri)
            ? Collections.<Object>singletonList("route") : Collections.<Object>emptyList());
    }
}
