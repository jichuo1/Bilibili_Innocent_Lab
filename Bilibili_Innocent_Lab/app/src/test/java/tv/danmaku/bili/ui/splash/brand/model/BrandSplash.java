// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package tv.danmaku.bili.ui.splash.brand.model;
public final class BrandSplash {
    public final long id;
    public final String source;
    public final String hash;
    public BrandSplash(long id, String source) { this(id, source, "hash" + id); }
    public BrandSplash(long id, String source, String hash) { this.id=id;this.source=source;this.hash=hash; }
    public long getId(){ return id; }
    public String getSource(){ return source; }
    public String getThumb(){ return "https://example.invalid/"+hash; }
    public String getThumbHash(){ return hash; }
    public String getMode(){ return "normal"; }
    public boolean getShowLogo(){ return true; }
}
