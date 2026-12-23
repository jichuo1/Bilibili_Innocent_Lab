// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.ship.theseus.united.page.intro.module.relate

import com.bilibili.app.gemini.ui.RunningUIComponent as Component

// From DetailRelateService.kt
open class DetailRelateService {
    open fun d(item: D0?): RunningUIComponent = RunningUIComponent()
}

// From ModernRelateServiceFixtures.kt
/** Central dispatcher and specialized factories really share the same signature. */
class ModernRelateService {
    private fun C0(item: r2): Component? = null
    private fun J0(item: r2): Component? = null
    private fun P0(item: r2): Component? = null
}

class AmbiguousRelateService {
    private fun J0(item: r2): Component? = null
    private fun P0(item: r2): Component? = null
}

class UnverifiedRelateItem
class UnverifiedRelateService {
    private fun C0(item: UnverifiedRelateItem): Component? = null
    private fun J0(item: UnverifiedRelateItem): Component? = null
}
