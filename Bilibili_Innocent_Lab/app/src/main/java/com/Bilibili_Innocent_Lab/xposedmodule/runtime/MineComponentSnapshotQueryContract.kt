// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.runtime

import java.security.MessageDigest
import com.Bilibili_Innocent_Lab.xposedmodule.BuildConfig

/** “我的”页扫描结果的模块 -> 宿主有序广播查询协议。 */
internal object MineComponentSnapshotQueryContract {
    const val PROTOCOL_VERSION = 1
    val MODULE_PACKAGE: String = BuildConfig.APPLICATION_ID
    const val TARGET_PACKAGE = "tv.danmaku.bili"

    val ACTION_QUERY =
        "$MODULE_PACKAGE.QUERY_MINE_COMPONENT_SNAPSHOT"
    val PERMISSION_QUERY =
        "$MODULE_PACKAGE.permission.QUERY_MINE_COMPONENT_SNAPSHOT"

    const val EXTRA_PROTOCOL_VERSION = "mine_snapshot_protocol_version"
    const val EXTRA_REQUEST_NONCE = "mine_snapshot_request_nonce"
    const val EXTRA_HANDLED = "mine_snapshot_handled"
    const val EXTRA_STATUS = "mine_snapshot_status"
    /** 请求方要哪一个宿主 UI 面的快照；缺省按"我的"页，兼容旧版模块 UI。 */
    const val EXTRA_SURFACE = "mine_snapshot_surface"
    const val EXTRA_PAYLOAD = "mine_snapshot_payload"
    const val EXTRA_PAYLOAD_SHA256 = "mine_snapshot_payload_sha256"
    const val EXTRA_TARGET_VERSION = "mine_snapshot_target_version"
    const val EXTRA_TARGET_UPDATE_TIME = "mine_snapshot_target_update_time"
    const val EXTRA_MODULE_VERSION = "mine_snapshot_module_version"

    const val STATUS_READY = "ready"
    const val STATUS_WAITING_PAGE = "waiting_page"
    const val STATUS_UNSUPPORTED = "unsupported"

    const val RESULT_CODE_UNHANDLED = 0
    const val RESULT_CODE_HANDLED = 0x4d49

    fun isValidNonce(value: String): Boolean =
        value.length in 16..128 && value.all { it.isLetterOrDigit() || it == '-' || it == '_' }

    fun sha256(payload: String): String = MessageDigest.getInstance("SHA-256")
        .digest(payload.toByteArray(Charsets.UTF_8))
        .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }

    fun digestMatches(payload: String, expected: String): Boolean =
        expected.length == 64 && sha256(payload).equals(expected, ignoreCase = true)
}

internal data class MineComponentSnapshotSource(
    val targetVersionCode: Long,
    val targetUpdateTime: Long,
    val moduleVersionCode: Long
) {
    val isComplete: Boolean
        get() = targetVersionCode > 0L && targetUpdateTime > 0L && moduleVersionCode > 0L
}
