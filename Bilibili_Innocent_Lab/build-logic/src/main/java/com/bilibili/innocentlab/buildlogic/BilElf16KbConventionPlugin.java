// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.innocentlab.buildlogic;

import org.gradle.api.Plugin;
import org.gradle.api.Project;

/**
 * Convention plugin exposing [BilMediaElf16KbCheck] on the consumer buildscript classpath.
 */
public class BilElf16KbConventionPlugin implements Plugin<Project> {
    @Override
    public void apply(Project target) {
        // Marker convention plugin; build scripts invoke BilMediaElf16KbCheck directly.
    }
}
