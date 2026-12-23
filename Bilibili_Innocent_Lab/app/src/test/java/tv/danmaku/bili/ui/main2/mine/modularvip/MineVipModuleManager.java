// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package tv.danmaku.bili.ui.main2.mine.modularvip;

import android.widget.FrameLayout;
import androidx.viewbinding.ViewBinding;

public final class MineVipModuleManager {
    @SuppressWarnings("unused")
    private TestVipBinding stableBinding;

    public void bind(FrameLayout root) {
        stableBinding = new TestVipBinding(root);
    }
}

// javac emits only a synthetic getRoot(): View on the concrete binding.
final class TestVipBinding extends GenericRoot<FrameLayout> implements ViewBinding {
    TestVipBinding(FrameLayout root) {
        super(root);
    }
}

class GenericRoot<T> {
    private final T root;

    GenericRoot(T root) {
        this.root = root;
    }

    public T getRoot() {
        return root;
    }
}
