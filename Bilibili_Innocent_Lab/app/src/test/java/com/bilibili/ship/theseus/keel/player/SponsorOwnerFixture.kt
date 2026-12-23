// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.bilibili.ship.theseus.keel.player

import com.bilibili.app.gemini.base.player.GeminiCommonPlayableParams
import kotlin.coroutines.Continuation

interface SponsorPlayable { fun values(): GeminiCommonPlayableParams }
class TheseusKeelPlayer(@JvmField var current: SponsorPlayable? = null) {
    fun active(): SponsorPlayable? = current
    fun runPlayable(playable: SponsorPlayable, continuation: Continuation<Any?>): Any? {
        current = playable
        return null
    }
}
class `TheseusKeelPlayer$runPlayable$1`(val owner: TheseusKeelPlayer) {
    @JvmField var label = 0
}

/** Renamed keel owner carrying the speed manager field the session locator requires. */
class RenamedSpeedSessionOwner(@JvmField var current: SponsorPlayable? = null) {
    @JvmField val speedManager = com.bilibili.player.tangram.basic.PlaySpeedManagerImpl()
    fun active(): SponsorPlayable? = current
    fun runPlayable(playable: SponsorPlayable, continuation: Continuation<Any?>): Any? {
        current = playable
        return null
    }
}

/** Same-shaped second owner: two verified owners must stay ambiguous, never guessed. */
class SecondSpeedSessionOwner(@JvmField var current: SponsorPlayable? = null) {
    @JvmField val speedManager = com.bilibili.player.tangram.basic.PlaySpeedManagerImpl()
    fun active(): SponsorPlayable? = current
    fun runPlayable(playable: SponsorPlayable, continuation: Continuation<Any?>): Any? {
        current = playable
        return null
    }
}
