// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature;

import kotlin.coroutines.Continuation;
import kotlin.coroutines.jvm.internal.SuspendLambda;

public final class MineVipExposureFixture {
    public static final class reportLatencyExposure$1 extends SuspendLambda {
        public int label;

        public reportLatencyExposure$1(MineVipExposureFixture owner, Continuation<?> continuation) {
            super(2, null);
        }

        @Override public Object invokeSuspend(Object value) { return value; }
    }

    public static final class reportExposure$1 extends SuspendLambda {
        public int label;

        public reportExposure$1(Object owner, Continuation<?> continuation) {
            super(2, null);
        }

        @Override public Object invokeSuspend(Object value) { return value; }
    }

    public static final class CardModel {}

    public static final class renderEnums$2 {
        private final MineVipExposureFixture this$0;
        private final CardModel $model;

        public renderEnums$2(MineVipExposureFixture owner, CardModel model) {
            this$0 = owner;
            $model = model;
        }
    }

    public static final class renderEnums$2$3$1 extends SuspendLambda {
        private final CardModel $model;
        public int label;

        public renderEnums$2$3$1(CardModel model, Continuation<?> continuation) {
            super(2, null);
            $model = model;
        }

        @Override public Object invokeSuspend(Object value) { return value; }
    }
}
