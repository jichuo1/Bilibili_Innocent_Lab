// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package kotlinx.serialization.encoding;
import kotlinx.serialization.descriptors.SerialDescriptor;
public interface CompositeEncoder {
    boolean shouldEncodeElementDefault(SerialDescriptor descriptor, int index);
    void encodeSerializableElement(SerialDescriptor descriptor, int index, Object serializer, Object value);
    void encodeNullableSerializableElement(SerialDescriptor descriptor, int index, Object serializer, Object value);
    void encodeStringElement(SerialDescriptor descriptor, int index, String value);
    void encodeLongElement(SerialDescriptor descriptor, int index, long value);
    void endStructure(SerialDescriptor descriptor);
}
