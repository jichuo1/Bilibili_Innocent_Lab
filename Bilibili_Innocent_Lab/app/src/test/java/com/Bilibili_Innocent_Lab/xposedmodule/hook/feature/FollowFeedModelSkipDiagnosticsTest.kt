// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.feature

import com.Bilibili_Innocent_Lab.xposedmodule.hook.HookPointRegistry
import org.junit.Assert.*
import org.junit.Test

class FollowFeedModelSkipDiagnosticsTest {
    @Test fun repeatedBudgetAndParentSkipsHaveBoundedFixedDiagnosticsWithoutAppliedEvidence() {
        val loader = javaClass.classLoader!!
        val stages = ArrayList<FeatureRuntimeStage>()
        val logs = ArrayList<Pair<String, String>>()
        val statuses = ArrayList<Pair<String, String>>()
        val environment = HookEnvironment("tv.danmaku.bili", loader, HookPointRegistry(loader), PlayerPortTestRegistrar(),
            { key, message -> logs += key to message }, { _, _ -> }, { key, value -> statuses += key to value },
            runtimeEvidence = { _, stage, _ -> stages += stage })
        val reported = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        repeat(100) {
            FollowFeedFeatureInstaller.reportModelSkip(environment, reported, "local-module-budget")
            FollowFeedFeatureInstaller.reportModelSkip(environment, reported, "parent-chain-unavailable")
        }
        assertEquals(2, logs.size); assertEquals(2, statuses.size)
        assertTrue(statuses.all { it.first == "follow_feed_model" })
        assertTrue(stages.isEmpty())
    }
}
