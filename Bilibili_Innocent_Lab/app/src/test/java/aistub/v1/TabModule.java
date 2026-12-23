// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package aistub.v1;

public class TabModule {
    private final IntroductionTab introduction;

    public TabModule(IntroductionTab introduction) { this.introduction = introduction; }

    public boolean hasIntroduction() { return introduction != null; }
    public IntroductionTab getIntroduction() { return introduction; }

    public static Builder newBuilder(TabModule original) { return new Builder(original); }

    public static final class Builder {
        private IntroductionTab introduction;

        Builder(TabModule original) { introduction = original.introduction; }

        public Builder setIntroduction(IntroductionTab value) { introduction = value; return this; }
        public TabModule build() { return new TabModule(introduction); }
    }
}
