// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature;

import kotlin.coroutines.Continuation;
import kotlin.coroutines.jvm.internal.SuspendLambda;
import tv.danmaku.bili.ui.main2.api.AccountMine;

public final class MineVipNativeUpdateFixture {
    public final void refreshCard(AccountMine account, boolean fromCache) {}

    public final void otherUpdate(AccountMine account) {}

    public static final class update$1 extends SuspendLambda {
        private final AccountMine account;
        private final MineVipNativeUpdateFixture manager;

        public update$1(AccountMine account, MineVipNativeUpdateFixture manager, Continuation<?> continuation) {
            super(2, null);
            this.account = account;
            this.manager = manager;
        }

        @Override public Object invokeSuspend(Object value) { return value; }
    }
}
