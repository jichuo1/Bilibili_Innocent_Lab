// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.nativelibrary;

import java.util.Map;

/** Fixture signer: joins the parameters in order and appends a recognisable signature. */
public final class LibBili {
    private LibBili() {}

    public static Object signQuery(Map<String, String> params) {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, String> entry : params.entrySet()) {
            out.append(entry.getKey()).append('=').append(entry.getValue()).append('&');
        }
        return out.append("sign=fixture").toString();
    }
}
