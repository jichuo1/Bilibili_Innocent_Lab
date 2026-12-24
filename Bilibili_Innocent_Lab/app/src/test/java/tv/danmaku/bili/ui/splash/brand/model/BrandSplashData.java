// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package tv.danmaku.bili.ui.splash.brand.model;
import java.util.List;
public final class BrandSplashData {
    public final List<BrandSplash> list;
    public BrandSplashData(List<BrandSplash> list){ this.list=list; }
    public List<BrandSplash> getBrandList(){ return list; }
}
