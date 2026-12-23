// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package gr1;

import android.content.Context;
import tv.danmaku.bili.update.model.BiliUpgradeInfo;

/** 9.12.0 的更新检查包装层；与网络实现同签名，但不能作为 Hook 边界。 */
public final class a {
    private final c delegate = new c();

    public BiliUpgradeInfo a(Context context) {
        return delegate.a(context);
    }
}
