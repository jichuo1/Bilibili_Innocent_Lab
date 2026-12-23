// Copyright (c) 2026 jichuo1
// SPDX-License-Identifier: LicenseRef-AGPLNC-3.0-Strict
//
// Licensed under the AGPL-3.0 + NO CLAUDE Strict License (AGPLNC-3.0-Strict).
// Access, use, training, evaluation, or feeding of this work by or into
// Anthropic, PBC or any Claude model/service is strictly prohibited under
// Part I of LICENSE. Part I controls absolutely over Part II.

package com.Bilibili_Innocent_Lab.xposedmodule.plugin

import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.BilpPackageVerifier
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.container.PluginRepository
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.group.PluginGroupArchive
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.group.PluginGroupStore
import com.Bilibili_Innocent_Lab.xposedmodule.plugin.state.PluginInstallUserDecision
import com.bilab.testfixtures.TestZipBuilder
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

class PluginGroupArchiveAndStoreTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun persistedOrderAndExclusiveMembershipSurviveMultipleStoreInstances() {
        val root = temporary.newFolder("groups")
        val store = PluginGroupStore(root, enforcePosixPermissions = false)
        val first = store.create("  第一组  ")
        val second = store.create("第二组")
        assertTrue(store.movePlugin(PLUGIN_A, first.id))
        assertTrue(store.movePlugin(PLUGIN_B, first.id))
        assertTrue(store.moveMember(first.id, PLUGIN_B, -1))
        assertTrue(store.moveGroup(second.id, -1))
        val old = store.readGroups()
        assertEquals(listOf(second.id, first.id), old.map { it.id })
        assertEquals(listOf(PLUGIN_B, PLUGIN_A), old.last().pluginIds)

        val reopened = PluginGroupStore(root, enforcePosixPermissions = false)
        assertTrue(reopened.movePlugin(PLUGIN_A, second.id))
        assertFalse(store.movePlugin(PLUGIN_A, second.id))
        assertEquals("新名称", store.rename(first.id, "新名称").name)
        val imported = reopened.importGroup("第二组", listOf(PLUGIN_A, PLUGIN_B))
        assertEquals(listOf(second.id, first.id, imported.id), store.readGroups().map { it.id })
        assertEquals(listOf(emptyList(), emptyList(), listOf(PLUGIN_A, PLUGIN_B)), store.readGroups().map { it.pluginIds })
        assertEquals(listOf(PLUGIN_B, PLUGIN_A), old.last().pluginIds)
        assertThrows(IllegalArgumentException::class.java) { store.importGroup("重复成员", listOf(PLUGIN_A, PLUGIN_A)) }
        assertEquals(2, reopened.removeMembers(setOf(PLUGIN_A, PLUGIN_B, MISSING_PLUGIN)))
        assertEquals(listOf(second.id, first.id, imported.id), store.readGroups().map { it.id })
        assertTrue(store.readGroups().all { it.pluginIds.isEmpty() })
        assertTrue(store.remove(imported.id))
        assertEquals(listOf(second.id, first.id), reopened.readGroups().map { it.id })
    }

    @Test
    fun crossGroupMovesKeepTheDropBesideTheTargetMember() {
        val root = temporary.newFolder("anchored-members")
        val store = PluginGroupStore(root, enforcePosixPermissions = false)
        val source = store.importGroup("Source", listOf(PLUGIN_A, PLUGIN_D))
        val destination = store.importGroup("Destination", listOf(PLUGIN_B, PLUGIN_C))

        assertTrue(store.movePlugin(PLUGIN_A, destination.id, anchorPluginId = PLUGIN_C))
        assertTrue(store.movePlugin(PLUGIN_D, destination.id, anchorPluginId = PLUGIN_B, placeAfterAnchor = true))
        assertFalse(store.movePlugin(PLUGIN_A, source.id, anchorPluginId = PLUGIN_B))

        val reopened = PluginGroupStore(root, enforcePosixPermissions = false).readGroups()
        assertTrue(reopened.first().pluginIds.isEmpty())
        assertEquals(listOf(PLUGIN_B, PLUGIN_D, PLUGIN_A, PLUGIN_C), reopened.last().pluginIds)
    }

    @Test
    fun archivePreservesExactPackagesAndRequiresEachSelectedInstallDecision() {
        val packageA = buildBilp(PLUGIN_A)
        val packageB = buildBilp(PLUGIN_B)
        val archive = exportGroup(packageA, packageB)
        ZipFile(archive).use { zip ->
            assertEquals(listOf("bilgroup-manifest.json", "packages/$PLUGIN_B.bilp", "packages/$PLUGIN_A.bilp"),
                zip.entries().asSequence().map { it.name }.toList())
            assertArrayEquals(packageA, zip.getInputStream(zip.getEntry("packages/$PLUGIN_A.bilp")).use { it.readBytes() })
            assertArrayEquals(packageB, zip.getInputStream(zip.getEntry("packages/$PLUGIN_B.bilp")).use { it.readBytes() })
        }

        val destination = temporary.newFolder("destination")
        val repo = PluginRepository(destination, enforcePosixPermissions = false)
        val store = PluginGroupStore(destination, enforcePosixPermissions = false)
        val staging = temporary.newFolder("import-stage")
        PluginGroupArchive.inspect(archive, staging, repo, HOST_VERSION).use { preview ->
            assertEquals("原分组", preview.groupName)
            assertEquals(listOf(PLUGIN_B, PLUGIN_A), preview.items.map { it.pluginId })
            assertTrue(preview.items.all { it.preview != null && it.failure == null })
            assertTrue(repo.exportIndexDocument().entries.isEmpty())

            val result = PluginGroupArchive.importReviewed(preview, "导入后改名", store, repo, HOST_VERSION, mapOf(
                PLUGIN_A to PluginInstallUserDecision.INSTALL_DISABLED,
                PLUGIN_B to PluginInstallUserDecision.INSTALL_AND_AUTHORIZE
            ))
            val imported = requireNotNull(result.group)
            assertEquals("导入后改名", imported.name)
            assertEquals(listOf(PLUGIN_B, PLUGIN_A), imported.pluginIds)
            assertNull(result.groupFailure)
            assertTrue(result.items.all { it.outcome != null && it.failure == null })
            assertTrue(repo.exportIndexDocument().entries.associateBy { it.pluginId }.getValue(PLUGIN_B).enabled)
            assertFalse(repo.exportIndexDocument().entries.associateBy { it.pluginId }.getValue(PLUGIN_A).enabled)
            assertNull(repo.grantStore().grantFor(PLUGIN_A))
            assertNotNull(repo.grantStore().grantFor(PLUGIN_B))
            assertEquals(listOf(imported), store.readGroups())
            assertThrows(IllegalStateException::class.java) {
                PluginGroupArchive.importReviewed(preview, "重复确认", store, repo, HOST_VERSION, emptyMap())
            }
        }
        assertTrue(File(staging, "group-imports").listFiles()?.isEmpty() == true)
    }

    @Test
    fun rejectedArchiveEntriesAndChangedReviewedBytesNeverReachInstall() {
        val archive = exportGroup(buildBilp(PLUGIN_A), buildBilp(PLUGIN_B))
        val entries = ZipFile(archive).use { zip ->
            zip.entries().asSequence().associate { it.name to zip.getInputStream(it).use { src -> src.readBytes() } }
        }
        val unsafe = temporary.newFile("unsafe.bilgroup").apply {
            writeBytes(TestZipBuilder.buildZipBytes(entries + ("../unexpected.bilp" to byteArrayOf(1))))
        }
        val badDirectory = temporary.newFile("large-directory.bilgroup").apply {
            val bytes = archive.readBytes()
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(bytes.size - 22 + 12, 2 * 1024 * 1024)
            writeBytes(bytes)
        }
        val mixed = temporary.newFile("mixed.bilgroup").apply {
            val key = "packages/$PLUGIN_B.bilp"
            val changed = entries.getValue(key).clone()
            changed[0] = 0
            writeBytes(TestZipBuilder.buildZipBytes(entries + (key to changed)))
        }
        val destination = temporary.newFolder("mixed-dest")
        val staging = temporary.newFolder("mixed-stage")
        val repo = PluginRepository(destination, enforcePosixPermissions = false)
        val store = PluginGroupStore(destination, enforcePosixPermissions = false)
        assertThrows(IllegalArgumentException::class.java) { PluginGroupArchive.inspect(unsafe, staging, repo, HOST_VERSION) }
        assertThrows(IllegalArgumentException::class.java) { PluginGroupArchive.inspect(badDirectory, staging, repo, HOST_VERSION) }
        PluginGroupArchive.inspect(mixed, staging, repo, HOST_VERSION).use { preview ->
            assertNotNull(preview.items.first { it.pluginId == PLUGIN_B }.failure)
            val staged = requireNotNull(preview.items.first { it.pluginId == PLUGIN_A }.stagedFile)
            assertTrue(staged.setWritable(true))
            staged.writeBytes(buildBilp(PLUGIN_A, version = 2))
            val result = PluginGroupArchive.importReviewed(preview, "失败分组", store, repo, HOST_VERSION, mapOf(
                PLUGIN_A to PluginInstallUserDecision.INSTALL_DISABLED,
                PLUGIN_B to PluginInstallUserDecision.INSTALL_DISABLED
            ))
            assertNull(result.group)
            assertTrue(result.items.all { it.outcome == null && it.failure != null })
            assertTrue(store.readGroups().isEmpty())
            assertTrue(repo.exportIndexDocument().entries.isEmpty())
        }
        PluginGroupArchive.inspect(mixed, staging, repo, HOST_VERSION).use { preview ->
            val result = PluginGroupArchive.importReviewed(preview, "部分成功", store, repo, HOST_VERSION, mapOf(
                PLUGIN_A to PluginInstallUserDecision.INSTALL_DISABLED,
                PLUGIN_B to PluginInstallUserDecision.INSTALL_DISABLED
            ))
            assertEquals(listOf(PLUGIN_A), requireNotNull(result.group).pluginIds)
            assertNotNull(result.items.first { it.pluginId == PLUGIN_B }.failure)
            assertEquals(listOf(PLUGIN_A), repo.exportIndexDocument().entries.map { it.pluginId })
        }
        assertTrue(File(staging, "group-imports").listFiles()?.isEmpty() == true)
    }

    private fun exportGroup(packageA: ByteArray, packageB: ByteArray): File {
        val root = temporary.newFolder()
        val owner = PluginRepository(root, enforcePosixPermissions = false)
        owner.install(packageA, HOST_VERSION).getOrThrow()
        owner.install(packageB, HOST_VERSION).getOrThrow()
        val group = PluginGroupStore(root, enforcePosixPermissions = false)
            .importGroup("原分组", listOf(PLUGIN_B, MISSING_PLUGIN, PLUGIN_A))
        return temporary.newFile().apply {
            outputStream().use { PluginGroupArchive.export(group, owner, it) }
        }
    }

    private fun buildBilp(pluginId: String, version: Int = 1): ByteArray {
        val manifest = JSONObject()
            .put("id", pluginId)
            .put("versionCode", version)
            .put("versionName", "$version.0.0")
            .put("displayName", pluginId)
            .put("tier", "DECLARATIVE_BUNDLE")
            .put("minApiLevel", 1)
            .put("maxApiLevel", 1)
            .put("minHostVersionCode", 1)
            .put("permissions", JSONArray(listOf("L1_CONTENT_FILTER")))
        return TestZipBuilder.buildZipBytes(mapOf(
            BilpPackageVerifier.ENTRY_MANIFEST to manifest.toString().toByteArray(Charsets.UTF_8)
        ))
    }

    companion object {
        private const val HOST_VERSION = 9_210_000L
        private const val PLUGIN_A = "com.example.groups.a"
        private const val PLUGIN_B = "com.example.groups.b"
        private const val PLUGIN_C = "com.example.groups.c"
        private const val PLUGIN_D = "com.example.groups.d"
        private const val MISSING_PLUGIN = "com.example.groups.missing"
    }
}
