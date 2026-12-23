// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package kmossfixture

import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.protobuf.ProtoBuf

class KReplyMoss {
    interface Handler { fun onNext(reply: Any?) }
    @Suppress("UNUSED_PARAMETER")
    fun mainList(request: Any, serializer: SerializationStrategy<Any>, decoder: DeserializationStrategy<Any>,
        handler: Handler, protoBuf: ProtoBuf) = Unit
}
