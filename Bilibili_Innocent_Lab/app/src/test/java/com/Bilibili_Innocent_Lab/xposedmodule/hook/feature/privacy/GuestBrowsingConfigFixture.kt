// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.lib.config

/** 宿主未混淆的远程配置门面：getBoolean(String[,boolean]) / getInt(String[,int]) 在 8.84–9.17 均存在。 */
class BLRemoteConfig {
    fun getBoolean(key: String): Boolean = false
    fun getBoolean(key: String, fallback: Boolean): Boolean = fallback
    fun getInt(key: String): Int = 0
    fun getInt(key: String, fallback: Int): Int = fallback
}
