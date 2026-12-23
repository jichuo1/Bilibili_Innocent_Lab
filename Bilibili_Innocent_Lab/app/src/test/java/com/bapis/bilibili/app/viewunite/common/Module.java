// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bapis.bilibili.app.viewunite.common;

/**
 * JVM 替身：{@code viewunite.common.Module}。
 *
 * <p>保留类型、活动条与 UGC 简介的读取方法，以及用于断言的标签。
 */
public class Module {

    private final int typeValue;
    private final String label;
    private final ActivityGuidanceBar guidanceBar;
    private final UgcIntroduction ugcIntroduction;

    public Module(int typeValue, String label) {
        this(typeValue, label, null);
    }

    public Module(int typeValue, String label, ActivityGuidanceBar guidanceBar) {
        this(typeValue, label, guidanceBar, null);
    }

    public Module(int typeValue, String label, ActivityGuidanceBar guidanceBar, UgcIntroduction ugcIntroduction) {
        this.typeValue = typeValue;
        this.label = label;
        this.guidanceBar = guidanceBar;
        this.ugcIntroduction = ugcIntroduction;
    }

    public int getTypeValue() {
        return typeValue;
    }

    public ActivityGuidanceBar getActivityGuidanceBar() {
        return guidanceBar;
    }

    public boolean hasActivityGuidanceBar() {
        return guidanceBar != null;
    }

    public UgcIntroduction getUgcIntroduction() {
        return ugcIntroduction;
    }

    public boolean hasUgcIntroduction() {
        return ugcIntroduction != null;
    }

    public String label() {
        return label;
    }

    @Override
    public String toString() {
        return "Module(" + typeValue + "," + label + ")";
    }
}
