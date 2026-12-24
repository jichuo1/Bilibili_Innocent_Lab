// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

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
