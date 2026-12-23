// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package tv.danmaku.bili.ui.watchlater.widget;

import kotlin.Unit;
import kotlin.jvm.functions.Function0;

/** Test fixture: the host's watch-later add action handed to the login helper (9.0.0 `widget.b`). */
public final class b implements Function0<Unit> {
    public int runs = 0;

    @Override
    public Unit invoke() {
        runs++;
        return Unit.INSTANCE;
    }
}
