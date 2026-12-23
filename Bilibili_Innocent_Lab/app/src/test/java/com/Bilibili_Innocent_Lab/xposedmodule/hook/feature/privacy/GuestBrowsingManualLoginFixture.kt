// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package fixtures.privacy.manual

import android.view.View

/** 保留真实 Tq 的静态参数形状；以计数替代 activity://main/login/ 的 Android 路由。 */
class HomeUserCenterFragment {
    var loginRequests = 0
    var lastView: View? = null

    companion object {
        @JvmStatic
        fun Tq(fragment: HomeUserCenterFragment, view: View?) {
            fragment.lastView = view
            fragment.loginRequests++
        }
    }
}
