// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilibili.lib.blconfig.internal;

import com.bilibili.lib.blconfig.Contract;

public final class TypedContract implements Contract<Object> {
    public int reads;
    @Override public Object get(String key, Object defaultValue) {
        reads++;
        return defaultValue;
    }
}
