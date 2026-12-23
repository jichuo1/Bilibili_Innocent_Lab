// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.pegasus.request;

/** Test fixture: the 9.16.x first-start wait predicate (static boolean h(), unique static ()Z). */
public final class d {
    public static volatile boolean a = true;

    private d() {}

    public static boolean h() {
        return firstStart && a;
    }

    /** Stands in for EnvironmentManager.isFirstStart(). */
    public static volatile boolean firstStart = true;
}
