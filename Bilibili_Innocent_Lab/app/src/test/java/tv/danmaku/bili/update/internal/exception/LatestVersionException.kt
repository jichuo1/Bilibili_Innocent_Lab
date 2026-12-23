// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package tv.danmaku.bili.update.internal.exception

/**
 * 宿主 `LatestVersionException(String)` 的 JVM 测试替身。
 *
 * 只需要“存在一个接受单个 String 的构造器且是 Throwable 子类”，让
 * `BlockUpdateFeatureInstaller` 的安装期结构校验能走到注册那一步。
 */
class LatestVersionException(message: String) : RuntimeException(message)
