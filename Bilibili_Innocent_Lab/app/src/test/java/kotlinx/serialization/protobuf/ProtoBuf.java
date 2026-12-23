// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package kotlinx.serialization.protobuf;

import kotlinx.serialization.DeserializationStrategy;
import kotlinx.serialization.SerializationStrategy;

/** 测试夹具：只保留桥用到的两个公开方法（宿主里 `ProtoBuf#encodeToByteArray/decodeFromByteArray` 未混淆）。 */
public class ProtoBuf {
    public static ProtoBuf Default = new ProtoBuf();
    @SuppressWarnings("rawtypes")
    public byte[] encodeToByteArray(SerializationStrategy serializer, Object value) {
        return ("K:" + value).getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    @SuppressWarnings("rawtypes")
    public Object decodeFromByteArray(DeserializationStrategy deserializer, byte[] bytes) {
        return "K:" + new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
    }
}
