// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.pegasus.vm;

import com.bilibili.pegasus.data.request.PegasusResponseWrapper;

/** 宿主 vm.ActionsKt 的凑组入口替身（8.84–9.17.0 同名同签名、私有静态）；凑组逻辑由测试链的 original 模拟。 */
public final class ActionsKt {
    private ActionsKt() {}

    private static PegasusResponseWrapper avoidEmptyWindow(PegasusResponseWrapper wrapper) {
        return wrapper;
    }
}
