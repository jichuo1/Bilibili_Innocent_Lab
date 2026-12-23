// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.app.comment3.ui.nextwidget;

/** Host field contract: d is current full rendering; e/f are compact text and like footer. */
public final class NextLikableTextView {
    private CharSequence d;
    private CharSequence e = "compact";
    private CharSequence f = "like footer";
    public NextLikableTextView(CharSequence full) { d = full; }
    public int getLikableTextMaxLines() { return 2; }
    public void rebind(CharSequence full) { d = full; }
}
