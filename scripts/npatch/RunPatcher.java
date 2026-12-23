// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

import java.security.Security;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

/** Runs the unmodified 833 patcher entry point with its BKS signature provider registered. */
public final class RunPatcher {
    public static void main(String[] args) throws Exception {
        Security.addProvider(new BouncyCastleProvider());
        top.nkbe.npatch.patch.NPatch.main(args);
    }
}
