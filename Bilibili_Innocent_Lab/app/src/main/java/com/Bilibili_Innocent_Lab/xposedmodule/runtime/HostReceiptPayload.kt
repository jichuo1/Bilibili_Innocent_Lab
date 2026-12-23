// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.runtime

import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.MineComponentSnapshotCodec

internal object HostReceiptPayload {
    fun validate(channel: String, payload: String, digest: String,
                 source: HostRuntimeDiagnosticsSource, current: HostRuntimeDiagnosticsSource): ReceiptQueryFailure {
        if (!source.isComplete || source != current) return ReceiptQueryFailure.SOURCE_MISMATCH
        val limit = if (channel == HostReceiptWire.DIAGNOSTICS) HostRuntimeDiagnosticsCodec.MAX_PAYLOAD_CHARS
            else MineComponentSnapshotCodec.maxPayloadBytes(channel)
        if (payload.isEmpty() || payload.length > limit) return ReceiptQueryFailure.MALFORMED_RESPONSE
        if (!HostRuntimeDiagnosticsQueryContract.digestMatches(payload, digest)) return ReceiptQueryFailure.DIGEST_MISMATCH
        if (channel == HostReceiptWire.DIAGNOSTICS) {
            if (HostRuntimeDiagnosticsCodec.decodeOrNull(payload) == null) return ReceiptQueryFailure.MALFORMED_RESPONSE
        } else {
            if (channel !in MineComponentSnapshotCodec.ALLOWED_SURFACES) return ReceiptQueryFailure.SURFACE_MISMATCH
            val snapshot = MineComponentSnapshotCodec.decodeOrNull(payload, allowLegacy = false)
                ?: return ReceiptQueryFailure.MALFORMED_RESPONSE
            if (snapshot.surface != channel || snapshot.processName != MineComponentSnapshotQueryContract.TARGET_PACKAGE)
                return ReceiptQueryFailure.SURFACE_MISMATCH
            if (snapshot.entries.isEmpty()) return ReceiptQueryFailure.MALFORMED_RESPONSE
        }
        return ReceiptQueryFailure.NONE
    }
}
