// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.agent.model

/** 进程共享兼容经验与健康统计；任务和媒体内容仍由各任务独立持有。 */
internal object AgentModelRuntime {
    val health = AgentHealthRegistry()
    val chatClient by lazy { AgentModelClient() }
    val decisionClient by lazy { AgentDecisionClient() }
}
