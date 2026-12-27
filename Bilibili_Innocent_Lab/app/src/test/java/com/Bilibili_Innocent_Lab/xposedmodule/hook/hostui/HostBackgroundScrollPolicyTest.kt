// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui

import com.Bilibili_Innocent_Lab.xposedmodule.hook.hostui.background.HostBackgroundScrollPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostBackgroundScrollPolicyTest {

    @Test
    fun `remaining discover delay returns zero for structural unprepared or shallow pages`() {
        assertEquals(
            0L,
            HostBackgroundScrollPolicy.remainingDiscoverDelayMs(
                wholePage = false,
                structuralDirty = false,
                prepared = true,
                lastDiscoverUptimeMs = 1_000L,
                lastScrollUptimeMs = 1_000L,
                nowUptimeMs = 1_010L
            )
        )
        assertEquals(
            0L,
            HostBackgroundScrollPolicy.remainingDiscoverDelayMs(
                wholePage = true,
                structuralDirty = true,
                prepared = true,
                lastDiscoverUptimeMs = 1_000L,
                lastScrollUptimeMs = 1_000L,
                nowUptimeMs = 1_010L
            )
        )
        assertEquals(
            0L,
            HostBackgroundScrollPolicy.remainingDiscoverDelayMs(
                wholePage = true,
                structuralDirty = false,
                prepared = false,
                lastDiscoverUptimeMs = 1_000L,
                lastScrollUptimeMs = 1_000L,
                nowUptimeMs = 1_010L
            )
        )
    }

    @Test
    fun `remaining discover delay reflects exact idle and active scroll windows`() {
        // 空闲态窗口为 60ms，已过 20ms 时仅需等待 40ms（而非旧版硬编码 260ms）。
        assertEquals(
            40L,
            HostBackgroundScrollPolicy.remainingDiscoverDelayMs(
                wholePage = true,
                structuralDirty = false,
                prepared = true,
                lastDiscoverUptimeMs = 1_000L,
                lastScrollUptimeMs = 0L,
                nowUptimeMs = 1_020L
            )
        )
        assertEquals(
            0L,
            HostBackgroundScrollPolicy.remainingDiscoverDelayMs(
                wholePage = true,
                structuralDirty = false,
                prepared = true,
                lastDiscoverUptimeMs = 1_000L,
                lastScrollUptimeMs = 0L,
                nowUptimeMs = 1_060L
            )
        )
        // 活跃滚动窗口为 300ms。
        assertEquals(
            200L,
            HostBackgroundScrollPolicy.remainingDiscoverDelayMs(
                wholePage = true,
                structuralDirty = false,
                prepared = true,
                lastDiscoverUptimeMs = 1_000L,
                lastScrollUptimeMs = 1_050L,
                nowUptimeMs = 1_100L
            )
        )
        assertEquals(
            0L,
            HostBackgroundScrollPolicy.remainingDiscoverDelayMs(
                wholePage = true,
                structuralDirty = false,
                prepared = true,
                lastDiscoverUptimeMs = 1_000L,
                lastScrollUptimeMs = 1_050L,
                nowUptimeMs = 1_300L
            )
        )
    }

    @Test
    fun `list top check gate short-circuits steady mid-list frames and breaks skip window on geometry reset`() {
        val gate = HostBackgroundScrollPolicy.ListTopCheckGate()

        // 首次有偏移必查。
        assertTrue(
            gate.shouldCheck(
                offset = 500L,
                mayBeAtTop = false,
                lastScrollDownUptimeMs = 1_000L,
                nowUptimeMs = 1_050L,
                childCount = 6,
                firstChildTop = -120,
                firstChildIdentity = 101
            )
        )
        gate.recordNotAtTop(offset = 500L, childCount = 6, firstChildTop = -120, firstChildIdentity = 101)

        // 完全静止超过 200ms 后仍短路，避免稳态每帧调用 isAtTop。
        assertFalse(
            gate.shouldCheck(
                offset = 500L,
                mayBeAtTop = false,
                lastScrollDownUptimeMs = 1_000L,
                nowUptimeMs = 5_000L,
                childCount = 6,
                firstChildTop = -120,
                firstChildIdentity = 101
            )
        )

        // 向下滚动且首项几何未变、200ms 内跳过。
        assertFalse(
            gate.shouldCheck(
                offset = 650L,
                mayBeAtTop = false,
                lastScrollDownUptimeMs = 5_000L,
                nowUptimeMs = 5_050L,
                childCount = 6,
                firstChildTop = -120,
                firstChildIdentity = 101
            )
        )

        // 程序化 scrollToPosition(0) / notifyDataSetChanged() 未发 dy<0，但首项变化立即突破 200ms 跳过窗口。
        assertTrue(
            gate.shouldCheck(
                offset = 650L,
                mayBeAtTop = false,
                lastScrollDownUptimeMs = 5_000L,
                nowUptimeMs = 5_010L,
                childCount = 6,
                firstChildTop = 0,
                firstChildIdentity = 202
            )
        )
        assertFalse(
            gate.shouldCheck(
                offset = 0L,
                mayBeAtTop = true,
                lastScrollDownUptimeMs = 5_000L,
                nowUptimeMs = 5_020L,
                childCount = 6,
                firstChildTop = 0,
                firstChildIdentity = 202
            )
        )
    }
}
