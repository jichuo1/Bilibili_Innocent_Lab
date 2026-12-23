// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.ship.theseus.united.page.tab;

import java.util.List;

public final class TabConfig {
    public final List<TabPage> tabs;
    public final String initial;
    public final String source;

    public TabConfig(List<? extends TabPage> tabs, String initial, String source) {
        this.tabs = List.copyOf(tabs);
        this.initial = initial;
        this.source = source;
    }
}
