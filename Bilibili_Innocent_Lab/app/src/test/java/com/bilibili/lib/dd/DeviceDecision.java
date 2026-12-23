// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.lib.dd;

import kotlin.Unit;
import kotlin.jvm.functions.Function1;

public class DeviceDecision {
    public boolean getBoolean(String key, boolean fallback) { return fallback; }
    public boolean getBoolean(String key, boolean fallback, Function1<Boolean, Unit> callback) { return fallback; }
    public boolean getBoolean(String key) { return true; }
    public boolean getBoolean(int key, boolean fallback) { return fallback; }
    public static boolean getBoolean(String key, boolean fallback, int first, int second) { return fallback; }
}
