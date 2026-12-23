// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginGroupReorderRulesTest {

    private data class FakeRow(val key: String, val isGroup: Boolean, val isCustomGroup: Boolean = false)

    private fun groupHeaderFor(rows: List<FakeRow>, pos: Int): Int {
        for (idx in pos downTo 0) {
            if (rows.getOrNull(idx)?.isGroup == true) return idx
        }
        return -1
    }

    private fun lastGroupPosition(rows: List<FakeRow>, header: Int): Int {
        var end = header
        while (rows.getOrNull(end + 1)?.isGroup == false) end++
        return end
    }

    @Test
    fun dragHandleVisibilityMatchesMovableSemantics() {
        assertFalse(PluginGroupReorderRules.canDragRow(isCustomGroup = false, isMember = true, customGroupCount = 0))
        assertFalse(PluginGroupReorderRules.canDragRow(isCustomGroup = true, isMember = false, customGroupCount = 1))
        assertTrue(PluginGroupReorderRules.canDragRow(isCustomGroup = false, isMember = true, customGroupCount = 1))
        assertTrue(PluginGroupReorderRules.canDragRow(isCustomGroup = true, isMember = false, customGroupCount = 2))
        assertFalse(PluginGroupReorderRules.canDragRow(isCustomGroup = false, isMember = false, customGroupCount = 3))
    }

    @Test
    fun memberMoveAllowsYieldingAcrossAllRowsExceptTopHeader() {
        assertNull(PluginGroupReorderRules.resolveMemberMove(from = 1, to = 0))
        assertNull(PluginGroupReorderRules.resolveMemberMove(from = 3, to = 3))
        assertEquals(2, PluginGroupReorderRules.resolveMemberMove(from = 1, to = 2))
        assertEquals(4, PluginGroupReorderRules.resolveMemberMove(from = 5, to = 4))
    }

    @Test
    fun foldedGroupHeaderMovesCleanlyDownPastMultiMemberGroupAndBlocksImmediateBounceBack() {
        // Group A (members already folded) sits at 0, Group B with 2 members spans 1..3, Ungrouped at 4..5
        val rows = mutableListOf(
            FakeRow("group:A", isGroup = true, isCustomGroup = true),
            FakeRow("group:B", isGroup = true, isCustomGroup = true),
            FakeRow("plugin:b1", isGroup = false),
            FakeRow("plugin:b2", isGroup = false),
            FakeRow("group:", isGroup = true, isCustomGroup = false),
            FakeRow("plugin:u1", isGroup = false)
        )

        val down = PluginGroupReorderRules.resolveGroupMove(
            from = 0,
            to = 1,
            pointerY = 120f,
            reversalThresholdPx = 24f,
            previousSwap = PluginGroupReorderRules.GroupSwapState(),
            isCustomGroupAt = { rows.getOrNull(it)?.isCustomGroup == true },
            keyAt = { rows.getOrNull(it)?.key },
            groupHeaderFor = { groupHeaderFor(rows, it) },
            lastGroupPosition = { lastGroupPosition(rows, it) }
        )
        assertNotNull(down)
        assertEquals(3, down!!.landingIndex)
        rows.add(down.landingIndex, rows.removeAt(0))
        assertEquals(listOf("group:B", "plugin:b1", "plugin:b2", "group:A", "group:", "plugin:u1"), rows.map { it.key })

        // Immediate next frame at same pointerY must not bounce back upward over Group B
        val bounce = PluginGroupReorderRules.resolveGroupMove(
            from = 3,
            to = 2,
            pointerY = 115f,
            reversalThresholdPx = 24f,
            previousSwap = down.nextState,
            isCustomGroupAt = { rows.getOrNull(it)?.isCustomGroup == true },
            keyAt = { rows.getOrNull(it)?.key },
            groupHeaderFor = { groupHeaderFor(rows, it) },
            lastGroupPosition = { lastGroupPosition(rows, it) }
        )
        assertNull(bounce)

        // Cannot drag custom group onto ungrouped header
        val ontoUngrouped = PluginGroupReorderRules.resolveGroupMove(
            from = 3,
            to = 4,
            pointerY = 260f,
            reversalThresholdPx = 24f,
            previousSwap = down.nextState,
            isCustomGroupAt = { rows.getOrNull(it)?.isCustomGroup == true },
            keyAt = { rows.getOrNull(it)?.key },
            groupHeaderFor = { groupHeaderFor(rows, it) },
            lastGroupPosition = { lastGroupPosition(rows, it) }
        )
        assertNull(ontoUngrouped)

        // Deliberate upward drag past reversal threshold swaps cleanly back above Group B
        val reverseUp = PluginGroupReorderRules.resolveGroupMove(
            from = 3,
            to = 2,
            pointerY = 90f,
            reversalThresholdPx = 24f,
            previousSwap = down.nextState,
            isCustomGroupAt = { rows.getOrNull(it)?.isCustomGroup == true },
            keyAt = { rows.getOrNull(it)?.key },
            groupHeaderFor = { groupHeaderFor(rows, it) },
            lastGroupPosition = { lastGroupPosition(rows, it) }
        )
        assertNotNull(reverseUp)
        assertEquals(0, reverseUp!!.landingIndex)
        rows.add(reverseUp.landingIndex, rows.removeAt(3))
        assertEquals(listOf("group:A", "group:B", "plugin:b1", "plugin:b2", "group:", "plugin:u1"), rows.map { it.key })
    }
}
