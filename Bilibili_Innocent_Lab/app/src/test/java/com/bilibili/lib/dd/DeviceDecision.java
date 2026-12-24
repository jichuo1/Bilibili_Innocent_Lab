// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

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
