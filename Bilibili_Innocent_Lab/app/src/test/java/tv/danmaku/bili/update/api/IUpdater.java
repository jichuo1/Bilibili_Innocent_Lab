// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package tv.danmaku.bili.update.api;

/** JVM 替身：{@code IUpdater} 回调接口。只需要类型存在，内容不参与判据。 */
public interface IUpdater {
    void onUpdate(Object upgradeInfo, boolean forced);
}
