// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.bapis.bilibili.main.community.reply.v1;

import java.util.Collections;
import java.util.Map;

public final class Content {
    public Map<String, Object> getUrls() {
        return getUrlsMap();
    }

    public Map<String, Object> getUrlsMap() {
        return Collections.emptyMap();
    }

    public String getMessage() {
        return "unchanged";
    }
}
