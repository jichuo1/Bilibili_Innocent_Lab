// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package kpurifyfixture;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** `Content` 形状：urls 关键词 → 跳转值。 */
public final class Content {
    private final String message;
    private final Map<String, Object> urls;

    public Content(Map<String, Object> urls) { this("", urls); }

    public Content(String message, Map<String, Object> urls) {
        this.message = message;
        this.urls = Collections.unmodifiableMap(new LinkedHashMap<>(urls));
    }

    public String getMessage() { return message; }
    public Map<String, Object> getUrlsMap() { return urls; }

    public static Builder newBuilder(Content prototype) { return new Builder(prototype); }

    public static final class Builder {
        private final String message;
        private final Map<String, Object> urls;

        Builder(Content prototype) { message = prototype.message; urls = new LinkedHashMap<>(prototype.urls); }

        public Builder clearUrls() { urls.clear(); return this; }

        public Builder putAllUrls(Map<String, Object> values) { urls.putAll(values); return this; }

        public Content build() { return new Content(message, urls); }
    }
}
