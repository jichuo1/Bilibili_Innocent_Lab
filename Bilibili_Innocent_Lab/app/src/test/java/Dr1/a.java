// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package Dr1;

import android.content.Context;
import tv.danmaku.bili.update.model.BiliUpgradeInfo;

/** 9.14.0 同签名缓存/回退包装层，不能被选成更新网络入口。 */
public final class a {
    public BiliUpgradeInfo a(Context context) { return new c().a(context); }
}
