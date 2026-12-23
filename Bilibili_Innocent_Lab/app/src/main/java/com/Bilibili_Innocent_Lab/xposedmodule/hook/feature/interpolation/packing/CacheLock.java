// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.interpolation.packing;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;

final class CacheLock {
    private CacheLock() { }
    static final class Busy extends IOException { Busy() { super("cache_busy"); } }
    static FileLock claim(FileChannel channel) throws IOException {
        final FileLock lock;
        try { lock = channel.tryLock(); }
        catch (OverlappingFileLockException busy) { throw new Busy(); }
        if (lock == null) throw new Busy();
        return lock;
    }
}
