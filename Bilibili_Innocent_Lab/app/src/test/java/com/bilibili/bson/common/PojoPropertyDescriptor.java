// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.bson.common;

import java.lang.reflect.Type;

/** Host contract fixture: accessors and nullable flag verified in the 8.90.2 DEX. */
public final class PojoPropertyDescriptor {
    private final String key;
    private final Type type;
    private final int flags;

    public PojoPropertyDescriptor(String key, Type type, int flags) {
        this.key = key;
        this.type = type;
        this.flags = flags;
    }

    public String getKeyName() { return key; }
    public Type getType() { return type; }
    public boolean getNonNull() { return (flags & 1) != 0; }
}
