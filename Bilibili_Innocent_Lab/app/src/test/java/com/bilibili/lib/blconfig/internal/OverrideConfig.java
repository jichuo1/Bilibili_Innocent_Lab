// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.lib.blconfig.internal;

import com.bilibili.lib.blconfig.Contract;

/** 真实泛型桥接样本：javac 生成 get(String,Object):Object 的 bridge。 */
public final class OverrideConfig implements Contract<String> {
    public int reads;
    @Override public String get(String key, String defaultValue) {
        reads++;
        return defaultValue;
    }
}
