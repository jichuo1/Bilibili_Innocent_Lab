// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.settings.remote

/** 候选的校验所有权独立于当前服务；旧服务死亡不能作废另一个新候选。 */
internal class ServiceCandidateGate<T : Any> {
    private var candidate: T? = null
    private var epoch = 0L
    @Synchronized fun arrive(value: T): Long { candidate = value; return ++epoch }
    @Synchronized fun remove(value: T) { if (candidate === value) { candidate = null; epoch++ } }
    @Synchronized fun matches(value: T, token: Long): Boolean = candidate === value && epoch == token
}
