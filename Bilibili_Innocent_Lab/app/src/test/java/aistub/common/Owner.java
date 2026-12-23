// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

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
