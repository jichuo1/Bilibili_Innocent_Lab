// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilibili.ship.theseus.united.page.tab;

public interface TabPage {
    enum LocatableTag {
        Introduction,
        Comment
    }

    LocatableTag getLocatableTag();
}
