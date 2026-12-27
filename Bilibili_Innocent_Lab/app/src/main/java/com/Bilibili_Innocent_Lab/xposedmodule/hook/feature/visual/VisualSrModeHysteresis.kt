// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.visual

/**
 * Asymmetric temporal hysteresis state machine for Auto super-resolution scene routing.
 *
 * - Starts safely in [Mode.LIVE].
 * - Transition frames (black/white/fade) and UI/text-dominant frames (`probUi >= uiFreezeThreshold`)
 *   freeze the current mode so anime title cards / PPT overlays never flicker back to LIVE.
 * - Non-finite probabilities (`NaN`/`Infinity`) freeze the current mode without corrupting counters.
 * - LIVE -> ANIME requires `enterHits` consecutive high-confidence anime frames (>= enterThreshold).
 * - ANIME -> LIVE reacts fast only on genuine live-action frames: single strong live frame
 *   (`probAnime < fastExitThreshold && probLive >= fastExitLiveThreshold`) or `exitHits` frames (< exitThreshold).
 * - Enforces `minDwellNs` between switches when monotonic `nowNs >= 0L` is provided.
 */
internal class VisualSrModeHysteresis(
    private val enterThreshold: Float,
    private val exitThreshold: Float,
    private val fastExitThreshold: Float = 0.25f,
    private val fastExitLiveThreshold: Float = 0.60f,
    private val uiFreezeThreshold: Float = 0.60f,
    private val enterHits: Int = 2,
    private val exitHits: Int = 2,
    private val minDwellNs: Long = DEFAULT_MIN_DWELL_NS
) {
    enum class Mode { LIVE, ANIME }

    var currentMode: Mode = Mode.LIVE
        private set

    private var consecEnter = 0
    private var consecExit = 0
    private var lastSwitchNs = Long.MIN_VALUE

    fun reset() {
        currentMode = Mode.LIVE
        consecEnter = 0
        consecExit = 0
        lastSwitchNs = Long.MIN_VALUE
    }

    fun update(
        probLive: Float,
        probAnime: Float,
        probUi: Float,
        isTransition: Boolean,
        nowNs: Long = -1L
    ): Mode {
        if (isTransition ||
            !probLive.isFinite() ||
            !probAnime.isFinite() ||
            !probUi.isFinite() ||
            probUi >= uiFreezeThreshold
        ) {
            return currentMode
        }
        if (nowNs >= 0L && lastSwitchNs >= 0L && nowNs >= lastSwitchNs && (nowNs - lastSwitchNs) < minDwellNs) {
            consecEnter = 0
            consecExit = 0
            return currentMode
        }
        if (currentMode == Mode.LIVE) {
            if (probAnime >= enterThreshold) {
                consecEnter++
                if (consecEnter >= enterHits) {
                    currentMode = Mode.ANIME
                    consecEnter = 0
                    consecExit = 0
                    if (nowNs >= 0L) lastSwitchNs = nowNs
                }
            } else {
                consecEnter = 0
            }
        } else {
            if (probAnime < fastExitThreshold && probLive >= fastExitLiveThreshold) {
                currentMode = Mode.LIVE
                consecEnter = 0
                consecExit = 0
                if (nowNs >= 0L) lastSwitchNs = nowNs
            } else if (probAnime < exitThreshold) {
                consecExit++
                if (consecExit >= exitHits) {
                    currentMode = Mode.LIVE
                    consecEnter = 0
                    consecExit = 0
                    if (nowNs >= 0L) lastSwitchNs = nowNs
                }
            } else {
                consecExit = 0
            }
        }
        return currentMode
    }

    companion object {
        const val DEFAULT_MIN_DWELL_NS = 2_000_000_000L
    }
}
