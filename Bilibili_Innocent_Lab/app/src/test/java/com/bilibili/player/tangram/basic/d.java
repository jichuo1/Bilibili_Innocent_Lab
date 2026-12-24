// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilibili.player.tangram.basic;

/** Actual 8.90.2 interface ABI, separate from legacy abstract-class Story fixtures. */
public interface d {
    final class a implements d {
        public static final a a = new a();
        private a() {}
    }
    final class b implements d {
        private final int a;
        private b(int quality) { a = quality; }
        public b(int quality, kotlin.jvm.internal.DefaultConstructorMarker marker) { this(quality); }
        public int a() { return a; }
    }
}
