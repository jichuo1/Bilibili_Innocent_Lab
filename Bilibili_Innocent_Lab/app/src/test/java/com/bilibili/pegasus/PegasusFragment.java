// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.pegasus;

/** Test fixture: the home feed fragment whose onCreate decides whether to wait for the interest wizard. */
public class PegasusFragment {
    public int immediateLoads = 0;
    public int waitedForWizard = 0;

    public void onCreate(Object bundle) {
        if (!com.bilibili.pegasus.request.d.h()) {
            immediateLoads++;
        } else {
            waitedForWizard++;
        }
    }
}
