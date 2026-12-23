// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter

import com.Bilibili_Innocent_Lab.xposedmodule.contract.SourceContract
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AdaptResult
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapter.AdaptState
import com.Bilibili_Innocent_Lab.xposedmodule.hook.VersionAdapterContract
import com.Bilibili_Innocent_Lab.xposedmodule.hook.adapter.dex.DexAssistQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

/**
 * 适配后端单一真值注册表（[SyncFamilyRegistry] / [DexFeatureRegistry] / [AdaptDomainCatalog] / [AdaptResultDraft]）完整性护栏：
 *
 * 防止未来新增或调整适配项时出现「改了 `AdaptResult` 漏改编解码/校验/合并/域剥离」或「改了刷新判定漏改后台规划」的跨文件漂移。
 */
class AdaptRegistryCompletenessContractTest {

    private val syncResultFields = setOf(
        "commentLow", "commentHigh", "mineEntry", "pause", "banner", "homeTopBar", "mineVip",
        "blockUpdate", "dynamicTabs", "fullNumbers", "playerPortrait", "playerInteractiveOverlays",
        "pgcAutoActivityPopup", "playerStatusBar", "homeRecommendFeed", "videoRelate", "homeTabs",
        "homeComponents", "mineComponents", "mineAccountMine", "storyFeed", "bottomBar", "playerQuality",
        "teenagersMode", "commentPurify", "commentFilter", "commentTopology", "commentSection", "splashAds"
    )

    private val metadataResultFields = setOf(
        "biliVersionCode", "ts", "hostFingerprint", "protocolFingerprint", "diagnostics",
        "dexSourceFingerprint", "startupExcluded", "coverage", "domainRuleVersions"
    )

    @Test
    fun `every AdaptResult standalone DEX field, DexAssistQuery, PointFamily, and diagnostic is uniquely registered`() {
        val declaredFields = AdaptResult::class.java.declaredFields
            .filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic && !it.name.endsWith("\$delegate") }
            .map { it.name }
            .toSet()

        assertEquals(29, syncResultFields.size)
        assertTrue("All sync fields must exist on AdaptResult", declaredFields.containsAll(syncResultFields))
        assertTrue("All metadata fields must exist on AdaptResult", declaredFields.containsAll(metadataResultFields))

        val standaloneFields = declaredFields - syncResultFields - metadataResultFields
        val standaloneAdapters = DexFeatureRegistry.standaloneAdapters
        assertEquals(
            "Every non-sync, non-metadata AdaptResult field must be registered as a standalone DexFeatureAdapter",
            standaloneFields.size,
            standaloneAdapters.size
        )

        val jsonKeys = standaloneAdapters.map { requireNotNull(it.jsonKey) }
        assertTrue(jsonKeys.all { it.isNotBlank() })
        assertEquals("Standalone JSON keys must be unique", jsonKeys.size, jsonKeys.toSet().size)

        // Every AdaptResult field must have an identical mutable mirror on AdaptResultDraft
        val draftFields = AdaptResultDraft::class.java.declaredFields
            .filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }
            .map { it.name }
            .toSet()
        assertEquals("AdaptResultDraft fields must match AdaptResult 1:1", declaredFields, draftFields)

        // All 61 DexAssistQuery entries partitioned disjointly across 13 AdaptDomains
        assertEquals(VersionAdapterContract.DOMAIN_RULE_VERSIONS.keys, AdaptDomain.entries.map { it.key }.toSet())
        val queryCounts = mutableMapOf<DexAssistQuery, Int>()
        AdaptDomain.entries.forEach { domain ->
            AdaptDomainCatalog.dexQueriesByDomain.getValue(domain).forEach { q ->
                queryCounts[q] = (queryCounts[q] ?: 0) + 1
            }
        }
        assertEquals(DexAssistQuery.entries.toSet(), queryCounts.keys)
        assertTrue("Each DexAssistQuery must belong to exactly one AdaptDomain", queryCounts.values.all { it == 1 })

        // All 29 PointFamily entries uniquely registered in SyncFamilyRegistry and partitioned disjointly across 13 AdaptDomains
        val syncDescriptors = SyncFamilyRegistry.descriptors
        assertEquals("SyncFamilyRegistry must register all 29 PointFamily entries 1:1", PointFamily.entries.size, syncDescriptors.size)
        assertEquals(PointFamily.entries.toSet(), syncDescriptors.map { it.family }.toSet())
        assertEquals("SyncFamilyRegistry property coverage must match syncResultFields 1:1", syncResultFields, syncDescriptors.map { it.read.name }.toSet())
        assertEquals("SyncFamilyRegistry draft write properties must match read properties 1:1", syncDescriptors.map { it.read.name }, syncDescriptors.map { it.write.name })
        val syncJsonKeys = syncDescriptors.map { it.family.key }
        assertEquals("Sync PointFamily JSON keys must be unique", syncJsonKeys.size, syncJsonKeys.toSet().size)
        assertTrue("Sync and standalone JSON keys must be disjoint", (syncJsonKeys.toSet() intersect jsonKeys.toSet()).isEmpty())

        val familyCounts = mutableMapOf<PointFamily, Int>()
        AdaptDomain.entries.forEach { domain ->
            AdaptDomainCatalog.pointFamiliesByDomain.getValue(domain).forEach { f ->
                familyCounts[f] = (familyCounts[f] ?: 0) + 1
            }
        }
        assertEquals(PointFamily.entries.toSet(), familyCounts.keys)
        assertTrue("Each PointFamily must belong to exactly one AdaptDomain", familyCounts.values.all { it == 1 })

        val seenSyncDiags = mutableSetOf<String>()
        syncDescriptors.forEach { d ->
            d.diagnosticIds.forEach { diagId ->
                assertTrue("Duplicate sync diagnosticId $diagId", seenSyncDiags.add(diagId))
                assertTrue(
                    "Sync $diagId must appear in AdaptDomainCatalog.diagnosticIdsByDomain[${d.domain}]",
                    diagId in AdaptDomainCatalog.diagnosticIdsByDomain.getValue(d.domain)
                )
            }
        }

        // All 39 adapters declare unique featureIds & diagnosticIds mapped into their AdaptDomains
        assertEquals(39, DexFeatureRegistry.adapters.size)
        val featureIds = DexFeatureRegistry.adapters.map { it.featureId }
        assertEquals(featureIds.size, featureIds.toSet().size)
        val seenDiags = mutableSetOf<String>()
        DexFeatureRegistry.adapters.forEach { adapter ->
            assertTrue("${adapter.featureId} must declare at least one diagnosticId", adapter.diagnosticIds.isNotEmpty())
            adapter.domainsByDiagnostic.forEach { (diagId, domain) ->
                assertTrue("Duplicate diagnosticId $diagId", seenDiags.add(diagId))
                assertTrue(
                    "$diagId must appear in AdaptDomainCatalog.diagnosticIdsByDomain[$domain]",
                    diagId in AdaptDomainCatalog.diagnosticIdsByDomain.getValue(domain)
                )
            }
        }
    }

    @Test
    fun `core adapter subsystems delegate standalone DEX handling to DexFeatureRegistry without HistorySnapshot duplication`() {
        val versionAdapter = VersionAdapterSource.versionAdapter()
        assertFalse("HistorySnapshot boilerplate must remain eliminated", versionAdapter.contains("class HistorySnapshot"))
        assertTrue(versionAdapter.contains("DexFeatureRegistry.planAll("))
        assertTrue(versionAdapter.contains("DexFeatureRegistry.executeAll("))
        assertTrue(versionAdapter.contains("SyncFamilyRegistry.hasPoint("))
        assertTrue(versionAdapter.contains("SyncFamilyRegistry.startupFamilyMapping"))

        val codec = SourceContract.read("hook/adapter/AdaptResultCodec.kt")
        assertTrue(codec.contains("SyncFamilyRegistry.encodeAll("))
        assertTrue(codec.contains("SyncFamilyRegistry.decodeAll("))
        assertTrue(codec.contains("DexFeatureRegistry.encodeAll("))
        assertTrue(codec.contains("DexFeatureRegistry.decodeAll("))

        val validator = SourceContract.read("hook/adapter/AdaptResultValidator.kt")
        assertTrue(validator.contains("DexFeatureRegistry.validateAll("))

        val merger = SourceContract.read("hook/adapter/AdaptResultMerger.kt")
        assertTrue(merger.contains("SyncFamilyRegistry.mergeAll("))
        assertTrue(merger.contains("SyncFamilyRegistry.stripStartupExcluded("))
        assertTrue(merger.contains("DexFeatureRegistry.mergeAll("))

        val catalog = SourceContract.read("hook/adapter/AdaptDomainCatalog.kt")
        assertTrue(catalog.contains("SyncFamilyRegistry.stripDomains("))
        assertTrue(catalog.contains("DexFeatureRegistry.stripDomains("))
        assertTrue(catalog.contains("SyncFamilyRegistry.descriptors.forEach"))
        assertTrue(catalog.contains("DexFeatureRegistry.adapters.forEach"))
        assertFalse("Sync diagnostic IDs must be derived from SyncFamilyRegistry", catalog.contains("syncDiagnosticIdsByDomain"))
    }

    @Test
    fun `buildDiagnostics performs zero ClassLoader lookups for unrequested plan families`() {
        var loadCalls = 0
        val countingLoader = object : ClassLoader(null) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                loadCalls++
                throw ClassNotFoundException(name)
            }
        }
        val emptyResult = AdaptResultDraft(
            biliVersionCode = 9210200,
            hostFingerprint = "tv.danmaku.bili|9210200|9.21.0|100|100|${VersionAdapterContract.RULE_VERSION}",
            protocolFingerprint = "protocol-v1:0:" + "0".repeat(24)
        ).build()

        val diags = VersionAdapter.buildDiagnostics(
            loader = countingLoader,
            plan = AdaptPlan(1L, emptySet(), emptySet()),
            previous = null,
            r = emptyResult,
            commentTopologyFailureDetail = "",
            hostVersionCode = 9210200
        )
        assertEquals("Unrequested plan must not touch ClassLoader during buildDiagnostics", 0, loadCalls)
        val expectedSyncDiagIds = SyncFamilyRegistry.descriptors.flatMapTo(linkedSetOf()) { it.diagnosticIds }
        assertEquals("buildDiagnostics IDs must match SyncFamilyRegistry.descriptors 1:1", expectedSyncDiagIds, diags.map { it.id }.toSet())
        assertTrue(diags.all { it.state == AdaptState.NOT_APPLICABLE && it.detail == VersionAdapter.PLAN_NOT_REQUESTED })
    }
}
