// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package tv.danmaku.bili.ui.main2.api;

import com.bilibili.lib.homepage.mine.MenuGroup;
import java.util.List;

/** 9.9.x fixture：同时存在 sectionList 与 sectionListV2，定位必须精确选择后者。 */
public final class AccountMine {
    public List<MenuGroup> sectionList;
    public List<MenuGroup> sectionListV2;
    public Object liveTip;
    public Object vipSectionRight;
}
