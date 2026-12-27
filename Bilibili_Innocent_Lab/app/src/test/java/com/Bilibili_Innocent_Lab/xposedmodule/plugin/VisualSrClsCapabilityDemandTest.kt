// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: AGPL-3.0-or-later

package com.Bilibili_Innocent_Lab.xposedmodule.plugin

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability.HostCapabilityCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability.PluginPreflight
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.capability.PluginPreflightCandidate
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.runtime.PluginProcessMatcher
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.BackupScope
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.BackupSetting
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.BackupSource
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.ImportStatus
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.SettingValue
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.SettingsBackupCodec
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.SettingsBackupDocument
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.SettingsCatalog
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.SettingsImportPlanner
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.SettingsSnapshot
import com.Bilibili_Innocent_Lab.xposedmodule.settings.backup.StoredSetting
import com.bilab.plugin.api.model.CapabilityVersionRange
import com.bilab.plugin.api.model.PluginCapabilityAccessMode
import com.bilab.plugin.api.model.PluginCapabilityFailureReason
import com.bilab.plugin.api.model.PluginCapabilityRequirement
import com.bilab.plugin.api.model.PluginPermission
import com.bilab.plugin.api.model.PluginProcessScope
import com.bilab.plugin.api.model.PluginTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VisualSrClsCapabilityDemandTest {

    @Test
    fun `host capability catalog registers visual sr cls as observe-only native capability for main and ijkservice`() {
        assertTrue(HostCapabilityCatalog.CATALOG_VERSION >= 3)
        val spec = requireNotNull(HostCapabilityCatalog.spec(CAPABILITY_ID))
        assertEquals(1, spec.descriptor.version)
        assertEquals(setOf(PluginCapabilityAccessMode.OBSERVE), spec.descriptor.supportedAccessModes)
        assertEquals(setOf(PluginProcessScope.MAIN, PluginProcessScope.IJK_SERVICE), spec.descriptor.supportedProcesses)
        assertEquals(PluginPermission.L3_NATIVE_OR_PRIVILEGED, spec.descriptor.requiredPermission)
        assertTrue(spec.descriptor.requiresNativePayload)
        assertTrue(spec.requiresDirectLocator)
        assertTrue(spec.requiredFamilies.isEmpty())
    }

    @Test
    fun `plugin preflight and process matcher allow main and ijkservice while rejecting web process`() {
        val targetProcesses = setOf(PluginProcessScope.MAIN, PluginProcessScope.IJK_SERVICE)
        assertEquals(PluginProcessScope.MAIN, PluginProcessMatcher.resolveScope("tv.danmaku.bili"))
        assertEquals(PluginProcessScope.IJK_SERVICE, PluginProcessMatcher.resolveScope("tv.danmaku.bili:ijkservice"))
        assertNull(PluginProcessMatcher.resolveScope("tv.danmaku.bili:web"))
        assertTrue(PluginProcessMatcher.matchesTargetProcesses("tv.danmaku.bili", targetProcesses))
        assertTrue(PluginProcessMatcher.matchesTargetProcesses("tv.danmaku.bili:ijkservice", targetProcesses))
        assertFalse(PluginProcessMatcher.matchesTargetProcesses("tv.danmaku.bili:web", targetProcesses))

        val candidate = visualSrClsCandidate()
        for (scope in targetProcesses) {
            val result = PluginPreflight.evaluate(candidates = listOf(candidate), processScope = scope)
            assertTrue("Expected no rejected plugins for $scope", result.rejectedPlugins.isEmpty())
            assertEquals(setOf(CAPABILITY_ID), result.acceptedCapabilitiesByPlugin[PLUGIN_ID])
            assertTrue(result.demand.familyRequests.isEmpty())
            assertTrue(result.demand.auxiliaryRequests.isEmpty())
        }
    }

    @Test
    fun `plugin preflight rejects missing native permission write mode and incompatible capability version`() {
        val missingL3 = PluginPreflight.evaluate(
            candidates = listOf(visualSrClsCandidate(grantedPermissions = setOf(PluginPermission.L2_ADAPT_AND_HOOK))),
            processScope = PluginProcessScope.MAIN
        )
        assertEquals(PluginCapabilityFailureReason.PERMISSION_DENIED, missingL3.rejectedPlugins[PLUGIN_ID])

        val writeAttempt = PluginPreflight.evaluate(
            candidates = listOf(visualSrClsCandidate(accessMode = PluginCapabilityAccessMode.WRITE)),
            processScope = PluginProcessScope.MAIN
        )
        assertEquals(PluginCapabilityFailureReason.PERMISSION_DENIED, writeAttempt.rejectedPlugins[PLUGIN_ID])

        val versionMismatch = PluginPreflight.evaluate(
            candidates = listOf(visualSrClsCandidate(versionRange = CapabilityVersionRange(minVersion = 2, maxVersion = 2))),
            processScope = PluginProcessScope.MAIN
        )
        assertEquals(PluginCapabilityFailureReason.API_INCOMPATIBLE, versionMismatch.rejectedPlugins[PLUGIN_ID])
    }

    @Test
    fun `legacy backup with super resolution mode auto imports cleanly as exact`() {
        val modeSpec = SettingsCatalog.byId.getValue(SettingsCatalog.ID_PLAYER_SUPER_RESOLUTION_MODE)
        val record = BackupSetting(modeSpec.id, modeSpec.valueVersion, true, SettingValue.Text("auto"))
        val source = SettingsBackupDocument(
            productId = SettingsCatalog.PRODUCT_ID,
            formatVersion = SettingsBackupCodec.CURRENT_FORMAT_VERSION,
            catalogVersion = 101,
            createdAtEpochMs = 1L,
            source = BackupSource("1.0.0", 1, "test.application"),
            scope = BackupScope(SettingsCatalog.SCOPE_ID, complete = true, recordCount = 1),
            settings = listOf(record)
        )
        val current = SettingsSnapshot(mapOf(modeSpec.id to StoredSetting(true, SettingValue.Text("live"))))
        val plan = SettingsImportPlanner(listOf(modeSpec), SettingsCatalog.CATALOG_VERSION).plan(source, current)
        assertEquals(ImportStatus.EXACT, plan.entries.single().status)
        assertEquals(SettingValue.Text("auto"), plan.writes.single().value)
    }

    private fun visualSrClsCandidate(
        grantedPermissions: Set<PluginPermission> = setOf(
            PluginPermission.L2_ADAPT_AND_HOOK,
            PluginPermission.L3_NATIVE_OR_PRIVILEGED
        ),
        accessMode: PluginCapabilityAccessMode = PluginCapabilityAccessMode.OBSERVE,
        versionRange: CapabilityVersionRange = CapabilityVersionRange(minVersion = 1, maxVersion = 1)
    ) = PluginPreflightCandidate(
        pluginId = PLUGIN_ID,
        versionCode = 1,
        packageSha256 = "a".repeat(64),
        tier = PluginTier.SIGNED_CODE,
        enabled = true,
        grantedPermissions = grantedPermissions,
        requires = listOf(
            PluginCapabilityRequirement(
                capabilityId = CAPABILITY_ID,
                versionRange = versionRange,
                accessMode = accessMode,
                optional = false,
                processes = setOf(PluginProcessScope.MAIN, PluginProcessScope.IJK_SERVICE)
            )
        ),
        targetProcesses = setOf(PluginProcessScope.MAIN, PluginProcessScope.IJK_SERVICE)
    )

    companion object {
        private const val PLUGIN_ID = "com.bilab.plugin.visual.sr_cls"
        private const val CAPABILITY_ID = "host.media.visual_sr_cls"
    }
}
