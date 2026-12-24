// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bapis.bilibili.app.viewunite.v1;

import com.bapis.bilibili.app.viewunite.common.RelateCard;
import java.util.Collections;
import java.util.List;

public class RelatesFeedReply {
    private List<RelateCard> relates = Collections.emptyList();

    public List<RelateCard> getRelatesList() { return relates; }
}
