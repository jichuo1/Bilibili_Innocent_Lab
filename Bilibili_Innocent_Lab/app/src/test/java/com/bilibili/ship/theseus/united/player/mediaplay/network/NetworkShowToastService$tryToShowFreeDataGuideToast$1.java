// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.ship.theseus.united.player.mediaplay.network;

/** 与宿主保留的协程名和 owner 捕获字段一致，不启动真实调度器。 */
public final class NetworkShowToastService$tryToShowFreeDataGuideToast$1 extends kotlin.coroutines.jvm.internal.ContinuationImpl {
    public final PromoNetworkServiceFixture this$0;
    public int label;

    public NetworkShowToastService$tryToShowFreeDataGuideToast$1(PromoNetworkServiceFixture owner) {
        super(null);
        this.this$0 = owner;
    }

    @Override protected Object invokeSuspend(Object result) { return this$0.f(this); }
}
