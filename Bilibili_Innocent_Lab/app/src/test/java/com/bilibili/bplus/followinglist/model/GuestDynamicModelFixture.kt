// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.bplus.followinglist.model

/**
 * 模拟动态页未登录视图的登录引导 item（宿主 8.90.2 `model.d5` / 9.16.1 `xS.H1`）：
 * 无参构造器 + 恰好一个自身声明的 boolean 字段。
 */
class GuestDynamicLoginRowFixture {
    var hasMore: Boolean = false
}

/** 反例：推荐流 item 自身字段不止一个 boolean，学习时形状验证必须拒绝。 */
class GuestDynamicFeedItemFixture(val title: String, val cover: String, val upName: String)

/** 反例：单 boolean 字段但没有无参构造器的 item。 */
class GuestDynamicNoCtorItemFixture(val hasMore: Boolean)
