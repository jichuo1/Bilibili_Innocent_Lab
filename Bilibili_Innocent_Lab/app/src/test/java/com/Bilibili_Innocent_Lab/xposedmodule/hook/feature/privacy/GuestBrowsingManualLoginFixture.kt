// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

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
