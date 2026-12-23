// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package lp3

/** a 排程 / c 清理 / run 显示；测试确保只注册 run。 */
class a : Runnable {
    var scheduled = 0
    var cleaned = 0
    var shown = 0

    fun a() { scheduled++ }
    fun c() { cleaned++ }
    override fun run() { shown++ }
}
