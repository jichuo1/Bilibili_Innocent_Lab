// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package tv.danmaku.bili.ui.login

import androidx.fragment.app.FragmentActivity

class OnePassLoginGuideHelperV2 {
    companion object {
        private fun w(source: String, activity: FragmentActivity?, enabled: Boolean) {
            check(source.isNotEmpty() || activity != null || !enabled)
        }

        private fun w(source: String, activity: FragmentActivity?, flags: Int) {
            check(source.isNotEmpty() || activity != null || flags == 0)
        }
    }
}
