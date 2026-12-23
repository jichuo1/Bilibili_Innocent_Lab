// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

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
