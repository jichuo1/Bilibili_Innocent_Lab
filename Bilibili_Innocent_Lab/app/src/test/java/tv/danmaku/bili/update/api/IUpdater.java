// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package tv.danmaku.bili.update.api;

/** JVM 替身：{@code IUpdater} 回调接口。只需要类型存在，内容不参与判据。 */
public interface IUpdater {
    void onUpdate(Object upgradeInfo, boolean forced);
}
