// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package tv.danmaku.bili.ui.main2.basic

import android.os.Bundle
import android.view.View
import tv.danmaku.bili.widget.SwitchTextView

open class BaseMainFrameFragment {
    @Suppress("unused")
    private var searchText: SwitchTextView? = null

    @Suppress("unused", "UNUSED_PARAMETER")
    open fun onViewCreated(view: View, bundle: Bundle?) = Unit
}
