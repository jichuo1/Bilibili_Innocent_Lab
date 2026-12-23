// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.settings.remote

/** 只在模块进程内流转的成功凭据，不进入管理器线协议。 */
internal data class RemotePublicationProof(
    val identity: PublicationIdentity,
    val connectionId: Long,
    val intentEpoch: Long,
    val operationCurrent: () -> Boolean
) {
    fun matches(currentIdentity: PublicationIdentity?, connection: Long, epoch: Long): Boolean =
        identity == currentIdentity && connectionId == connection && intentEpoch == epoch && operationCurrent()
}
