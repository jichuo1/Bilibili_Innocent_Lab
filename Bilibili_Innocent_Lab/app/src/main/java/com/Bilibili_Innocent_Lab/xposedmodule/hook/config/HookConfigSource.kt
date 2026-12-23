// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.config

/**
 * Hook 安装阶段的只读配置边界。
 *
 * 它只统一功能配置读取，不暴露 Remote Preferences 或框架服务对象。API 102 宿主
 * 只读取启动时已经完成目录、类型、条款版本与摘要校验的不可变快照。
 */
internal interface HookConfigSource {
    /**
     * 本快照对应的配置代际（远端配置协议的 generation）。同步定位计划按它标记自己由哪一份快照生成；
     * 没有代际语义的来源保持 0。
     */
    val revision: Long get() = 0L

    fun getBoolean(key: String, defaultValue: Boolean): Boolean

    fun getInt(key: String, defaultValue: Int): Int

    fun getLong(key: String, defaultValue: Long): Long

    fun getString(key: String, defaultValue: String): String
}

internal class SnapshotHookConfigSource(
    values: Map<String, Any>,
    override val revision: Long = 0L
) : HookConfigSource {
    private val values = values.toMap()

    override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
        values[key] as? Boolean ?: defaultValue

    override fun getInt(key: String, defaultValue: Int): Int =
        values[key] as? Int ?: defaultValue

    override fun getLong(key: String, defaultValue: Long): Long =
        values[key] as? Long ?: defaultValue

    override fun getString(key: String, defaultValue: String): String =
        values[key] as? String ?: defaultValue
}
