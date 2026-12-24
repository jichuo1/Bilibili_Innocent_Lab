// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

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
