// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.live.shoppingcard.service;

import kotlin.coroutines.Continuation;
import kotlin.coroutines.jvm.internal.SuspendLambda;

public final class LiveShoppingCardServiceImpl {
    public static final class prefetchGoods$1 extends SuspendLambda {
        private final long $waitMs;
        private final long $roomId;
        private final LiveShoppingCardServiceImpl this$0;
        private final String $itemId;
        public int label;

        public prefetchGoods$1(long waitMs, long roomId, LiveShoppingCardServiceImpl service, String itemId,
                               Continuation<?> continuation) {
            super(2, null);
            $waitMs = waitMs;
            $roomId = roomId;
            this$0 = service;
            $itemId = itemId;
        }

        @Override public Object invokeSuspend(Object value) { return value; }
    }
}
