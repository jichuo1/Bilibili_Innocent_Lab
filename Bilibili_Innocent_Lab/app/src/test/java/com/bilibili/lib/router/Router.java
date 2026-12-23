// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.lib.router;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import java.util.ArrayList;
import java.util.List;

/**
 * Shape fixture for the legacy router. The host class is Router with a nested RouterProxy whose open(String), open(Uri),
 * getMExtras and getMContext are public and unobfuscated. open() only records what it was asked to open.
 */
public final class Router {
    public static final class RouterProxy {
        public final List<String> opened = new ArrayList<>();
        public Bundle extras;
        public Context context;

        public void open(String route) {
            opened.add(route);
        }

        public void open(Uri route) {
            opened.add(String.valueOf(route));
        }

        public Bundle getMExtras() {
            return extras;
        }

        public Context getMContext() {
            return context;
        }
    }
}
