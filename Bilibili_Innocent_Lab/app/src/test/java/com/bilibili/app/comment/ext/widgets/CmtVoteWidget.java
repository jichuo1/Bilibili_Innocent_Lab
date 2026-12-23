// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.app.comment.ext.widgets;

import android.content.Context;
import android.view.View;
import kotlin.Unit;
import kotlin.jvm.functions.Function0;
import kotlin.jvm.functions.Function1;

public final class CmtVoteWidget extends View {
    public CmtVoteWidget(Context context) {
        super(context);
    }

    public void renamedBind(
            VoteData data,
            CmtThemeStrategy theme,
            Function1<Long, Unit> onVote,
            Function0<Unit> onClose
    ) {
    }

    public void decoy(VoteData data) {
    }

    public static final class VoteData {
    }
}
