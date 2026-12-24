// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilibili.lib.homepage.widget;

import android.view.View;
import java.util.List;

public final class TabHost {
    private List<h> tabs;

    public List<h> getTabs() {
        return tabs;
    }

    public void bind(int index, View view) {
    }

    public static final class h {
        public String name;
        public String uri;
        public int id;
    }
}
