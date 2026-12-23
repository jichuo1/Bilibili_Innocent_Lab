// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.ship.theseus.ugc.endpage.relatedrecommand
class RenamedMerger {
    companion object { @JvmStatic fun merge(a: List<*>, b: List<*>): List<*> = a + b }
}
class OtherMerger { fun merge(a: List<*>, b: List<*>): List<*> = a + b }
