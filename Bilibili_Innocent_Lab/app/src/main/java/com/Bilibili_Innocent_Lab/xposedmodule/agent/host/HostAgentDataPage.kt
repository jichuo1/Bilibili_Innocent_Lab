// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.agent.host

import org.json.JSONObject

/** 已投影的业务事实；只保留有界 JSON 与可加入本任务观察集合的身份，不持有宿主响应。 */
internal data class HostAgentDataPage(
    val data: JSONObject,
    val videos: List<HostAgentVideo> = emptyList(),
    val next: String? = null
)
