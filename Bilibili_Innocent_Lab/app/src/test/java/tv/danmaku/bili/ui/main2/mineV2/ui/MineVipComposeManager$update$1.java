// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package tv.danmaku.bili.ui.main2.mineV2.ui;

import kotlin.coroutines.Continuation;
import kotlin.coroutines.jvm.internal.SuspendLambda;
import tv.danmaku.bili.ui.main2.api.AccountMineV2;

public final class MineVipComposeManager$update$1 extends SuspendLambda {
    private final AccountMineV2 account;
    private final VipFixtureManager manager;
    public int label;

    public MineVipComposeManager$update$1(AccountMineV2 account, VipFixtureManager manager, Continuation<?> continuation) {
        super(2, null);
        this.account = account;
        this.manager = manager;
    }

    @Override public Object invokeSuspend(Object value) { return value; }
}
