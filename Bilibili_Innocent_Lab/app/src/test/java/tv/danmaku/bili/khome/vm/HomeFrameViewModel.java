// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package tv.danmaku.bili.khome.vm;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 新首页框架 ViewModel 夹具（宿主里类名未混淆）。
 *
 * <p>真机字段是 {@code StateFlow<HomeFrameState>} / {@code Flow<List<HomeTabItemData>>}；
 * 定位器只看泛型参数，容器类型换成 JDK 自带的 AtomicReference 不影响判定。
 */
public class HomeFrameViewModel {
    public final AtomicReference<Zl1.a> c = new AtomicReference<>();
    public final AtomicReference<List<fm1.n>> e = new AtomicReference<>();
}
