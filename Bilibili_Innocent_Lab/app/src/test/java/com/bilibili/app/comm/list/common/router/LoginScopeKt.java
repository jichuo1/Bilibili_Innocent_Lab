// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.app.comm.list.common.router;

import kotlin.jvm.functions.Function0;

/** Test fixture: the 8.97+ login helper that runs an action when logged in and otherwise routes to login. */
public final class LoginScopeKt {
    public static boolean loggedIn = false;
    public static int loginRoutes = 0;

    private LoginScopeKt() {}

    public static Object loginRequire(boolean wait, Object lifecycle, Object route, long id, Function0<?> action) {
        if (loggedIn) {
            action.invoke();
            return null;
        }
        loginRoutes++;
        return new Object();
    }

    public static Object loginRequire$default(boolean wait, Object lifecycle, Object route, long id, Function0<?> action, int mask, Object unused) {
        return loginRequire(wait, lifecycle, route, id, action);
    }
}
