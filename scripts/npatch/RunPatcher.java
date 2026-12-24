// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

import java.security.Security;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

/** Runs the unmodified 833 patcher entry point with its BKS signature provider registered. */
public final class RunPatcher {
    public static void main(String[] args) throws Exception {
        Security.addProvider(new BouncyCastleProvider());
        top.nkbe.npatch.patch.NPatch.main(args);
    }
}
