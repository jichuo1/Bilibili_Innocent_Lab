// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bapis.bilibili.metadata;

/** 测试夹具：生成消息的 Builder 基类。 */
public abstract class FakeBuilderBase<M extends FakeMessageBase<M, B>, B extends FakeBuilderBase<M, B>> {
    protected final String[] fields;

    protected FakeBuilderBase(int size) {
        fields = new String[size];
        java.util.Arrays.fill(fields, "");
    }

    protected abstract M create(String[] fields);

    public final M build() {
        return create(fields.clone());
    }
}
