// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package kotlinx.serialization;

import kotlinx.serialization.descriptors.SerialDescriptor;

/** 测试夹具：只保留定位器用到的描述符访问器（宿主里该接口名与访问器名均未混淆）。 */
public interface KSerializer<T> {
    SerialDescriptor getDescriptor();
}
