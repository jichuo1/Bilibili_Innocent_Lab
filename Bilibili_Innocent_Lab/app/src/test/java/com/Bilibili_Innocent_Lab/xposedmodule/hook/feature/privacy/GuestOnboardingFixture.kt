// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.pegasus.components.interest

class NewUserInterestChoosePlugin {
    var requests = 0
    var dialogs = 0
    var loading = true
    var submittedChoice = false
    var completed = 0
    fun E() { requests++ }
    fun F(interest: com.bilibili.pegasus.data.interestchoose.InterestChoose?) { dialogs++ }
    fun B(fromConfirm: Boolean, choice: bn3.h?) {
        loading = false
        submittedChoice = fromConfirm || choice != null
        completed++
    }
}

class LowActiveInterestChoosePlugin {
    var dialogs = 0
    var loading = true
    var submittedChoice = false
    fun C(interest: com.bilibili.pegasus.data.interestchoose.InterestChoose?) { dialogs++ }
    fun A(fromConfirm: Boolean, choice: bn3.h?, realtime: Boolean) {
        loading = false
        submittedChoice = fromConfirm || choice != null || realtime
    }
}
