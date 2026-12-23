// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package endpagefixture;

import java.util.ArrayList;
import java.util.List;

/** 9.12.0+ 同包合并器：详情页卡片 + 结束页卡片 -> 结束页 UI 卡片。 */
public final class d {
    public List<Object> a(List<Object> detail, List<Object> endPage) {
        List<Object> merged = new ArrayList<>(detail);
        merged.addAll(endPage);
        return merged;
    }
}
