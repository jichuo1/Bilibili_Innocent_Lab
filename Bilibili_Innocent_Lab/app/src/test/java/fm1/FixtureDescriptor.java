// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package fm1;

import kotlinx.serialization.descriptors.SerialDescriptor;

/** 固定元素表的描述符夹具。 */
final class FixtureDescriptor implements SerialDescriptor {
    private final String serialName;
    private final String[] elements;

    FixtureDescriptor(String serialName, String... elements) {
        this.serialName = serialName;
        this.elements = elements;
    }

    @Override
    public String getSerialName() {
        return serialName;
    }

    @Override
    public int getElementsCount() {
        return elements.length;
    }

    @Override
    public String getElementName(int index) {
        return elements[index];
    }
}
