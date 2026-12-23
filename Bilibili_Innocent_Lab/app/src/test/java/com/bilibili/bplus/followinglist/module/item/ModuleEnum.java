// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.bplus.followinglist.module.item;

/** Arbitrary JVM viewTypes exercise lookup from the official enum; no production numeric literals. */
public enum ModuleEnum {
    Author(71), Desc(112), OpusDesc(203), OpusDescList(304), Archive(505), Footer(919);
    private final int type;
    ModuleEnum(int type) { this.type = type; }
    public int viewType() { return type; }
}
