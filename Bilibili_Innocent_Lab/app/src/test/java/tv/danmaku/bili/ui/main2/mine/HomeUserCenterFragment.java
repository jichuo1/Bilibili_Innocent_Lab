// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package tv.danmaku.bili.ui.main2.mine;

import android.os.Bundle;
import android.view.View;
import tv.danmaku.bili.ui.main2.mine.modularvip.MineVipModuleManager;
import tv.danmaku.bili.ui.main2.api.AccountMine;

public final class HomeUserCenterFragment {
    @SuppressWarnings("unused")
    private final MineVipModuleManager vipManager = new MineVipModuleManager();

    public MineVipModuleManager vipManager() {
        return vipManager;
    }

    public void onViewCreated(View view, Bundle state) {
    }

    public void onResume() {
    }

    public static void bind(HomeUserCenterFragment fragment, AccountMine accountMine) {
    }

    public final void ug(AccountMine accountMine) {
    }
}
