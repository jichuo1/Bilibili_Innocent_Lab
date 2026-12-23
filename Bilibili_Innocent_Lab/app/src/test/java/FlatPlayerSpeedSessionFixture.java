// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

import kotlin.coroutines.jvm.internal.ContinuationImpl;
import kotlinx.coroutines.CoroutineScope;
import tv.danmaku.biliplayerv2.service.IPlayerCoreService;

/** Models the relocated playable interface and the related core-wrapper constructor. */
public interface FlatPlayerSpeedSessionFixture {
    Params params();

    final class Params {
        public long getAvid() { return 1; }
        public long getCid() { return 2; }
    }

    final class Manager {}

    final class Owner {
        public final Manager manager = new Manager();
        public FlatPlayerSpeedSessionFixture active() { return null; }
        public Object run(FlatPlayerSpeedSessionFixture playable, ContinuationImpl continuation) { return null; }
        public Object other(Decoy value, ContinuationImpl continuation) { return null; }
    }

    interface Decoy {}

    final class Wrapper {
        public Wrapper(IPlayerCoreService core, Owner owner, CoroutineScope scope) {}
    }
}
