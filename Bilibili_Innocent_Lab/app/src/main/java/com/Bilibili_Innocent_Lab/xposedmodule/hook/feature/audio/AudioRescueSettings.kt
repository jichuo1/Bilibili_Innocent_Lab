// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.audio

import com.Bilibili_Innocent_Lab.xposedmodule.hook.config.HookConfigSource
import com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.FeaturePreferences

internal fun readAudioRescueConfig(source: HookConfigSource) = AudioRescueConfig(
    source.getBoolean(FeaturePreferences.PLAYER_AUDIO_PEAK_GUARD, false),
    source.getInt(FeaturePreferences.PLAYER_AUDIO_CHANNELS, 0).takeIf { it in 0..2 } ?: 0,
    source.getBoolean(FeaturePreferences.PLAYER_AUDIO_NOISE_REDUCTION, false),
    source.getBoolean(FeaturePreferences.PLAYER_AUDIO_VOICE_FOCUS, false)
)
