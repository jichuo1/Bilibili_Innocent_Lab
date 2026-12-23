// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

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
