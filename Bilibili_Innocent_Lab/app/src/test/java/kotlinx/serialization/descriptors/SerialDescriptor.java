// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package kotlinx.serialization.descriptors;

/** 测试夹具：kotlinx 描述符的三个只读访问器。 */
public interface SerialDescriptor {
    String getSerialName();

    int getElementsCount();

    String getElementName(int index);
}
