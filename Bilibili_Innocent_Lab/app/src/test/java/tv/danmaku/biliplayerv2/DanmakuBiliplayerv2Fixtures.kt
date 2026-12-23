// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package tv.danmaku.biliplayerv2

import tv.danmaku.biliplayerv2.service.IPlayerCoreService

// From SharedPlayerFixture.kt
class PlayerSharingBundle

class PlayerParamsV2 {
    var sharingBundle: PlayerSharingBundle? = null
}

// From SponsorContainerFixture.kt
interface IPlayerContainer {
    fun getPlayerCoreService(): IPlayerCoreService

    class Builder {
        @JvmField val parameters = PlayerParamsV2()
        fun build(): IPlayerContainer = object : IPlayerContainer {
            override fun getPlayerCoreService(): IPlayerCoreService = error("unused fixture core")
        }
    }
}

abstract class PlayerContainer : IPlayerContainer
