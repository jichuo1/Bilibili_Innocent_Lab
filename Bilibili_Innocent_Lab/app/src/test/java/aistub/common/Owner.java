// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package aistub.common;

public class Owner {
    private final String title;
    private final long mid;

    public Owner(String title, long mid) {
        this.title = title;
        this.mid = mid;
    }

    public String getTitle() { return title; }
    public long getMid() { return mid; }
}
