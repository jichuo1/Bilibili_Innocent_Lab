// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bapis.bilibili.playershared

// protobuf-lite 形状替身：复制 builder 保留非目标数据，默认实例身份可断言。
class ArcConf(val blocked: Boolean = true, val allowed: Boolean = false, val unrelated: String = "original") {
    fun getDisabled() = blocked
    fun getIsSupport() = allowed
    class Builder(original: ArcConf) {
        private var blocked = original.blocked
        private var allowed = original.allowed
        private val unrelated = original.unrelated
        fun setDisabled(value: Boolean) = apply { blocked = value }
        fun setIsSupport(value: Boolean) = apply { allowed = value }
        fun build() = ArcConf(blocked, allowed, unrelated)
    }
    companion object {
        private val DEFAULT = ArcConf(false, false, "default")
        @JvmStatic fun getDefaultInstance() = DEFAULT
        @JvmStatic fun newBuilder(original: ArcConf) = Builder(original)
    }
}
class PlayArcConf(val arcs: Map<Int, ArcConf> = emptyMap(), val unrelated: String = "keep-container") {
    fun getArcConfsMap() = arcs
    class Builder(original: PlayArcConf) {
        private val arcs = original.arcs.toMutableMap()
        private val unrelated = original.unrelated
        fun putArcConfs(id: Int, value: ArcConf) = apply { arcs[id] = value }
        fun build() = PlayArcConf(arcs.toMap(), unrelated)
    }
    companion object {
        private val DEFAULT = PlayArcConf()
        @JvmStatic fun getDefaultInstance() = DEFAULT
        @JvmStatic fun newBuilder(original: PlayArcConf) = Builder(original)
    }
}
