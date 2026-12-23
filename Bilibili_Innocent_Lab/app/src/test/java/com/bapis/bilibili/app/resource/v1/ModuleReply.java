// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bapis.bilibili.app.resource.v1;

public final class ModuleReply {
    private final String moduleName;

    public ModuleReply(String moduleName) {
        this.moduleName = moduleName;
    }

    public String getModuleName() {
        return moduleName;
    }

    public static final class Builder {
        private String moduleName;

        public Builder setModuleName(String value) {
            moduleName = value;
            return this;
        }

        public ModuleReply build() {
            return new ModuleReply(moduleName);
        }
    }
}
