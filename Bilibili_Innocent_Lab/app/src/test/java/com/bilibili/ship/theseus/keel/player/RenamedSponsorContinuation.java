// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bilibili.ship.theseus.keel.player;

public final class RenamedSponsorContinuation extends kotlin.coroutines.jvm.internal.ContinuationImpl {
    public final TheseusKeelPlayer owner;
    public int label;
    public RenamedSponsorContinuation(TheseusKeelPlayer owner, kotlin.coroutines.Continuation<Object> continuation) {
        super(continuation);
        this.owner = owner;
    }
    @Override protected Object invokeSuspend(Object result) { return kotlin.Unit.INSTANCE; }
}
