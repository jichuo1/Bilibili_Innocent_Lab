// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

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
