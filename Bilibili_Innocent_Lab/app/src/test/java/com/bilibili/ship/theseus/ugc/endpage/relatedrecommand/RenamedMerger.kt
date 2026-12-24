// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilibili.ship.theseus.ugc.endpage.relatedrecommand
class RenamedMerger {
    companion object { @JvmStatic fun merge(a: List<*>, b: List<*>): List<*> = a + b }
}
class OtherMerger { fun merge(a: List<*>, b: List<*>): List<*> = a + b }
