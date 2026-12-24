// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package kotlinx.serialization.encoding;
import kotlinx.serialization.descriptors.SerialDescriptor;
public interface Encoder {
    CompositeEncoder beginStructure(SerialDescriptor descriptor);
}
